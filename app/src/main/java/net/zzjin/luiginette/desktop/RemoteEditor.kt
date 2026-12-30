// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.desktop

import android.text.InputType
import android.text.Selection
import android.view.KeyEvent
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import net.zzjin.luiginette.interaction.HidKeyCodes
import net.zzjin.luiginette.interaction.Keyboard
import net.zzjin.luiginette.interaction.KeyModifiers
import net.zzjin.luiginette.interaction.KeyEvent as RemoteKeyEvent
import net.zzjin.luiginette.interaction.Keys
import java.text.BreakIterator
import java.util.Locale

/** Number of extended grapheme clusters in [text], matching one Mac Backspace per cluster. */
internal fun countGraphemes(text: String): Int {
    if (text.isEmpty()) return 0
    val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
    iterator.setText(text)
    var count = 0
    iterator.first()
    while (iterator.next() != BreakIterator.DONE) count++
    return count
}

/** Length in UTF-16 code units of the common extended-grapheme-cluster prefix of both strings. */
internal fun commonGraphemePrefixLength(first: String, second: String): Int {
    val a = BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(first) }
    val b = BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(second) }
    var posA = a.first()
    var posB = b.first()
    var matched = 0
    while (true) {
        val nextA = a.next()
        val nextB = b.next()
        if (nextA == BreakIterator.DONE || nextB == BreakIterator.DONE) break
        if (first.substring(posA, nextA) != second.substring(posB, nextB)) break
        matched = nextA
        posA = nextA
        posB = nextB
    }
    return matched
}

/** Keep only the last [maxCount] extended grapheme clusters of [text]. */
private fun keepLastGraphemes(text: String, maxCount: Int): String {
    if (maxCount <= 0) return ""
    if (text.isEmpty()) return text
    val iterator = BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(text) }
    var boundary = iterator.last()
    repeat(maxCount) {
        val previous = iterator.previous()
        if (previous == BreakIterator.DONE) return text
        boundary = previous
    }
    return text.substring(boundary)
}

/** Remove the last [count] extended grapheme clusters of [text]. */
private fun dropLastGraphemes(text: String, count: Int): String {
    if (count <= 0 || text.isEmpty()) return text
    val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
    iterator.setText(text)
    var boundary = iterator.last()
    var remaining = count
    while (remaining > 0 && boundary > 0) {
        val previous = iterator.previous()
        if (previous == BreakIterator.DONE) break
        boundary = previous
        remaining--
    }
    return text.substring(0, boundary.coerceIn(0, text.length))
}

/** Tail of [text] made of at most [count] UTF-16 code units, never splitting a surrogate pair. */
private fun tailUtf16(text: String, count: Int): String {
    if (count <= 0 || text.isEmpty()) return ""
    var start = (text.length - count).coerceAtLeast(0)
    if (start > 0 && start < text.length &&
        Character.isLowSurrogate(text[start]) && Character.isHighSurrogate(text[start - 1])
    ) {
        start -= 1
    }
    return text.substring(start)
}

/** Tail of [text] made of at most [count] Unicode code points. */
private fun tailCodePoints(text: String, count: Int): String {
    if (count <= 0 || text.isEmpty()) return ""
    val total = text.codePointCount(0, text.length)
    val take = count.coerceAtMost(total)
    val start = text.offsetByCodePoints(text.length, -take)
    return text.substring(start)
}

/**
 * Stand-in editor for the system IME. It keeps a sliding window of what was already sent to the
 * Mac (last 64 grapheme clusters) so correction, swipe typing and Backspace see real context,
 * while turning every Android edit into the exact Mac key operations.
 */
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
    private var committedContext = ""

    init {
        attributes.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        attributes.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN or
            EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_ACTION_NONE
        attributes.initialSelStart = committedContext.length
        attributes.initialSelEnd = committedContext.length
    }

    fun invalidate() {
        isValid = false
        batchDepth = 0
        dirtyInBatch = false
        committedContext = ""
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
        val committedLength = committedContext.length.coerceIn(0, current.length)
        input.composingText = if (candStart >= 0 && candEnd > candStart && candEnd <= current.length) {
            val start = maxOf(candStart, committedLength)
            if (candEnd > start) current.subSequence(start, candEnd).toString() else ""
        } else if (current.length > committedLength) {
            current.subSequence(committedLength, current.length).toString()
        } else {
            ""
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

    private fun syncEditableToCommitted() {
        val current = editable ?: return
        removeComposingSpans(current)
        if (current.toString() != committedContext) {
            current.replace(0, current.length, committedContext)
        }
        Selection.setSelection(current, committedContext.length)
    }

    private fun trimCommittedContext() {
        committedContext = keepLastGraphemes(committedContext, MAX_COMMITTED_GRAPHEMES)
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
        val current = editable
        if (current == null) {
            input.keyboard.commit(value)
            committedContext = keepLastGraphemes(committedContext + value, MAX_COMMITTED_GRAPHEMES)
            input.composingText = ""
            notifyStateChanged()
            return true
        }
        val before = current.toString()
        val compA = getComposingSpanStart(current)
        val compB = getComposingSpanEnd(current)
        val hasComposing = compA >= 0 && compB >= 0
        val composingStart = if (hasComposing) minOf(compA, compB).coerceIn(0, before.length) else -1
        val composingEnd = if (hasComposing) maxOf(compA, compB).coerceIn(0, before.length) else -1
        val selA = Selection.getSelectionStart(current)
        val selB = Selection.getSelectionEnd(current)
        val replaceStart: Int
        val replaceEnd: Int
        if (hasComposing) {
            replaceStart = composingStart
            replaceEnd = composingEnd
        } else if (selA >= 0 && selB >= 0 && selA != selB) {
            replaceStart = minOf(selA, selB).coerceIn(0, before.length)
            replaceEnd = maxOf(selA, selB).coerceIn(0, before.length)
        } else {
            replaceStart = selA.coerceIn(0, before.length)
            replaceEnd = replaceStart
        }
        val committedLength = committedContext.length
        val coversCommitted = replaceStart < committedLength && replaceEnd > replaceStart
        if (!coversCommitted) {
            input.keyboard.commit(value)
            committedContext += value
            trimCommittedContext()
        } else {
            val tailStart = replaceStart.coerceIn(0, committedLength)
            val tailEnd = replaceEnd.coerceIn(tailStart, committedLength)
            val keptPrefix = committedContext.substring(0, tailStart)
            val keptSuffix = committedContext.substring(tailEnd)
            val oldCommitted = committedContext
            val nextCommitted = keptPrefix + value + keptSuffix
            val common = commonGraphemePrefixLength(oldCommitted, nextCommitted)
            val removedSuffix = oldCommitted.substring(common)
            val addedSuffix = nextCommitted.substring(common)
            val backspaces = countGraphemes(removedSuffix)
            repeat(backspaces) { input.keyboard.stroke(Keys.Backspace) }
            if (addedSuffix.isNotEmpty()) input.keyboard.commit(addedSuffix)
            committedContext = nextCommitted
            trimCommittedContext()
        }
        syncEditableToCommitted()
        input.composingText = ""
        notifyStateChanged()
        return true
    }

    override fun finishComposingText(): Boolean {
        if (!active) return false
        val current = editable
        if (current == null) {
            notifyStateChanged()
            return true
        }
        val content = current.toString()
        if (content.startsWith(committedContext) && content.length > committedContext.length) {
            return commitText(content.substring(committedContext.length), 1)
        }
        removeComposingSpans(current)
        if (current.length == committedContext.length) {
            Selection.setSelection(current, committedContext.length)
        }
        notifyStateChanged()
        return true
    }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) =
        delete(beforeLength, afterLength, byCodePoints = false)

    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int) =
        delete(beforeLength, afterLength, byCodePoints = true)

    private fun delete(beforeLength: Int, afterLength: Int, byCodePoints: Boolean): Boolean {
        if (!active) return false
        val before = beforeLength.coerceIn(0, 256)
        val after = afterLength.coerceIn(0, 256)
        val current = editable
        if (current == null) {
            repeat(before) { input.keyboard.stroke(Keys.Backspace) }
            repeat(after) { input.keyboard.stroke(Keys.Delete) }
            notifyStateChanged()
            return true
        }
        val content = current.toString()
        val committedLength = committedContext.length
        if (content.length > committedLength && content.startsWith(committedContext)) {
            if (before == 0) {
                repeat(after) { input.keyboard.stroke(Keys.Delete) }
                notifyStateChanged()
                return true
            }
            val preEdit = content.substring(committedLength)
            val removed = if (byCodePoints) tailCodePoints(preEdit, before) else tailUtf16(preEdit, before)
            val remainingPreEdit = preEdit.substring(0, preEdit.length - removed.length)
            current.replace(committedLength, content.length, remainingPreEdit)
            if (remainingPreEdit.isEmpty()) {
                removeComposingSpans(current)
            } else {
                super.setComposingRegion(committedLength, committedLength + remainingPreEdit.length)
            }
            Selection.setSelection(current, committedLength + remainingPreEdit.length)
            repeat(after) { input.keyboard.stroke(Keys.Delete) }
            notifyStateChanged()
            return true
        }
        deleteCommitted(before, after, byCodePoints)
        notifyStateChanged()
        return true
    }

    private fun deleteCommitted(before: Int, after: Int, byCodePoints: Boolean) {
        val deletedText = if (byCodePoints) {
            tailCodePoints(committedContext, before)
        } else {
            tailUtf16(committedContext, before)
        }
        val consumed = if (byCodePoints) {
            deletedText.codePointCount(0, deletedText.length)
        } else {
            deletedText.length
        }
        val clusters = countGraphemes(deletedText)
        val excess = (before - consumed).coerceAtLeast(0)
        val backspaces = (clusters + excess).coerceIn(0, 256)
        repeat(backspaces) { input.keyboard.stroke(Keys.Backspace) }
        if (clusters > 0) {
            committedContext = dropLastGraphemes(committedContext, clusters)
        }
        syncEditableToCommitted()
        repeat(after.coerceIn(0, 256)) { input.keyboard.stroke(Keys.Delete) }
    }

    override fun performEditorAction(actionCode: Int) = commitText("\n", 1)

    override fun sendKeyEvent(event: KeyEvent): Boolean {
        if (!active) return false
        if (event.keyCode == KeyEvent.KEYCODE_DEL) {
            return event.action != KeyEvent.ACTION_DOWN || delete(1, 0, byCodePoints = false)
        }
        return view.dispatchKeyEvent(event)
    }

    private companion object {
        const val MAX_COMMITTED_GRAPHEMES = 64
    }
}

/** Hardware events still arrive with the soft keyboard hidden. Leave Android navigation to the OS. */
internal fun Keyboard.handle(event: KeyEvent): Boolean {
    val code = event.keyCode
    if (event.action == KeyEvent.ACTION_UP) return up(code)
    if (event.action != KeyEvent.ACTION_DOWN) return false
    val activeMods = activeHardwareModifiers(event.metaState, code)
    synchronizeHardwareModifiers(activeMods)
    val modifiers = keyModifiers(event.metaState, code)
    val shortcut = KeyModifiers.hasCommand(modifiers) || KeyModifiers.hasControl(modifiers)
    val shiftMeta = event.metaState and (
        KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON or KeyEvent.META_SHIFT_RIGHT_ON
        )
    val layoutMeta = if (shortcut) {
        shiftMeta
    } else {
        shiftMeta or (event.metaState and (
            KeyEvent.META_CAPS_LOCK_ON or KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON or
                KeyEvent.META_ALT_RIGHT_ON
            ))
    }
    val ignoreMeta = if (shortcut) {
        shiftMeta
    } else {
        shiftMeta or (event.metaState and KeyEvent.META_CAPS_LOCK_ON)
    }
    val full = unicode(event.getUnicodeChar(layoutMeta))
    val ignoring = unicode(event.getUnicodeChar(ignoreMeta))
    var characters = full?.takeUnless(::isCombining)
    var charactersIgnoring = ignoring
    val named = namedSymbol(code)
    val hid = androidKeyToHid(code)
    var symbol = named ?: characters?.let(::keysymForCharacter)
        ?: charactersIgnoring?.let(::keysymForCharacter)
    if (shortcut && hid != null) {
        val pair = HidKeyCodes.usCharacters(hid)
        if (pair != null) {
            val hasShift = KeyModifiers.hasShift(modifiers)
            val usChar = (if (hasShift) pair.second else pair.first).toString()
            if (charactersIgnoring == null) charactersIgnoring = usChar
            if (characters == null) characters = usChar
            if (symbol == null) symbol = keysymForCharacter(usChar)
        }
    }
    if (symbol == null) {
        symbol = if (hid != null) Keys.Void else return false
    }
    val input = RemoteKeyEvent(
        symbol = symbol,
        down = true,
        key = hid,
        characters = characters,
        charactersIgnoringModifiers = charactersIgnoring,
        modifiers = modifiers,
        repeat = event.repeatCount > 0,
    )
    hardware(code, input)
    return true
}

/** Modifiers the platform says are actually held, excluding the key currently being pressed. */
private fun activeHardwareModifiers(metaState: Int, code: Int = -1): Int = keyModifiers(metaState, code)

private fun unicode(code: Int): String? {
    if (code <= 0 || Character.isISOControl(code)) return null
    if (!Character.isValidCodePoint(code)) return null
    return String(Character.toChars(code))
}

private fun isCombining(value: String): Boolean {
    val type = Character.getType(value.codePointAt(0))
    return type == Character.NON_SPACING_MARK.toInt() ||
        type == Character.COMBINING_SPACING_MARK.toInt() ||
        type == Character.ENCLOSING_MARK.toInt()
}

private fun keysymForCharacter(value: String): Int? {
    val codePoint = value.codePointAt(0)
    return when (codePoint) {
        in 32..126, in 160..255 -> codePoint
        in 256..0x10ffff -> 0x01000000 or codePoint
        else -> null
    }
}

private fun namedSymbol(code: Int): Int? = when (code) {
    KeyEvent.KEYCODE_SHIFT_LEFT -> Keys.Shift
    KeyEvent.KEYCODE_SHIFT_RIGHT -> Keys.ShiftRight
    KeyEvent.KEYCODE_CTRL_LEFT -> Keys.Control
    KeyEvent.KEYCODE_CTRL_RIGHT -> Keys.ControlRight
    KeyEvent.KEYCODE_ALT_LEFT -> Keys.Option
    KeyEvent.KEYCODE_ALT_RIGHT -> Keys.OptionRight
    KeyEvent.KEYCODE_META_LEFT -> Keys.Command
    KeyEvent.KEYCODE_META_RIGHT -> Keys.CommandRight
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
    KeyEvent.KEYCODE_MENU -> 0xff67
    KeyEvent.KEYCODE_MOVE_HOME -> Keys.Home
    KeyEvent.KEYCODE_MOVE_END -> Keys.End
    KeyEvent.KEYCODE_PAGE_UP -> Keys.PageUp
    KeyEvent.KEYCODE_PAGE_DOWN -> Keys.PageDown
    KeyEvent.KEYCODE_DPAD_LEFT -> Keys.Left
    KeyEvent.KEYCODE_DPAD_UP -> Keys.Up
    KeyEvent.KEYCODE_DPAD_RIGHT -> Keys.Right
    KeyEvent.KEYCODE_DPAD_DOWN -> Keys.Down
    in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 ->
        Keys.Numpad0 + code - KeyEvent.KEYCODE_NUMPAD_0
    KeyEvent.KEYCODE_NUMPAD_DIVIDE -> Keys.NumpadDivide
    KeyEvent.KEYCODE_NUMPAD_MULTIPLY -> Keys.NumpadMultiply
    KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> Keys.NumpadSubtract
    KeyEvent.KEYCODE_NUMPAD_ADD -> Keys.NumpadAdd
    KeyEvent.KEYCODE_NUMPAD_DOT -> Keys.NumpadDecimal
    KeyEvent.KEYCODE_NUMPAD_EQUALS -> Keys.NumpadEquals
    in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 -> Keys.F1 + code - KeyEvent.KEYCODE_F1
    in KeyEvent.KEYCODE_F13..KeyEvent.KEYCODE_F20 -> Keys.F13 + code - KeyEvent.KEYCODE_F13
    else -> null
}

private fun keyModifiers(meta: Int, code: Int): Int {
    var modifiers = KeyModifiers.NONE
    if (meta and KeyEvent.META_SHIFT_ON != 0) {
        modifiers = modifiers or if (meta and KeyEvent.META_SHIFT_RIGHT_ON != 0 ||
            code == KeyEvent.KEYCODE_SHIFT_RIGHT
        ) KeyModifiers.RightShift else KeyModifiers.LeftShift
    }
    if (meta and KeyEvent.META_CTRL_ON != 0) {
        modifiers = modifiers or if (meta and KeyEvent.META_CTRL_RIGHT_ON != 0 ||
            code == KeyEvent.KEYCODE_CTRL_RIGHT
        ) KeyModifiers.RightControl else KeyModifiers.LeftControl
    }
    if (meta and KeyEvent.META_ALT_ON != 0) {
        modifiers = modifiers or if (meta and KeyEvent.META_ALT_RIGHT_ON != 0 ||
            code == KeyEvent.KEYCODE_ALT_RIGHT
        ) KeyModifiers.RightOption else KeyModifiers.LeftOption
    }
    if (meta and KeyEvent.META_META_ON != 0) {
        modifiers = modifiers or if (meta and KeyEvent.META_META_RIGHT_ON != 0 ||
            code == KeyEvent.KEYCODE_META_RIGHT
        ) KeyModifiers.RightCommand else KeyModifiers.LeftCommand
    }
    if (meta and KeyEvent.META_CAPS_LOCK_ON != 0) modifiers = modifiers or KeyModifiers.CapsLock
    return when (code) {
        KeyEvent.KEYCODE_SHIFT_LEFT -> modifiers and KeyModifiers.LeftShift.inv()
        KeyEvent.KEYCODE_SHIFT_RIGHT -> modifiers and KeyModifiers.RightShift.inv()
        KeyEvent.KEYCODE_CTRL_LEFT -> modifiers and KeyModifiers.LeftControl.inv()
        KeyEvent.KEYCODE_CTRL_RIGHT -> modifiers and KeyModifiers.RightControl.inv()
        KeyEvent.KEYCODE_ALT_LEFT -> modifiers and KeyModifiers.LeftOption.inv()
        KeyEvent.KEYCODE_ALT_RIGHT -> modifiers and KeyModifiers.RightOption.inv()
        KeyEvent.KEYCODE_META_LEFT -> modifiers and KeyModifiers.LeftCommand.inv()
        KeyEvent.KEYCODE_META_RIGHT -> modifiers and KeyModifiers.RightCommand.inv()
        else -> modifiers
    }
}

private fun androidKeyToHid(code: Int): Int? = when (code) {
    in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z -> 0x04 + code - KeyEvent.KEYCODE_A
    KeyEvent.KEYCODE_1 -> 0x1E
    KeyEvent.KEYCODE_2 -> 0x1F
    KeyEvent.KEYCODE_3 -> 0x20
    KeyEvent.KEYCODE_4 -> 0x21
    KeyEvent.KEYCODE_5 -> 0x22
    KeyEvent.KEYCODE_6 -> 0x23
    KeyEvent.KEYCODE_7 -> 0x24
    KeyEvent.KEYCODE_8 -> 0x25
    KeyEvent.KEYCODE_9 -> 0x26
    KeyEvent.KEYCODE_0 -> 0x27
    KeyEvent.KEYCODE_ENTER -> 0x28
    KeyEvent.KEYCODE_ESCAPE -> 0x29
    KeyEvent.KEYCODE_DEL -> 0x2A
    KeyEvent.KEYCODE_TAB -> 0x2B
    KeyEvent.KEYCODE_SPACE -> 0x2C
    KeyEvent.KEYCODE_MINUS -> 0x2D
    KeyEvent.KEYCODE_EQUALS -> 0x2E
    KeyEvent.KEYCODE_LEFT_BRACKET -> 0x2F
    KeyEvent.KEYCODE_RIGHT_BRACKET -> 0x30
    KeyEvent.KEYCODE_BACKSLASH -> 0x31
    KeyEvent.KEYCODE_SEMICOLON -> 0x33
    KeyEvent.KEYCODE_APOSTROPHE -> 0x34
    KeyEvent.KEYCODE_GRAVE -> 0x35
    KeyEvent.KEYCODE_COMMA -> 0x36
    KeyEvent.KEYCODE_PERIOD -> 0x37
    KeyEvent.KEYCODE_SLASH -> 0x38
    KeyEvent.KEYCODE_CAPS_LOCK -> 0x39
    in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 -> 0x3A + code - KeyEvent.KEYCODE_F1
    KeyEvent.KEYCODE_SYSRQ -> 0x46
    KeyEvent.KEYCODE_SCROLL_LOCK -> 0x47
    KeyEvent.KEYCODE_BREAK -> 0x48
    KeyEvent.KEYCODE_INSERT -> 0x49
    KeyEvent.KEYCODE_MOVE_HOME -> 0x4A
    KeyEvent.KEYCODE_PAGE_UP -> 0x4B
    KeyEvent.KEYCODE_FORWARD_DEL -> 0x4C
    KeyEvent.KEYCODE_MOVE_END -> 0x4D
    KeyEvent.KEYCODE_PAGE_DOWN -> 0x4E
    KeyEvent.KEYCODE_DPAD_RIGHT -> 0x4F
    KeyEvent.KEYCODE_DPAD_LEFT -> 0x50
    KeyEvent.KEYCODE_DPAD_DOWN -> 0x51
    KeyEvent.KEYCODE_DPAD_UP -> 0x52
    KeyEvent.KEYCODE_NUM_LOCK -> 0x53
    KeyEvent.KEYCODE_NUMPAD_DIVIDE -> 0x54
    KeyEvent.KEYCODE_NUMPAD_MULTIPLY -> 0x55
    KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> 0x56
    KeyEvent.KEYCODE_NUMPAD_ADD -> 0x57
    KeyEvent.KEYCODE_NUMPAD_ENTER -> 0x58
    KeyEvent.KEYCODE_NUMPAD_1 -> 0x59
    KeyEvent.KEYCODE_NUMPAD_2 -> 0x5A
    KeyEvent.KEYCODE_NUMPAD_3 -> 0x5B
    KeyEvent.KEYCODE_NUMPAD_4 -> 0x5C
    KeyEvent.KEYCODE_NUMPAD_5 -> 0x5D
    KeyEvent.KEYCODE_NUMPAD_6 -> 0x5E
    KeyEvent.KEYCODE_NUMPAD_7 -> 0x5F
    KeyEvent.KEYCODE_NUMPAD_8 -> 0x60
    KeyEvent.KEYCODE_NUMPAD_9 -> 0x61
    KeyEvent.KEYCODE_NUMPAD_0 -> 0x62
    KeyEvent.KEYCODE_NUMPAD_DOT -> 0x63
    KeyEvent.KEYCODE_MENU -> HidKeyCodes.APPLICATION
    KeyEvent.KEYCODE_NUMPAD_EQUALS -> 0x67
    in KeyEvent.KEYCODE_F13..KeyEvent.KEYCODE_F20 -> HidKeyCodes.F13 + code - KeyEvent.KEYCODE_F13
    KeyEvent.KEYCODE_RO -> HidKeyCodes.INTERNATIONAL1
    KeyEvent.KEYCODE_YEN -> HidKeyCodes.INTERNATIONAL3
    KeyEvent.KEYCODE_KANA, KeyEvent.KEYCODE_HENKAN -> HidKeyCodes.LANG1
    KeyEvent.KEYCODE_MUHENKAN, KeyEvent.KEYCODE_ZENKAKU_HANKAKU -> HidKeyCodes.LANG2
    KeyEvent.KEYCODE_CTRL_LEFT -> 0xE0
    KeyEvent.KEYCODE_SHIFT_LEFT -> 0xE1
    KeyEvent.KEYCODE_ALT_LEFT -> 0xE2
    KeyEvent.KEYCODE_META_LEFT -> 0xE3
    KeyEvent.KEYCODE_CTRL_RIGHT -> 0xE4
    KeyEvent.KEYCODE_SHIFT_RIGHT -> 0xE5
    KeyEvent.KEYCODE_ALT_RIGHT -> 0xE6
    KeyEvent.KEYCODE_META_RIGHT -> 0xE7
    else -> null
}
