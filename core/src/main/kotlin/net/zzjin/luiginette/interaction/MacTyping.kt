// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's RemoteDesktopCore MacTyping and X11Keysym character mapping.

package net.zzjin.luiginette.interaction

import java.util.Locale

/**
 * Types text at a Mac as the keyboard in front of it would, modifier keys included. A Mac maps a
 * keysym itself and marks the key with the modifiers it takes, but posts no modifier-key events;
 * an app that passes key codes on needs Shift and Option pressed around the run of characters.
 */
object MacTyping {
    data class Stroke(val keysym: Int, val keyCode: Int? = null, val isDown: Boolean)

    enum class Style { STANDARD, MAC }

    fun strokes(
        forText: String,
        layout: MacKeyMap?,
        style: Style = Style.MAC,
        held: Collection<Int> = emptyList(),
    ): List<Stroke> {
        val isShiftHeld = Keys.ShiftLeftOrRight.any { it in held }
        val isOptionHeld = Keys.OptionLeftOrRight.any { it in held }
        val strokes = ArrayList<Stroke>()
        var pressed = emptyList<Int>()
        val normalized = normalizeNfc(forText.replace("\r\n", "\n"))
        for (cluster in graphemes(normalized)) {
            val key = layout?.stroke(cluster)
            val needed = key?.modifiers ?: if (layout == null && isCapital(cluster)) {
                KeyModifiers.LeftShift
            } else KeyModifiers.NONE
            val wanted = buildList {
                if (KeyModifiers.hasOption(needed) && !isOptionHeld) add(Keys.Option)
                if (KeyModifiers.hasShift(needed) && !isShiftHeld) add(Keys.Shift)
            }
            // A run of characters that need the same modifiers is typed with them held throughout.
            for (keysym in pressed.reversed()) if (keysym !in wanted) strokes += Stroke(keysym, isDown = false)
            for (keysym in wanted) if (keysym !in pressed) strokes += Stroke(keysym, isDown = true)
            pressed = wanted
            var index = 0
            while (index < cluster.length) {
                val codePoint = cluster.codePointAt(index)
                index += Character.charCount(codePoint)
                for (keysym in keysyms(codePoint, style)) {
                    strokes += Stroke(keysym, keyCode = key?.keyCode, isDown = true)
                    strokes += Stroke(keysym, keyCode = key?.keyCode, isDown = false)
                }
            }
        }
        for (keysym in pressed.reversed()) strokes += Stroke(keysym, isDown = false)
        return strokes
    }

    private fun isCapital(character: String): Boolean {
        if (character.codePointCount(0, character.length) != 1) return false
        val codePoint = character.codePointAt(0)
        return Character.isUpperCase(codePoint) && character.lowercase(Locale.ROOT) != character
    }

    /** The keysyms that type one Unicode scalar. */
    fun keysyms(codePoint: Int, style: Style = Style.MAC): List<Int> = when (codePoint) {
        0x08 -> listOf(Keys.Backspace)
        0x09 -> listOf(Keys.Tab)
        0x0a, 0x0d -> listOf(Keys.Return)
        0x1b -> listOf(Keys.Escape)
        0x7f -> listOf(Keys.Delete)
        in 0x20..0x7e, in 0xa0..0xff -> listOf(codePoint)
        in 0x100..0x10ffff -> {
            if (style == Style.MAC && codePoint > 0xffff) {
                val chars = Character.toChars(codePoint)
                chars.map { 0x0100_0000 or (it.code and 0xffff) }
            } else listOf(0x0100_0000 or codePoint)
        }
        else -> emptyList()
    }
}
