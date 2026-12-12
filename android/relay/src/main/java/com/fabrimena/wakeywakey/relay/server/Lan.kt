package com.fabrimena.wakeywakey.relay.server

import com.fabrimena.wakeywakey.domain.Subnets
import com.fabrimena.wakeywakey.net.LanEndpoint
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketException

/** Una dirección IPv4 del relay en la red de la casa y el tamaño de su subred. */
data class LanAddress(val address: Inet4Address, val prefixLength: Int) {
    val broadcast: InetAddress get() = Subnets.broadcastOf(address, prefixLength)

    fun contains(candidate: Inet4Address): Boolean = Subnets.contains(address, prefixLength, candidate)

    /** Para la PC el campo mac sirve para encenderla; el relay no se enciende por red, así que va vacío. */
    fun toEndpoint(): LanEndpoint =
        LanEndpoint(address.hostAddress ?: "", prefixLength, broadcast.hostAddress ?: "", "")
}

fun interface LanProvider {
    fun current(): List<LanAddress>
}

/**
 * Lee las direcciones del Wi-Fi (o Ethernet) del celular. Los datos móviles no cuentan: la vinculación y
 * el paquete mágico solo tienen sentido en la red de la casa.
 */
object SystemLan : LanProvider {
    override fun current(): List<LanAddress> = try {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { nic -> nic.isUp && !nic.isLoopback && (nic.name.startsWith("wlan") || nic.name.startsWith("eth")) }
            .flatMap { nic -> nic.interfaceAddresses }
            .mapNotNull { link ->
                val address = link.address as? Inet4Address ?: return@mapNotNull null
                if (address.isLinkLocalAddress || Subnets.isTailscale(address.hostAddress ?: "")) return@mapNotNull null
                LanAddress(address, link.networkPrefixLength.toInt())
            }
    } catch (e: SocketException) {
        emptyList()
    }
}

/** Quién puede hablar con cada puerto del relay. */
object AddressPolicy {

    /** Un IPv4 que llega por un socket de doble pila (::ffff:a.b.c.d) se trata como IPv4. */
    fun normalize(address: InetAddress): InetAddress {
        if (address is Inet6Address) {
            val bytes = address.address
            val mapped = bytes.size == 16 && bytes.take(10).all { it == 0.toByte() } &&
                bytes[10] == 0xFF.toByte() && bytes[11] == 0xFF.toByte()
            if (mapped) return InetAddress.getByAddress(bytes.copyOfRange(12, 16))
        }
        return address
    }

    /** Misma red local: misma subred que el Wi-Fi del relay y nunca una dirección de Tailscale. */
    fun isLan(remote: InetAddress, lan: List<LanAddress>): Boolean {
        val address = normalize(remote) as? Inet4Address ?: return false
        if (Subnets.isTailscale(address.hostAddress ?: "")) return false
        return lan.any { it.contains(address) }
    }

    /**
     * Control: la red local o 127.0.0.1. Las conexiones que llegan por Tailscale las reenvía el nodo
     * incrustado desde 127.0.0.1; igual tienen que presentar el certificado de un celular vinculado.
     */
    fun isControlAllowed(remote: InetAddress, lan: List<LanAddress>): Boolean =
        normalize(remote).isLoopbackAddress || isLan(remote, lan)
}
