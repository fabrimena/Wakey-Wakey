package com.fabrimena.wakeywakey.net

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

// Mensajes con cuerpo JSON. Los nombres de los campos son los mismos que en la PC (Messages.cs).

/** Una interfaz de red de la PC: dirección, prefijo, difusión de su subred y MAC. */
data class LanEndpoint(val address: String, val prefixLength: Int, val broadcast: String, val mac: String)

/**
 * Qué tipo de equipo responde: una PC con Wakey-Wakey o un relay (un celular que se queda en la casa
 * y reenvía el paquete mágico). Las PCs no envían el campo: si falta, es una PC.
 */
object PeerKind {
    const val PC = "pc"
    const val RELAY = "relay"

    fun of(value: String?): String = if (value == RELAY) RELAY else PC
}

data class DiscoveredPc(
    val id: String,
    val name: String,
    val pairing: Boolean,
    val pairingPort: Int,
    val controlPort: Int,
    val address: String,
    val kind: String = PeerKind.PC,
)

data class PcIdentity(
    val pcId: String,
    val pcName: String,
    val certificate: String,
    val lan: List<LanEndpoint>,
    val tailscaleAddress: String?,
    val controlPort: Int,
    val kind: String = PeerKind.PC,
)

/** Identidad del celular durante la vinculación (lado del servidor). */
data class PhoneIdentity(val phoneId: String, val phoneName: String, val certificate: String)

/** Saludo del celular al abrir una conexión de control (lado del servidor). */
data class Hello(val version: Int, val mode: String, val phoneName: String)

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

/** Motivos de PairReject. Iguales que en la PC (PairRejectReasons). */
object PairRejectReasons {
    const val WRONG_PIN = "pin"
    const val EXPIRED = "expired"
    const val LOCKED = "locked"
    const val NOT_LAN = "not-lan"
    const val BUSY = "busy"
    const val CLOSED = "closed"
    const val BAD_REQUEST = "bad-request"
}

/** Motivos de Bye. Iguales que en la PC (ByeReasons). */
object ByeReasons {
    const val CLIENT = "client"
    const val UNPAIRED = "unpaired"
    const val REPLACED = "replaced"
    const val KICKED = "kicked"
    const val SHUTDOWN = "shutdown"
}

/** Códigos de Notice que envía el relay. */
object NoticeCodes {
    /** El relay envió el paquete mágico a su red. */
    const val WAKE_SENT = "wake-sent"

    /** El relay ignoró el pedido porque llegó otro igual hace muy poco. */
    const val WAKE_THROTTLED = "wake-throttled"
}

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
            kind = PeerKind.of(json.optString("kind", PeerKind.PC)),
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
            kind = PeerKind.of(json.optString("kind", PeerKind.PC)),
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

    fun lanToJson(lan: List<LanEndpoint>): String = lanArray(lan).toString()

    // Lado del servidor (el relay). La PC arma los mismos mensajes en Messages.cs.

    fun discoveryResponse(id: String, name: String, pairing: Boolean, kind: String): JSONObject = JSONObject()
        .put("version", Protocol.VERSION)
        .put("id", id)
        .put("name", name)
        .put("pairing", pairing)
        .put("pairingPort", Protocol.PAIRING_PORT)
        .put("controlPort", Protocol.CONTROL_PORT)
        .put("kind", kind)

    fun pairChallenge(salt: String, b: String): JSONObject = JSONObject().put("salt", salt).put("b", b)

    fun pairAccept(m2: String): JSONObject = JSONObject().put("m2", m2)

    fun pairReject(reason: String, attemptsLeft: Int): JSONObject =
        JSONObject().put("reason", reason).put("attemptsLeft", attemptsLeft)

    fun pcIdentityJson(identity: PcIdentity): JSONObject = JSONObject()
        .put("pcId", identity.pcId)
        .put("pcName", identity.pcName)
        .put("certificate", identity.certificate)
        .put("lan", lanArray(identity.lan))
        .put("tailscaleAddress", identity.tailscaleAddress ?: JSONObject.NULL)
        .put("controlPort", identity.controlPort)
        .put("kind", identity.kind)

    fun welcomeJson(welcome: Welcome): JSONObject = JSONObject()
        .put("version", Protocol.VERSION)
        .put("pcName", welcome.pcName)
        .put("monitors", JSONArray())
        .put("currentMonitor", welcome.currentMonitor)
        .put("lan", lanArray(welcome.lan))
        .put("tailscaleAddress", welcome.tailscaleAddress ?: JSONObject.NULL)

    fun notice(code: String, message: String): JSONObject = JSONObject().put("code", code).put("message", message)

    fun pairHelloVersion(json: JSONObject): Int = guard { json.getInt("version") }

    fun pairProofValues(json: JSONObject): Pair<String, String> = guard { json.getString("a") to json.getString("m1") }

    fun pairDoneOk(json: JSONObject): Boolean = guard { json.getBoolean("ok") }

    fun phoneIdentityOf(json: JSONObject): PhoneIdentity = guard {
        PhoneIdentity(json.getString("phoneId"), json.getString("phoneName"), json.getString("certificate"))
    }

    fun helloOf(json: JSONObject): Hello = guard {
        Hello(json.getInt("version"), json.getString("mode"), json.optString("phoneName", ""))
    }

    fun wakeMac(json: JSONObject): String = guard { json.getString("mac") }

    private fun lanArray(lan: List<LanEndpoint>): JSONArray = JSONArray().apply {
        lan.forEach {
            put(
                JSONObject()
                    .put("address", it.address)
                    .put("prefixLength", it.prefixLength)
                    .put("broadcast", it.broadcast)
                    .put("mac", it.mac),
            )
        }
    }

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
