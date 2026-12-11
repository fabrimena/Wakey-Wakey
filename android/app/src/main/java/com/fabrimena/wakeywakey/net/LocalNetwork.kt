package com.fabrimena.wakeywakey.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.fabrimena.wakeywakey.domain.MagicPacket
import com.fabrimena.wakeywakey.domain.Subnets
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.SocketTimeoutException

/** La red Wi-Fi (o Ethernet) del celular y sus subredes IPv4. */
data class LocalLink(val network: Network, val subnets: List<Pair<Inet4Address, Int>>) {
    val broadcasts: List<InetAddress> get() = subnets.map { (address, prefix) -> Subnets.broadcastOf(address, prefix) }
}

/** Descubrimiento de PCs y Wake-on-LAN. Todo ocurre solo en la red local. */
class LocalNetwork(context: Context) {

    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    /**
     * La red Wi-Fi o Ethernet actual, o null si el celular solo tiene datos móviles. Se busca entre
     * todas las redes porque, con Tailscale encendido, la red "activa" es la VPN.
     */
    fun currentLink(): LocalLink? {
        @Suppress("DEPRECATION")
        val networks = connectivity.allNetworks
        for (network in networks) {
            val caps = connectivity.getNetworkCapabilities(network) ?: continue
            val isLocal = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            if (!isLocal || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            val properties = connectivity.getLinkProperties(network) ?: continue
            val subnets = properties.linkAddresses
                .mapNotNull { link -> (link.address as? Inet4Address)?.let { it to link.prefixLength } }
                .filterNot { (address, _) -> address.isLoopbackAddress || address.isLinkLocalAddress }
            if (subnets.isNotEmpty()) return LocalLink(network, subnets)
        }
        return null
    }

    /** Pregunta por difusión qué PCs con Wakey-Wakey hay en la red y espera las respuestas. */
    fun discover(timeoutMs: Long = 1_500): List<DiscoveredPc> {
        val link = currentLink() ?: return emptyList()
        val found = linkedMapOf<String, DiscoveredPc>()
        DatagramSocket().use { socket ->
            link.network.bindSocket(socket)
            socket.broadcast = true
            socket.soTimeout = 200
            val targets = (link.broadcasts + InetAddress.getByName("255.255.255.255")).distinct()
            repeat(2) {
                for (target in targets) {
                    val request = Protocol.DISCOVERY_REQUEST
                    socket.send(DatagramPacket(request, request.size, target, Protocol.DISCOVERY_PORT))
                }
            }

            val buffer = ByteArray(2048)
            val deadline = System.nanoTime() + timeoutMs * 1_000_000
            while (System.nanoTime() < deadline) {
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (e: SocketTimeoutException) {
                    continue
                }
                val pc = parseResponse(packet) ?: continue
                // Solo se aceptan respuestas de la propia subred.
                val sender = packet.address as? Inet4Address ?: continue
                if (link.subnets.none { (address, prefix) -> Subnets.contains(address, prefix, sender) }) continue
                found[pc.id] = pc
            }
        }
        return found.values.toList()
    }

    /**
     * Envía el paquete mágico a la difusión de la red actual, a las difusiones conocidas de la PC y a
     * la difusión general. Solo funciona si el celular está en la misma red que la PC.
     */
    fun wake(mac: String, knownBroadcasts: List<String>): Boolean {
        val macBytes = MagicPacket.parseMac(mac) ?: return false
        val packet = MagicPacket.build(macBytes)
        val link = currentLink()
        DatagramSocket().use { socket ->
            link?.network?.bindSocket(socket)
            socket.broadcast = true
            val targets = buildList {
                link?.broadcasts?.let(::addAll)
                knownBroadcasts.mapNotNull { runCatching { InetAddress.getByName(it) }.getOrNull() }.let(::addAll)
                add(InetAddress.getByName("255.255.255.255"))
            }.distinct()
            repeat(3) {
                for (target in targets) {
                    socket.send(DatagramPacket(packet, packet.size, target, 9))
                    socket.send(DatagramPacket(packet, packet.size, target, 7))
                }
            }
        }
        return link != null
    }

    private fun parseResponse(packet: DatagramPacket): DiscoveredPc? {
        val prefix = Protocol.DISCOVERY_RESPONSE_PREFIX
        val data = packet.data.copyOfRange(packet.offset, packet.offset + packet.length)
        if (data.size <= prefix.size || !data.copyOfRange(0, prefix.size).contentEquals(prefix)) return null
        return try {
            ProtocolJson.discovery(
                ProtocolJson.parse(data.copyOfRange(prefix.size, data.size)),
                packet.address.hostAddress ?: return null,
            )
        } catch (e: ProtocolException) {
            null
        }
    }
}
