package com.fabrimena.wakeywakey.relay.tailnet

import com.fabrimena.wakeywakey.go.tailnet.Tailnet
import org.json.JSONException
import org.json.JSONObject
import java.io.File

/** Estado del nodo de Tailscale incrustado. */
data class TailnetStatus(
    val state: String,
    val authUrl: String? = null,
    val ips: List<String> = emptyList(),
    val dnsName: String? = null,
    val error: String? = null,
) {
    val running: Boolean get() = state == "Running"

    /** Falta autorizar el relay en la cuenta de Tailscale (o que un administrador lo apruebe). */
    val needsLogin: Boolean get() = state == "NeedsLogin"
    val needsApproval: Boolean get() = state == "NeedsMachineAuth"
    val stopped: Boolean get() = state == "Stopped"

    val address: String? get() = ips.firstOrNull()

    companion object {
        val STOPPED = TailnetStatus("Stopped")

        fun parse(json: String): TailnetStatus = try {
            val o = JSONObject(json)
            val ips = o.optJSONArray("ips")
            TailnetStatus(
                state = o.optString("state", "Stopped"),
                authUrl = o.optString("authUrl").takeIf { it.startsWith("https://") },
                ips = (0 until (ips?.length() ?: 0)).map { ips!!.getString(it) },
                dnsName = o.optString("dnsName").takeIf { it.isNotEmpty() },
                error = o.optString("error").takeIf { it.isNotEmpty() },
            )
        } catch (e: JSONException) {
            TailnetStatus("Stopped", error = "Estado ilegible")
        }
    }
}

/**
 * Nodo de Tailscale dentro de la app (android/tailnet, compilado con gomobile). Abre en la tailnet solo
 * el puerto de control del relay y lo reenvía a 127.0.0.1.
 */
object TailnetNode {
    const val HOSTNAME = "wakey-relay"

    /** @throws Exception si el nodo no pudo arrancar (por ejemplo, sin espacio para su estado). */
    fun start(stateDir: File, port: Int) {
        stateDir.mkdirs()
        Tailnet.start(stateDir.absolutePath, HOSTNAME, port.toLong(), port.toLong())
    }

    fun stop() = Tailnet.stop()

    fun status(): TailnetStatus = TailnetStatus.parse(Tailnet.status())

    /** Pide un enlace nuevo para autorizar el relay. */
    fun login() = Tailnet.login()

    /** Cierra la sesión del relay en Tailscale y borra su llave. */
    fun logout() = Tailnet.logout()
}
