package com.fabrimena.wakeywakey.net

import com.fabrimena.wakeywakey.domain.MagicPacket
import com.fabrimena.wakeywakey.domain.Subnets
import org.bouncycastle.crypto.agreement.srp.SRP6Server
import org.bouncycastle.crypto.agreement.srp.SRP6VerifierGenerator
import org.bouncycastle.crypto.digests.SHA256Digest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.security.MessageDigest
import java.security.SecureRandom

class ProtocolTest {

    @Test
    fun frame_roundTrips() {
        val out = ByteArrayOutputStream()
        FrameCodec.write(out, MessageType.TEXT, byteArrayOf(1, 2, 3))
        assertArrayEquals(byteArrayOf(0x24, 0, 0, 3, 1, 2, 3), out.toByteArray())

        val frame = FrameCodec.read(ByteArrayInputStream(out.toByteArray()), 1024)
        assertNotNull(frame)
        assertEquals(MessageType.TEXT, frame!!.type)
        assertArrayEquals(byteArrayOf(1, 2, 3), frame.payload)
        assertNull(FrameCodec.read(ByteArrayInputStream(ByteArray(0)), 1024))
    }

    @Test(expected = IOException::class)
    fun frame_overLimit_throws() {
        FrameCodec.read(ByteArrayInputStream(byteArrayOf(0x24, 0, 1, 0)), 10)
    }

    @Test
    fun mouseMove_isBigEndianAndClamped() {
        assertArrayEquals(byteArrayOf(0, 1, -1, -1), InputMessages.mouseMove(1, -1).payload)
        assertArrayEquals(byteArrayOf(0x7F, -1, -128, 0), InputMessages.mouseMove(100_000, -100_000).payload)
    }

    @Test
    fun magicPacket_layout() {
        val mac = MagicPacket.parseMac("aa-bb-cc-dd-ee-ff")!!
        val packet = MagicPacket.build(mac)
        assertEquals(102, packet.size)
        assertTrue(packet.take(6).all { it == 0xFF.toByte() })
        for (i in 0 until 16) assertArrayEquals(mac, packet.copyOfRange(6 + i * 6, 12 + i * 6))
        assertNull(MagicPacket.parseMac("zz:bb:cc:dd:ee:ff"))
        assertNull(MagicPacket.parseMac("aa:bb"))
    }

    @Test
    fun subnets() {
        val pc = InetAddress.getByName("192.168.1.6") as Inet4Address
        assertEquals("192.168.1.255", Subnets.broadcastOf(pc, 24).hostAddress)
        assertTrue(Subnets.contains(pc, 24, InetAddress.getByName("192.168.1.200") as Inet4Address))
        assertFalse(Subnets.contains(pc, 24, InetAddress.getByName("192.168.2.2") as Inet4Address))
        assertTrue(Subnets.isTailscale("100.101.102.103"))
        assertFalse(Subnets.isTailscale("100.128.0.1"))
        assertFalse(Subnets.isTailscale("192.168.1.6"))
    }

    @Test
    fun pcIdentity_parsesNullTailscale() {
        val json = ProtocolJson.parse(
            """{"pcId":"a","pcName":"PC","certificate":"AA==","lan":[{"address":"192.168.1.6",
               "prefixLength":24,"broadcast":"192.168.1.255","mac":"AA:BB:CC:DD:EE:FF"}],
               "tailscaleAddress":null,"controlPort":47802}""".toByteArray(),
        )
        val pc = ProtocolJson.pcIdentity(json)
        assertNull(pc.tailscaleAddress)
        assertEquals("AA:BB:CC:DD:EE:FF", pc.lan.single().mac)
        assertEquals(pc.lan, ProtocolJson.lanFromJson(ProtocolJson.lanToJson(pc.lan)))
    }

    @Test(expected = ProtocolException::class)
    fun pcIdentity_missingField_throws() {
        ProtocolJson.pcIdentity(ProtocolJson.parse("""{"pcId":"a"}""".toByteArray()))
    }
}

class PairingCryptoTest {

    @Test
    fun srp_correctPin_bothSidesAgree() {
        val (server, salt, b) = server("123456")
        val client = SrpClientSession()
        val (a, m1) = client.respond(salt, b, "123456")

        server.calculateSecret(a)
        assertTrue(server.verifyClientEvidenceMessage(m1))
        val key = client.confirm(server.calculateServerEvidenceMessage())

        assertNotNull(key)
        assertArrayEquals(PairingCrypto.sessionKeyBytes(server.calculateSessionKey()), key)
    }

    @Test
    fun srp_wrongPin_failsOnServer() {
        val (server, salt, b) = server("123456")
        val (a, m1) = SrpClientSession().respond(salt, b, "000000")
        server.calculateSecret(a)
        assertFalse(server.verifyClientEvidenceMessage(m1))
    }

    @Test
    fun srp_fakeServer_isDetected() {
        val (_, salt, b) = server("999999")
        val client = SrpClientSession()
        client.respond(salt, b, "123456")
        assertNull(client.confirm(java.math.BigInteger.valueOf(12345)))
    }

    /**
     * Mismo vector que PairingTests.cs (Verifier_MatchesSharedVector): si cambia cómo se calcula el
     * verificador en uno de los dos lados, el celular y la PC dejarían de poder vincularse.
     */
    @Test
    fun verifier_matchesSharedVectorWithPc() {
        val salt = ByteArray(16) { it.toByte() }
        val generator = SRP6VerifierGenerator().apply { init(PairingCrypto.group, SHA256Digest()) }
        val verifier = generator.generateVerifier(salt, PairingCrypto.SRP_IDENTITY, PairingCrypto.pinBytes("123456"))
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(org.bouncycastle.util.BigIntegers.asUnsignedByteArray(verifier))
            .joinToString("") { "%02x".format(it) }
        assertEquals(SharedVectors.VERIFIER_SHA256, hash)
    }

    @Test
    fun deriveKey_matchesSharedVectorWithPc() {
        val key = PairingCrypto.deriveKey(ByteArray(32), PairingCrypto.LABEL_CLIENT_TO_SERVER)
        assertEquals(SharedVectors.DERIVED_C2S_ZERO_KEY, key.joinToString("") { "%02x".format(it) })
    }

    @Test
    fun sealAndOpen_roundTrip_andDetectTampering() {
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        val sealed = PairingCrypto.seal(key, MessageType.PAIR_DONE, "hola".toByteArray())
        assertArrayEquals("hola".toByteArray(), PairingCrypto.open(key, MessageType.PAIR_DONE, sealed))
        sealed[sealed.size - 1] = (sealed.last().toInt() xor 1).toByte()
        try {
            PairingCrypto.open(key, MessageType.PAIR_DONE, sealed)
            fail("Se esperaba un error de autenticación")
        } catch (e: javax.crypto.AEADBadTagException) {
            // correcto
        }
    }

    private fun server(pin: String): Triple<SRP6Server, ByteArray, java.math.BigInteger> {
        val salt = ByteArray(16).also(SecureRandom()::nextBytes)
        val verifier = SRP6VerifierGenerator().apply { init(PairingCrypto.group, SHA256Digest()) }
            .generateVerifier(salt, PairingCrypto.SRP_IDENTITY, PairingCrypto.pinBytes(pin))
        val server = SRP6Server().apply { init(PairingCrypto.group, verifier, SHA256Digest(), SecureRandom()) }
        return Triple(server, salt, server.generateServerCredentials())
    }

    @Test
    fun srpServerSession_withClient_agreeOnSessionKey() {
        val server = SrpServerSession("482913")
        val client = SrpClientSession()
        val (a, m1) = client.respond(server.salt, server.b, "482913")
        val verified = server.verify(a, m1)
        assertNotNull(verified)
        val clientKey = client.confirm(verified!!.m2)
        assertNotNull(clientKey)
        assertArrayEquals(verified.sessionKey, clientKey)
        assertEquals(PairingCrypto.KEY_LENGTH, clientKey!!.size)
    }

    @Test
    fun srpServerSession_wrongPin_isRejected() {
        val server = SrpServerSession("482913")
        val (a, m1) = SrpClientSession().respond(server.salt, server.b, "000000")
        assertNull(server.verify(a, m1))
    }

    @Test
    fun srpServerSession_invalidA_isRejected() {
        val server = SrpServerSession("482913")
        // A = 0 (mod N) dejaría la clave de sesión predecible: BouncyCastle lo rechaza.
        assertNull(server.verify(java.math.BigInteger.ZERO, java.math.BigInteger.ONE))
        assertEquals(PairingCrypto.SALT_LENGTH, server.salt.size)
    }

    @Test
    fun peerKind_missingOrUnknown_isPc() {
        val pc = ProtocolJson.discovery(
            org.json.JSONObject("""{"version":1,"id":"a","name":"PC","pairing":false,"pairingPort":47801,"controlPort":47802}"""),
            "192.168.1.20",
        )
        assertEquals(PeerKind.PC, pc.kind)
        assertEquals(PeerKind.PC, PeerKind.of("tostadora"))
        assertEquals(PeerKind.RELAY, PeerKind.of("relay"))
    }

    @Test
    fun relayMessages_roundTrip() {
        val discovery = ProtocolJson.discovery(
            ProtocolJson.parse(ProtocolJson.bytes(ProtocolJson.discoveryResponse("abc", "Relay", true, PeerKind.RELAY))),
            "192.168.1.30",
        )
        assertEquals(DiscoveredPc("abc", "Relay", true, 47801, 47802, "192.168.1.30", PeerKind.RELAY), discovery)

        val lan = listOf(LanEndpoint("192.168.1.30", 24, "192.168.1.255", ""))
        val identity = PcIdentity("abc", "Relay", "Y2VydA==", lan, null, 47802, PeerKind.RELAY)
        assertEquals(identity, ProtocolJson.pcIdentity(ProtocolJson.parse(ProtocolJson.bytes(ProtocolJson.pcIdentityJson(identity)))))
        val withTailscale = identity.copy(tailscaleAddress = "100.101.102.103")
        assertEquals(
            withTailscale,
            ProtocolJson.pcIdentity(ProtocolJson.parse(ProtocolJson.bytes(ProtocolJson.pcIdentityJson(withTailscale)))),
        )

        val welcome = Welcome("Relay", emptyList(), 0, lan, "100.101.102.103")
        assertEquals(welcome, ProtocolJson.welcome(ProtocolJson.parse(ProtocolJson.bytes(ProtocolJson.welcomeJson(welcome)))))

        val phone = ProtocolJson.phoneIdentityOf(ProtocolJson.phoneIdentity("id1", "Honor", "Y2VydA=="))
        assertEquals(PhoneIdentity("id1", "Honor", "Y2VydA=="), phone)
        val hello = ProtocolJson.helloOf(ProtocolJson.hello(Protocol.MODE_COMMAND, "Honor", 0, 0, 0, 0))
        assertEquals(Hello(Protocol.VERSION, Protocol.MODE_COMMAND, "Honor"), hello)
        assertEquals("AA:BB:CC:DD:EE:FF", ProtocolJson.wakeMac(ProtocolJson.wake("AA:BB:CC:DD:EE:FF")))
        assertEquals("pin" to "m1", ProtocolJson.pairProofValues(ProtocolJson.pairProof("pin", "m1")))
        assertTrue(ProtocolJson.pairDoneOk(ProtocolJson.pairDone()))
    }

    @Test(expected = ProtocolException::class)
    fun phoneIdentity_incomplete_throwsProtocolException() {
        ProtocolJson.phoneIdentityOf(org.json.JSONObject().put("phoneId", "x"))
    }
}

/** Valores calculados por la PC (WakeyWakey.Core.Tests). Deben coincidir exactamente. */
object SharedVectors {
    const val VERIFIER_SHA256 = "c91618f87e8908b56866e9aee36c874aaf0684a4199f540eeee20b34ff7e38d0"
    const val DERIVED_C2S_ZERO_KEY = "2cb7efa1c4a3894977f36aa5415b62d9a54c809da30bb7b93d1d019a5f864410"
}
