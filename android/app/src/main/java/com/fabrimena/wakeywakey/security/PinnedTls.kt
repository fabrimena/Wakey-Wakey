package com.fabrimena.wakeywakey.security

import com.fabrimena.wakeywakey.net.PairingCrypto
import java.net.Socket
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509ExtendedTrustManager

/**
 * Confía solo en el certificado exacto de la PC vinculada (su huella SHA-256 se guardó al vincular).
 * No se usa ninguna autoridad certificadora: una PC impostora no puede hacerse pasar por la tuya.
 */
class PinnedTrustManager(private val expectedSha256: String) : X509ExtendedTrustManager() {

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = verify(chain)

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) =
        verify(chain)

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) =
        verify(chain)

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
        throw CertificateException("Este celular no acepta conexiones entrantes")

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) =
        throw CertificateException("Este celular no acepta conexiones entrantes")

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) =
        throw CertificateException("Este celular no acepta conexiones entrantes")

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    private fun verify(chain: Array<out X509Certificate>?) {
        val leaf = chain?.firstOrNull() ?: throw CertificateException("La PC no envió certificado")
        val actual = PairingCrypto.fingerprint(leaf.encoded)
        val matches = MessageDigest.isEqual(
            actual.toByteArray(Charsets.US_ASCII),
            expectedSha256.lowercase().toByteArray(Charsets.US_ASCII),
        )
        if (!matches) throw PcIdentityMismatchException()
    }
}

/** El certificado de la PC no es el que se guardó al vincular. */
class PcIdentityMismatchException : CertificateException("El certificado de la PC no coincide con el vinculado")

/** Presenta a la PC el certificado del celular, cuya llave privada vive en el Keystore. */
class KeystoreKeyManager(
    private val alias: String,
    private val certificate: X509Certificate,
    private val privateKey: PrivateKey,
) : X509ExtendedKeyManager() {

    override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = alias

    override fun chooseEngineClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?) =
        alias

    override fun getCertificateChain(alias: String?): Array<X509Certificate> = arrayOf(certificate)

    override fun getPrivateKey(alias: String?): PrivateKey = privateKey

    override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?) = arrayOf(alias)

    override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null

    override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null
}

object PinnedTls {
    /** Contexto TLS 1.3 con autenticación mutua: el celular presenta su llave y fija la de la PC. */
    fun context(keys: DeviceKeys, alias: String, pcCertificateSha256: String): SSLContext {
        val certificate = keys.certificate(alias) ?: throw MissingKeyException()
        val privateKey = keys.privateKey(alias) ?: throw MissingKeyException()
        return SSLContext.getInstance("TLSv1.3").apply {
            init(
                arrayOf(KeystoreKeyManager(alias, certificate, privateKey)),
                arrayOf(PinnedTrustManager(pcCertificateSha256)),
                SecureRandom(),
            )
        }
    }
}

/** La llave de esta PC ya no existe (se desvinculó o el teléfono la invalidó). */
class MissingKeyException : Exception("La llave de esta PC ya no existe en el teléfono")
