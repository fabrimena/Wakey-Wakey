package com.fabrimena.wakeywakey.domain

import android.view.KeyEvent
import com.fabrimena.wakeywakey.net.Frame
import com.fabrimena.wakeywakey.net.InputMessages

/** Códigos de tecla virtual de Windows (VK_*) que usa la app. */
object VirtualKeys {
    const val BACK = 0x08
    const val TAB = 0x09
    const val RETURN = 0x0D
    const val SHIFT = 0x10
    const val CONTROL = 0x11
    const val ALT = 0x12
    const val ESCAPE = 0x1B
    const val SPACE = 0x20
    const val PAGE_UP = 0x21
    const val PAGE_DOWN = 0x22
    const val END = 0x23
    const val HOME = 0x24
    const val LEFT = 0x25
    const val UP = 0x26
    const val RIGHT = 0x27
    const val DOWN = 0x28
    const val DELETE = 0x2E
    const val WIN = 0x5B
    const val F1 = 0x70
}

/** Modificadores "pegajosos" de la barra de teclas: se activan con un toque y valen para la próxima tecla. */
enum class Modifier(val virtualKey: Int, val label: String) {
    CTRL(VirtualKeys.CONTROL, "Ctrl"),
    ALT(VirtualKeys.ALT, "Alt"),
    SHIFT(VirtualKeys.SHIFT, "Shift"),
    WIN(VirtualKeys.WIN, "Win"),
}

/**
 * Traduce lo que se escribe en el celular a mensajes de teclado. El texto se manda tal cual (la PC lo
 * escribe como Unicode, así que tildes, ñ y emojis salen bien con cualquier distribución de teclado).
 * Con un modificador activo, letras y números se mandan como teclas para que funcionen atajos como
 * Ctrl+C o Win+D.
 */
object KeyMapper {

    fun typed(text: String, modifiers: Set<Modifier>): List<Frame> {
        if (text.isEmpty()) return emptyList()
        if (modifiers.isNotEmpty()) {
            return text.flatMap { char ->
                val vk = virtualKeyFor(char)
                when {
                    vk != null -> keyPress(vk, modifiers + shiftFor(char))
                    char == '\n' -> keyPress(VirtualKeys.RETURN, modifiers)
                    else -> listOf(InputMessages.text(char.toString()))
                }
            }
        }

        // Los saltos de línea se mandan como Enter; el resto, como texto en trozos.
        val frames = mutableListOf<Frame>()
        text.split('\n').forEachIndexed { index, part ->
            if (index > 0) frames += keyPress(VirtualKeys.RETURN, emptySet())
            part.chunked(MAX_CHUNK).forEach { frames += InputMessages.text(it) }
        }
        return frames
    }

    /** Pulsar y soltar una tecla con los modificadores (presionados antes y soltados después). */
    fun keyPress(virtualKey: Int, modifiers: Set<Modifier>): List<Frame> {
        val ordered = Modifier.entries.filter { it in modifiers }
        return buildList {
            ordered.forEach { add(InputMessages.key(it.virtualKey, true)) }
            add(InputMessages.key(virtualKey, true))
            add(InputMessages.key(virtualKey, false))
            ordered.asReversed().forEach { add(InputMessages.key(it.virtualKey, false)) }
        }
    }

    fun backspaces(count: Int): List<Frame> = (0 until count).flatMap { keyPress(VirtualKeys.BACK, emptySet()) }

    /** Teclas físicas o especiales del teclado de Android. */
    fun androidKeyToVirtualKey(keyCode: Int): Int? = when (keyCode) {
        KeyEvent.KEYCODE_DEL -> VirtualKeys.BACK
        KeyEvent.KEYCODE_FORWARD_DEL -> VirtualKeys.DELETE
        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> VirtualKeys.RETURN
        KeyEvent.KEYCODE_TAB -> VirtualKeys.TAB
        KeyEvent.KEYCODE_ESCAPE -> VirtualKeys.ESCAPE
        KeyEvent.KEYCODE_DPAD_LEFT -> VirtualKeys.LEFT
        KeyEvent.KEYCODE_DPAD_RIGHT -> VirtualKeys.RIGHT
        KeyEvent.KEYCODE_DPAD_UP -> VirtualKeys.UP
        KeyEvent.KEYCODE_DPAD_DOWN -> VirtualKeys.DOWN
        KeyEvent.KEYCODE_MOVE_HOME -> VirtualKeys.HOME
        KeyEvent.KEYCODE_MOVE_END -> VirtualKeys.END
        KeyEvent.KEYCODE_PAGE_UP -> VirtualKeys.PAGE_UP
        KeyEvent.KEYCODE_PAGE_DOWN -> VirtualKeys.PAGE_DOWN
        in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 -> VirtualKeys.F1 + (keyCode - KeyEvent.KEYCODE_F1)
        else -> null
    }

    fun virtualKeyFor(char: Char): Int? = when (char) {
        in 'a'..'z' -> 0x41 + (char - 'a')
        in 'A'..'Z' -> 0x41 + (char - 'A')
        in '0'..'9' -> 0x30 + (char - '0')
        ' ' -> VirtualKeys.SPACE
        '\t' -> VirtualKeys.TAB
        else -> null
    }

    private fun shiftFor(char: Char): Set<Modifier> = if (char in 'A'..'Z') setOf(Modifier.SHIFT) else emptySet()

    private const val MAX_CHUNK = 256
}

/**
 * Convierte lo que hace el teclado del celular con el texto "en composición" (las sugerencias que
 * subrayan la palabra) en borrados y texto nuevo, para que la PC vea lo mismo que el usuario.
 */
class CompositionTracker {
    private var composing = ""

    /** El teclado reemplazó la palabra en composición por [text]. */
    fun setComposing(text: String): Pair<Int, String> {
        val common = composing.commonPrefixWith(text)
        val deletions = composing.length - common.length
        val insert = text.substring(common.length)
        composing = text
        return deletions to insert
    }

    /** El teclado confirmó [text] (reemplaza lo que estuviera en composición). */
    fun commit(text: String): Pair<Int, String> {
        val result = setComposing(text)
        composing = ""
        return result
    }

    /** La palabra en composición quedó tal cual. */
    fun finish() {
        composing = ""
    }

    /** Borrados hechos por el teclado: también recortan lo que esté en composición. */
    fun deleteBefore(count: Int) {
        composing = composing.dropLast(count)
    }
}
