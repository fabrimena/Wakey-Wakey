package com.fabrimena.wakeywakey.ui.components

import android.content.Context
import android.content.ContextWrapper
import androidx.fragment.app.FragmentActivity
import com.fabrimena.wakeywakey.security.AppLock

/**
 * Las llaves del Keystore solo sirven unos minutos después de la huella. Antes de usarlas (conectar o
 * desvincular) se pide de nuevo si ese tiempo está por vencer.
 */
suspend fun ensureKeyAuth(context: Context, lock: AppLock, force: Boolean = false): Boolean {
    if (!force && !lock.keysNeedReauth()) return true
    val activity = context.findActivity() ?: return false
    val ok = AppLock.authenticate(activity, "Confirma que eres tú", "Para conectar con la PC")
    if (ok) lock.onAuthenticated()
    return ok
}

fun Context.findActivity(): FragmentActivity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is FragmentActivity) return current
        current = current.baseContext
    }
    return null
}
