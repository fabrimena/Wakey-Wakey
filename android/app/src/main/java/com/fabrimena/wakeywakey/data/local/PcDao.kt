package com.fabrimena.wakeywakey.data.local

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface PcDao {

    @Query("SELECT * FROM pcs ORDER BY COALESCE(last_connected_at, paired_at) DESC")
    fun observeAll(): Flow<List<PcEntity>>

    @Query("SELECT * FROM pcs WHERE id = :id")
    suspend fun get(id: String): PcEntity?

    @Query("SELECT * FROM pcs")
    suspend fun getAll(): List<PcEntity>

    @Upsert
    suspend fun upsert(pc: PcEntity)

    @Query("DELETE FROM pcs WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM pcs")
    suspend fun deleteAll()

    @Query(
        "UPDATE pcs SET name = :name, lan_json = :lanJson, tailscale_address = :tailscale, " +
            "last_connected_at = :connectedAt WHERE id = :id",
    )
    suspend fun updateNetwork(id: String, name: String, lanJson: String, tailscale: String?, connectedAt: Long)

    @Query("UPDATE pcs SET last_monitor = :monitor WHERE id = :id")
    suspend fun updateMonitor(id: String, monitor: Int)
}
