package com.fabrimena.wakeywakey.relay.server

import com.fabrimena.wakeywakey.net.PairingCrypto
import com.fabrimena.wakeywakey.relay.core.PairedPhones
import com.fabrimena.wakeywakey.relay.core.RelayIdentity
import java.net.Socket
import java.security.Principal
import java.security.PrivateKey
import java.security.Provider
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509ExtendedTrustManager

/**
 * Solo confía en los certificados de los celulares vinculados (por su huella SHA-256). No hay autoridad
 * certificadora: un celular que no se vinculó con el PIN no pasa del handshake.
 */
class PairedPhonesTrustManager(private val phones: PairedPhones) : X509ExtendedTrustManager() {

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = verify(chain)

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = verify(chain)

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = verify(chain)

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) =
        throw CertificateException("El relay no se conecta a servidores")

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) =
        throw CertificateException("El relay no se conecta a servidores")

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) =
        throw CertificateException("El relay no se conecta a servidores")

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    private fun verify(chain: Array<out X509Certificate>?) {
        val leaf = chain?.firstOrNull() ?: throw CertificateException("El celular no envió certificado")
        phones.findByFingerprint(PairingCrypto.fingerprint(leaf.encoded))
            ?: throw CertificateException("Celular no vinculado")
    }
}

/** Presenta el certificado del relay. */
class RelayKeyManager(private val identity: RelayIdentity) : X509ExtendedKeyManager() {

    override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?) = ALIAS

    override fun chooseEngineServerAlias(keyType: String?, issuers: Array<out Principal>?, engine: SSLEngine?) = ALIAS

    override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?) = arrayOf(ALIAS)

    override fun getCertificateChain(alias: String?): Array<X509Certificate> = arrayOf(identity.certificate)

    override fun getPrivateKey(alias: String?): PrivateKey = identity.privateKey

    override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?): String? = null

    override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null

    private companion object {
        const val ALIAS = "relay"
    }
}

object RelayTls {
    /**
     * Contexto TLS 1.3 del servidor. En el celular se usa Conscrypt incluido en la app ([provider]),
     * porque Android 7 solo trae hasta TLS 1.2; en las pruebas, el de la JVM.
     */
    fun serverContext(identity: RelayIdentity, phones: PairedPhones, provider: Provider? = null): SSLContext {
        val context = if (provider != null) SSLContext.getInstance("TLSv1.3", provider) else SSLContext.getInstance("TLSv1.3")
        context.init(arrayOf(RelayKeyManager(identity)), arrayOf(PairedPhonesTrustManager(phones)), SecureRandom())
        return context
    }
}
