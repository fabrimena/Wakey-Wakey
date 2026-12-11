package com.fabrimena.wakeywakey.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.security.auth.x500.X500Principal

/**
 * Llaves del celular en el Android Keystore (hardware seguro del teléfono). La llave privada nunca
 * sale del chip y solo se puede usar durante [AUTH_VALIDITY_SECONDS] después de validar la huella o
 * el PIN del teléfono, aunque alguien lograra saltarse la pantalla de bloqueo de la app.
 *
 * Cada PC vinculada tiene su propia llave: desvincular una PC destruye su llave y ese celular ya no
 * puede volver a conectarse a ella.
 */
class DeviceKeys {

    private val keyStore: KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    fun newAlias(): String = PAIRING_PREFIX + UUID.randomUUID().toString().replace("-", "")

    /** Crea el par de llaves EC P-256 para vincular una PC y devuelve su certificado autofirmado. */
    fun createPairingKey(alias: String): X509Certificate {
        require(alias.startsWith(PAIRING_PREFIX))
        delete(alias)
        try {
            generate(alias, strongBox = true)
        } catch (e: StrongBoxUnavailableException) {
            generate(alias, strongBox = false)
        }
        return certificate(alias) ?: error("El Keystore no devolvió el certificado")
    }

    fun certificate(alias: String): X509Certificate? = keyStore.getCertificate(alias) as? X509Certificate

    fun privateKey(alias: String): PrivateKey? = keyStore.getKey(alias, null) as? PrivateKey

    fun delete(alias: String) {
        if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
    }

    fun deleteAllPairingKeys() {
        keyStore.aliases().toList().filter { it.startsWith(PAIRING_PREFIX) }.forEach(keyStore::deleteEntry)
    }

    /**
     * Detecta si alguien agregó o quitó huellas desde la última vez. Usa una llave centinela que
     * Android invalida al cambiar las huellas registradas. Si cambiaron, quien tenga el PIN del
     * teléfono podría haber agregado su propia huella, así que las vinculaciones se borran.
     *
     * @return true si las huellas siguen iguales (o si el teléfono no tiene huellas registradas).
     */
    fun biometricsUnchanged(): Boolean {
        val key = keyStore.getKey(SENTINEL_ALIAS, null) as? SecretKey
        if (key == null) {
            createSentinel()
            return true
        }
        return try {
            Cipher.getInstance("AES/GCM/NoPadding").init(Cipher.ENCRYPT_MODE, key)
            true
        } catch (e: KeyPermanentlyInvalidatedException) {
            keyStore.deleteEntry(SENTINEL_ALIAS)
            createSentinel()
            false
        }
    }

    private fun createSentinel() {
        try {
            val spec = KeyGenParameterSpec.Builder(SENTINEL_ALIAS, KeyProperties.PURPOSE_ENCRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setUserAuthenticationRequired(true)
                .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
                .setInvalidatedByBiometricEnrollment(true)
                .build()
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).apply { init(spec) }
                .generateKey()
        } catch (e: Exception) {
            // Sin huellas registradas no se puede crear; se intentará de nuevo en el próximo desbloqueo.
        }
    }

    private fun generate(alias: String, strongBox: Boolean) {
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_NONE)
            .setUserAuthenticationRequired(true)
            .setUserAuthenticationParameters(
                AUTH_VALIDITY_SECONDS,
                KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL,
            )
            .setCertificateSubject(X500Principal("CN=Wakey-Wakey"))
            .setCertificateSerialNumber(BigInteger.valueOf(System.currentTimeMillis()))
            .setIsStrongBoxBacked(strongBox)
            .build()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE).apply { initialize(spec) }
            .generateKeyPair()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val PAIRING_PREFIX = "pc_"
        private const val SENTINEL_ALIAS = "biometric_sentinel"

        /** Tiempo durante el que la llave se puede usar después de validar la huella. */
        const val AUTH_VALIDITY_SECONDS = 300
    }
}
