package com.fabrimena.wakeywakey.net

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

// Mensajes con cuerpo JSON. Los nombres de los campos son los mismos que en la PC (Messages.cs).

/** Una interfaz de red de la PC: dirección, prefijo, difusión de su subred y MAC. */
data class LanEndpoint(val address: String, val prefixLength: Int, val broadcast: String, val mac: String)

data class DiscoveredPc(
    val id: String,
    val name: String,
    val pairing: Boolean,
    val pairingPort: Int,
    val controlPort: Int,
    val address: String,
)

data class PcIdentity(
    val pcId: String,
    val pcName: String,
    val certificate: String,
    val lan: List<LanEndpoint>,
    val tailscaleAddress: String?,
    val controlPort: Int,
)

data class MonitorInfo(val index: Int, val name: String, val width: Int, val height: Int, val primary: Boolean)

data class Welcome(
    val pcName: String,
    val monitors: List<MonitorInfo>,
    val currentMonitor: Int,
    val lan: List<LanEndpoint>,
    val tailscaleAddress: String?,
)

data class VideoConfig(val codec: String, val width: Int, val height: Int, val monitor: Int, val fps: Int, val bitrateKbps: Int)

class ProtocolException(message: String, cause: Throwable? = null) : Exception(message, cause)

object ProtocolJson {

    fun bytes(json: JSONObject): ByteArray = json.toString().toByteArray(Charsets.UTF_8)

    fun parse(payload: ByteArray): JSONObject = try {
        JSONObject(String(payload, Charsets.UTF_8))
    } catch (e: JSONException) {
        throw ProtocolException("JSON inválido", e)
    }

    fun pairHello(): JSONObject = JSONObject().put("version", Protocol.VERSION)

    fun pairProof(a: String, m1: String): JSONObject = JSONObject().put("a", a).put("m1", m1)

    fun phoneIdentity(phoneId: String, phoneName: String, certificate: String): JSONObject =
        JSONObject().put("phoneId", phoneId).put("phoneName", phoneName).put("certificate", certificate)

    fun pairDone(): JSONObject = JSONObject().put("ok", true)

    fun hello(mode: String, phoneName: String, width: Int, height: Int, bitrateKbps: Int, fps: Int): JSONObject =
        JSONObject()
            .put("version", Protocol.VERSION)
            .put("mode", mode)
            .put("phoneName", phoneName)
            .put("screenWidth", width)
            .put("screenHeight", height)
            .put("bitrateKbps", bitrateKbps)
            .put("fps", fps)

    fun quality(bitrateKbps: Int, fps: Int): JSONObject = JSONObject().put("bitrateKbps", bitrateKbps).put("fps", fps)

    fun wake(mac: String): JSONObject = JSONObject().put("mac", mac)

    fun bye(reason: String): JSONObject = JSONObject().put("reason", reason)

    fun discovery(json: JSONObject, address: String): DiscoveredPc = guard {
        DiscoveredPc(
            id = json.getString("id"),
            name = json.getString("name"),
            pairing = json.getBoolean("pairing"),
            pairingPort = json.getInt("pairingPort"),
            controlPort = json.getInt("controlPort"),
            address = address,
        )
    }

    fun pcIdentity(json: JSONObject): PcIdentity = guard {
        PcIdentity(
            pcId = json.getString("pcId"),
            pcName = json.getString("pcName"),
            certificate = json.getString("certificate"),
            lan = lanList(json.getJSONArray("lan")),
            tailscaleAddress = json.optStringOrNull("tailscaleAddress"),
            controlPort = json.getInt("controlPort"),
        )
    }

    fun welcome(json: JSONObject): Welcome = guard {
        val monitors = json.getJSONArray("monitors")
        Welcome(
            pcName = json.getString("pcName"),
            monitors = (0 until monitors.length()).map { monitor(monitors.getJSONObject(it)) },
            currentMonitor = json.getInt("currentMonitor"),
            lan = lanList(json.getJSONArray("lan")),
            tailscaleAddress = json.optStringOrNull("tailscaleAddress"),
        )
    }

    fun monitors(array: JSONArray): List<MonitorInfo> = guard {
        (0 until array.length()).map { monitor(array.getJSONObject(it)) }
    }

    fun videoConfig(json: JSONObject): VideoConfig = guard {
        VideoConfig(
            codec = json.getString("codec"),
            width = json.getInt("width"),
            height = json.getInt("height"),
            monitor = json.getInt("monitor"),
            fps = json.getInt("fps"),
            bitrateKbps = json.getInt("bitrateKbps"),
        )
    }

    fun lanToJson(lan: List<LanEndpoint>): String = JSONArray().apply {
        lan.forEach {
            put(
                JSONObject()
                    .put("address", it.address)
                    .put("prefixLength", it.prefixLength)
                    .put("broadcast", it.broadcast)
                    .put("mac", it.mac),
            )
        }
    }.toString()

    fun lanFromJson(text: String): List<LanEndpoint> = try {
        lanList(JSONArray(text))
    } catch (e: JSONException) {
        emptyList()
    }

    private fun monitor(json: JSONObject) = MonitorInfo(
        index = json.getInt("index"),
        name = json.getString("name"),
        width = json.getInt("width"),
        height = json.getInt("height"),
        primary = json.getBoolean("primary"),
    )

    private fun lanList(array: JSONArray): List<LanEndpoint> = (0 until array.length()).map {
        val item = array.getJSONObject(it)
        LanEndpoint(
            address = item.getString("address"),
            prefixLength = item.getInt("prefixLength"),
            broadcast = item.getString("broadcast"),
            mac = item.getString("mac"),
        )
    }

    private fun JSONObject.optStringOrNull(name: String): String? =
        if (isNull(name) || !has(name)) null else getString(name)

    private inline fun <T> guard(block: () -> T): T = try {
        block()
    } catch (e: JSONException) {
        throw ProtocolException("Mensaje incompleto: ${e.message}", e)
    }
}
