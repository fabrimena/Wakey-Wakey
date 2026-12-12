package com.fabrimena.wakeywakey.domain

import java.net.Inet4Address
import java.net.InetAddress

/** Paquete mágico de Wake-on-LAN: 6 bytes 0xFF seguidos de la MAC repetida 16 veces. */
object MagicPacket {
    const val LENGTH = 102

    fun build(mac: ByteArray): ByteArray {
        require(mac.size == 6) { "La MAC debe tener 6 bytes" }
        val packet = ByteArray(LENGTH) { 0xFF.toByte() }
        for (i in 0 until 16) mac.copyInto(packet, 6 + i * 6)
        return packet
    }

    /** Acepta AA:BB:CC:DD:EE:FF, AA-BB-CC-DD-EE-FF o AABBCCDDEEFF. */
    fun parseMac(text: String?): ByteArray? {
        val hex = text?.replace(":", "")?.replace("-", "")?.trim() ?: return null
        if (hex.length != 12) return null
        return ByteArray(6) { i ->
            hex.substring(i * 2, i * 2 + 2).toIntOrNull(16)?.toByte() ?: return null
        }
    }
}

/** Cálculos de subredes IPv4 y reglas sobre direcciones. */
object Subnets {

    fun broadcastOf(address: Inet4Address, prefixLength: Int): InetAddress {
        val value = toInt(address)
        val hostMask = if (prefixLength >= 32) 0 else (-1 ushr prefixLength)
        return fromInt(value or hostMask)
    }

    fun contains(network: Inet4Address, prefixLength: Int, candidate: Inet4Address): Boolean {
        if (prefixLength == 0) return true
        val mask = -1 shl (32 - prefixLength)
        return (toInt(network) and mask) == (toInt(candidate) and mask)
    }

    /** Tailscale asigna direcciones de 100.64.0.0/10. */
    fun isTailscale(address: String): Boolean {
        val parts = address.split('.')
        if (parts.size != 4) return address.startsWith("fd7a:115c:a1e0:", ignoreCase = true)
        val first = parts[0].toIntOrNull() ?: return false
        val second = parts[1].toIntOrNull() ?: return false
        return first == 100 && second in 64..127
    }

    private fun toInt(address: Inet4Address): Int =
        address.address.fold(0) { acc, byte -> (acc shl 8) or (byte.toInt() and 0xFF) }

    private fun fromInt(value: Int): InetAddress = InetAddress.getByAddress(
        byteArrayOf((value ushr 24).toByte(), (value ushr 16).toByte(), (value ushr 8).toByte(), value.toByte()),
    )
}
