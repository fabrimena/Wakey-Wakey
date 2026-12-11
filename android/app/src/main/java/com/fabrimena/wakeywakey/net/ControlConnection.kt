package com.fabrimena.wakeywakey.net

import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.UserNotAuthenticatedException
import com.fabrimena.wakeywakey.security.PcIdentityMismatchException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket

/** Motivo por el que no se pudo conectar, para mostrarle al usuario qué hacer. */
sealed class ConnectError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** Las llaves necesitan que se valide la huella otra vez. */
    class AuthRequired(cause: Throwable) : ConnectError("Vuelve a validar tu huella", cause)

    /** El teléfono invalidó la llave (se quitó el bloqueo de pantalla). Hay que vincular de nuevo. */
    class KeyInvalidated(cause: Throwable) : ConnectError("La llave de esta PC ya no es válida", cause)

    /** La PC presentó un certificado distinto al vinculado. */
    class WrongPc(cause: Throwable) : ConnectError("La PC no es la que se vinculó", cause)

    /** La PC rechazó a este celular (probablemente lo desvincularon desde la PC). */
    class Rejected(cause: Throwable?) : ConnectError("La PC no reconoce este celular", cause)

    /** Ninguna dirección respondió: la PC está apagada o fuera de alcance. */
    class Unreachable(cause: Throwable?) : ConnectError("No se pudo llegar a la PC", cause)
}

/**
 * Conexión de control con la PC: TLS 1.3 con autenticación mutua sobre TCP. Un hilo lee (video,
 * cursor, respuestas) y otro escribe (entrada); los movimientos del mouse que se acumulan mientras el
 * hilo de escritura está ocupado se suman en uno solo para no agregar latencia.
 */
class ControlConnection private constructor(
    private val socket: SSLSocket,
    private val listener: Listener,
    val welcome: Welcome,
    val remoteAddress: String,
) {
    interface Listener {
        fun onVideoConfig(config: VideoConfig) {}
        fun onVideoFrame(keyFrame: Boolean, data: ByteArray, offset: Int, length: Int) {}
        fun onCursor(x: Int, y: Int, visible: Boolean) {}
        fun onPong(rttNanos: Long) {}
        fun onMonitors(monitors: List<MonitorInfo>) {}
        fun onNotice(code: String, message: String) {}
        fun onClosed(reason: String?, error: Throwable?) {}
    }

    private val input = DataInputStream(BufferedInputStream(socket.inputStream, 256 * 1024))
    private val output = BufferedOutputStream(socket.outputStream, 16 * 1024)
    private val queue = ArrayDeque<Frame>()
    private val lock = Object()

    @Volatile
    private var closed = false

    @Volatile
    private var closeReason: String? = null

    private val reader = Thread(::readLoop, "wakey-reader")
    private val writer = Thread(::writeLoop, "wakey-writer")

    private fun start() {
        reader.priority = Thread.MAX_PRIORITY
        reader.start()
        writer.start()
    }

    /** Encola un mensaje. Nunca bloquea al hilo de la interfaz. */
    fun send(frame: Frame) {
        if (closed) return
        synchronized(lock) {
            val last = queue.lastOrNull()
            if (frame.type == MessageType.MOUSE_MOVE && last?.type == MessageType.MOUSE_MOVE) {
                queue.removeLast()
                queue.addLast(mergeMoves(last, frame))
            } else {
                queue.addLast(frame)
            }
            lock.notifyAll()
        }
    }

    fun sendJson(type: Int, json: org.json.JSONObject) = send(Frame(type, ProtocolJson.bytes(json)))

    fun close(reason: String = "client") {
        if (closed) return
        closeReason = reason
        send(Frame(MessageType.BYE, ProtocolJson.bytes(ProtocolJson.bye(reason))))
        synchronized(lock) {
            closed = true
            lock.notifyAll()
        }
    }

    private fun writeLoop() {
        try {
            while (true) {
                val frame = synchronized(lock) {
                    while (queue.isEmpty() && !closed) lock.wait()
                    queue.removeFirstOrNull()
                } ?: break
                output.write(FrameCodec.encode(frame.type, frame.payload))
                val idle = synchronized(lock) { queue.isEmpty() }
                if (idle) output.flush()
                if (frame.type == MessageType.BYE) break
            }
            output.flush()
        } catch (e: IOException) {
            // El lector detecta el cierre y avisa.
        } finally {
            if (closed) runCatching { socket.close() }
        }
    }

    private fun readLoop() {
        var error: Throwable? = null
        var reason: String? = null
        try {
            while (true) {
                val frame = FrameCodec.read(input, Protocol.MAX_PAYLOAD) ?: break
                when (frame.type) {
                    MessageType.VIDEO_FRAME -> if (frame.payload.size > VIDEO_HEADER) {
                        val keyFrame = (frame.payload[0].toInt() and 0x01) != 0
                        listener.onVideoFrame(keyFrame, frame.payload, VIDEO_HEADER, frame.payload.size - VIDEO_HEADER)
                    }
                    MessageType.CURSOR -> if (frame.payload.size >= 5) {
                        listener.onCursor(
                            InputMessages.readUShort(frame.payload, 0),
                            InputMessages.readUShort(frame.payload, 2),
                            frame.payload[4].toInt() != 0,
                        )
                    }
                    MessageType.PONG -> if (frame.payload.size >= 8) {
                        listener.onPong(System.nanoTime() - InputMessages.readLong(frame.payload, 0))
                    }
                    MessageType.VIDEO_CONFIG -> listener.onVideoConfig(ProtocolJson.videoConfig(ProtocolJson.parse(frame.payload)))
                    MessageType.MONITORS -> listener.onMonitors(
                        ProtocolJson.monitors(org.json.JSONArray(String(frame.payload, Charsets.UTF_8))),
                    )
                    MessageType.NOTICE -> ProtocolJson.parse(frame.payload).let {
                        listener.onNotice(it.optString("code"), it.optString("message"))
                    }
                    MessageType.BYE -> {
                        reason = ProtocolJson.parse(frame.payload).optString("reason")
                        break
                    }
                }
            }
        } catch (e: SocketTimeoutException) {
            error = e
        } catch (e: Exception) {
            if (!closed) error = e
        } finally {
            synchronized(lock) {
                closed = true
                lock.notifyAll()
            }
            runCatching { socket.close() }
            listener.onClosed(reason ?: closeReason, error)
        }
    }

    private fun mergeMoves(a: Frame, b: Frame): Frame {
        fun short(p: ByteArray, i: Int) = ((p[i].toInt() shl 8) or (p[i + 1].toInt() and 0xFF)).toShort().toInt()
        return InputMessages.mouseMove(
            short(a.payload, 0) + short(b.payload, 0),
            short(a.payload, 2) + short(b.payload, 2),
        )
    }

    companion object {
        private const val VIDEO_HEADER = 9 // flags (1) + marca de tiempo (8)
        private const val CONNECT_TIMEOUT_MS = 2_500
        private const val HANDSHAKE_TIMEOUT_MS = 8_000

        /** Sin datos de la PC durante este tiempo, la conexión se da por perdida. */
        const val READ_TIMEOUT_MS = 6_000

        /**
         * Prueba todas las direcciones a la vez (red local y Tailscale) y usa la primera que responde,
         * luego hace el handshake TLS y el saludo. Bloquea: llamar desde un hilo de E/S.
         */
        suspend fun connect(
            candidates: List<String>,
            port: Int,
            tls: SSLContext,
            hello: org.json.JSONObject,
            listener: Listener,
        ): ControlConnection {
            if (candidates.isEmpty()) throw ConnectError.Unreachable(null)
            val tcp = firstReachable(candidates, port)
            val host = tcp.inetAddress.hostAddress ?: candidates.first()
            val ssl = try {
                (tls.socketFactory.createSocket(tcp, host, port, true) as SSLSocket).apply {
                    enabledProtocols = arrayOf("TLSv1.3")
                    soTimeout = HANDSHAKE_TIMEOUT_MS
                    startHandshake()
                }
            } catch (e: Exception) {
                runCatching { tcp.close() }
                throw classify(e)
            }

            try {
                val input = DataInputStream(ssl.inputStream)
                FrameCodec.write(ssl.outputStream, MessageType.HELLO, ProtocolJson.bytes(hello))
                val first = FrameCodec.read(input, Protocol.MAX_PAYLOAD) ?: throw ConnectError.Rejected(null)
                if (first.type == MessageType.BYE) throw ConnectError.Rejected(null)
                if (first.type != MessageType.WELCOME) throw ProtocolException("Respuesta inesperada (${first.type})")
                val welcome = ProtocolJson.welcome(ProtocolJson.parse(first.payload))
                ssl.soTimeout = READ_TIMEOUT_MS
                return ControlConnection(ssl, listener, welcome, host).also { it.start() }
            } catch (e: ConnectError) {
                runCatching { ssl.close() }
                throw e
            } catch (e: Exception) {
                runCatching { ssl.close() }
                throw classify(e)
            }
        }

        private suspend fun firstReachable(candidates: List<String>, port: Int): Socket {
            val result = CompletableDeferred<Socket>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val attempts = candidates.distinct().mapIndexed { index, address ->
                scope.launch {
                    delay(index * 150L) // Ligera preferencia por el orden: primero la red local.
                    if (result.isCompleted) return@launch
                    val socket = Socket()
                    try {
                        socket.tcpNoDelay = true
                        socket.receiveBufferSize = 1 shl 20
                        socket.connect(InetSocketAddress(address, port), CONNECT_TIMEOUT_MS)
                        if (!result.complete(socket)) socket.close()
                    } catch (e: IOException) {
                        runCatching { socket.close() }
                    }
                }
            }
            scope.launch {
                attempts.joinAll()
                result.completeExceptionally(ConnectError.Unreachable(null))
            }
            return result.await()
        }

        /** Traduce las excepciones de TLS y del Keystore a un motivo entendible. */
        fun classify(error: Throwable): ConnectError {
            var cause: Throwable? = error
            while (cause != null) {
                when (cause) {
                    is ConnectError -> return cause
                    is UserNotAuthenticatedException -> return ConnectError.AuthRequired(error)
                    is KeyPermanentlyInvalidatedException -> return ConnectError.KeyInvalidated(error)
                    is PcIdentityMismatchException -> return ConnectError.WrongPc(error)
                }
                cause = cause.cause
            }
            return if (error is SSLException) ConnectError.Rejected(error) else ConnectError.Unreachable(error)
        }
    }
}
