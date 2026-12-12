package com.fabrimena.wakeywakey.relay

import android.app.Application
import android.content.Context
import android.os.Build
import com.fabrimena.wakeywakey.relay.core.FileTextStorage
import com.fabrimena.wakeywakey.relay.core.IdentityStore
import com.fabrimena.wakeywakey.relay.core.PairedPhones
import com.fabrimena.wakeywakey.relay.core.PairingWindow
import com.fabrimena.wakeywakey.relay.core.RelayIdentity
import com.fabrimena.wakeywakey.relay.tailnet.TailnetStatus
import kotlinx.coroutines.flow.MutableStateFlow
import org.conscrypt.Conscrypt
import java.io.File
import java.security.Provider

class RelayApp : Application() {
    lateinit var container: RelayContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = RelayContainer(this)
    }
}

val Context.relay: RelayContainer get() = (applicationContext as RelayApp).container

/** Estado compartido entre la pantalla y el servicio (los dos viven en el mismo proceso). */
class RelayContainer(context: Context) {

    // noBackupFilesDir: nada de esto debe copiarse a otro equipo.
    private val dataDir: File = context.noBackupFilesDir

    val phones = PairedPhones(FileTextStorage(File(dataDir, "celulares.json")))
    val window = PairingWindow()
    val tailnetDir = File(dataDir, "tailnet")

    val identity: RelayIdentity by lazy { IdentityStore(File(dataDir, "identidad.bin")).loadOrCreate() }

    /** TLS 1.3 en Android 7: Conscrypt incluido en la app. Solo lo usa el servidor de control. */
    val tlsProvider: Provider by lazy { Conscrypt.newProvider() }

    /** Nombre que ve el celular: el modelo de este equipo. */
    val name: String = "Relay ${Build.MODEL}".trim().take(48)

    val running = MutableStateFlow(false)
    val tailnet = MutableStateFlow(TailnetStatus.STOPPED)
    val serverError = MutableStateFlow<String?>(null)

    /** Con la pantalla abierta el estado de Tailscale se consulta más seguido. */
    val screenVisible = MutableStateFlow(false)

    private val prefs = context.getSharedPreferences("relay", Context.MODE_PRIVATE)

    /** El usuario dejó el relay encendido: se vuelve a encender al reiniciar el celular. */
    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_ENABLED, value).apply()

    private companion object {
        const val KEY_ENABLED = "enabled"
    }
}
