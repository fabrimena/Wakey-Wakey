package com.fabrimena.wakeywakey.domain

import com.fabrimena.wakeywakey.net.LanEndpoint
import java.net.Inet4Address
import java.net.InetAddress

/** Cómo enviar la señal de encendido a una PC, según la red en la que está el celular. */
sealed interface WakePlan {
    /** El celular está en la red de la PC: el paquete mágico se envía directo. */
    data object Direct : WakePlan

    /** El celular está fuera de la red de la PC: se le pide a estos relays, en este orden. */
    data class ViaRelays(val relayIds: List<String>) : WakePlan

    /**
     * El celular está en otra red Wi-Fi y no hay relay. Se envía directo por si la PC cambió de red,
     * pero lo más probable es que la señal no le llegue.
     */
    data object DirectUnlikely : WakePlan

    /** Solo datos móviles y ningún relay: no hay forma de que la señal llegue. */
    data object Unavailable : WakePlan
}

/** Decide la ruta del paquete mágico. No toca la red: recibe lo que el celular sabe de cada equipo. */
object WakePlanner {

    /** Un relay vinculado y las redes locales que informó la última vez. */
    data class Relay(val id: String, val lan: List<LanEndpoint>)

    /**
     * @param pcLan redes locales de la PC (dirección y prefijo de cada interfaz).
     * @param phoneSubnets redes Wi-Fi o Ethernet del celular; vacía si solo tiene datos móviles.
     * @param relays relays vinculados.
     */
    fun plan(pcLan: List<LanEndpoint>, phoneSubnets: List<Pair<Inet4Address, Int>>, relays: List<Relay>): WakePlan {
        val pcAddresses = pcLan.mapNotNull { parseIpv4(it.address) }
        val sameNetwork = phoneSubnets.any { (network, prefix) ->
            pcAddresses.any { Subnets.contains(network, prefix, it) }
        }
        return when {
            sameNetwork -> WakePlan.Direct
            relays.isNotEmpty() -> WakePlan.ViaRelays(orderRelays(pcLan, relays))
            phoneSubnets.isNotEmpty() -> WakePlan.DirectUnlikely
            else -> WakePlan.Unavailable
        }
    }

    /**
     * Si algún relay está en la red de la PC, solo se usan esos: un relay de otra casa no puede
     * despertarla. Si ninguno coincide (por ejemplo, porque el relay cambió de IP y todavía no lo
     * informó), se prueban todos.
     */
    private fun orderRelays(pcLan: List<LanEndpoint>, relays: List<Relay>): List<String> {
        val pcNetworks = pcLan
            .filter { it.prefixLength in 1..32 }
            .mapNotNull { endpoint -> parseIpv4(endpoint.address)?.let { it to endpoint.prefixLength } }
        val matching = relays.filter { relay ->
            relay.lan.mapNotNull { parseIpv4(it.address) }.any { address ->
                pcNetworks.any { (network, prefix) -> Subnets.contains(network, prefix, address) }
            }
        }
        return matching.ifEmpty { relays }.map { it.id }
    }

    /** Solo literales IPv4 (a.b.c.d): nunca resuelve nombres. */
    fun parseIpv4(text: String): Inet4Address? {
        val parts = text.trim().split('.')
        if (parts.size != 4) return null
        val bytes = ByteArray(4)
        parts.forEachIndexed { i, part ->
            if (part.isEmpty() || part.length > 3 || !part.all(Char::isDigit)) return null
            val value = part.toInt()
            if (value > 255) return null
            bytes[i] = value.toByte()
        }
        return InetAddress.getByAddress(bytes) as Inet4Address
    }
}
