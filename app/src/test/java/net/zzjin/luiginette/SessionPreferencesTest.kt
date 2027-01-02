// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette

import net.zzjin.luiginette.interaction.DisplayZoom
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36, 37])
class SessionPreferencesTest {
    @Test fun keyboardTabDefaultsToSystemAndPersistsTheLastChoice() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("session_preferences", 0).edit().clear().commit()
        assertEquals(KeyboardTab.SYSTEM, SessionPreferences.load(context).keyboardTab)

        SessionPreferences(keyboardTab = KeyboardTab.MAC).save(context)
        assertEquals(KeyboardTab.MAC, SessionPreferences.load(context).keyboardTab)

        SessionPreferences(keyboardTab = KeyboardTab.SHORTCUTS).save(context)
        assertEquals(KeyboardTab.SHORTCUTS, SessionPreferences.load(context).keyboardTab)
    }

    @Test fun floatingKeyboardPositionsDefaultToBottomCentreAndPersistSeparately() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("session_preferences", 0).edit().clear().commit()
        val defaults = SessionPreferences.load(context)
        assertEquals(FloatingKeyboardPosition(0.5f, 1f), defaults.keyboardPosition(KeyboardTab.MAC))
        assertEquals(FloatingKeyboardPosition(0.5f, 1f), defaults.keyboardPosition(KeyboardTab.SHORTCUTS))

        SessionPreferences(
            macKeyboardPosition = FloatingKeyboardPosition(0.2f, 0.35f),
            shortcutsPosition = FloatingKeyboardPosition(0.8f, 0.6f),
        ).save(context)
        val restored = SessionPreferences.load(context)
        assertEquals(FloatingKeyboardPosition(0.2f, 0.35f), restored.keyboardPosition(KeyboardTab.MAC))
        assertEquals(FloatingKeyboardPosition(0.8f, 0.6f), restored.keyboardPosition(KeyboardTab.SHORTCUTS))
    }

    @Test fun floatingDetailsPositionDefaultsToTopRightAndPersists() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("session_preferences", 0).edit().clear().commit()
        assertEquals(FloatingKeyboardPosition(1f, 0f), SessionPreferences.load(context).detailsPosition)

        SessionPreferences(detailsPosition = FloatingKeyboardPosition(0.25f, 0.7f)).save(context)
        assertEquals(FloatingKeyboardPosition(0.25f, 0.7f), SessionPreferences.load(context).detailsPosition)
    }

    @Test fun scrollSpeedAndDisplayZoomDefaultAndPersistAcrossSaves() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("session_preferences", 0).edit().clear().commit()
        val defaults = SessionPreferences.load(context)
        assertEquals(1f, defaults.scrollSpeed, 0f)
        assertEquals(DisplayZoom.STANDARD, defaults.displayZoom)

        SessionPreferences(scrollSpeed = 1.75f, displayZoom = DisplayZoom.LARGER_TEXT).save(context)
        val larger = SessionPreferences.load(context)
        assertEquals(1.75f, larger.scrollSpeed, 0f)
        assertEquals(DisplayZoom.LARGER_TEXT, larger.displayZoom)

        SessionPreferences(scrollSpeed = 0.5f, displayZoom = DisplayZoom.MORE_SPACE).save(context)
        val moreSpace = SessionPreferences.load(context)
        assertEquals(0.5f, moreSpace.scrollSpeed, 0f)
        assertEquals(DisplayZoom.MORE_SPACE, moreSpace.displayZoom)

        SessionPreferences(scrollSpeed = 1f, displayZoom = DisplayZoom.STANDARD).save(context)
        val standard = SessionPreferences.load(context)
        assertEquals(1f, standard.scrollSpeed, 0f)
        assertEquals(DisplayZoom.STANDARD, standard.displayZoom)
    }
}
