package com.fabrimena.wakeywakey.relay.server

import com.fabrimena.wakeywakey.net.ByeReasons
import com.fabrimena.wakeywakey.net.FrameCodec
import com.fabrimena.wakeywakey.net.MessageType
import com.fabrimena.wakeywakey.net.NoticeCodes
import com.fabrimena.wakeywakey.net.PairingCrypto
import com.fabrimena.wakeywakey.net.Protocol
import com.fabrimena.wakeywakey.net.ProtocolException
import com.fabrimena.wakeywakey.net.ProtocolJson
import com.fabrimena.wakeywakey.net.Welcome
import com.fabrimena.wakeywakey.relay.core.PairedPhone
import com.fabrimena.wakeywakey.relay.core.PairedPhones
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.cert.X509Certificate
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

/**
 * Puerto de control del relay: TLS 1.3 con autenticación mutua, igual que la PC, pero solo en modo
 * "command" y solo con Wake, Ping, Unpair y Bye. No hay video ni entrada: lo único que puede hacer un
 * celular vinculado es pedir que se envíe un paquete mágico a la red de la casa.
 */
class ControlServer(
    private val sslContext: SSLContext,
    private val phones: PairedPhones,
    private val welcome: () -> Welcome,
    private val wake: WakeSender,
    private val isAllowed: (InetAddress) -> Boolean,
    private val bindAddress: InetAddress? = null,
    private val port: Int = Protocol.CONTROL_PORT,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private var server: SSLServerSocket? = null
    private val open = AtomicInteger()

    val localPort: Int get() = synchronized(lock) { server?.localPort ?: -1 }

    /** @throws IOException si el puerto está ocupado. */
    fun start() = synchronized(lock) {
        if (server != null) return@synchronized
        val socket = sslContext.serverSocketFactory.createServerSocket() as SSLServerSocket
        try {
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(bindAddress, port), 16)
            socket.enabledProtocols = arrayOf("TLSv1.3")
            socket.needClientAuth = true
        } catch (e: IOException) {
            socket.close()
            throw e
        }
        server = socket
        thread(name = "relay-control", isDaemon = true) { acceptLoop(socket) }
    }

    fun stop() = synchronized(lock) {
        runCatching { server?.close() }
        server = null
    }

    private fun acceptLoop(socket: SSLServerSocket) {
        while (!socket.isClosed) {
            val client = try {
                socket.accept() as SSLSocket
            } catch (e: IOException) {
                return
            }
            // Ni siquiera se empieza TLS con direcciones que no son de la red local ni del nodo de Tailscale.
            if (!isAllowed(AddressPolicy.normalize(client.inetAddress))) {
                runCatching { client.close() }
                continue
            }
            if (open.incrementAndGet() > MAX_CONNECTIONS) {
                open.decrementAndGet()
                runCatching { client.close() }
                continue
            }
            thread(name = "relay-control-conn", isDaemon = true) {
                try {
                    handle(client)
                } finally {
                    open.decrementAndGet()
                }
            }
        }
    }

    private fun handle(client: SSLSocket) {
        client.use { socket ->
            try {
                socket.tcpNoDelay = true
                socket.soTimeout = HANDSHAKE_TIMEOUT_MS
                socket.startHandshake()
                val phone = authenticate(socket) ?: return
                val input = DataInputStream(BufferedInputStream(socket.inputStream))
                val output = socket.outputStream

                val helloFrame = FrameCodec.read(input, Protocol.MAX_PAIRING_PAYLOAD) ?: return
                if (helloFrame.type != MessageType.HELLO) return
                val hello = ProtocolJson.helloOf(ProtocolJson.parse(helloFrame.payload))
                if (hello.version != Protocol.VERSION || hello.mode != Protocol.MODE_COMMAND) {
                    // El relay no tiene pantalla que compartir: solo atiende comandos.
                    send(output, MessageType.BYE, ProtocolJson.bytes(ProtocolJson.bye(ByeReasons.CLIENT)))
                    return
                }

                send(output, MessageType.WELCOME, ProtocolJson.bytes(ProtocolJson.welcomeJson(welcome())))
                phones.markSeen(phone.id, now())
                socket.soTimeout = READ_TIMEOUT_MS
                readLoop(phone, input, output)
            } catch (e: IOException) {
                // Conexión cortada, handshake rechazado o un sondeo TCP para saber si el relay responde.
            } catch (e: ProtocolException) {
                // Mensaje mal formado.
            }
        }
    }

    /** Devuelve el celular dueño del certificado presentado, o null. */
    private fun authenticate(socket: SSLSocket): PairedPhone? {
        val leaf = socket.session.peerCertificates.firstOrNull() as? X509Certificate ?: return null
        return phones.findByFingerprint(PairingCrypto.fingerprint(leaf.encoded))
    }

    private fun readLoop(phone: PairedPhone, input: DataInputStream, output: OutputStream) {
        while (true) {
            val frame = FrameCodec.read(input, Protocol.MAX_PAIRING_PAYLOAD) ?: return
            when (frame.type) {
                MessageType.PING -> if (frame.payload.size == 8) send(output, MessageType.PONG, frame.payload)
                MessageType.WAKE -> {
                    val result = wake.request(ProtocolJson.wakeMac(ProtocolJson.parse(frame.payload)))
                    val notice = when (result) {
                        WakeSender.Result.SENT -> ProtocolJson.notice(NoticeCodes.WAKE_SENT, "Paquete mágico enviado.")
                        WakeSender.Result.THROTTLED -> ProtocolJson.notice(
                            NoticeCodes.WAKE_THROTTLED,
                            "Ya se envió hace un momento.",
                        )
                        WakeSender.Result.INVALID -> null
                    }
                    if (notice != null) send(output, MessageType.NOTICE, ProtocolJson.bytes(notice))
                }
                MessageType.UNPAIR -> {
                    phones.remove(phone.id)
                    send(output, MessageType.BYE, ProtocolJson.bytes(ProtocolJson.bye(ByeReasons.UNPAIRED)))
                    return
                }
                MessageType.BYE -> return
            }
            // Si lo desvincularon desde el relay mientras estaba conectado, se corta.
            if (phones.get(phone.id) == null) {
                send(output, MessageType.BYE, ProtocolJson.bytes(ProtocolJson.bye(ByeReasons.UNPAIRED)))
                return
            }
        }
    }

    private fun send(output: OutputStream, type: Int, payload: ByteArray) = FrameCodec.write(output, type, payload)

    companion object {
        private const val MAX_CONNECTIONS = 4
        private const val HANDSHAKE_TIMEOUT_MS = 8_000
        private const val READ_TIMEOUT_MS = 10_000
    }
}
