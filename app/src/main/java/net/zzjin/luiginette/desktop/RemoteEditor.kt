// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.desktop

import android.text.InputType
import android.text.Selection
import android.view.KeyEvent
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import net.zzjin.luiginette.interaction.Keyboard
import net.zzjin.luiginette.interaction.Keys

/** Only the unfinished composition lives in the editor. Closing or replacing it discards pre-edit. */
internal class RemoteEditor(
    private val view: InputView,
    attributes: EditorInfo,
    private val input: DesktopInput,
    private val ime: InputMethodManager? = view.context.getSystemService(InputMethodManager::class.java),
) : BaseInputConnection(view, true) {
    internal var isValid = true
        private set
    private val active get() = isValid && view.hasWindowFocus() && input.writable
    private var batchDepth = 0
    private var dirtyInBatch = false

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
        batchDepth = 0
        dirtyInBatch = false
        editable?.clear()
        input.composingText = ""
    }

    override fun closeConnection() {
        invalidate()
        super.closeConnection()
    }

    override fun beginBatchEdit(): Boolean {
        if (!isValid) return false
        batchDepth++
        return true
    }

    override fun endBatchEdit(): Boolean {
        if (batchDepth > 0) batchDepth--
        if (batchDepth == 0 && dirtyInBatch) {
            dirtyInBatch = false
            syncSelectionAndPublish()
        }
        return batchDepth > 0
    }

    private fun updateComposingPreview() {
        val current = editable
        if (current.isNullOrEmpty()) {
            input.composingText = ""
            return
        }
        val candStart = getComposingSpanStart(current)
        val candEnd = getComposingSpanEnd(current)
        input.composingText = if (candStart >= 0 && candEnd > candStart && candEnd <= current.length) {
            current.subSequence(candStart, candEnd).toString()
        } else {
            current.toString()
        }
    }

    private fun notifyStateChanged() {
        updateComposingPreview()
        if (batchDepth > 0) {
            dirtyInBatch = true
        } else {
            syncSelectionAndPublish()
        }
    }

    private fun syncSelectionAndPublish() {
        if (isValid) {
            val current = editable
            val length = current?.length ?: 0
            val selStart = if (current != null) Selection.getSelectionStart(current).coerceIn(0, length) else 0
            val selEnd = if (current != null) Selection.getSelectionEnd(current).coerceIn(0, length) else 0
            val candStart = if (current != null) getComposingSpanStart(current) else -1
            val candEnd = if (current != null) getComposingSpanEnd(current) else -1
            ime?.updateSelection(view, selStart, selEnd, candStart, candEnd)
        }
        input.publish()
    }

    override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
        if (!active) return false
        val applied = super.setComposingText(text ?: "", newCursorPosition)
        if (applied) notifyStateChanged()
        return applied
    }

    override fun setComposingRegion(start: Int, end: Int): Boolean {
        if (!active) return false
        val length = editable?.length ?: 0
        val clampedStart = start.coerceIn(0, length)
        val clampedEnd = end.coerceIn(0, length)
        val applied = super.setComposingRegion(clampedStart, clampedEnd)
        if (applied) notifyStateChanged()
        return applied
    }

    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
        if (!active) return false
        val value = text?.toString().orEmpty()
        editable?.let {
            it.clear()
            removeComposingSpans(it)
            Selection.setSelection(it, 0)
        }
        input.composingText = ""
        input.keyboard.commit(value)
        notifyStateChanged()
        return true
    }

    override fun finishComposingText(): Boolean {
        if (!active) return false
        if (editable.isNullOrEmpty()) {
            editable?.let(::removeComposingSpans)
            notifyStateChanged()
            return true
        }
        return commitText(editable, 1)
    }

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
        notifyStateChanged()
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
