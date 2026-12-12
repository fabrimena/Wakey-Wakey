package com.fabrimena.wakeywakey.relay.server

import com.fabrimena.wakeywakey.net.Frame
import com.fabrimena.wakeywakey.net.FrameCodec
import com.fabrimena.wakeywakey.net.MessageType
import com.fabrimena.wakeywakey.net.PairRejectReasons
import com.fabrimena.wakeywakey.net.PairingCrypto
import com.fabrimena.wakeywakey.net.PcIdentity
import com.fabrimena.wakeywakey.net.PhoneIdentity
import com.fabrimena.wakeywakey.net.Protocol
import com.fabrimena.wakeywakey.net.ProtocolException
import com.fabrimena.wakeywakey.net.ProtocolJson
import com.fabrimena.wakeywakey.net.SrpServerSession
import com.fabrimena.wakeywakey.relay.core.AttemptResult
import com.fabrimena.wakeywakey.relay.core.PairingWindow
import com.fabrimena.wakeywakey.relay.core.RelayIdentity
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.PublicKey
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPublicKey
import javax.crypto.AEADBadTagException
import kotlin.concurrent.thread

enum class PairingOutcome { PAIRED, REJECTED, WRONG_PIN, FAILED }

/**
 * Puerto de vinculación del relay. Solo está abierto mientras el relay muestra un PIN y solo atiende a
 * celulares de la misma red local, nunca por Tailscale (el nodo incrustado no reenvía este puerto).
 * Es el mismo protocolo que la PC (docs/protocolo.md), así que la app usa el mismo código para ambos.
 */
class PairingServer(
    private val window: PairingWindow,
    private val identity: () -> PcIdentity,
    private val onPaired: (phone: PhoneIdentity, fingerprint: String) -> Unit,
    private val isAllowed: (InetAddress) -> Boolean,
    private val bindAddress: InetAddress? = null,
    private val port: Int = Protocol.PAIRING_PORT,
) {
    private val lock = Any()
    private var server: ServerSocket? = null

    val localPort: Int get() = synchronized(lock) { server?.localPort ?: -1 }

    val isListening: Boolean get() = synchronized(lock) { server != null }

    /** @throws IOException si el puerto está ocupado. */
    fun start() = synchronized(lock) {
        if (server != null) return@synchronized
        val socket = ServerSocket()
        try {
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(bindAddress, port), 4)
        } catch (e: IOException) {
            socket.close()
            throw e
        }
        server = socket
        thread(name = "relay-pairing", isDaemon = true) { acceptLoop(socket) }
    }

    fun stop() = synchronized(lock) {
        runCatching { server?.close() }
        server = null
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (!socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (e: IOException) {
                return
            }
            thread(name = "relay-pairing-conn", isDaemon = true) { handleClient(client) }
        }
    }

    private fun handleClient(client: Socket) {
        client.use {
            try {
                it.tcpNoDelay = true
                it.soTimeout = READ_TIMEOUT_MS
                val input = DataInputStream(BufferedInputStream(it.getInputStream()))
                val output = BufferedOutputStream(it.getOutputStream())
                if (!isAllowed(AddressPolicy.normalize(it.inetAddress))) {
                    // Se lee el saludo antes de responder para que el rechazo llegue antes del cierre.
                    FrameCodec.read(input, 1024)
                    reject(output, PairRejectReasons.NOT_LAN, 0)
                    return
                }
                handle(input, output)
            } catch (e: IOException) {
                // Conexión cortada o tiempo agotado.
            } catch (e: ProtocolException) {
                // Mensaje mal formado.
            }
        }
    }

    /** Atiende una vinculación completa. Público para las pruebas. */
    fun handle(input: InputStream, output: OutputStream): PairingOutcome {
        val hello = readExpecting(input, MessageType.PAIR_HELLO)
        if (ProtocolJson.pairHelloVersion(ProtocolJson.parse(hello.payload)) != Protocol.VERSION) {
            reject(output, PairRejectReasons.BAD_REQUEST, 0)
            return PairingOutcome.REJECTED
        }

        val (allowed, pin) = window.tryBeginAttempt()
        if (allowed != AttemptResult.ALLOWED || pin == null) {
            val reason = when (allowed) {
                AttemptResult.EXPIRED -> PairRejectReasons.EXPIRED
                AttemptResult.LOCKED -> PairRejectReasons.LOCKED
                AttemptResult.BUSY -> PairRejectReasons.BUSY
                else -> PairRejectReasons.CLOSED
            }
            reject(output, reason, 0)
            return PairingOutcome.REJECTED
        }

        var settled = false
        try {
            val srp = SrpServerSession(pin)
            write(
                output,
                MessageType.PAIR_CHALLENGE,
                ProtocolJson.bytes(
                    ProtocolJson.pairChallenge(PairingCrypto.encodeBase64(srp.salt), PairingCrypto.toBase64(srp.b)),
                ),
            )

            val proof = ProtocolJson.pairProofValues(ProtocolJson.parse(readExpecting(input, MessageType.PAIR_PROOF).payload))
            val verified = try {
                srp.verify(PairingCrypto.fromBase64(proof.first), PairingCrypto.fromBase64(proof.second))
            } catch (e: ProtocolException) {
                null
            }
            if (verified == null) {
                // Cualquier prueba que no verifica cuenta como intento: no se puede tantear gratis.
                settled = true
                val left = window.recordFailure()
                reject(output, if (left == 0) PairRejectReasons.LOCKED else PairRejectReasons.WRONG_PIN, left)
                return PairingOutcome.WRONG_PIN
            }

            write(output, MessageType.PAIR_ACCEPT, ProtocolJson.bytes(ProtocolJson.pairAccept(PairingCrypto.toBase64(verified.m2))))
            val clientKey = PairingCrypto.deriveKey(verified.sessionKey, PairingCrypto.LABEL_CLIENT_TO_SERVER)
            val serverKey = PairingCrypto.deriveKey(verified.sessionKey, PairingCrypto.LABEL_SERVER_TO_CLIENT)

            val phone = ProtocolJson.phoneIdentityOf(readSealed(input, MessageType.PAIR_PHONE_IDENTITY, clientKey))
            val fingerprint = validateCertificate(phone.certificate)
            if (phone.phoneId.isBlank() || phone.phoneId.length > 64) throw ProtocolException("Identificador de celular inválido")

            write(
                output,
                MessageType.PAIR_PC_IDENTITY,
                PairingCrypto.seal(serverKey, MessageType.PAIR_PC_IDENTITY, ProtocolJson.bytes(ProtocolJson.pcIdentityJson(identity()))),
            )
            if (!ProtocolJson.pairDoneOk(readSealed(input, MessageType.PAIR_DONE, clientKey))) return PairingOutcome.FAILED

            val name = sanitizeName(phone.phoneName)
            onPaired(phone.copy(phoneName = name), fingerprint)
            settled = true
            window.complete(name)
            return PairingOutcome.PAIRED
        } finally {
            if (!settled) window.abandonAttempt()
        }
    }

    private fun readExpecting(input: InputStream, expected: Int): Frame {
        val frame = FrameCodec.read(input, Protocol.MAX_PAIRING_PAYLOAD)
            ?: throw IOException("La conexión se cerró durante la vinculación")
        if (frame.type != expected) throw ProtocolException("Se esperaba $expected y llegó ${frame.type}")
        return frame
    }

    private fun readSealed(input: InputStream, expected: Int, key: ByteArray) = try {
        ProtocolJson.parse(PairingCrypto.open(key, expected, readExpecting(input, expected).payload))
    } catch (e: AEADBadTagException) {
        throw ProtocolException("Mensaje cifrado inválido", e)
    }

    private fun reject(output: OutputStream, reason: String, attemptsLeft: Int) =
        write(output, MessageType.PAIR_REJECT, ProtocolJson.bytes(ProtocolJson.pairReject(reason, attemptsLeft)))

    private fun write(output: OutputStream, type: Int, payload: ByteArray) = FrameCodec.write(output, type, payload)

    companion object {
        private const val READ_TIMEOUT_MS = 30_000

        /** Sin caracteres de control y de largo razonable, como en la PC. */
        fun sanitizeName(name: String?): String {
            val clean = (name ?: "").filterNot { it.isISOControl() }.trim()
            if (clean.isEmpty()) return "Celular"
            return if (clean.length > 48) clean.take(48) else clean
        }

        /** Comprueba que el certificado sea X.509 con llave EC o RSA y devuelve su huella SHA-256. */
        fun validateCertificate(base64Der: String): String {
            val der = PairingCrypto.decodeBase64(base64Der)
            val key: PublicKey = try {
                RelayIdentity.parseCertificate(der).publicKey
            } catch (e: Exception) {
                throw ProtocolException("Certificado inválido", e)
            }
            if (key !is ECPublicKey && key !is RSAPublicKey) throw ProtocolException("El certificado no tiene una llave EC ni RSA")
            return PairingCrypto.fingerprint(der)
        }
    }
}
