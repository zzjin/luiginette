// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import net.zzjin.luiginette.interaction.DisplayZoom

/** The last keyboard panel tab chosen; restored the next time the panel opens, across sessions. */
enum class KeyboardTab { SYSTEM, MAC, SHORTCUTS }

/** Normalised top-left position for a floating overlay (keyboard, details card) inside its safe bounds. */
data class FloatingKeyboardPosition(val x: Float = 0.5f, val y: Float = 1f) {
    fun clamped() = FloatingKeyboardPosition(x.normalized(), y.normalized())

    private fun Float.normalized() = if (isFinite()) coerceIn(0f, 1f) else 0.5f
}

/**
 * App-wide session preferences (the reference's `SessionPreferences`): persisted in
 * SharedPreferences, read once per Attempt and applied live where the UI allows.
 */
data class SessionPreferences(
    val naturalScrolling: Boolean = true,
    val pointerSpeed: Float = 1f,
    val scrollSpeed: Float = 1f,
    val displayZoom: DisplayZoom = DisplayZoom.STANDARD,
    val relativeByDefault: Boolean = false,
    val audioMutedByDefault: Boolean = false,
    val fullScreen: Boolean = false,
    val keyboardTab: KeyboardTab = KeyboardTab.SYSTEM,
    val macKeyboardPosition: FloatingKeyboardPosition = FloatingKeyboardPosition(),
    val shortcutsPosition: FloatingKeyboardPosition = FloatingKeyboardPosition(),
    /** Floating session details start in the top-right corner. */
    val detailsPosition: FloatingKeyboardPosition = FloatingKeyboardPosition(1f, 0f),
) {
    fun keyboardPosition(tab: KeyboardTab): FloatingKeyboardPosition = when (tab) {
        KeyboardTab.MAC -> macKeyboardPosition
        KeyboardTab.SHORTCUTS -> shortcutsPosition
        KeyboardTab.SYSTEM -> FloatingKeyboardPosition()
    }

    fun save(context: Context) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_NATURAL, naturalScrolling)
            .putFloat(KEY_SPEED, pointerSpeed)
            .putFloat(KEY_SCROLL_SPEED, scrollSpeed)
            .putString(KEY_DISPLAY_ZOOM, displayZoom.name)
            .putBoolean(KEY_RELATIVE, relativeByDefault)
            .putBoolean(KEY_MUTED, audioMutedByDefault)
            .putBoolean(KEY_FULL_SCREEN, fullScreen)
            .putString(KEY_KEYBOARD_TAB, keyboardTab.name)
            .putFloat(KEY_MAC_KB_X, macKeyboardPosition.x)
            .putFloat(KEY_MAC_KB_Y, macKeyboardPosition.y)
            .putFloat(KEY_SHORTCUTS_X, shortcutsPosition.x)
            .putFloat(KEY_SHORTCUTS_Y, shortcutsPosition.y)
            .putFloat(KEY_DETAILS_X, detailsPosition.x)
            .putFloat(KEY_DETAILS_Y, detailsPosition.y)
            .commit()
    }

    companion object {
        private const val FILE = "session_preferences"
        private const val KEY_NATURAL = "input.naturalScrolling"
        private const val KEY_SPEED = "input.pointerSpeed"
        private const val KEY_SCROLL_SPEED = "input.scrollSpeed"
        private const val KEY_DISPLAY_ZOOM = "display.zoom"
        private const val KEY_RELATIVE = "input.relativeByDefault"
        private const val KEY_MUTED = "audio.muted"
        private const val KEY_FULL_SCREEN = "session.fullScreen"
        private const val KEY_KEYBOARD_TAB = "keyboard.tab"
        private const val KEY_MAC_KB_X = "keyboard.mac.x"
        private const val KEY_MAC_KB_Y = "keyboard.mac.y"
        private const val KEY_SHORTCUTS_X = "keyboard.shortcuts.x"
        private const val KEY_SHORTCUTS_Y = "keyboard.shortcuts.y"
        private const val KEY_DETAILS_X = "details.x"
        private const val KEY_DETAILS_Y = "details.y"

        fun load(context: Context): SessionPreferences {
            val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            return SessionPreferences(
                naturalScrolling = prefs.getBoolean(KEY_NATURAL, true),
                pointerSpeed = prefs.getFloat(KEY_SPEED, 1f).coerceIn(0.25f, 3f),
                scrollSpeed = prefs.getFloat(KEY_SCROLL_SPEED, 1f).coerceIn(0.25f, 3f),
                displayZoom = runCatching {
                    DisplayZoom.valueOf(prefs.getString(KEY_DISPLAY_ZOOM, DisplayZoom.STANDARD.name)!!)
                }.getOrDefault(DisplayZoom.STANDARD),
                relativeByDefault = prefs.getBoolean(KEY_RELATIVE, false),
                audioMutedByDefault = prefs.getBoolean(KEY_MUTED, false),
                fullScreen = prefs.getBoolean(KEY_FULL_SCREEN, false),
                keyboardTab = runCatching {
                    KeyboardTab.valueOf(prefs.getString(KEY_KEYBOARD_TAB, KeyboardTab.SYSTEM.name)!!)
                }.getOrDefault(KeyboardTab.SYSTEM),
                macKeyboardPosition = FloatingKeyboardPosition(
                    x = prefs.getFloat(KEY_MAC_KB_X, 0.5f),
                    y = prefs.getFloat(KEY_MAC_KB_Y, 1f),
                ).clamped(),
                shortcutsPosition = FloatingKeyboardPosition(
                    x = prefs.getFloat(KEY_SHORTCUTS_X, 0.5f),
                    y = prefs.getFloat(KEY_SHORTCUTS_Y, 1f),
                ).clamped(),
                detailsPosition = FloatingKeyboardPosition(
                    x = prefs.getFloat(KEY_DETAILS_X, 1f),
                    y = prefs.getFloat(KEY_DETAILS_Y, 0f),
                ).clamped(),
            )
        }
    }
}

/** Observable holder used by the connection Attempt and the settings dialog. */
internal class PreferencesState(context: Context) {
    var value by mutableStateOf(SessionPreferences.load(context))
        private set
    private val appContext = context.applicationContext

    fun update(transform: (SessionPreferences) -> SessionPreferences) {
        val updated = transform(value)
        value = updated
        updated.save(appContext)
    }
}
