// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package net.zzjin.luiginette.interaction

/** X11 keysyms as interpreted by Screen Sharing. Option is Meta, not Alt, on a Mac. */
object Keys {
    const val Backspace = 0xff08
    const val Tab = 0xff09
    const val Return = 0xff0d
    const val Escape = 0xff1b
    const val ScrollLock = 0xff14
    const val Pause = 0xff13
    const val Home = 0xff50
    const val Left = 0xff51
    const val Up = 0xff52
    const val Right = 0xff53
    const val Down = 0xff54
    const val PageUp = 0xff55
    const val PageDown = 0xff56
    const val End = 0xff57
    const val PrintScreen = 0xff61
    const val Insert = 0xff63
    const val NumLock = 0xff7f
    const val NumpadEnter = 0xff8d
    const val NumpadMultiply = 0xffaa
    const val NumpadAdd = 0xffab
    const val NumpadSubtract = 0xffad
    const val NumpadDecimal = 0xffae
    const val NumpadDivide = 0xffaf
    const val Numpad0 = 0xffb0
    const val NumpadEquals = 0xffbd
    const val F1 = 0xffbe
    const val F13 = 0xffca
    const val Shift = 0xffe1
    const val ShiftRight = 0xffe2
    const val Control = 0xffe3
    const val ControlRight = 0xffe4
    const val CapsLock = 0xffe5
    const val Option = 0xffe7
    const val OptionRight = 0xffe8
    const val Command = 0xffeb
    const val CommandRight = 0xffec
    const val Delete = 0xffff

    /** No character: for a key known only by its virtual key code. */
    const val Void = 0xffffff

    val ShiftLeftOrRight = listOf(Shift, ShiftRight)
    val OptionLeftOrRight = listOf(Option, OptionRight)

    fun functionLayer(key: Int) = when (key) {
        Left -> Home
        Right -> End
        Up -> PageUp
        Down -> PageDown
        Backspace -> Delete
        Return -> NumpadEnter
        in '1'.code..'9'.code -> F1 + (key - '1'.code)
        '0'.code -> F1 + 9
        '-'.code -> F1 + 10
        '='.code -> F1 + 11
        '!'.code -> F1
        '@'.code -> F1 + 1
        '#'.code -> F1 + 2
        '$'.code -> F1 + 3
        '%'.code -> F1 + 4
        '^'.code -> F1 + 5
        '&'.code -> F1 + 6
        '*'.code -> F1 + 7
        '('.code -> F1 + 8
        ')'.code -> F1 + 9
        '_'.code -> F1 + 10
        '+'.code -> F1 + 11
        else -> key
    }
}

enum class Auxiliary(val keysym: Int?) {
    Control(Keys.Control), Option(Keys.Option), Shift(Keys.Shift), Command(Keys.Command), Function(null),
}

enum class Latch { Off, Once, Locked }

/** Multiplexes the auxiliary row, on-screen key caps and a physical keyboard without releasing a still-held modifier. */
class Keyboard(
    private val send: (Int, Boolean) -> Unit,
    private val text: (String) -> Unit,
    private val event: ((KeyEvent) -> Unit)? = null,
) {
    private data class Pressed(val key: Int, val event: KeyEvent? = null)

    private val latches = mutableMapOf<Auxiliary, Latch>()
    private val physical = mutableMapOf<Int, Pressed>()
    private val onScreen = mutableMapOf<Int, Int>()

    fun state(key: Auxiliary) = latches[key] ?: Latch.Off
    private fun latched(keysym: Int) = latches.keys.any { it.keysym == keysym }
    private fun heldElsewhere(keysym: Int) = physical.values.any { it.key == keysym } || keysym in onScreen.values

    private fun latchedModifiers(): Int {
        var modifiers = KeyModifiers.NONE
        if (Auxiliary.Shift in latches) modifiers = modifiers or KeyModifiers.LeftShift
        if (Auxiliary.Control in latches) modifiers = modifiers or KeyModifiers.LeftControl
        if (Auxiliary.Option in latches) modifiers = modifiers or KeyModifiers.LeftOption
        if (Auxiliary.Command in latches) modifiers = modifiers or KeyModifiers.LeftCommand
        if (Auxiliary.Function in latches) modifiers = modifiers or KeyModifiers.Function
        return modifiers
    }

    private fun modifierFlagForSymbol(symbol: Int): Int = when (symbol) {
        Keys.Shift -> KeyModifiers.LeftShift
        Keys.ShiftRight -> KeyModifiers.RightShift
        Keys.Control -> KeyModifiers.LeftControl
        Keys.ControlRight -> KeyModifiers.RightControl
        Keys.Option -> KeyModifiers.LeftOption
        Keys.OptionRight -> KeyModifiers.RightOption
        Keys.Command -> KeyModifiers.LeftCommand
        Keys.CommandRight -> KeyModifiers.RightCommand
        Keys.CapsLock -> KeyModifiers.CapsLock
        else -> KeyModifiers.NONE
    }

    private fun modifierKind(flag: Int): Int = when {
        flag and KeyModifiers.Shift != 0 -> KeyModifiers.Shift
        flag and KeyModifiers.Control != 0 -> KeyModifiers.Control
        flag and KeyModifiers.Option != 0 -> KeyModifiers.Option
        flag and KeyModifiers.Command != 0 -> KeyModifiers.Command
        else -> KeyModifiers.NONE
    }

    private fun physicalModifiers(): Int {
        var modifiers = KeyModifiers.NONE
        for (pressed in physical.values) {
            val flag = modifierFlagForSymbol(pressed.key)
            if (flag and (KeyModifiers.Shift or KeyModifiers.Control or KeyModifiers.Option or KeyModifiers.Command) != 0) {
                modifiers = modifiers or flag
            }
        }
        return modifiers
    }

    private fun dispatch(input: KeyEvent?, symbol: Int, down: Boolean) {
        val callback = event
        if (input != null && callback != null) {
            callback(input.copy(symbol = symbol, down = down, modifiers = input.modifiers or latchedModifiers()))
        } else {
            send(symbol, down)
        }
    }

    /**
     * Dispatches a synthesized keysym (on-screen keys, latched modifiers and strokes). When a
     * [KeyEvent] callback is wired the event carries the USB HID key, US characters and active
     * modifiers; otherwise it falls back to a plain keysym callback for compatibility.
     */
    private fun emitSymbol(
        symbol: Int,
        down: Boolean,
        repeat: Boolean = false,
        extraModifiers: Int = KeyModifiers.NONE,
    ) {
        val callback = event
        if (callback == null) {
            send(symbol, down)
            return
        }
        val hidKey = HidKeyCodes.hidForKeysym(symbol)
        val own = modifierFlagForSymbol(symbol)
        val modifiers = (latchedModifiers() or physicalModifiers() or extraModifiers) and own.inv()
        var characters: String? = null
        var charactersIgnoringModifiers: String? = null
        if (hidKey != null) {
            val pair = HidKeyCodes.usCharacters(hidKey)
            if (pair != null) {
                val shift = KeyModifiers.hasShift(modifiers)
                val caps = KeyModifiers.hasCapsLock(modifiers) && hidKey in HidKeyCodes.A..HidKeyCodes.Z
                val character = if (shift != caps) pair.second else pair.first
                charactersIgnoringModifiers = character.toString()
                if (!KeyModifiers.hasControl(modifiers) && !KeyModifiers.hasOption(modifiers)) {
                    characters = character.toString()
                }
            }
        }
        callback(
            KeyEvent(
                symbol = symbol,
                down = down,
                key = hidKey,
                characters = characters,
                charactersIgnoringModifiers = charactersIgnoringModifiers,
                modifiers = modifiers,
                repeat = repeat,
            ),
        )
    }

    fun tap(key: Auxiliary) {
        when (state(key)) {
            Latch.Off -> {
                latches[key] = Latch.Once
                key.keysym?.let { if (!heldElsewhere(it)) emitSymbol(it, true) }
            }
            Latch.Once -> latches[key] = Latch.Locked
            Latch.Locked -> release(key)
        }
    }

    private fun release(key: Auxiliary) {
        latches.remove(key)
        key.keysym?.let { if (!heldElsewhere(it)) emitSymbol(it, false) }
    }

    fun consumeOnce() {
        for (key in Auxiliary.entries.reversed()) if (state(key) == Latch.Once) release(key)
    }

    private fun shiftedSymbol(symbol: Int): Int? {
        if (symbol !in 0x20..0x7e) return null
        val shifted = when (symbol.toChar()) {
            '`' -> '~'
            '1' -> '!'
            '2' -> '@'
            '3' -> '#'
            '4' -> '$'
            '5' -> '%'
            '6' -> '^'
            '7' -> '&'
            '8' -> '*'
            '9' -> '('
            '0' -> ')'
            '-' -> '_'
            '=' -> '+'
            '[' -> '{'
            ']' -> '}'
            '\\' -> '|'
            ';' -> ':'
            '\'' -> '"'
            ',' -> '<'
            '.' -> '>'
            '/' -> '?'
            else -> null
        }
        return shifted?.code
    }

    private fun translate(symbol: Int): Int {
        if (Auxiliary.Function in latches) return Keys.functionLayer(symbol)
        if (Auxiliary.Shift in latches) {
            if (symbol in 'a'.code..'z'.code) return symbol.toChar().uppercaseChar().code
            shiftedSymbol(symbol)?.let { return it }
        }
        return symbol
    }

    fun stroke(symbol: Int) {
        val key = translate(symbol)
        emitSymbol(key, true)
        emitSymbol(key, false)
        consumeOnce()
    }

    /** Immediate finger-down on an on-screen key cap; remembers the sent symbol until release. */
    fun onScreenDown(id: Int, symbol: Int) {
        if (id in onScreen) return
        val key = translate(symbol)
        val alreadyDown = latched(key) || heldElsewhere(key)
        onScreen[id] = key
        if (!alreadyDown) emitSymbol(key, true)
    }

    /** Client-driven auto-repeat while an on-screen key stays held (Mac servers do not repeat held keys). */
    fun onScreenRepeat(id: Int): Boolean {
        val key = onScreen[id] ?: return false
        if (isModifierKey(key) || key == Keys.CapsLock) return false
        emitSymbol(key, true, repeat = true)
        return true
    }

    /** Matching finger-up or cancellation for [onScreenDown]. */
    fun onScreenUp(id: Int): Boolean {
        val key = onScreen.remove(id) ?: return false
        if (!latched(key) && !heldElsewhere(key)) emitSymbol(key, false)
        if (!isModifierKey(key)) consumeOnce()
        return true
    }

    /** Only explicit commits enter this path, never the pinyin pre-edit. */
    fun commit(value: String) {
        if (value.isEmpty()) return
        when {
            value == "\n" || value == "\r" -> stroke(Keys.Return)
            value == "\t" -> stroke(Keys.Tab)
            value.length == 1 && value[0] in ' '..'~' && latches.isNotEmpty() -> {
                val ch = value[0]
                val needsShift = HidKeyCodes.usKeyForChar(ch)?.third == true
                val shiftHeld = Auxiliary.Shift in latches
                val chord = Auxiliary.Command in latches || Auxiliary.Control in latches ||
                    Auxiliary.Option in latches || Auxiliary.Function in latches
                if (needsShift && !shiftHeld && chord) {
                    val symbol = translate(ch.code)
                    val extra = KeyModifiers.LeftShift
                    emitSymbol(Keys.Shift, true)
                    emitSymbol(symbol, true, extraModifiers = extra)
                    emitSymbol(symbol, false, extraModifiers = extra)
                    emitSymbol(Keys.Shift, false)
                    consumeOnce()
                } else {
                    stroke(ch.code)
                }
            }
            else -> {
                text(value)
                consumeOnce()
            }
        }
    }

    /** Remember the exact down symbol even if Shift or the layout changes before key up. */
    fun down(code: Int, symbol: Int) = hardware(code, null, symbol)

    /** A physical key with its layout metadata, when the platform knows more than a keysym. */
    fun hardware(code: Int, input: KeyEvent) = hardware(code, input, input.symbol)

    private fun hardware(code: Int, input: KeyEvent?, symbol: Int) {
        val existing = physical[code]
        if (existing != null) {
            if (input != null && input.repeat) dispatch(input, existing.key, true)
            else if (input == null) dispatch(null, existing.key, true)
            else dispatch(input.copy(repeat = true), existing.key, true)
            return
        }
        val key = translate(symbol)
        val alreadyDown = latched(key) || heldElsewhere(key)
        val stored = input?.copy(symbol = key)
        physical[code] = Pressed(key, stored)
        if (!latched(key) && !alreadyDown) dispatch(stored, key, true)
    }

    fun up(code: Int): Boolean {
        val pressed = physical.remove(code) ?: return false
        val key = pressed.key
        if (!latched(key) && !heldElsewhere(key)) dispatch(pressed.event, key, false)
        if (!isModifierKey(key)) consumeOnce()
        return true
    }

    private fun isModifierKey(key: Int) = key in Keys.Shift..Keys.Command + 1

    /**
     * Releases every physical modifier key that the platform says is no longer held. A lost key-up
     * (for example while another app had focus) would otherwise leave the Mac seeing it held.
     */
    fun synchronizeHardwareModifiers(activeModifiers: Int) {
        val stale = physical.entries
            .filter { (_, pressed) ->
                val kind = modifierKind(modifierFlagForSymbol(pressed.key))
                kind != KeyModifiers.NONE && activeModifiers and kind == 0
            }
            .map { it.key }
            .asReversed()
        for (code in stale) up(code)
    }

    /** The transport releases its outstanding events atomically at a focus or session boundary. */
    fun reset() {
        latches.clear()
        physical.clear()
        onScreen.clear()
    }

    companion object {
        /** macOS defaults: InitialKeyRepeat = 15 ticks (225 ms), KeyRepeat = 2 ticks (30 ms). */
        const val REPEAT_DELAY_MS = 225L
        const val REPEAT_INTERVAL_MS = 30L
    }
}
