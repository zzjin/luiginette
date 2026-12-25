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
    const val Control = 0xffe3
    const val CapsLock = 0xffe5
    const val Option = 0xffe7
    const val Command = 0xffeb
    const val Delete = 0xffff

    fun functionLayer(key: Int) = when (key) {
        Left -> Home
        Right -> End
        Up -> PageUp
        Down -> PageDown
        Backspace -> Delete
        else -> key
    }
}

enum class Auxiliary(val keysym: Int?) {
    Control(Keys.Control), Option(Keys.Option), Shift(Keys.Shift), Command(Keys.Command), Function(null),
}

enum class Latch { Off, Once, Locked }

/** Multiplexes the auxiliary row, on-screen key caps and a physical keyboard without releasing a still-held modifier. */
class Keyboard(private val send: (Int, Boolean) -> Unit, private val text: (String) -> Unit) {
    private val latches = mutableMapOf<Auxiliary, Latch>()
    private val physical = mutableMapOf<Int, Int>()
    private val onScreen = mutableMapOf<Int, Int>()

    fun state(key: Auxiliary) = latches[key] ?: Latch.Off
    private fun latched(keysym: Int) = latches.keys.any { it.keysym == keysym }
    private fun heldElsewhere(keysym: Int) = keysym in physical.values || keysym in onScreen.values

    fun tap(key: Auxiliary) {
        when (state(key)) {
            Latch.Off -> {
                latches[key] = Latch.Once
                key.keysym?.let { if (!heldElsewhere(it)) send(it, true) }
            }
            Latch.Once -> latches[key] = Latch.Locked
            Latch.Locked -> release(key)
        }
    }

    private fun release(key: Auxiliary) {
        latches.remove(key)
        key.keysym?.let { if (!heldElsewhere(it)) send(it, false) }
    }

    fun consumeOnce() {
        for (key in Auxiliary.entries.reversed()) if (state(key) == Latch.Once) release(key)
    }

    private fun translate(symbol: Int): Int {
        if (Auxiliary.Shift in latches && symbol in 'a'.code..'z'.code) return symbol.toChar().uppercaseChar().code
        return if (Auxiliary.Function in latches) Keys.functionLayer(symbol) else symbol
    }

    fun stroke(symbol: Int) {
        val key = translate(symbol)
        send(key, true)
        send(key, false)
        consumeOnce()
    }

    /** Immediate finger-down on an on-screen key cap; remembers the sent symbol until release. */
    fun onScreenDown(id: Int, symbol: Int) {
        if (id in onScreen) return
        val key = translate(symbol)
        val alreadyDown = latched(key) || heldElsewhere(key)
        onScreen[id] = key
        if (!alreadyDown) send(key, true)
    }

    /** Client-driven auto-repeat while an on-screen key stays held (Mac servers do not repeat held keys). */
    fun onScreenRepeat(id: Int): Boolean {
        val key = onScreen[id] ?: return false
        if (key in Keys.Shift..Keys.Command + 1 || key == Keys.CapsLock) return false
        send(key, true)
        return true
    }

    /** Matching finger-up or cancellation for [onScreenDown]. */
    fun onScreenUp(id: Int): Boolean {
        val key = onScreen.remove(id) ?: return false
        if (!latched(key) && !heldElsewhere(key)) send(key, false)
        if (key !in Keys.Shift..Keys.Command + 1) consumeOnce()
        return true
    }

    /** Only explicit commits enter this path, never the pinyin pre-edit. */
    fun commit(value: String) {
        if (value.isEmpty()) return
        if (value.length == 1 && value[0] in ' '..'~' && latches.isNotEmpty()) {
            stroke(value[0].code)
        } else {
            text(value)
            consumeOnce()
        }
    }

    /** Remember the exact down symbol even if Shift or the layout changes before key up. */
    fun down(code: Int, symbol: Int) {
        val existing = physical[code]
        val key = existing ?: translate(symbol)
        val alreadyDown = existing == null && (latched(key) || heldElsewhere(key))
        physical[code] = key
        if (!latched(key) && !alreadyDown) send(key, true)
    }

    fun up(code: Int): Boolean {
        val key = physical.remove(code) ?: return false
        if (!latched(key) && !heldElsewhere(key)) send(key, false)
        if (key !in Keys.Shift..Keys.Command + 1) consumeOnce()
        return true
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
