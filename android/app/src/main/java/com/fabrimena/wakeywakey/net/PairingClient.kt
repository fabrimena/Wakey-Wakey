package com.fabrimena.wakeywakey.net

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Base64
import javax.crypto.AEADBadTagException

/** La PC rechazó la vinculación (PIN incorrecto, expirado, demasiados intentos, etc.). */
class PairingRejectedException(val reason: String, val attemptsLeft: Int) :
    Exception("La PC rechazó la vinculación: $reason")

/**
 * Lado del celular del protocolo de vinculación (docs/protocolo.md):
 * Hello → Challenge(sal, B) → Proof(A, M1) → Accept(M2) → identidades cifradas → Done.
 *
 * El PIN nunca viaja: SRP-6a demuestra que ambos lo conocen y deriva una clave de sesión con la que
 * se intercambian los certificados. Después, cada lado solo confía en el certificado del otro.
 */
object PairingClient {
    private const val CONNECT_TIMEOUT_MS = 4_000
    private const val READ_TIMEOUT_MS = 20_000

    fun pair(
        address: String,
        port: Int,
        pin: String,
        phoneId: String,
        phoneName: String,
        certificateDer: ByteArray,
    ): PcIdentity {
        Socket().use { socket ->
            socket.tcpNoDelay = true
            socket.soTimeout = READ_TIMEOUT_MS
            socket.connect(InetSocketAddress(address, port), CONNECT_TIMEOUT_MS)
            val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
            val output = BufferedOutputStream(socket.getOutputStream())

            FrameCodec.write(output, MessageType.PAIR_HELLO, ProtocolJson.bytes(ProtocolJson.pairHello()))

            val challengeFrame = readExpecting(input, MessageType.PAIR_CHALLENGE)
            val challenge = ProtocolJson.parse(challengeFrame.payload)
            val salt = Base64.getDecoder().decode(challenge.getString("salt"))
            val serverB = PairingCrypto.fromBase64(challenge.getString("b"))

            val srp = SrpClientSession()
            val (a, m1) = try {
                srp.respond(salt, serverB, pin)
            } catch (e: org.bouncycastle.crypto.CryptoException) {
                throw ProtocolException("La PC envió un valor de SRP inválido", e)
            }
            FrameCodec.write(
                output,
                MessageType.PAIR_PROOF,
                ProtocolJson.bytes(ProtocolJson.pairProof(PairingCrypto.toBase64(a), PairingCrypto.toBase64(m1))),
            )

            val acceptFrame = readExpecting(input, MessageType.PAIR_ACCEPT)
            val m2 = PairingCrypto.fromBase64(ProtocolJson.parse(acceptFrame.payload).getString("m2"))
            val sessionKey = srp.confirm(m2)
                ?: throw ProtocolException("La PC no demostró conocer el PIN. Podría ser un equipo falso.")

            val clientKey = PairingCrypto.deriveKey(sessionKey, PairingCrypto.LABEL_CLIENT_TO_SERVER)
            val serverKey = PairingCrypto.deriveKey(sessionKey, PairingCrypto.LABEL_SERVER_TO_CLIENT)

            val identity = ProtocolJson.phoneIdentity(
                phoneId,
                phoneName,
                Base64.getEncoder().encodeToString(certificateDer),
            )
            FrameCodec.write(
                output,
                MessageType.PAIR_PHONE_IDENTITY,
                PairingCrypto.seal(clientKey, MessageType.PAIR_PHONE_IDENTITY, ProtocolJson.bytes(identity)),
            )

            val pcFrame = readExpecting(input, MessageType.PAIR_PC_IDENTITY)
            val pcJson = try {
                ProtocolJson.parse(PairingCrypto.open(serverKey, MessageType.PAIR_PC_IDENTITY, pcFrame.payload))
            } catch (e: AEADBadTagException) {
                throw ProtocolException("La identidad de la PC no pasó la verificación", e)
            }
            val pc = ProtocolJson.pcIdentity(pcJson)

            FrameCodec.write(
                output,
                MessageType.PAIR_DONE,
                PairingCrypto.seal(clientKey, MessageType.PAIR_DONE, ProtocolJson.bytes(ProtocolJson.pairDone())),
            )
            return pc
        }
    }

    private fun readExpecting(input: DataInputStream, expected: Int): Frame {
        val frame = FrameCodec.read(input, Protocol.MAX_PAIRING_PAYLOAD)
            ?: throw ProtocolException("La PC cerró la conexión")
        if (frame.type == MessageType.PAIR_REJECT) {
            val json = ProtocolJson.parse(frame.payload)
            throw PairingRejectedException(json.optString("reason", "desconocido"), json.optInt("attemptsLeft", 0))
        }
        if (frame.type != expected) throw ProtocolException("Respuesta inesperada de la PC (${frame.type})")
        return frame
    }
}
