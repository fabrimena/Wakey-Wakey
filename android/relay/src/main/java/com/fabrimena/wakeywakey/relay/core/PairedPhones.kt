package com.fabrimena.wakeywakey.relay.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException

/** Un celular vinculado al relay. Nada de esto es secreto: la seguridad está en la llave del celular. */
data class PairedPhone(
    val id: String,
    val name: String,
    val certificateSha256: String,
    val pairedAt: Long,
    val lastSeenAt: Long? = null,
)

/** Dónde se guarda la lista (un archivo en la app; memoria en las pruebas). */
interface TextStorage {
    fun read(): String?
    fun write(text: String)
}

/** Archivo privado de la app. Se escribe en uno temporal y se renombra, para no dejarlo a medias. */
class FileTextStorage(private val file: File) : TextStorage {
    override fun read(): String? = if (file.exists()) file.readText() else null

    override fun write(text: String) {
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.writeText(text)
        if (!temp.renameTo(file)) {
            file.delete()
            if (!temp.renameTo(file)) throw IOException("No se pudo guardar ${file.name}")
        }
    }
}

/** Celulares vinculados. Las conexiones de control solo se aceptan de los certificados de esta lista. */
class PairedPhones(private val storage: TextStorage) {

    private val lock = Any()
    private val _phones = MutableStateFlow(load())
    val phones: StateFlow<List<PairedPhone>> = _phones.asStateFlow()

    fun findByFingerprint(sha256: String): PairedPhone? =
        _phones.value.firstOrNull { it.certificateSha256.equals(sha256, ignoreCase = true) }

    fun get(id: String): PairedPhone? = _phones.value.firstOrNull { it.id == id }

    /** Agrega el celular. Si ya estaba (mismo id o mismo certificado), lo reemplaza. */
    fun add(phone: PairedPhone) = change { list ->
        list.filterNot { it.id == phone.id || it.certificateSha256.equals(phone.certificateSha256, ignoreCase = true) } +
            phone
    }

    /** @return true si estaba vinculado. */
    fun remove(id: String): Boolean {
        var removed = false
        change { list ->
            removed = list.any { it.id == id }
            list.filterNot { it.id == id }
        }
        return removed
    }

    fun markSeen(id: String, at: Long) = change { list ->
        list.map { if (it.id == id) it.copy(lastSeenAt = at) else it }
    }

    private fun change(transform: (List<PairedPhone>) -> List<PairedPhone>) = synchronized(lock) {
        _phones.update(transform)
        storage.write(encode(_phones.value))
    }

    private fun load(): List<PairedPhone> {
        val text = storage.read() ?: return emptyList()
        return try {
            val array = JSONArray(text)
            (0 until array.length()).map { i ->
                val item = array.getJSONObject(i)
                PairedPhone(
                    id = item.getString("id"),
                    name = item.getString("name"),
                    certificateSha256 = item.getString("certificateSha256"),
                    pairedAt = item.getLong("pairedAt"),
                    lastSeenAt = if (item.has("lastSeenAt") && !item.isNull("lastSeenAt")) item.getLong("lastSeenAt") else null,
                )
            }
        } catch (e: JSONException) {
            // Un archivo dañado no debe impedir que el relay arranque; habrá que vincular de nuevo.
            emptyList()
        }
    }

    private fun encode(list: List<PairedPhone>): String = JSONArray().apply {
        list.forEach {
            put(
                JSONObject()
                    .put("id", it.id)
                    .put("name", it.name)
                    .put("certificateSha256", it.certificateSha256)
                    .put("pairedAt", it.pairedAt)
                    .put("lastSeenAt", it.lastSeenAt ?: JSONObject.NULL),
            )
        }
    }.toString()
}
