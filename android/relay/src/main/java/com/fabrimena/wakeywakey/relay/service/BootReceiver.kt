package com.fabrimena.wakeywakey.relay.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.fabrimena.wakeywakey.relay.relay

/** Vuelve a encender el relay después de reiniciar el celular o de actualizar la app. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (context.relay.enabled) RelayService.start(context)
    }
}
