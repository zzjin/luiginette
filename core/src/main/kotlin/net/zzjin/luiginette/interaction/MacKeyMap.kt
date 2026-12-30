// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's RemoteDesktopCore MacKeyMap.

package net.zzjin.luiginette.interaction

import java.text.BreakIterator
import java.text.Normalizer
import java.util.Locale

internal fun normalizeNfc(text: String): String =
    if (Normalizer.isNormalized(text, Normalizer.Form.NFC)) text else Normalizer.normalize(text, Normalizer.Form.NFC)

internal fun graphemes(text: String): List<String> {
    if (text.isEmpty()) return emptyList()
    val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
    iterator.setText(text)
    val result = ArrayList<String>()
    var start = iterator.first()
    var end = iterator.next()
    while (end != BreakIterator.DONE) {
        result += text.substring(start, end)
        start = end
        end = iterator.next()
    }
    return result
}

internal fun isSingleGrapheme(text: String): Boolean {
    if (text.isEmpty()) return false
    if (text.length == 1) return !Character.isSurrogate(text[0])
    if (text.length == 2 && Character.isHighSurrogate(text[0]) && Character.isLowSurrogate(text[1])) return true
    val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
    iterator.setText(text)
    return iterator.next() == text.length
}

/**
 * What each key of a Mac types on one of macOS's keyboard layouts, on an ANSI keyboard.
 * The layout table is generated from macOS 27 by upstream Marionette's make-mac-layouts script.
 */
class MacKeyMap private constructor(private val keys: List<List<Key>>, private val strokes: Map<String, Stroke>) {
    data class Stroke(val keyCode: Int, val modifiers: Int)

    private data class Key(val text: String, val isDead: Boolean)

    /**
     * The key that types a character, with as few modifiers as it can be typed with; null when it
     * takes a dead key or is not on the layout.
     */
    fun stroke(character: String): Stroke? {
        val normalized = normalizeNfc(character)
        if (!isSingleGrapheme(normalized)) return null
        return strokes[normalized]
    }

    /**
     * The key that types [text] with exactly [modifiers] held (Shift, Option, both or none), the
     * one at [position] if it does. [isDead] looks for the dead key that puts [text] on the next
     * letter as an accent.
     */
    fun key(text: String, modifiers: Int, isDead: Boolean = false, position: Int): Int? {
        if (text.isEmpty()) return null
        val normalized = normalizeNfc(text)
        val layer = keys[(if (KeyModifiers.hasShift(modifiers)) 1 else 0) + (if (KeyModifiers.hasOption(modifiers)) 2 else 0)]
        val wanted = Key(normalized, isDead)
        if (position in layer.indices && layer[position] == wanted) return position
        if (normalized == " ") return 49
        val index = layer.indexOf(wanted)
        return if (index >= 0) index else null
    }

    override fun equals(other: Any?): Boolean =
        other is MacKeyMap && keys == other.keys && strokes == other.strokes

    override fun hashCode(): Int = 31 * keys.hashCode() + strokes.hashCode()

    companion object {
        private val layers = listOf(
            KeyModifiers.NONE,
            KeyModifiers.LeftShift,
            KeyModifiers.LeftOption,
            KeyModifiers.LeftShift or KeyModifiers.LeftOption,
        )

        /** The US layout, which most of the others share their ASCII keys with. */
        val us: MacKeyMap by lazy { forInputSource("com.apple.keylayout.US")!! }

        /** Null for any layout that does not come with macOS, and for an input method. */
        fun forInputSource(inputSource: String): MacKeyMap? {
            val prefix = "com.apple.keylayout."
            if (!inputSource.startsWith(prefix)) return null
            val line = lines[inputSource.removePrefix(prefix)] ?: return null
            val parts = line.split('\t')
            if (parts.size < 5) return null
            val keys = parts.drop(1).take(4).map { layer ->
                splitPreservingEmpty(layer, ' ').map { cell ->
                    val isDead = cell.startsWith("◌")
                    val text = if (isDead) cell.substring(1) else cell
                    val nfcText = if (text.isEmpty()) text else normalizeNfc(text)
                    Key(nfcText, isDead)
                }
            }
            if (keys.any { it.isEmpty() }) return null
            val strokes = mutableMapOf<String, Stroke>()
            strokes[" "] = Stroke(49, KeyModifiers.NONE)
            for ((layer, modifiers) in keys.zip(layers)) {
                for ((keyCode, key) in layer.withIndex()) {
                    if (!key.isDead && key.text.isNotEmpty() && isSingleGrapheme(key.text)) {
                        if (key.text !in strokes) strokes[key.text] = Stroke(keyCode, modifiers)
                    }
                }
            }
            return MacKeyMap(keys, strokes)
        }

        /** Whether the input source composes text rather than typing what is on the keys. */
        fun isInputMethod(inputSource: String): Boolean =
            ".inputmethod." in inputSource || inputSource.endsWith("PinyinKeyboard")

        private fun splitPreservingEmpty(value: String, delimiter: Char): List<String> {
            val result = ArrayList<String>()
            var start = 0
            while (true) {
                val index = value.indexOf(delimiter, start)
                if (index < 0) {
                    result += value.substring(start)
                    break
                }
                result += value.substring(start, index)
                start = index + 1
            }
            return result
        }

        private val lines: Map<String, String> by lazy {
            val stream = MacKeyMap::class.java.getResourceAsStream("/net/zzjin/luiginette/interaction/MacKeyboardLayouts.txt")
                ?: return@lazy emptyMap()
            val table = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val map = HashMap<String, String>()
            for (line in table.lineSequence()) {
                if (line.isEmpty()) continue
                val tab = line.indexOf('\t')
                if (tab <= 0) continue
                for (name in line.substring(0, tab).split(',')) map[name] = line
            }
            map
        }
    }
}
