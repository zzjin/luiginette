// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's MacKeyMap, MacTyping, MacVirtualKeyCode tests.

package net.zzjin.luiginette.interaction

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MacInputTest {
    private val us = "com.apple.keylayout.US"

    private fun typed(text: String, inputSource: String?, held: Collection<Int> = emptyList()): String {
        val layout = inputSource?.let(MacKeyMap::forInputSource)
        val down = mutableSetOf<Int>()
        val parts = mutableListOf<String>()
        for (stroke in MacTyping.strokes(text, layout, held = held)) {
            if (stroke.isDown) assertTrue("duplicate down ${stroke.keysym}", down.add(stroke.keysym))
            else assertTrue("release of ${stroke.keysym}", down.remove(stroke.keysym))
            when (stroke.keysym) {
                Keys.Shift -> parts += if (stroke.isDown) "+⇧" else "-⇧"
                Keys.Option -> parts += if (stroke.isDown) "+⌥" else "-⌥"
                else -> if (stroke.isDown) parts += String(Character.toChars(stroke.keysym and 0xffffff))
            }
        }
        assertTrue(down.isEmpty())
        return parts.joinToString(" ")
    }

    @Test fun aSymbolIsTypedWithTheModifiersItTakes() {
        assertEquals("a +⇧ ! -⇧ b", typed("a!b", us))
        assertEquals("+⌥ å -⌥", typed("å", us))
        assertEquals("+⌥ +⇧ € -⇧ -⌥", typed("€", us))
        assertEquals("1 - = [ ] ; ' , . / ` \\   é", typed("1-=[];',./`\\ é", us))
    }

    @Test fun aModifierStaysDownThroughARunThatNeedsIt() {
        assertEquals("+⇧ A B ! -⇧ c", typed("AB!c", us))
        assertEquals("+⇧ A +⌥ € -⇧ å -⌥", typed("A€å", us))
    }

    @Test fun aModifierAlreadyHeldIsLeftAlone() {
        assertEquals("A", typed("A", us, held = listOf(Keys.ShiftRight)))
        assertEquals("+⇧ € -⇧", typed("€", us, held = listOf(Keys.Option)))
    }

    @Test fun everyLayoutHasItsOwnModifiers() {
        assertEquals("a +⇧ Ä -⇧ +⌥ { -⌥ +⇧ & -⇧", typed("aÄ{&", "com.apple.keylayout.German"))
        assertEquals("+⇧ 1 -⇧ &", typed("1&", "com.apple.keylayout.French"))
        assertEquals("+⇧ Ё -⇧ ё", typed("Ёё", "com.apple.keylayout.Russian"))
    }

    @Test fun onAnUnknownLayoutOnlyACapitalTakesShift() {
        assertEquals("a { +⇧ Ä -⇧", typed("a{Ä", "org.example.keylayout.Mine"))
    }

    @Test fun aCharacterIsOnTheKeyThatTypesIt() {
        assertEquals(MacKeyMap.Stroke(6, KeyModifiers.NONE), MacKeyMap.us.stroke("z"))
        assertEquals(MacKeyMap.Stroke(49, KeyModifiers.NONE), MacKeyMap.us.stroke(" "))
        val german = MacKeyMap.forInputSource("com.apple.keylayout.German")!!
        assertEquals(MacKeyMap.Stroke(16, KeyModifiers.NONE), german.stroke("z"))
        assertEquals(MacKeyMap.Stroke(37, KeyModifiers.LeftOption), german.stroke("@"))
        assertEquals(MacKeyMap.Stroke(23, KeyModifiers.LeftShift),
            MacKeyMap.forInputSource("com.apple.keylayout.French")!!.stroke("5"))
        assertNull(MacKeyMap.us.stroke("ф"))
    }

    @Test fun theKeyAtTheSamePlaceComesFirst() {
        assertEquals(0, MacKeyMap.us.key("a", KeyModifiers.NONE, position = 0))
        assertEquals(50, MacKeyMap.us.key("`", KeyModifiers.LeftShift or KeyModifiers.LeftOption, position = 50))
        assertNull(MacKeyMap.us.key("a", KeyModifiers.LeftOption, position = 0))
    }

    @Test fun aDeadKeyTypesNoCharacterByItself() {
        val german = MacKeyMap.forInputSource("com.apple.keylayout.German")!!
        assertNull(german.stroke("´"))
        assertEquals(24, german.key("´", KeyModifiers.NONE, isDead = true, position = 0))
        assertEquals(24, german.key("`", KeyModifiers.LeftShift, isDead = true, position = 0))
        assertNull(german.key("´", KeyModifiers.NONE, position = 24))
    }

    @Test fun layoutsThatTypeTheSameShareTheirKeys() {
        assertEquals(MacKeyMap.us, MacKeyMap.forInputSource("com.apple.keylayout.ABC"))
        assertEquals(
            MacKeyMap.forInputSource("com.apple.keylayout.German"),
            MacKeyMap.forInputSource("com.apple.keylayout.Austrian"),
        )
    }

    @Test fun onlyLayoutsThatComeWithMacOSAreKnown() {
        assertNull(MacKeyMap.forInputSource("com.apple.keylayout.NoSuchLayout"))
        assertNull(MacKeyMap.forInputSource("com.apple.inputmethod.SCIM.ITABC"))
        assertTrue(MacKeyMap.isInputMethod("com.apple.inputmethod.SCIM.ITABC"))
        assertTrue(MacKeyMap.isInputMethod("com.apple.keylayout.PinyinKeyboard"))
        assertFalse(MacKeyMap.isInputMethod("com.apple.keylayout.ABC"))
    }

    private fun pressed(
        key: Int,
        characters: String?,
        ignoring: String? = characters,
        modifiers: Int = KeyModifiers.NONE,
        layout: String,
    ): Int? = MacVirtualKeyCode.forEvent(
        KeyEvent(
            symbol = Keys.Void,
            down = true,
            key = key,
            characters = characters,
            charactersIgnoringModifiers = ignoring,
            modifiers = modifiers,
        ),
        MacKeyMap.forInputSource("com.apple.keylayout.$layout"),
    )

    @Test fun mapsPhysicalKeysToMacOSVirtualKeyCodes() {
        assertEquals(0x28, MacVirtualKeyCode.ANSI_KEYBOARD_TYPE)
        val samples = listOf(
            0x04 to 0x00, 0x16 to 0x01, 0x06 to 0x08, 0x1A to 0x0D, 0x08 to 0x0E, 0x10 to 0x2E,
            0x1E to 0x12, 0x22 to 0x17, 0x23 to 0x16, 0x27 to 0x1D,
            0x28 to 0x24, 0x2B to 0x30, 0x2C to 0x31, 0x35 to 0x32,
            0x2A to 0x33, 0x29 to 0x35, 0x4C to 0x75,
            0xE7 to 0x36, 0xE3 to 0x37, 0xE1 to 0x38, 0xE2 to 0x3A, 0xE0 to 0x3B,
            0xE5 to 0x3C, 0xE6 to 0x3D, 0xE4 to 0x3E,
            0x3A to 0x7A, 0x45 to 0x6F, 0x6C to 0x40, 0x6F to 0x5A,
            0x4A to 0x73, 0x4B to 0x74, 0x4D to 0x77, 0x4E to 0x79,
            0x50 to 0x7B, 0x4F to 0x7C, 0x51 to 0x7D, 0x52 to 0x7E,
            0x62 to 0x52, 0x60 to 0x5B, 0x61 to 0x5C, 0x58 to 0x4C,
            0x64 to 0x0A, 0x32 to 0x2A, 0x65 to 0x6E,
        )
        for ((hid, expected) in samples) assertEquals("HID $hid", expected, MacVirtualKeyCode.forKey(hid))
    }

    @Test fun keysWithoutAMacVirtualKeyCodeAreLeftUnmapped() {
        for (key in listOf(0x49, 0x39, 0x46, 0x47, 0x48, 0xFF01)) {
            assertNull("HID $key", MacVirtualKeyCode.forKey(key))
        }
        for (raw in 0..0xFF) {
            val vk = MacVirtualKeyCode.forKey(raw)
            assertTrue("raw HID $raw mapped to $vk", vk != 0x72 && vk != 0x3F)
        }
    }

    @Test fun aKeyThatTypesTheSameThereIsPressedWhereItIs() {
        assertEquals(0x10, pressed(0x1C, "z", layout = "German"))
        assertEquals(0x12, pressed(0x1E, "!", modifiers = KeyModifiers.LeftShift, layout = "US"))
        assertEquals(0x53, pressed(0x59, "1", layout = "French"))
        assertEquals(0x24, pressed(0x28, null, layout = "German"))
    }

    @Test fun onAnotherLayoutTheKeyThatTypesTheCharacterIsPressed() {
        assertEquals(0x10, pressed(0x1D, "z", layout = "German"))
        assertEquals(0x1B, pressed(0x38, "?", modifiers = KeyModifiers.LeftShift, layout = "German"))
        assertNull(pressed(0x38, "/", layout = "German"))
        assertNull(pressed(0x04, "ф", layout = "US"))
    }

    @Test fun aDeadKeyIsPressedForItsAccent() {
        assertEquals(0x2D, pressed(0x11, null, ignoring = "n", modifiers = KeyModifiers.LeftOption, layout = "German"))
        assertEquals(0x18, pressed(0x2E, null, layout = "German"))
        assertEquals(0x0A, pressed(0x35, null, ignoring = "^", layout = "German"))
        assertNull(pressed(0x35, "^", layout = "German"))
    }

    @Test fun aShortcutGoesByTheLetterAndThenByThePlace() {
        assertEquals(0x10, pressed(0x1D, null, ignoring = "z", modifiers = KeyModifiers.LeftCommand, layout = "German"))
        assertEquals(0x00, pressed(0x04, null, ignoring = "ф", modifiers = KeyModifiers.LeftCommand, layout = "US"))
        assertEquals(0x00, pressed(0x04, null, ignoring = "ф", modifiers = KeyModifiers.LeftCommand, layout = "Russian"))
        assertEquals(0x00, pressed(0x04, null, ignoring = "A",
            modifiers = KeyModifiers.LeftCommand or KeyModifiers.CapsLock, layout = "US"))
        assertNull(pressed(0x30, null, ignoring = "+", modifiers = KeyModifiers.LeftCommand, layout = "US"))
    }

    @Test fun aCharacterTypedWithOptionStaysThatCharacter() {
        assertEquals(0x25, pressed(0x0F, "@", ignoring = "l", modifiers = KeyModifiers.LeftOption, layout = "German"))
        assertNull(pressed(0x0F, "@", ignoring = "l", modifiers = KeyModifiers.LeftOption, layout = "US"))
        assertEquals(0x12, pressed(0x1E, "¡", ignoring = "1", modifiers = KeyModifiers.LeftOption, layout = "US"))
        assertEquals(0x25, pressed(0x0F, null, ignoring = "l", modifiers = KeyModifiers.LeftOption, layout = "German"))
    }

    @Test fun aQuoteIsNotPressedOnADeadKey() {
        assertNull(pressed(0x31, "'", layout = "USInternational-PC"))
    }

    @Test fun aLetterCapsLockMadeCapitalGoesAsACharacter() {
        assertNull(pressed(0x04, "A", modifiers = KeyModifiers.CapsLock, layout = "US"))
    }

    @Test fun onAnUnknownLayoutThePlaceDecides() {
        assertEquals(0x06, pressed(0x1D, "z", layout = "NoSuchLayout"))
    }

    @Test fun extendedGraphemeClustersAndNfcNormalization() {
        assertEquals(emptyList<String>(), graphemes(""))
        assertEquals(listOf("a", "\n", "b", "👍🏽"), graphemes("a\nb👍🏽"))
        assertEquals(listOf("e\u0323"), graphemes("e\u0323"))
        assertEquals("ẹ", normalizeNfc("e\u0323"))
        assertTrue(isSingleGrapheme("a"))
        assertTrue(isSingleGrapheme("👍"))
        assertTrue(isSingleGrapheme("👍🏽"))
        assertTrue(isSingleGrapheme("e\u0323"))
        assertFalse(isSingleGrapheme(""))
        assertFalse(isSingleGrapheme("ab"))
        assertFalse(isSingleGrapheme("\uD83D"))
    }

    @Test fun aDecomposedCharacterFindsTheSameKeyAsItsComposedForm() {
        val skoltSami = MacKeyMap.forInputSource("com.apple.keylayout.SkoltSami")!!
        val composed = "\u1EB9" // ẹ
        val decomposed = "e\u0323"
        assertTrue(isSingleGrapheme(decomposed))
        assertEquals(MacKeyMap.Stroke(14, KeyModifiers.LeftOption), skoltSami.stroke(composed))
        assertEquals(MacKeyMap.Stroke(14, KeyModifiers.LeftOption), skoltSami.stroke(decomposed))
        assertEquals(14, skoltSami.key(composed, KeyModifiers.LeftOption, position = 14))
        assertEquals(14, skoltSami.key(decomposed, KeyModifiers.LeftOption, position = 14))
        assertEquals(14, skoltSami.key(decomposed, KeyModifiers.LeftOption, position = 0))

        val composedUpper = "\u1EB8" // Ẹ
        val decomposedUpper = "E\u0323"
        val both = KeyModifiers.LeftShift or KeyModifiers.LeftOption
        assertEquals(MacKeyMap.Stroke(14, both), skoltSami.stroke(composedUpper))
        assertEquals(MacKeyMap.Stroke(14, both), skoltSami.stroke(decomposedUpper))
        assertEquals(14, skoltSami.key(decomposedUpper, both, position = 14))
        assertEquals(14, skoltSami.key(composedUpper, both, position = 0))
    }

    @Test fun aKeyOfSeveralCodePointsIsMappedInBothStrokeAndKeyLookup() {
        val chochenyo = MacKeyMap.forInputSource("com.apple.keylayout.Chochenyo")!!
        val tBelow = "t\u0324" // t with combining diaeresis below
        assertEquals(2, tBelow.codePointCount(0, tBelow.length))
        assertTrue(isSingleGrapheme(tBelow))
        assertEquals(MacKeyMap.Stroke(17, KeyModifiers.LeftOption), chochenyo.stroke(tBelow))
        assertEquals(17, chochenyo.key(tBelow, KeyModifiers.LeftOption, position = 0))

        val hebrew = MacKeyMap.forInputSource("com.apple.keylayout.Hebrew")!!
        val holamVav = "\u05D5\u05B9" // וֹ
        assertEquals(2, holamVav.codePointCount(0, holamVav.length))
        assertTrue(isSingleGrapheme(holamVav))
        assertEquals(MacKeyMap.Stroke(32, KeyModifiers.LeftShift), hebrew.stroke(holamVav))
        assertEquals(32, hebrew.key(holamVav, KeyModifiers.LeftShift, position = 0))
    }

    @Test fun aMultiCodePointCharacterIsTypedWithItsModifiersAndKeyCode() {
        val chochenyo = MacKeyMap.forInputSource("com.apple.keylayout.Chochenyo")!!
        assertEquals(
            listOf(
                MacTyping.Stroke(Keys.Option, isDown = true),
                MacTyping.Stroke(0x74, keyCode = 17, isDown = true),
                MacTyping.Stroke(0x74, keyCode = 17, isDown = false),
                MacTyping.Stroke(0x01000324, keyCode = 17, isDown = true),
                MacTyping.Stroke(0x01000324, keyCode = 17, isDown = false),
                MacTyping.Stroke(Keys.Option, isDown = false),
            ),
            MacTyping.strokes("t\u0324", chochenyo),
        )

        val hebrew = MacKeyMap.forInputSource("com.apple.keylayout.Hebrew")!!
        assertEquals(
            listOf(
                MacTyping.Stroke(Keys.Shift, isDown = true),
                MacTyping.Stroke(0x010005D5, keyCode = 32, isDown = true),
                MacTyping.Stroke(0x010005D5, keyCode = 32, isDown = false),
                MacTyping.Stroke(0x010005B9, keyCode = 32, isDown = true),
                MacTyping.Stroke(0x010005B9, keyCode = 32, isDown = false),
                MacTyping.Stroke(Keys.Shift, isDown = false),
            ),
            MacTyping.strokes("\u05D5\u05B9", hebrew),
        )
    }

    @Test fun aMultiCodePointCharacterOnAPhysicalKeyFindsItsMacKeyCode() {
        val holamVav = "\u05D5\u05B9"
        assertEquals(
            32,
            pressed(0x04, holamVav, modifiers = KeyModifiers.LeftShift, layout = "Hebrew"),
        )
        assertEquals(
            32,
            pressed(
                0x04,
                null,
                ignoring = holamVav,
                modifiers = KeyModifiers.LeftCommand or KeyModifiers.LeftShift,
                layout = "Hebrew",
            ),
        )
    }

    @Test fun crlfTypesOneReturnAndSupplementaryCodePointsGoAsUtf16Units() {
        val strokes = MacTyping.strokes("a\r\nb👍🏽", MacKeyMap.us, MacTyping.Style.MAC)
        assertEquals(
            listOf(
                MacTyping.Stroke(0x61, keyCode = 0, isDown = true),
                MacTyping.Stroke(0x61, keyCode = 0, isDown = false),
                MacTyping.Stroke(Keys.Return, isDown = true),
                MacTyping.Stroke(Keys.Return, isDown = false),
                MacTyping.Stroke(0x62, keyCode = 11, isDown = true),
                MacTyping.Stroke(0x62, keyCode = 11, isDown = false),
                MacTyping.Stroke(0x0100D83D, isDown = true),
                MacTyping.Stroke(0x0100D83D, isDown = false),
                MacTyping.Stroke(0x0100DC4D, isDown = true),
                MacTyping.Stroke(0x0100DC4D, isDown = false),
                MacTyping.Stroke(0x0100D83C, isDown = true),
                MacTyping.Stroke(0x0100D83C, isDown = false),
                MacTyping.Stroke(0x0100DFFD, isDown = true),
                MacTyping.Stroke(0x0100DFFD, isDown = false),
            ),
            strokes,
        )
        assertEquals(1, strokes.count { it.keysym == Keys.Return && it.isDown })
        assertEquals(1, strokes.count { it.keysym == Keys.Return && !it.isDown })
        assertEquals(
            listOf(
                MacTyping.Stroke(Keys.Return, isDown = true),
                MacTyping.Stroke(Keys.Return, isDown = false),
            ),
            MacTyping.strokes("\r", MacKeyMap.us, MacTyping.Style.MAC),
        )
    }
}
