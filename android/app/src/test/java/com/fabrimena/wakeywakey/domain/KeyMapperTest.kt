package com.fabrimena.wakeywakey.domain

import com.fabrimena.wakeywakey.net.Frame
import com.fabrimena.wakeywakey.net.MessageType
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KeyMapperTest {

    @Test
    fun plainText_isSentAsUnicode() {
        val frames = KeyMapper.typed("Ñandú", emptySet())
        assertEquals(1, frames.size)
        assertEquals(MessageType.TEXT, frames[0].type)
        assertEquals("Ñandú", String(frames[0].payload, Charsets.UTF_8))
    }

    @Test
    fun newline_isSentAsEnter() {
        val frames = KeyMapper.typed("a\nb", emptySet())
        assertEquals(listOf("text", "key+0D", "key-0D", "text"), frames.map(::describe))
    }

    @Test
    fun ctrlC_isSentAsKeyCombination() {
        val frames = KeyMapper.typed("c", setOf(Modifier.CTRL))
        assertEquals(listOf("key+11", "key+43", "key-43", "key-11"), frames.map(::describe))
    }

    @Test
    fun upperCaseWithModifier_addsShift() {
        val frames = KeyMapper.typed("T", setOf(Modifier.CTRL))
        assertEquals(listOf("key+11", "key+10", "key+54", "key-54", "key-10", "key-11"), frames.map(::describe))
    }

    @Test
    fun accentedCharWithModifier_fallsBackToText() {
        val frames = KeyMapper.typed("é", setOf(Modifier.ALT))
        assertEquals(listOf("text"), frames.map(::describe))
    }

    @Test
    fun keyPayload_isBigEndianWithState() {
        val frame = KeyMapper.keyPress(VirtualKeys.RETURN, emptySet()).first()
        assertArrayEquals(byteArrayOf(0x00, 0x0D, 0x01), frame.payload)
    }

    @Test
    fun androidKeys_mapToWindowsKeys() {
        assertEquals(VirtualKeys.BACK, KeyMapper.androidKeyToVirtualKey(android.view.KeyEvent.KEYCODE_DEL))
        assertEquals(0x70 + 4, KeyMapper.androidKeyToVirtualKey(android.view.KeyEvent.KEYCODE_F5))
        assertNull(KeyMapper.androidKeyToVirtualKey(android.view.KeyEvent.KEYCODE_VOLUME_UP))
    }

    @Test
    fun composition_isTranslatedToEdits() {
        val tracker = CompositionTracker()
        assertEquals(0 to "h", tracker.setComposing("h"))
        assertEquals(0 to "ola", tracker.setComposing("hola"))
        assertEquals(2 to "ja", tracker.setComposing("hoja"))
        assertEquals(4 to "Hola ", tracker.commit("Hola "))
        assertEquals(0 to "x", tracker.commit("x"))
    }

    private fun describe(frame: Frame): String = when (frame.type) {
        MessageType.TEXT -> "text"
        MessageType.KEY -> (if (frame.payload[2].toInt() == 1) "key+" else "key-") + "%02X".format(frame.payload[1])
        else -> "otro"
    }
}
