package com.fabrimena.wakeywakey.net

import org.bouncycastle.crypto.agreement.srp.SRP6Client
import org.bouncycastle.crypto.agreement.srp.SRP6Server
import org.bouncycastle.crypto.agreement.srp.SRP6VerifierGenerator
import org.bouncycastle.crypto.agreement.srp.SRP6StandardGroups
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.params.SRP6GroupParameters
import org.bouncycastle.util.BigIntegers
import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Parámetros y primitivas de la vinculación. Deben ser idénticos a los de la PC (PairingCrypto.cs):
 * SRP-6a con el grupo de 2048 bits del RFC 5054 y SHA-256 (BouncyCastle en ambos lados),
 * llaves derivadas con HKDF-Expand y mensajes cifrados con AES-256-GCM.
 */
object PairingCrypto {
    val SRP_IDENTITY: ByteArray = "wakey-wakey".toByteArray(Charsets.US_ASCII)
    const val LABEL_CLIENT_TO_SERVER = "wakey/pair/c2s"
    const val LABEL_SERVER_TO_CLIENT = "wakey/pair/s2c"
    const val KEY_LENGTH = 32
    const val SALT_LENGTH = 16
    private const val NONCE_LENGTH = 12
    private const val TAG_BITS = 128

    val group: SRP6GroupParameters get() = SRP6StandardGroups.rfc5054_2048

    private val random = SecureRandom()

    fun pinBytes(pin: String): ByteArray = pin.toByteArray(Charsets.US_ASCII)

    fun sessionKeyBytes(key: BigInteger): ByteArray = BigIntegers.asUnsignedByteArray(KEY_LENGTH, key)

    /** HKDF-Expand (RFC 5869) de un solo bloque: HMAC-SHA256(clave, etiqueta || 0x01). */
    fun deriveKey(sessionKey: ByteArray, label: String): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(sessionKey, "HmacSHA256"))
        mac.update(label.toByteArray(Charsets.US_ASCII))
        mac.update(0x01)
        return mac.doFinal()
    }

    /** AES-256-GCM. Salida: nonce (12) || texto cifrado || etiqueta (16). El tipo va como dato asociado. */
    fun seal(key: ByteArray, type: Int, plaintext: ByteArray): ByteArray {
        val nonce = ByteArray(NONCE_LENGTH).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(byteArrayOf(type.toByte()))
        return nonce + cipher.doFinal(plaintext)
    }

    /** @throws javax.crypto.AEADBadTagException si el mensaje fue alterado o la llave no coincide. */
    fun open(key: ByteArray, type: Int, sealed: ByteArray): ByteArray {
        if (sealed.size < NONCE_LENGTH + TAG_BITS / 8) throw ProtocolException("Mensaje cifrado demasiado corto")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(key, "AES"),
            GCMParameterSpec(TAG_BITS, sealed, 0, NONCE_LENGTH),
        )
        cipher.updateAAD(byteArrayOf(type.toByte()))
        return cipher.doFinal(sealed, NONCE_LENGTH, sealed.size - NONCE_LENGTH)
    }

    fun toBase64(value: BigInteger): String = encodeBase64(BigIntegers.asUnsignedByteArray(value))

    fun fromBase64(value: String): BigInteger {
        val bytes = try {
            decodeBase64(value)
        } catch (e: ProtocolException) {
            throw ProtocolException("Entero de SRP no es base64", e)
        }
        if (bytes.isEmpty() || bytes.size > 512) throw ProtocolException("Entero de SRP con longitud inválida")
        return BigInteger(1, bytes)
    }

    /**
     * Base64 estándar. Se usa el de BouncyCastle porque java.util.Base64 no existe en Android 7, donde
     * corre el relay.
     */
    fun encodeBase64(bytes: ByteArray): String = org.bouncycastle.util.encoders.Base64.toBase64String(bytes)

    /** @throws ProtocolException si el texto no es base64 válido. */
    fun decodeBase64(text: String): ByteArray = try {
        org.bouncycastle.util.encoders.Base64.decode(text)
    } catch (e: RuntimeException) {
        throw ProtocolException("Texto base64 inválido", e)
    }

    /** Huella SHA-256 de un certificado (DER), en hexadecimal minúscula. */
    fun fingerprint(certificateDer: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(certificateDer).joinToString("") { "%02x".format(it) }
}

/** Lado del celular de SRP-6a. */
class SrpClientSession(random: SecureRandom = SecureRandom()) {
    private val client = SRP6Client().apply { init(PairingCrypto.group, SHA256Digest(), random) }

    /** Calcula A y la prueba M1 a partir de la sal, el B de la PC y el PIN. */
    fun respond(salt: ByteArray, serverB: BigInteger, pin: String): Pair<BigInteger, BigInteger> {
        val a = client.generateClientCredentials(salt, PairingCrypto.SRP_IDENTITY, PairingCrypto.pinBytes(pin))
        client.calculateSecret(serverB)
        return a to client.calculateClientEvidenceMessage()
    }

    /** Verifica M2. Si la PC no demuestra conocer el PIN (una PC falsa), devuelve null. */
    fun confirm(serverM2: BigInteger): ByteArray? = try {
        if (client.verifyServerEvidenceMessage(serverM2)) {
            PairingCrypto.sessionKeyBytes(client.calculateSessionKey())
        } else {
            null
        }
    } catch (e: org.bouncycastle.crypto.CryptoException) {
        null
    }
}

/**
 * Lado del servidor de SRP-6a (el relay; la PC hace lo mismo en PairingCrypto.cs). Con el PIN genera
 * una sal y un verificador nuevos en cada intento, de modo que una prueba solo sirve para una conexión.
 */
class SrpServerSession(pin: String, random: SecureRandom = SecureRandom()) {
    val salt: ByteArray = ByteArray(PairingCrypto.SALT_LENGTH).also(random::nextBytes)
    private val server = SRP6Server()
    val b: BigInteger

    init {
        val verifier = SRP6VerifierGenerator().run {
            init(PairingCrypto.group, SHA256Digest())
            generateVerifier(salt, PairingCrypto.SRP_IDENTITY, PairingCrypto.pinBytes(pin))
        }
        server.init(PairingCrypto.group, verifier, SHA256Digest(), random)
        b = server.generateServerCredentials()
    }

    /** Resultado de una prueba correcta: M2 para el celular y la clave de sesión. */
    class Verified(val m2: BigInteger, val sessionKey: ByteArray)

    /** Verifica A y M1 del celular. Devuelve null si el PIN no coincide o los valores son inválidos. */
    fun verify(clientA: BigInteger, clientM1: BigInteger): Verified? = try {
        server.calculateSecret(clientA)
        if (server.verifyClientEvidenceMessage(clientM1)) {
            Verified(server.calculateServerEvidenceMessage(), PairingCrypto.sessionKeyBytes(server.calculateSessionKey()))
        } else {
            null
        }
    } catch (e: org.bouncycastle.crypto.CryptoException) {
        null
    }
}
