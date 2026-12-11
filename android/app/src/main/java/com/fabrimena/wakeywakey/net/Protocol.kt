package com.fabrimena.wakeywakey.net

import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Puertos y constantes del protocolo. Deben coincidir con la PC (ProtocolConstants.cs). */
object Protocol {
    const val VERSION = 1
    const val DISCOVERY_PORT = 47800
    const val PAIRING_PORT = 47801
    const val CONTROL_PORT = 47802

    val DISCOVERY_REQUEST = "WAKEY1?".toByteArray(Charsets.US_ASCII)
    val DISCOVERY_RESPONSE_PREFIX = "WAKEY1!".toByteArray(Charsets.US_ASCII)

    const val HEADER_SIZE = 4
    const val MAX_PAYLOAD = 0xFF_FFFF
    const val MAX_PAIRING_PAYLOAD = 64 * 1024
    const val MAX_TEXT_LENGTH = 1024

    const val MODE_SESSION = "session"
    const val MODE_COMMAND = "command"
}

/** Tipo de cada mensaje (primer byte de la cabecera). Ver docs/protocolo.md. */
object MessageType {
    const val PAIR_HELLO = 0x01
    const val PAIR_CHALLENGE = 0x02
    const val PAIR_PROOF = 0x03
    const val PAIR_ACCEPT = 0x04
    const val PAIR_REJECT = 0x05
    const val PAIR_PHONE_IDENTITY = 0x06
    const val PAIR_PC_IDENTITY = 0x07
    const val PAIR_DONE = 0x08

    const val HELLO = 0x10
    const val WELCOME = 0x11

    const val MOUSE_MOVE = 0x20
    const val MOUSE_BUTTON = 0x21
    const val MOUSE_WHEEL = 0x22
    const val KEY = 0x23
    const val TEXT = 0x24

    const val SELECT_MONITOR = 0x30
    const val SET_QUALITY = 0x31
    const val REQUEST_KEY_FRAME = 0x32
    const val PING = 0x33

    const val WAKE = 0x40
    const val UNPAIR = 0x41
    const val BYE = 0x42

    const val VIDEO_CONFIG = 0x50
    const val VIDEO_FRAME = 0x51
    const val CURSOR = 0x52
    const val PONG = 0x53
    const val MONITORS = 0x54
    const val NOTICE = 0x5F
}

/** Un mensaje: tipo y cuerpo. */
class Frame(val type: Int, val payload: ByteArray)

/** Formato: 1 byte de tipo, 3 bytes de longitud big-endian y el cuerpo. */
object FrameCodec {

    fun encode(type: Int, payload: ByteArray): ByteArray {
        require(payload.size <= Protocol.MAX_PAYLOAD) { "Mensaje demasiado grande" }
        val out = ByteArray(Protocol.HEADER_SIZE + payload.size)
        out[0] = type.toByte()
        out[1] = (payload.size ushr 16).toByte()
        out[2] = (payload.size ushr 8).toByte()
        out[3] = payload.size.toByte()
        payload.copyInto(out, Protocol.HEADER_SIZE)
        return out
    }

    /** Escribe cabecera y cuerpo de una vez, para que TLS los mande en el mismo registro. */
    fun write(output: OutputStream, type: Int, payload: ByteArray) {
        output.write(encode(type, payload))
        output.flush()
    }

    /** Lee un mensaje completo. Devuelve null si la conexión se cerró entre dos mensajes. */
    fun read(input: InputStream, maxPayload: Int): Frame? {
        val data = if (input is DataInputStream) input else DataInputStream(input)
        val first = data.read()
        if (first < 0) return null
        val header = ByteArray(3)
        data.readFully(header)
        val length = ((header[0].toInt() and 0xFF) shl 16) or
            ((header[1].toInt() and 0xFF) shl 8) or
            (header[2].toInt() and 0xFF)
        if (length > maxPayload) throw IOException("Mensaje de $length bytes; el máximo es $maxPayload")
        val payload = ByteArray(length)
        try {
            data.readFully(payload)
        } catch (e: EOFException) {
            throw IOException("La conexión se cortó a mitad de un mensaje", e)
        }
        return Frame(first, payload)
    }
}

enum class MouseButton(val code: Int) { LEFT(1), RIGHT(2), MIDDLE(3) }

/** Mensajes de entrada (celular → PC), con cuerpo binario big-endian. */
object InputMessages {

    fun mouseMove(dx: Int, dy: Int): Frame = Frame(MessageType.MOUSE_MOVE, shorts(dx, dy))

    fun mouseButton(button: MouseButton, down: Boolean): Frame =
        Frame(MessageType.MOUSE_BUTTON, byteArrayOf(button.code.toByte(), if (down) 1 else 0))

    /** Rueda en unidades de Windows: 120 = una muesca. Positivo = hacia arriba / derecha. */
    fun mouseWheel(vertical: Int, horizontal: Int): Frame = Frame(MessageType.MOUSE_WHEEL, shorts(vertical, horizontal))

    fun key(virtualKey: Int, down: Boolean): Frame = Frame(
        MessageType.KEY,
        byteArrayOf((virtualKey ushr 8).toByte(), virtualKey.toByte(), if (down) 1 else 0),
    )

    fun text(text: String): Frame = Frame(MessageType.TEXT, text.toByteArray(Charsets.UTF_8))

    fun ping(timestampNanos: Long): Frame = Frame(MessageType.PING, longBytes(timestampNanos))

    private fun shorts(a: Int, b: Int): ByteArray {
        val x = a.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
        val y = b.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
        return byteArrayOf((x shr 8).toByte(), x.toByte(), (y shr 8).toByte(), y.toByte())
    }

    fun longBytes(value: Long): ByteArray = ByteArray(8) { i -> (value ushr (56 - 8 * i)).toByte() }

    fun readLong(bytes: ByteArray, offset: Int): Long {
        var value = 0L
        for (i in 0 until 8) value = (value shl 8) or (bytes[offset + i].toLong() and 0xFF)
        return value
    }

    fun readUShort(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)
}
