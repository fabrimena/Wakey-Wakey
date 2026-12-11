package com.fabrimena.wakeywakey.security

import android.os.SystemClock
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Bloqueo de la app con huella (o con el PIN del teléfono como respaldo). La app se bloquea al abrirla
 * y cuando pasa más de [BACKGROUND_TIMEOUT_MS] en segundo plano.
 */
class AppLock {

    private val _unlocked = MutableStateFlow(false)
    val unlocked: StateFlow<Boolean> = _unlocked.asStateFlow()

    private var lastAuthAt = 0L
    private var backgroundSince = 0L

    fun onAuthenticated() {
        lastAuthAt = SystemClock.elapsedRealtime()
        _unlocked.value = true
    }

    fun lock() {
        _unlocked.value = false
    }

    fun onBackground() {
        backgroundSince = SystemClock.elapsedRealtime()
    }

    fun onForeground() {
        if (backgroundSince != 0L && SystemClock.elapsedRealtime() - backgroundSince > BACKGROUND_TIMEOUT_MS) {
            lock()
        }
        backgroundSince = 0L
    }

    /**
     * Las llaves del Keystore solo funcionan [DeviceKeys.AUTH_VALIDITY_SECONDS] después de la huella.
     * Antes de conectar se pide de nuevo si ese tiempo está por vencer.
     */
    fun keysNeedReauth(): Boolean =
        SystemClock.elapsedRealtime() - lastAuthAt > (DeviceKeys.AUTH_VALIDITY_SECONDS - 20) * 1_000L

    companion object {
        const val BACKGROUND_TIMEOUT_MS = 30_000L
        const val AUTHENTICATORS = BIOMETRIC_STRONG or DEVICE_CREDENTIAL

        /** null si se puede autenticar; si no, el motivo para mostrarlo. */
        fun unavailableReason(activity: FragmentActivity): String? =
            when (BiometricManager.from(activity).canAuthenticate(AUTHENTICATORS)) {
                BiometricManager.BIOMETRIC_SUCCESS -> null
                BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED ->
                    "Configura un bloqueo de pantalla (huella o PIN) en el teléfono para usar la app."
                BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE,
                BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE ->
                    "El sensor no está disponible. Configura un PIN de pantalla en el teléfono."
                else -> "No se puede verificar tu identidad en este teléfono."
            }

        /** Muestra el diálogo del sistema. Devuelve true si la huella o el PIN fueron correctos. */
        suspend fun authenticate(activity: FragmentActivity, title: String, subtitle: String): Boolean =
            suspendCancellableCoroutine { continuation ->
                val prompt = BiometricPrompt(
                    activity,
                    ContextCompat.getMainExecutor(activity),
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                            if (continuation.isActive) continuation.resume(true)
                        }

                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                            if (continuation.isActive) continuation.resume(false)
                        }
                    },
                )
                val info = BiometricPrompt.PromptInfo.Builder()
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setAllowedAuthenticators(AUTHENTICATORS)
                    .build()
                prompt.authenticate(info)
                continuation.invokeOnCancellation { prompt.cancelAuthentication() }
            }
    }
}
