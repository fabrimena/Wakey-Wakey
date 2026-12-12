package com.fabrimena.wakeywakey.relay

import com.fabrimena.wakeywakey.relay.core.AttemptResult
import com.fabrimena.wakeywakey.relay.core.PairedPhone
import com.fabrimena.wakeywakey.relay.core.PairedPhones
import com.fabrimena.wakeywakey.relay.core.PairingWindow
import com.fabrimena.wakeywakey.relay.core.RelayIdentity
import com.fabrimena.wakeywakey.relay.server.AddressPolicy
import com.fabrimena.wakeywakey.relay.server.LanAddress
import com.fabrimena.wakeywakey.relay.server.PairingServer
import com.fabrimena.wakeywakey.relay.server.WakeSender
import com.fabrimena.wakeywakey.relay.tailnet.TailnetStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress

class RelayCoreTest {

    @Test
    fun pairingWindow_expiresAndLocks() {
        var now = 1_000L
        val window = PairingWindow { now }
        assertEquals(AttemptResult.CLOSED, window.tryBeginAttempt().first)

        window.open(durationMs = 60_000, maxAttempts = 2)
        val pin = window.status.value.pin!!
        assertEquals(6, pin.length)
        val (allowed, granted) = window.tryBeginAttempt()
        assertEquals(AttemptResult.ALLOWED, allowed)
        assertEquals(pin, granted)
        assertEquals(AttemptResult.BUSY, window.tryBeginAttempt().first)
        assertEquals(1, window.recordFailure())
        window.tryBeginAttempt()
        assertEquals(0, window.recordFailure())
        assertFalse(window.status.value.open)

        window.open(durationMs = 60_000)
        now += 60_000
        assertEquals(AttemptResult.EXPIRED, window.tryBeginAttempt().first)
        assertEquals("El PIN expiró.", window.status.value.lastEvent)
    }

    @Test
    fun pairingWindow_complete_closes() {
        val window = PairingWindow()
        window.open()
        window.tryBeginAttempt()
        window.complete("Celular")
        assertFalse(window.status.value.open)
        assertEquals("Celular quedó vinculado.", window.status.value.lastEvent)
    }

    @Test
    fun pairedPhones_persistAndReplace() {
        val storage = MemoryStorage()
        val phones = PairedPhones(storage)
        phones.add(PairedPhone("a", "Celular", "AB12", 1L))
        phones.add(PairedPhone("b", "Pixel", "cd34", 2L))
        // Mismo certificado con otro id: reemplaza al anterior.
        phones.add(PairedPhone("c", "Celular nuevo", "ab12", 3L))
        phones.markSeen("b", 9L)

        val reloaded = PairedPhones(storage)
        assertEquals(listOf("b", "c"), reloaded.phones.value.map { it.id })
        assertEquals(9L, reloaded.get("b")!!.lastSeenAt)
        assertNotNull(reloaded.findByFingerprint("AB12"))
        assertTrue(reloaded.remove("b"))
        assertFalse(reloaded.remove("b"))
    }

    @Test
    fun pairedPhones_corruptFile_startsEmpty() {
        assertTrue(PairedPhones(MemoryStorage("{no es json")).phones.value.isEmpty())
    }

    @Test
    fun relayIdentity_roundTrips() {
        val identity = RelayIdentity.generate()
        val decoded = RelayIdentity.decode(identity.encode())
        assertEquals(identity.fingerprint, decoded.fingerprint)
        assertEquals(16, decoded.id.length)
        assertTrue(decoded.privateKey.encoded.contentEquals(identity.privateKey.encoded))
    }

    @Test(expected = java.io.IOException::class)
    fun relayIdentity_garbage_throws() {
        RelayIdentity.decode(byteArrayOf(0, 0, 0, 1, 0, 0, 0, 5, 1, 2))
    }

    @Test
    fun wakeSender_throttlesPerMacAndRejectsInvalid() {
        var now = 0L
        var sent = 0
        val sender = WakeSender({ emptyList() }, { now }, { _, _ -> sent++ })
        assertEquals(WakeSender.Result.INVALID, sender.request("no-es-mac"))
        assertEquals(WakeSender.Result.SENT, sender.request("AA:BB:CC:DD:EE:01"))
        assertEquals(WakeSender.Result.THROTTLED, sender.request("aa-bb-cc-dd-ee-01"))
        assertEquals(WakeSender.Result.SENT, sender.request("AA:BB:CC:DD:EE:02"))
        now += WakeSender.SAME_MAC_INTERVAL_MS
        assertEquals(WakeSender.Result.SENT, sender.request("AA:BB:CC:DD:EE:01"))
        assertEquals(3, sent)
    }

    @Test
    fun wakeSender_limitsPerMinute() {
        var now = 0L
        val sender = WakeSender({ emptyList() }, { now }, { _, _ -> })
        repeat(WakeSender.MAX_PER_WINDOW) { i ->
            assertEquals(WakeSender.Result.SENT, sender.request("AA:BB:CC:DD:%02X:00".format(i)))
        }
        assertEquals(WakeSender.Result.THROTTLED, sender.request("AA:BB:CC:DD:FF:FF"))
        now += WakeSender.WINDOW_MS
        assertEquals(WakeSender.Result.SENT, sender.request("AA:BB:CC:DD:FF:FF"))
    }

    @Test
    fun addressPolicy_lanOnlyForPairing_loopbackForControl() {
        val lan = listOf(LanAddress(InetAddress.getByName("192.168.1.30") as Inet4Address, 24))
        assertTrue(AddressPolicy.isLan(InetAddress.getByName("192.168.1.40"), lan))
        assertFalse(AddressPolicy.isLan(InetAddress.getByName("192.168.2.40"), lan))
        assertFalse(AddressPolicy.isLan(InetAddress.getByName("127.0.0.1"), lan))
        assertFalse(AddressPolicy.isLan(InetAddress.getByName("100.101.102.103"), lan))
        // IPv4 que llega por un socket de doble pila.
        val mapped = InetAddress.getByAddress(byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, -1, -1, -64, -88, 1, 40))
        assertTrue(AddressPolicy.isLan(mapped, lan))
        assertTrue(AddressPolicy.isControlAllowed(InetAddress.getByName("127.0.0.1"), lan))
        assertFalse(AddressPolicy.isControlAllowed(InetAddress.getByName("8.8.8.8"), lan))
        assertEquals("192.168.1.255", lan[0].broadcast.hostAddress)
    }

    @Test
    fun sanitizeName_matchesPc() {
        assertEquals("Celular", PairingServer.sanitizeName("  \u0000 "))
        assertEquals("a".repeat(48), PairingServer.sanitizeName("a".repeat(60)))
        assertEquals("Celular 200", PairingServer.sanitizeName("Celular\n 200".replace("\n", "")))
    }

    @Test
    fun tailnetStatus_parsesGoJson() {
        val running = TailnetStatus.parse("""{"state":"Running","ips":["100.101.102.103"],"dnsName":"wakey-relay.tail1234.ts.net"}""")
        assertTrue(running.running)
        assertEquals("100.101.102.103", running.address)
        val login = TailnetStatus.parse("""{"state":"NeedsLogin","authUrl":"https://login.tailscale.com/a/abc","ips":[]}""")
        assertTrue(login.needsLogin)
        assertEquals("https://login.tailscale.com/a/abc", login.authUrl)
        // Un enlace que no es https no se muestra.
        assertNull(TailnetStatus.parse("""{"state":"NeedsLogin","authUrl":"javascript:x","ips":[]}""").authUrl)
        assertTrue(TailnetStatus.parse("basura").stopped)
    }
}
