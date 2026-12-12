package com.fabrimena.wakeywakey.relay.core

import com.fabrimena.wakeywakey.net.PairingCrypto
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date

/**
 * Llave ECDSA P-256 y certificado autofirmado del relay, como los de la PC. El celular fija la huella
 * del certificado al vincular y después solo confía en ese certificado exacto.
 */
class RelayIdentity(val privateKey: PrivateKey, val certificate: X509Certificate) {

    val certificateDer: ByteArray get() = certificate.encoded

    val fingerprint: String = PairingCrypto.fingerprint(certificate.encoded)

    /** Igual que la PC: los primeros 16 caracteres de la huella del certificado. */
    val id: String get() = fingerprint.take(16)

    /** Formato para guardar: llave PKCS#8 y certificado DER, cada uno con su largo. */
    fun encode(): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use {
            it.writeInt(FORMAT_VERSION)
            it.writeInt(privateKey.encoded.size)
            it.write(privateKey.encoded)
            it.writeInt(certificate.encoded.size)
            it.write(certificate.encoded)
        }
        return out.toByteArray()
    }

    companion object {
        private const val FORMAT_VERSION = 1
        private const val MAX_PART = 16 * 1024
        private const val DAY_MS = 86_400_000L

        fun generate(commonName: String = "Wakey-Wakey Relay", random: SecureRandom = SecureRandom()): RelayIdentity {
            val generator = KeyPairGenerator.getInstance("EC")
            generator.initialize(ECGenParameterSpec("secp256r1"), random)
            val pair = generator.generateKeyPair()

            val now = System.currentTimeMillis()
            val subject = X500Name("CN=$commonName")
            val holder = JcaX509v3CertificateBuilder(
                subject,
                BigInteger(63, random),
                Date(now - DAY_MS),
                // El certificado no caduca en la práctica: lo que vale es su huella, fijada al vincular.
                Date(now + 100 * 365 * DAY_MS),
                subject,
                pair.public,
            ).build(JcaContentSignerBuilder("SHA256withECDSA").build(pair.private))
            return RelayIdentity(pair.private, parseCertificate(holder.encoded))
        }

        /** @throws IOException si los datos no tienen el formato de [encode]. */
        fun decode(bytes: ByteArray): RelayIdentity {
            try {
                DataInputStream(ByteArrayInputStream(bytes)).use { input ->
                    if (input.readInt() != FORMAT_VERSION) throw IOException("Formato de identidad desconocido")
                    val key = readPart(input)
                    val certificate = readPart(input)
                    val privateKey = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(key))
                    return RelayIdentity(privateKey, parseCertificate(certificate))
                }
            } catch (e: IOException) {
                throw e
            } catch (e: Exception) {
                throw IOException("Identidad del relay inválida", e)
            }
        }

        fun parseCertificate(der: ByteArray): X509Certificate =
            CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der)) as X509Certificate

        private fun readPart(input: DataInputStream): ByteArray {
            val length = input.readInt()
            if (length <= 0 || length > MAX_PART) throw IOException("Largo inválido en la identidad")
            return ByteArray(length).also(input::readFully)
        }
    }
}
