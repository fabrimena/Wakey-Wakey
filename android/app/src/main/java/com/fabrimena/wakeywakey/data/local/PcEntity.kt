package com.fabrimena.wakeywakey.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import com.fabrimena.wakeywakey.net.PeerKind

/**
 * Un equipo vinculado: una PC o un relay ([kind]). Nada de esto es secreto: la seguridad está en la llave del Keystore ([keyAlias])
 * y en la huella del certificado de la PC ([certificateSha256]), que se fija al vincular.
 */
@Entity(tableName = "pcs")
data class PcEntity(
    @PrimaryKey val id: String,
    val name: String,
    @ColumnInfo(name = "certificate_sha256") val certificateSha256: String,
    @ColumnInfo(name = "key_alias") val keyAlias: String,
    /** Interfaces de red de la PC (JSON): dirección, difusión y MAC para Wake-on-LAN. */
    @ColumnInfo(name = "lan_json") val lanJson: String,
    @ColumnInfo(name = "tailscale_address") val tailscaleAddress: String?,
    @ColumnInfo(name = "control_port") val controlPort: Int,
    @ColumnInfo(name = "paired_at") val pairedAt: Long,
    @ColumnInfo(name = "last_connected_at") val lastConnectedAt: Long?,
    @ColumnInfo(name = "last_monitor") val lastMonitor: Int = 0,
    /** [PeerKind.PC] o [PeerKind.RELAY]. Nulo en las PCs vinculadas antes de la versión 0.3. */
    @ColumnInfo(name = "kind") val kind: String? = PeerKind.PC,
)

val PcEntity.isRelay: Boolean get() = PeerKind.of(kind) == PeerKind.RELAY
