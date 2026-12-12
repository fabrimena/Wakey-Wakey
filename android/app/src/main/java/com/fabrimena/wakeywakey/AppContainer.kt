package com.fabrimena.wakeywakey

import android.content.Context
import android.os.Build
import android.provider.Settings
import com.fabrimena.wakeywakey.data.PcRepository
import com.fabrimena.wakeywakey.data.local.AppDatabase
import com.fabrimena.wakeywakey.net.LocalNetwork
import com.fabrimena.wakeywakey.net.PcConnector
import com.fabrimena.wakeywakey.net.RelayWaker
import com.fabrimena.wakeywakey.security.AppLock
import com.fabrimena.wakeywakey.security.DeviceKeys
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.util.UUID

/**
 * Inyección de dependencias manual. Para una app de este tamaño evita el costo de arranque
 * y la complejidad de un framework como Hilt.
 */
class AppContainer(context: Context) {

    private val appContext = context.applicationContext

    /** Ámbito que vive lo mismo que el proceso (desvincular aunque se cierre la pantalla). */
    val applicationScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val keys: DeviceKeys by lazy { DeviceKeys() }

    val appLock = AppLock()

    private val database: AppDatabase by lazy { AppDatabase.build(appContext) }

    val pcRepository: PcRepository by lazy { PcRepository(database, keys) }

    val localNetwork: LocalNetwork by lazy { LocalNetwork(appContext) }

    val connector: PcConnector by lazy { PcConnector(keys, pcRepository, localNetwork) { phoneName } }

    val relayWaker: RelayWaker by lazy { RelayWaker(connector) }

    /** Nombre que verá la PC en su lista de celulares vinculados. */
    val phoneName: String
        get() = Settings.Global.getString(appContext.contentResolver, Settings.Global.DEVICE_NAME)
            ?.takeIf { it.isNotBlank() }
            ?: "${Build.MANUFACTURER} ${Build.MODEL}"

    /** Identificador aleatorio de este celular (no es secreto; solo distingue celulares en la PC). */
    val phoneId: String by lazy {
        val prefs = appContext.getSharedPreferences("wakey", Context.MODE_PRIVATE)
        prefs.getString(KEY_PHONE_ID, null) ?: UUID.randomUUID().toString().also {
            prefs.edit().putString(KEY_PHONE_ID, it).apply()
        }
    }

    private companion object {
        const val KEY_PHONE_ID = "phone_id"
    }
}
