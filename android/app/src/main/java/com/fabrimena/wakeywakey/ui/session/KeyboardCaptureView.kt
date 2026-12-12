package com.fabrimena.wakeywakey.ui.session

import android.content.Context
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import com.fabrimena.wakeywakey.domain.CompositionTracker
import com.fabrimena.wakeywakey.domain.KeyMapper

/** Lo que se escribe con el teclado del celular, ya traducido. */
interface KeyboardSink {
    fun onText(text: String)
    fun onBackspace(count: Int)
    fun onKey(virtualKey: Int)
}

/**
 * Vista invisible que recibe el teclado del celular y reenvía cada tecla al instante. Pide un campo de
 * "contraseña visible" sin sugerencias para que el teclado no retenga palabras; si igual usa texto en
 * composición, [CompositionTracker] lo convierte en borrados y texto nuevo.
 */
class KeyboardCaptureView(context: Context) : View(context) {

    var sink: KeyboardSink? = null
    private val tracker = CompositionTracker()

    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    override fun onCheckIsTextEditor(): Boolean = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
            InputType.TYPE_TEXT_FLAG_MULTI_LINE
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_FLAG_NO_FULLSCREEN or
            EditorInfo.IME_ACTION_NONE or
            EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        return Connection()
    }

    fun showKeyboard() {
        requestFocus()
        context.getSystemService(InputMethodManager::class.java).showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
    }

    fun hideKeyboard() {
        context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(windowToken, 0)
        clearFocus()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = handleKey(event) || super.onKeyDown(keyCode, event)

    private fun handleKey(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return event.action == KeyEvent.ACTION_UP && isMapped(event)
        KeyMapper.androidKeyToVirtualKey(event.keyCode)?.let { vk ->
            if (event.keyCode == KeyEvent.KEYCODE_DEL) sink?.onBackspace(1) else sink?.onKey(vk)
            return true
        }
        val char = event.unicodeChar
        if (char != 0) {
            sink?.onText(String(Character.toChars(char)))
            return true
        }
        return false
    }

    private fun isMapped(event: KeyEvent) =
        KeyMapper.androidKeyToVirtualKey(event.keyCode) != null || event.unicodeChar != 0

    private fun emit(change: Pair<Int, String>) {
        val (deletions, insert) = change
        if (deletions > 0) sink?.onBackspace(deletions)
        if (insert.isNotEmpty()) sink?.onText(insert)
    }

    private inner class Connection : BaseInputConnection(this@KeyboardCaptureView, false) {

        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
            emit(tracker.commit(text?.toString().orEmpty()))
            return true
        }

        override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
            emit(tracker.setComposing(text?.toString().orEmpty()))
            return true
        }

        override fun finishComposingText(): Boolean {
            tracker.finish()
            return true
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            if (beforeLength > 0) {
                tracker.deleteBefore(beforeLength)
                sink?.onBackspace(beforeLength)
            }
            repeat(afterLength) { sink?.onKey(com.fabrimena.wakeywakey.domain.VirtualKeys.DELETE) }
            return true
        }

        override fun sendKeyEvent(event: KeyEvent): Boolean {
            handleKey(event)
            return true
        }

        override fun performEditorAction(actionCode: Int): Boolean {
            sink?.onKey(com.fabrimena.wakeywakey.domain.VirtualKeys.RETURN)
            return true
        }

        // El campo siempre parece vacío: así el teclado manda teclas de borrar en lugar de editar texto.
        override fun getTextBeforeCursor(length: Int, flags: Int): CharSequence = ""

        override fun getTextAfterCursor(length: Int, flags: Int): CharSequence = ""
    }
}
