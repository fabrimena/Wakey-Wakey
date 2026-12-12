package com.fabrimena.wakeywakey.relay

import com.fabrimena.wakeywakey.net.ByeReasons
import com.fabrimena.wakeywakey.net.FrameCodec
import com.fabrimena.wakeywakey.net.MessageType
import com.fabrimena.wakeywakey.net.NoticeCodes
import com.fabrimena.wakeywakey.net.PairingClient
import com.fabrimena.wakeywakey.net.PairingCrypto
import com.fabrimena.wakeywakey.net.PairingRejectedException
import com.fabrimena.wakeywakey.net.PcIdentity
import com.fabrimena.wakeywakey.net.PeerKind
import com.fabrimena.wakeywakey.net.Protocol
import com.fabrimena.wakeywakey.net.ProtocolJson
import com.fabrimena.wakeywakey.net.Welcome
import com.fabrimena.wakeywakey.relay.core.PairedPhone
import com.fabrimena.wakeywakey.relay.core.PairedPhones
import com.fabrimena.wakeywakey.relay.core.PairingWindow
import com.fabrimena.wakeywakey.relay.core.RelayIdentity
import com.fabrimena.wakeywakey.relay.core.TextStorage
import com.fabrimena.wakeywakey.relay.server.ControlServer
import com.fabrimena.wakeywakey.relay.server.LanAddress
import com.fabrimena.wakeywakey.relay.server.PairingServer
import com.fabrimena.wakeywakey.relay.server.RelayTls
import com.fabrimena.wakeywakey.relay.server.WakeSender
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.DataInputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Socket
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

class MemoryStorage(var text: String? = null) : TextStorage {
    override fun read(): String? = text
    override fun write(text: String) {
        this.text = text
    }
}

/** Pruebas de los servidores del relay contra el mismo cliente de vinculación que usa la app. */
class RelayServersTest {

    private val loopback: InetAddress = InetAddress.getByName("127.0.0.1")
    private val relayIdentity = RelayIdentity.generate()
    private val phones = PairedPhones(MemoryStorage())
    private val window = PairingWindow()
    private val toStop = mutableListOf<() -> Unit>()

    @After
    fun tearDown() = toStop.forEach { it() }

    private fun waitUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!condition()) {
            check(System.nanoTime() < deadline) { "La condición no se cumplió a tiempo" }
            Thread.sleep(10)
        }
    }

    private fun pairingServer(allowed: Boolean = true): PairingServer {
        val server = PairingServer(
            window = window,
            identity = {
                PcIdentity(
                    relayIdentity.id,
                    "Relay de prueba",
                    PairingCrypto.encodeBase64(relayIdentity.certificateDer),
                    emptyList(),
                    "100.101.102.103",
                    Protocol.CONTROL_PORT,
                    PeerKind.RELAY,
                )
            },
            onPaired = { phone, fingerprint -> phones.add(PairedPhone(phone.phoneId, phone.phoneName, fingerprint, 1L)) },
            isAllowed = { allowed },
            bindAddress = loopback,
            port = 0,
        )
        server.start()
        toStop += server::stop
        return server
    }

    @Test
    fun pairing_withCorrectPin_exchangesIdentities() {
        val server = pairingServer()
        window.open()
        val phone = RelayIdentity.generate("Celular")

        val identity = PairingClient.pair(
            "127.0.0.1", server.localPort, window.status.value.pin!!, "id-celular", "Celular\u0007", phone.certificateDer,
        )

        assertEquals(PeerKind.RELAY, identity.kind)
        assertEquals(relayIdentity.id, identity.pcId)
        assertEquals("100.101.102.103", identity.tailscaleAddress)
        assertEquals(relayIdentity.fingerprint, PairingCrypto.fingerprint(PairingCrypto.decodeBase64(identity.certificate)))
        // El celular termina al enviar PairDone; el relay guarda la vinculación justo después.
        waitUntil { !window.status.value.open }
        val saved = phones.findByFingerprint(phone.fingerprint)
        assertNotNull(saved)
        assertEquals("Celular", saved!!.name)
    }

    @Test
    fun pairing_withWrongPin_countsAttempt() {
        val server = pairingServer()
        window.open()
        val wrong = if (window.status.value.pin == "000000") "111111" else "000000"
        try {
            PairingClient.pair("127.0.0.1", server.localPort, wrong, "id", "Celular", RelayIdentity.generate().certificateDer)
            fail("Debió rechazar el PIN")
        } catch (e: PairingRejectedException) {
            assertEquals("pin", e.reason)
            assertEquals(4, e.attemptsLeft)
        }
        assertTrue(phones.phones.value.isEmpty())
        assertEquals(4, window.status.value.attemptsLeft)
    }

    @Test
    fun pairing_outsideLan_isRejected() {
        val server = pairingServer(allowed = false)
        window.open()
        try {
            PairingClient.pair("127.0.0.1", server.localPort, window.status.value.pin!!, "id", "Celular", RelayIdentity.generate().certificateDer)
            fail("Debió rechazar la dirección")
        } catch (e: PairingRejectedException) {
            assertEquals("not-lan", e.reason)
        }
    }

    @Test
    fun pairing_withoutPin_isRejected() {
        val server = pairingServer()
        try {
            PairingClient.pair("127.0.0.1", server.localPort, "123456", "id", "Celular", RelayIdentity.generate().certificateDer)
            fail("Debió rechazar sin ventana abierta")
        } catch (e: PairingRejectedException) {
            assertEquals("closed", e.reason)
        }
    }

    private class Sent(val packet: ByteArray, val targets: List<InetAddress>)

    private fun controlServer(sent: MutableList<Sent>): ControlServer {
        val lan = listOf(LanAddress(InetAddress.getByName("192.168.1.30") as Inet4Address, 24))
        val wake = WakeSender({ lan }, transmit = { packet, targets -> sent += Sent(packet, targets) })
        val server = ControlServer(
            sslContext = RelayTls.serverContext(relayIdentity, phones),
            phones = phones,
            welcome = { Welcome("Relay de prueba", emptyList(), 0, lan.map { it.toEndpoint() }, null) },
            wake = wake,
            isAllowed = { it.isLoopbackAddress },
            bindAddress = loopback,
            port = 0,
        )
        server.start()
        toStop += server::stop
        return server
    }

    private fun clientSocket(port: Int, phone: RelayIdentity): SSLSocket {
        val context = SSLContext.getInstance("TLSv1.3")
        context.init(arrayOf(ClientKeyManager(phone)), arrayOf(PinnedTrust(relayIdentity.fingerprint)), SecureRandom())
        return (context.socketFactory.createSocket("127.0.0.1", port) as SSLSocket).apply {
            enabledProtocols = arrayOf("TLSv1.3")
            soTimeout = 5_000
            startHandshake()
        }
    }

    private fun hello(socket: SSLSocket, mode: String = Protocol.MODE_COMMAND) = FrameCodec.write(
        socket.outputStream,
        MessageType.HELLO,
        ProtocolJson.bytes(ProtocolJson.hello(mode, "Celular", 0, 0, 0, 0)),
    )

    @Test
    fun control_pairedPhone_canWakeAndUnpair() {
        val sent = mutableListOf<Sent>()
        val server = controlServer(sent)
        val phone = RelayIdentity.generate("Celular")
        phones.add(PairedPhone("p1", "Celular", phone.fingerprint, 1L))

        clientSocket(server.localPort, phone).use { socket ->
            val input = DataInputStream(socket.inputStream)
            hello(socket)
            val welcome = FrameCodec.read(input, Protocol.MAX_PAYLOAD)!!
            assertEquals(MessageType.WELCOME, welcome.type)
            assertEquals("Relay de prueba", ProtocolJson.welcome(ProtocolJson.parse(welcome.payload)).pcName)

            FrameCodec.write(socket.outputStream, MessageType.WAKE, ProtocolJson.bytes(ProtocolJson.wake("AA:BB:CC:DD:EE:FF")))
            val notice = FrameCodec.read(input, Protocol.MAX_PAYLOAD)!!
            assertEquals(MessageType.NOTICE, notice.type)
            assertEquals(NoticeCodes.WAKE_SENT, ProtocolJson.parse(notice.payload).getString("code"))
            assertEquals(1, sent.size)
            assertEquals(102, sent[0].packet.size)
            assertTrue(sent[0].targets.contains(InetAddress.getByName("192.168.1.255")))
            assertTrue(sent[0].targets.contains(InetAddress.getByName("255.255.255.255")))

            FrameCodec.write(socket.outputStream, MessageType.WAKE, ProtocolJson.bytes(ProtocolJson.wake("aa-bb-cc-dd-ee-ff")))
            val throttled = FrameCodec.read(input, Protocol.MAX_PAYLOAD)!!
            assertEquals(NoticeCodes.WAKE_THROTTLED, ProtocolJson.parse(throttled.payload).getString("code"))
            assertEquals(1, sent.size)

            FrameCodec.write(socket.outputStream, MessageType.UNPAIR, ByteArray(0))
            val bye = FrameCodec.read(input, Protocol.MAX_PAYLOAD)!!
            assertEquals(MessageType.BYE, bye.type)
            assertEquals(ByeReasons.UNPAIRED, ProtocolJson.parse(bye.payload).getString("reason"))
        }
        assertNull(phones.get("p1"))
        assertNotNull(phones.phones.value)
    }

    @Test
    fun control_sessionMode_isRefused() {
        val server = controlServer(mutableListOf())
        val phone = RelayIdentity.generate("Celular")
        phones.add(PairedPhone("p1", "Celular", phone.fingerprint, 1L))
        clientSocket(server.localPort, phone).use { socket ->
            hello(socket, Protocol.MODE_SESSION)
            val reply = FrameCodec.read(DataInputStream(socket.inputStream), Protocol.MAX_PAYLOAD)!!
            assertEquals(MessageType.BYE, reply.type)
        }
    }

    @Test
    fun control_unknownPhone_failsHandshake() {
        val server = controlServer(mutableListOf())
        try {
            clientSocket(server.localPort, RelayIdentity.generate("Intruso")).use { socket ->
                // En TLS 1.3 el rechazo del certificado del cliente puede llegar en la primera lectura.
                hello(socket)
                val reply = FrameCodec.read(DataInputStream(socket.inputStream), Protocol.MAX_PAYLOAD)
                assertNull(reply)
            }
        } catch (e: SSLException) {
            // Rechazado en el handshake.
        } catch (e: java.net.SocketException) {
            // Conexión cortada por el relay.
        }
    }

    private class ClientKeyManager(private val identity: RelayIdentity) : X509ExtendedKeyManager() {
        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = "c"
        override fun getCertificateChain(alias: String?): Array<X509Certificate> = arrayOf(identity.certificate)
        override fun getPrivateKey(alias: String?): PrivateKey = identity.privateKey
        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?) = arrayOf("c")
        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null
    }

    private class PinnedTrust(private val expected: String) : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = throw CertificateException()
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            if (PairingCrypto.fingerprint(chain!!.first().encoded) != expected) throw CertificateException("Otro relay")
        }
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
}
