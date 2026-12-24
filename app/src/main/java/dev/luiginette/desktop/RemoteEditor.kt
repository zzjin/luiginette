// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette.desktop

import android.text.InputType
import android.text.Selection
import android.view.KeyEvent
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import dev.luiginette.interaction.Keyboard
import dev.luiginette.interaction.Keys

/** Only the unfinished composition lives in the editor. Closing or replacing it discards pre-edit. */
internal class RemoteEditor(
    private val view: InputView,
    attributes: EditorInfo,
    private val input: DesktopInput,
) : BaseInputConnection(view, true) {
    internal var isValid = true
        private set
    private val active get() = isValid && view.hasWindowFocus() && input.writable

    init {
        attributes.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        attributes.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN or
            EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_ACTION_NONE
        attributes.initialSelStart = 0
        attributes.initialSelEnd = 0
    }

    fun invalidate() {
        isValid = false
        editable?.clear()
    }

    override fun closeConnection() {
        invalidate()
        super.closeConnection()
    }

    override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean =
        active && super.setComposingText(text ?: "", newCursorPosition)

    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
        if (!active) return false
        val value = text?.toString().orEmpty()
        editable?.let {
            it.clear()
            removeComposingSpans(it)
            Selection.setSelection(it, 0)
        }
        input.keyboard.commit(value)
        input.publish()
        return true
    }

    override fun finishComposingText(): Boolean = commitText(editable, 1)

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) = delete(beforeLength, afterLength)
    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int) = delete(beforeLength, afterLength)

    private fun delete(before: Int, after: Int): Boolean {
        if (!active) return false
        if (!editable.isNullOrEmpty()) {
            // Candidate editing never erases previously committed text on the Mac.
            val value = editable.toString()
            val count = value.codePointCount(0, value.length)
            val end = value.offsetByCodePoints(value.length, -before.coerceIn(0, count))
            return setComposingText(value.substring(0, end), 1)
        }
        repeat(before.coerceIn(0, 256)) { input.keyboard.stroke(Keys.Backspace) }
        repeat(after.coerceIn(0, 256)) { input.keyboard.stroke(Keys.Delete) }
        input.publish()
        return true
    }

    override fun performEditorAction(actionCode: Int) = commitText("\n", 1)

    override fun sendKeyEvent(event: KeyEvent): Boolean {
        if (!active) return false
        if (event.keyCode == KeyEvent.KEYCODE_DEL && !editable.isNullOrEmpty()) {
            return event.action != KeyEvent.ACTION_DOWN || delete(1, 0)
        }
        return view.dispatchKeyEvent(event)
    }
}

/** Hardware events still arrive with the soft keyboard hidden. Leave Android navigation to the OS. */
internal fun Keyboard.handle(event: KeyEvent): Boolean {
    val code = event.keyCode
    if (event.action == KeyEvent.ACTION_UP) return up(code)
    if (event.action != KeyEvent.ACTION_DOWN) return false
    val symbol = when (code) {
        KeyEvent.KEYCODE_SHIFT_LEFT -> Keys.Shift
        KeyEvent.KEYCODE_SHIFT_RIGHT -> Keys.Shift + 1
        KeyEvent.KEYCODE_CTRL_LEFT -> Keys.Control
        KeyEvent.KEYCODE_CTRL_RIGHT -> Keys.Control + 1
        KeyEvent.KEYCODE_ALT_LEFT -> Keys.Option
        KeyEvent.KEYCODE_ALT_RIGHT -> Keys.Option + 1
        KeyEvent.KEYCODE_META_LEFT -> Keys.Command
        KeyEvent.KEYCODE_META_RIGHT -> Keys.Command + 1
        KeyEvent.KEYCODE_CAPS_LOCK -> Keys.CapsLock
        KeyEvent.KEYCODE_NUM_LOCK -> Keys.NumLock
        KeyEvent.KEYCODE_SCROLL_LOCK -> Keys.ScrollLock
        KeyEvent.KEYCODE_SYSRQ -> Keys.PrintScreen
        KeyEvent.KEYCODE_BREAK -> Keys.Pause
        KeyEvent.KEYCODE_INSERT -> Keys.Insert
        KeyEvent.KEYCODE_ENTER -> Keys.Return
        KeyEvent.KEYCODE_NUMPAD_ENTER -> Keys.NumpadEnter
        KeyEvent.KEYCODE_TAB -> Keys.Tab
        KeyEvent.KEYCODE_ESCAPE -> Keys.Escape
        KeyEvent.KEYCODE_DEL -> Keys.Backspace
        KeyEvent.KEYCODE_FORWARD_DEL -> Keys.Delete
        KeyEvent.KEYCODE_MOVE_HOME -> Keys.Home
        KeyEvent.KEYCODE_MOVE_END -> Keys.End
        KeyEvent.KEYCODE_PAGE_UP -> Keys.PageUp
        KeyEvent.KEYCODE_PAGE_DOWN -> Keys.PageDown
        KeyEvent.KEYCODE_DPAD_LEFT -> Keys.Left
        KeyEvent.KEYCODE_DPAD_UP -> Keys.Up
        KeyEvent.KEYCODE_DPAD_RIGHT -> Keys.Right
        KeyEvent.KEYCODE_DPAD_DOWN -> Keys.Down
        in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> Keys.Numpad0 + code - KeyEvent.KEYCODE_NUMPAD_0
        KeyEvent.KEYCODE_NUMPAD_DIVIDE -> Keys.NumpadDivide
        KeyEvent.KEYCODE_NUMPAD_MULTIPLY -> Keys.NumpadMultiply
        KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> Keys.NumpadSubtract
        KeyEvent.KEYCODE_NUMPAD_ADD -> Keys.NumpadAdd
        KeyEvent.KEYCODE_NUMPAD_DOT -> Keys.NumpadDecimal
        KeyEvent.KEYCODE_NUMPAD_EQUALS -> Keys.NumpadEquals
        in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 -> Keys.F1 + code - KeyEvent.KEYCODE_F1
        else -> {
            val char = event.getUnicodeChar(event.metaState and (KeyEvent.META_SHIFT_MASK or KeyEvent.META_CAPS_LOCK_ON))
            when (char) {
                in 32..126, in 160..255 -> char
                in 256..65535 -> 0x01000000 or char
                else -> return false
            }
        }
    }
    down(code, symbol)
    return true
}
