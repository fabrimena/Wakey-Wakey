package com.fabrimena.wakeywakey.relay.server

import com.fabrimena.wakeywakey.net.Protocol
import com.fabrimena.wakeywakey.net.ProtocolJson
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlin.concurrent.thread

/**
 * Responde a "WAKEY1?" en el puerto 47800 para que la app encuentre el relay al vincularlo. Solo
 * responde a la red local y como máximo 20 veces por segundo, igual que la PC.
 */
class DiscoveryResponder(
    private val response: () -> ByteArray,
    private val isAllowed: (InetAddress) -> Boolean,
    private val bindAddress: InetAddress? = null,
    private val port: Int = Protocol.DISCOVERY_PORT,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private var socket: DatagramSocket? = null
    private var windowStart = 0L
    private var repliesInWindow = 0

    val localPort: Int get() = synchronized(lock) { socket?.localPort ?: -1 }

    /** @throws IOException si el puerto está ocupado. */
    fun start() = synchronized(lock) {
        if (socket != null) return@synchronized
        val created = DatagramSocket(null)
        try {
            created.reuseAddress = true
            created.broadcast = true
            created.bind(InetSocketAddress(bindAddress, port))
        } catch (e: IOException) {
            created.close()
            throw e
        }
        socket = created
        thread(name = "relay-discovery", isDaemon = true) { loop(created) }
    }

    fun stop() = synchronized(lock) {
        socket?.close()
        socket = null
    }

    private fun loop(socket: DatagramSocket) {
        val buffer = ByteArray(64)
        while (!socket.isClosed) {
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                socket.receive(packet)
            } catch (e: IOException) {
                return
            }
            val request = packet.data.copyOfRange(packet.offset, packet.offset + packet.length)
            if (!request.contentEquals(Protocol.DISCOVERY_REQUEST)) continue
            if (!isAllowed(AddressPolicy.normalize(packet.address)) || !allowReply()) continue
            val reply = Protocol.DISCOVERY_RESPONSE_PREFIX + response()
            runCatching { socket.send(DatagramPacket(reply, reply.size, packet.socketAddress)) }
        }
    }

    private fun allowReply(): Boolean {
        val time = now()
        if (time - windowStart >= 1_000) {
            windowStart = time
            repliesInWindow = 0
        }
        repliesInWindow++
        return repliesInWindow <= MAX_REPLIES_PER_SECOND
    }

    companion object {
        const val MAX_REPLIES_PER_SECOND = 20

        fun responseJson(id: String, name: String, pairing: Boolean, kind: String): ByteArray =
            ProtocolJson.bytes(ProtocolJson.discoveryResponse(id, name, pairing, kind))
    }
}
