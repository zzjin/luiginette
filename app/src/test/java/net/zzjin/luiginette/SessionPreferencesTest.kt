// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette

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
}
