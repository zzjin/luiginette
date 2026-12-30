// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's RemoteDesktopCore Input types (KeyCode, KeyModifiers, KeyEvent).

package net.zzjin.luiginette.interaction

/** Modifier flags carried with a key event, with left and right distinguished. */
object KeyModifiers {
    const val NONE = 0
    const val LeftShift = 1 shl 0
    const val RightShift = 1 shl 1
    const val LeftControl = 1 shl 2
    const val RightControl = 1 shl 3
    const val LeftOption = 1 shl 4
    const val RightOption = 1 shl 5
    const val LeftCommand = 1 shl 6
    const val RightCommand = 1 shl 7
    const val CapsLock = 1 shl 8
    const val Function = 1 shl 9

    const val Shift = LeftShift or RightShift
    const val Control = LeftControl or RightControl
    const val Option = LeftOption or RightOption
    const val Command = LeftCommand or RightCommand

    fun hasShift(mask: Int) = mask and Shift != 0
    fun hasControl(mask: Int) = mask and Control != 0
    fun hasOption(mask: Int) = mask and Option != 0
    fun hasCommand(mask: Int) = mask and Command != 0
    fun hasCapsLock(mask: Int) = mask and CapsLock != 0
    fun without(mask: Int, other: Int) = mask and other.inv()
}

/**
 * USB HID Keyboard/Keypad Page (0x07) usage codes and the US ANSI character layout, mirroring the
 * physical key identifiers used by the reference implementation.
 */
object HidKeyCodes {
    // Letters
    const val A = 0x04
    const val B = 0x05
    const val C = 0x06
    const val D = 0x07
    const val E = 0x08
    const val F = 0x09
    const val G = 0x0A
    const val H = 0x0B
    const val I = 0x0C
    const val J = 0x0D
    const val K = 0x0E
    const val L = 0x0F
    const val M = 0x10
    const val N = 0x11
    const val O = 0x12
    const val P = 0x13
    const val Q = 0x14
    const val R = 0x15
    const val S = 0x16
    const val T = 0x17
    const val U = 0x18
    const val V = 0x19
    const val W = 0x1A
    const val X = 0x1B
    const val Y = 0x1C
    const val Z = 0x1D

    // Number row
    const val DIGIT_1 = 0x1E
    const val DIGIT_2 = 0x1F
    const val DIGIT_3 = 0x20
    const val DIGIT_4 = 0x21
    const val DIGIT_5 = 0x22
    const val DIGIT_6 = 0x23
    const val DIGIT_7 = 0x24
    const val DIGIT_8 = 0x25
    const val DIGIT_9 = 0x26
    const val DIGIT_0 = 0x27

    // Editing, punctuation and whitespace
    const val RETURN = 0x28
    const val ESCAPE = 0x29
    const val BACKSPACE = 0x2A
    const val TAB = 0x2B
    const val SPACE = 0x2C
    const val MINUS = 0x2D
    const val EQUAL = 0x2E
    const val LEFT_BRACKET = 0x2F
    const val RIGHT_BRACKET = 0x30
    const val BACKSLASH = 0x31
    const val NON_US_HASH = 0x32
    const val SEMICOLON = 0x33
    const val APOSTROPHE = 0x34
    const val GRAVE = 0x35
    const val COMMA = 0x36
    const val PERIOD = 0x37
    const val SLASH = 0x38
    const val CAPS_LOCK = 0x39

    // Function keys F1..F12
    const val F1 = 0x3A
    const val F2 = 0x3B
    const val F3 = 0x3C
    const val F4 = 0x3D
    const val F5 = 0x3E
    const val F6 = 0x3F
    const val F7 = 0x40
    const val F8 = 0x41
    const val F9 = 0x42
    const val F10 = 0x43
    const val F11 = 0x44
    const val F12 = 0x45

    // Navigation
    const val PRINT_SCREEN = 0x46
    const val SCROLL_LOCK = 0x47
    const val PAUSE = 0x48
    const val INSERT = 0x49
    const val HOME = 0x4A
    const val PAGE_UP = 0x4B
    const val DELETE = 0x4C
    const val END = 0x4D
    const val PAGE_DOWN = 0x4E
    const val RIGHT = 0x4F
    const val LEFT = 0x50
    const val DOWN = 0x51
    const val UP = 0x52

    // Keypad
    const val NUM_LOCK = 0x53
    const val KEYPAD_DIVIDE = 0x54
    const val KEYPAD_MULTIPLY = 0x55
    const val KEYPAD_SUBTRACT = 0x56
    const val KEYPAD_ADD = 0x57
    const val KEYPAD_ENTER = 0x58
    const val KEYPAD_1 = 0x59
    const val KEYPAD_2 = 0x5A
    const val KEYPAD_3 = 0x5B
    const val KEYPAD_4 = 0x5C
    const val KEYPAD_5 = 0x5D
    const val KEYPAD_6 = 0x5E
    const val KEYPAD_7 = 0x5F
    const val KEYPAD_8 = 0x60
    const val KEYPAD_9 = 0x61
    const val KEYPAD_0 = 0x62
    const val KEYPAD_DECIMAL = 0x63
    const val NON_US_BACKSLASH = 0x64
    const val APPLICATION = 0x65
    const val KEYPAD_EQUAL = 0x67

    // Function keys F13..F20
    const val F13 = 0x68
    const val F14 = 0x69
    const val F15 = 0x6A
    const val F16 = 0x6B
    const val F17 = 0x6C
    const val F18 = 0x6D
    const val F19 = 0x6E
    const val F20 = 0x6F

    // Japanese keys: _, ¥, かな and 英数
    const val INTERNATIONAL1 = 0x87
    const val INTERNATIONAL3 = 0x89
    const val LANG1 = 0x90
    const val LANG2 = 0x91

    // Modifiers
    const val LEFT_CONTROL = 0xE0
    const val LEFT_SHIFT = 0xE1
    const val LEFT_OPTION = 0xE2
    const val LEFT_COMMAND = 0xE3
    const val RIGHT_CONTROL = 0xE4
    const val RIGHT_SHIFT = 0xE5
    const val RIGHT_OPTION = 0xE6
    const val RIGHT_COMMAND = 0xE7

    const val LEFT_ALT = LEFT_OPTION
    const val RIGHT_ALT = RIGHT_OPTION
    const val LEFT_GUI = LEFT_COMMAND
    const val RIGHT_GUI = RIGHT_COMMAND
    const val KP_0 = KEYPAD_0
    const val KP_1 = KEYPAD_1
    const val KP_2 = KEYPAD_2
    const val KP_3 = KEYPAD_3
    const val KP_4 = KEYPAD_4
    const val KP_5 = KEYPAD_5
    const val KP_6 = KEYPAD_6
    const val KP_7 = KEYPAD_7
    const val KP_8 = KEYPAD_8
    const val KP_9 = KEYPAD_9
    const val KP_DECIMAL = KEYPAD_DECIMAL
    const val KP_ENTER = KEYPAD_ENTER
    const val KP_EQUAL = KEYPAD_EQUAL

    private val usLayoutByHid: Map<Int, Pair<Char, Char>> = buildMap {
        for (i in 0 until 26) {
            val plain = 'a' + i
            put(A + i, plain to plain.uppercaseChar())
        }
        val digits = "1234567890"
        val shiftedDigits = "!@#$%^&*()"
        for (i in digits.indices) put(DIGIT_1 + i, digits[i] to shiftedDigits[i])
        put(MINUS, '-' to '_')
        put(EQUAL, '=' to '+')
        put(LEFT_BRACKET, '[' to '{')
        put(RIGHT_BRACKET, ']' to '}')
        put(BACKSLASH, '\\' to '|')
        put(SEMICOLON, ';' to ':')
        put(APOSTROPHE, '\'' to '"')
        put(GRAVE, '`' to '~')
        put(COMMA, ',' to '<')
        put(PERIOD, '.' to '>')
        put(SLASH, '/' to '?')
        put(SPACE, ' ' to ' ')
    }

    private val usLayoutByChar: Map<Char, Triple<Int, Char, Boolean>> = buildMap {
        for ((hid, pair) in usLayoutByHid) {
            put(pair.first, Triple(hid, pair.first, false))
            if (pair.second != pair.first) put(pair.second, Triple(hid, pair.first, true))
        }
    }

    /** The US ANSI (plain, shifted) pair produced at physical key [hidKey], if it types text. */
    fun usCharacters(hidKey: Int): Pair<Char, Char>? = usLayoutByHid[hidKey]

    /**
     * The physical key that types printable ASCII [ch] on the US ANSI layout, its unshifted
     * character, and whether Shift is required.
     */
    fun usKeyForChar(ch: Char): Triple<Int, Char, Boolean>? = usLayoutByChar[ch]

    /** The USB HID usage code for an X11 keysym or printable ASCII character, if mapped. */
    fun hidForKeysym(keysym: Int): Int? {
        if (keysym in 0x20..0x7e) return usLayoutByChar[keysym.toChar()]?.first
        return when (keysym) {
            Keys.Backspace -> BACKSPACE
            Keys.Tab -> TAB
            Keys.Return -> RETURN
            Keys.Escape -> ESCAPE
            Keys.ScrollLock -> SCROLL_LOCK
            Keys.Pause -> PAUSE
            Keys.Home -> HOME
            Keys.Left -> LEFT
            Keys.Up -> UP
            Keys.Right -> RIGHT
            Keys.Down -> DOWN
            Keys.PageUp -> PAGE_UP
            Keys.PageDown -> PAGE_DOWN
            Keys.End -> END
            Keys.PrintScreen -> PRINT_SCREEN
            Keys.Insert -> INSERT
            Keys.Delete -> DELETE
            Keys.CapsLock -> CAPS_LOCK
            Keys.NumLock -> NUM_LOCK
            Keys.NumpadEnter -> KEYPAD_ENTER
            Keys.NumpadMultiply -> KEYPAD_MULTIPLY
            Keys.NumpadAdd -> KEYPAD_ADD
            Keys.NumpadSubtract -> KEYPAD_SUBTRACT
            Keys.NumpadDecimal -> KEYPAD_DECIMAL
            Keys.NumpadDivide -> KEYPAD_DIVIDE
            Keys.NumpadEquals -> KEYPAD_EQUAL
            Keys.Numpad0 -> KEYPAD_0
            in (Keys.Numpad0 + 1)..(Keys.Numpad0 + 9) -> KEYPAD_1 + (keysym - Keys.Numpad0 - 1)
            Keys.Shift -> LEFT_SHIFT
            Keys.ShiftRight -> RIGHT_SHIFT
            Keys.Control -> LEFT_CONTROL
            Keys.ControlRight -> RIGHT_CONTROL
            Keys.Option -> LEFT_OPTION
            Keys.OptionRight -> RIGHT_OPTION
            Keys.Command -> LEFT_COMMAND
            Keys.CommandRight -> RIGHT_COMMAND
            0xff67 -> APPLICATION
            in Keys.F1..(Keys.F1 + 11) -> F1 + (keysym - Keys.F1)
            in 0xffca..0xffd5 -> F13 + (keysym - 0xffca)
            else -> null
        }
    }
}

/**
 * A key going down or up. [symbol] is the X11 keysym the front end would send for a keysym-only
 * event; [key] is the physical key's USB HID usage (page 0x07), when known, so a Mac can receive
 * its virtual key code.
 */
data class KeyEvent(
    val symbol: Int,
    val down: Boolean,
    val key: Int? = null,
    /** What the key produces with the current modifiers and layout, if anything. */
    val characters: String? = null,
    /** What the key produces without modifiers other than Shift. */
    val charactersIgnoringModifiers: String? = null,
    /** Modifiers held while this event happened, not counting the key itself. */
    val modifiers: Int = KeyModifiers.NONE,
    /** A further down of a key already down, for a held key repeating. */
    val repeat: Boolean = false,
)
