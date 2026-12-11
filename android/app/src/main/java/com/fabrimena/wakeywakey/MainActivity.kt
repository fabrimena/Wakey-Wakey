package com.fabrimena.wakeywakey

import android.graphics.Color
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.fabrimena.wakeywakey.security.AppLock
import com.fabrimena.wakeywakey.ui.lock.LockScreen
import com.fabrimena.wakeywakey.ui.navigation.AppNavHost
import com.fabrimena.wakeywakey.ui.theme.WakeyTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Única actividad. Es una FragmentActivity porque el diálogo de huella del sistema (BiometricPrompt)
 * la necesita. Mientras la app está bloqueada no se muestra nada más que la pantalla de bloqueo.
 */
class MainActivity : FragmentActivity() {

    private val container by lazy { (application as WakeyApp).container }

    private var lockMessage by mutableStateOf<String?>(null)
    private var authenticating = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        // Nada de la app aparece en la vista de apps recientes ni en capturas de pantalla.
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)

        setContent {
            WakeyTheme {
                val unlocked by container.appLock.unlocked.collectAsStateWithLifecycle()
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background),
                ) {
                    if (unlocked) {
                        AppNavHost()
                    } else {
                        LockScreen(message = lockMessage, onUnlock = ::unlock)
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        container.appLock.onForeground()
        if (!container.appLock.unlocked.value) unlock()
    }

    override fun onStop() {
        super.onStop()
        container.appLock.onBackground()
    }

    private fun unlock() {
        if (authenticating) return
        AppLock.unavailableReason(this)?.let {
            lockMessage = it
            return
        }
        authenticating = true
        lifecycleScope.launch {
            try {
                val ok = AppLock.authenticate(this@MainActivity, "Desbloquear Wakey-Wakey", "Usa tu huella o el PIN")
                if (!ok) return@launch
                val notice = withContext(Dispatchers.IO) { verifyDeviceIntegrity() }
                lockMessage = null
                container.appLock.onAuthenticated()
                notice?.let { lockMessage = it }
            } finally {
                authenticating = false
            }
        }
    }

    /**
     * Si cambiaron las huellas del teléfono, alguien con el PIN pudo agregar la suya: se borran todas
     * las vinculaciones. También se limpian PCs cuya llave invalidó el sistema.
     */
    private suspend fun verifyDeviceIntegrity(): String? {
        if (!container.keys.biometricsUnchanged()) {
            container.pcRepository.removeAll()
            return "Las huellas del teléfono cambiaron. Por seguridad se borraron las PCs vinculadas."
        }
        val pruned = container.pcRepository.pruneMissingKeys()
        return if (pruned > 0) "Se quitaron $pruned PCs cuya llave ya no era válida. Vuelve a vincularlas." else null
    }
}
