package com.fabrimena.wakeywakey.data

import com.fabrimena.wakeywakey.data.local.AppDatabase
import com.fabrimena.wakeywakey.data.local.PcEntity
import com.fabrimena.wakeywakey.net.LanEndpoint
import com.fabrimena.wakeywakey.net.PcIdentity
import com.fabrimena.wakeywakey.net.PeerKind
import com.fabrimena.wakeywakey.net.PairingCrypto
import com.fabrimena.wakeywakey.net.ProtocolJson
import com.fabrimena.wakeywakey.net.Welcome
import com.fabrimena.wakeywakey.security.DeviceKeys
import kotlinx.coroutines.flow.Flow
import java.util.Base64

/** Única entrada a la lista de PCs vinculadas. Mantiene la base de datos y el Keystore en sincronía. */
class PcRepository(database: AppDatabase, private val keys: DeviceKeys) {

    private val dao = database.pcDao()

    fun observePcs(): Flow<List<PcEntity>> = dao.observeAll()

    suspend fun get(id: String): PcEntity? = dao.get(id)

    suspend fun getAll(): List<PcEntity> = dao.getAll()

    /** Guarda la PC recién vinculada con la llave que se generó para ella. */
    suspend fun savePaired(identity: PcIdentity, keyAlias: String) {
        val certificate = Base64.getDecoder().decode(identity.certificate)
        dao.get(identity.pcId)?.let { previous ->
            if (previous.keyAlias != keyAlias) keys.delete(previous.keyAlias)
        }
        dao.upsert(
            PcEntity(
                id = identity.pcId,
                name = identity.pcName,
                certificateSha256 = PairingCrypto.fingerprint(certificate),
                keyAlias = keyAlias,
                lanJson = ProtocolJson.lanToJson(identity.lan),
                tailscaleAddress = identity.tailscaleAddress,
                controlPort = identity.controlPort,
                pairedAt = System.currentTimeMillis(),
                lastConnectedAt = null,
                kind = PeerKind.of(identity.kind),
            ),
        )
    }

    /** La PC informa su red en cada conexión; así el celular la encuentra aunque cambie de IP. */
    suspend fun updateFromWelcome(id: String, welcome: Welcome) {
        dao.updateNetwork(
            id = id,
            name = welcome.pcName,
            lanJson = ProtocolJson.lanToJson(welcome.lan.ifEmpty { lan(dao.get(id)) }),
            tailscale = welcome.tailscaleAddress ?: dao.get(id)?.tailscaleAddress,
            connectedAt = System.currentTimeMillis(),
        )
    }

    suspend fun updateMonitor(id: String, monitor: Int) = dao.updateMonitor(id, monitor)

    /** Borra la PC y destruye su llave: este celular ya no podrá conectarse a ella. */
    suspend fun remove(id: String) {
        dao.get(id)?.let { keys.delete(it.keyAlias) }
        dao.delete(id)
    }

    /** Borra todo (por ejemplo, si cambiaron las huellas del teléfono). */
    suspend fun removeAll() {
        keys.deleteAllPairingKeys()
        dao.deleteAll()
    }

    /** Quita PCs cuya llave ya no existe (el teléfono la invalidó al quitar el bloqueo de pantalla). */
    suspend fun pruneMissingKeys(): Int {
        val orphaned = dao.getAll().filter { keys.certificate(it.keyAlias) == null }
        orphaned.forEach { dao.delete(it.id) }
        return orphaned.size
    }

    companion object {
        fun lan(pc: PcEntity?): List<LanEndpoint> = pc?.let { ProtocolJson.lanFromJson(it.lanJson) } ?: emptyList()
    }
}
