package com.fabrimena.wakeywakey.relay.service

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.fabrimena.wakeywakey.net.Protocol
import com.fabrimena.wakeywakey.relay.R
import com.fabrimena.wakeywakey.relay.relay
import com.fabrimena.wakeywakey.relay.server.RelayServer
import com.fabrimena.wakeywakey.relay.server.SystemLan
import com.fabrimena.wakeywakey.relay.tailnet.TailnetNode
import com.fabrimena.wakeywakey.relay.tailnet.TailnetStatus
import com.fabrimena.wakeywakey.relay.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Mantiene el relay encendido: el nodo de Tailscale, los servidores de vinculación y control, y los
 * bloqueos de Wi-Fi y CPU para que siga atendiendo con la pantalla apagada (el celular vive enchufado).
 */
class RelayService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var server: RelayServer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification(TailnetStatus.STOPPED),
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
        )
        acquireLocks()

        val c = relay
        c.running.value = true
        scope.launch {
            val relayServer = RelayServer(
                identity = c.identity,
                phones = c.phones,
                window = c.window,
                name = { c.name },
                tailscaleAddress = { c.tailnet.value.address },
                lan = SystemLan,
                tlsProvider = c.tlsProvider,
            )
            relayServer.start(scope)
            server = relayServer
            c.serverError.value = relayServer.lastError

            try {
                TailnetNode.start(c.tailnetDir, Protocol.CONTROL_PORT)
            } catch (e: Exception) {
                c.tailnet.value = TailnetStatus("Stopped", error = "Tailscale no arrancó: ${e.message}")
            }
            pollTailnet()
        }
        // La búsqueda por difusión solo hace falta mientras se muestra un PIN.
        scope.launch {
            c.window.status.collect { status -> setMulticast(status.open) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            relay.enabled = false
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        server?.stop()
        runCatching { TailnetNode.stop() }
        releaseLocks()
        relay.running.value = false
        relay.tailnet.value = TailnetStatus.STOPPED
        super.onDestroy()
    }

    private suspend fun CoroutineScope.pollTailnet() {
        val c = relay
        var shown: TailnetStatus? = null
        while (isActive) {
            val status = runCatching { TailnetNode.status() }.getOrElse { TailnetStatus("Stopped", error = it.message) }
            c.tailnet.value = status
            if (status.state != shown?.state || status.address != shown?.address) {
                shown = status
                getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification(status))
            }
            delay(if (c.screenVisible.value || !status.running) 2_000 else 15_000)
        }
    }

    private fun notification(status: TailnetStatus) = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle("Relay encendido")
        .setContentText(
            when {
                status.running -> "Tailscale conectado (${status.address ?: status.dnsName ?: "sin dirección"})"
                status.needsLogin -> "Falta autorizar el relay en Tailscale"
                status.needsApproval -> "Falta que aprueben el relay en la consola de Tailscale"
                else -> "Conectando con Tailscale…"
            },
        )
        .setOngoing(true)
        .setShowWhen(false)
        .setPriority(NotificationCompat.PRIORITY_LOW)
        .setContentIntent(
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ),
        )
        .addAction(
            0,
            "Apagar relay",
            PendingIntent.getService(
                this,
                1,
                Intent(this, RelayService::class.java).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ),
        )
        .build()

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val channel = NotificationChannel(CHANNEL_ID, "Relay", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Avisa que el relay está encendido"
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireLocks() {
        // Sin estos bloqueos, con la pantalla apagada el celular suspende la CPU y el Wi-Fi, el nodo de
        // Tailscale pierde la conexión y el relay deja de responder.
        wakeLock = getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WakeyRelay:relay")
            ?.apply { setReferenceCounted(false); acquire() }
        val wifi = applicationContext.getSystemService(WifiManager::class.java)
        @Suppress("DEPRECATION")
        wifiLock = wifi?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "WakeyRelay:wifi")
            ?.apply { setReferenceCounted(false); acquire() }
    }

    private fun setMulticast(on: Boolean) {
        if (on && multicastLock == null) {
            multicastLock = applicationContext.getSystemService(WifiManager::class.java)
                ?.createMulticastLock("WakeyRelay:descubrimiento")
                ?.apply { setReferenceCounted(false); acquire() }
        } else if (!on) {
            multicastLock?.takeIf { it.isHeld }?.release()
            multicastLock = null
        }
    }

    private fun releaseLocks() {
        setMulticast(false)
        wifiLock?.takeIf { it.isHeld }?.release()
        wakeLock?.takeIf { it.isHeld }?.release()
        wifiLock = null
        wakeLock = null
    }

    companion object {
        private const val CHANNEL_ID = "relay"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_STOP = "com.fabrimena.wakeywakey.relay.STOP"

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, RelayService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, RelayService::class.java))
        }
    }
}
