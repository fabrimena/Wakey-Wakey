package com.fabrimena.wakeywakey.relay.server

import com.fabrimena.wakeywakey.domain.MagicPacket
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/**
 * Envía el paquete mágico a la red de la casa. Solo lo piden celulares vinculados, pero igual se limita:
 * el mismo equipo como máximo una vez cada 2 segundos y 30 pedidos por minuto en total.
 */
class WakeSender(
    private val lan: LanProvider,
    private val now: () -> Long = System::currentTimeMillis,
    private val transmit: (packet: ByteArray, targets: List<InetAddress>) -> Unit = ::broadcast,
) {
    enum class Result { SENT, THROTTLED, INVALID }

    private val lock = Any()
    private val lastByMac = HashMap<String, Long>()
    private val recent = ArrayDeque<Long>()

    fun request(mac: String): Result {
        val bytes = MagicPacket.parseMac(mac) ?: return Result.INVALID
        val key = bytes.joinToString(":") { "%02x".format(it) }
        synchronized(lock) {
            val time = now()
            while (recent.isNotEmpty() && time - recent.first() >= WINDOW_MS) recent.removeFirst()
            val last = lastByMac[key]
            if ((last != null && time - last < SAME_MAC_INTERVAL_MS) || recent.size >= MAX_PER_WINDOW) {
                return Result.THROTTLED
            }
            lastByMac[key] = time
            recent.addLast(time)
        }
        val targets = (lan.current().map { it.broadcast } + InetAddress.getByName("255.255.255.255")).distinct()
        transmit(MagicPacket.build(bytes), targets)
        return Result.SENT
    }

    companion object {
        const val SAME_MAC_INTERVAL_MS = 2_000L
        const val WINDOW_MS = 60_000L
        const val MAX_PER_WINDOW = 30

        /** A los puertos 9 y 7, tres veces: UDP no garantiza la entrega y el paquete es inofensivo. */
        fun broadcast(packet: ByteArray, targets: List<InetAddress>) {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                repeat(3) {
                    for (target in targets) {
                        runCatching { socket.send(DatagramPacket(packet, packet.size, target, 9)) }
                        runCatching { socket.send(DatagramPacket(packet, packet.size, target, 7)) }
                    }
                }
            }
        }
    }
}
