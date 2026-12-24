// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** How the local clipboard relates to the remote one. Mirrors the reference `ClipboardMode`. */
enum class ClipboardMode { OFF, EXPLICIT, AUTOMATIC }

/**
 * App-wide session preferences (the reference's `SessionPreferences`): persisted in
 * SharedPreferences, read once per Attempt and applied live where the UI allows.
 */
data class SessionPreferences(
    val clipboardMode: ClipboardMode = ClipboardMode.EXPLICIT,
    val naturalScrolling: Boolean = false,
    val pointerSpeed: Float = 1f,
    val relativeByDefault: Boolean = false,
    val audioMutedByDefault: Boolean = false,
    val fullScreen: Boolean = false,
) {
    fun save(context: Context) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString(KEY_CLIPBOARD, clipboardMode.name)
            .putBoolean(KEY_NATURAL, naturalScrolling)
            .putFloat(KEY_SPEED, pointerSpeed)
            .putBoolean(KEY_RELATIVE, relativeByDefault)
            .putBoolean(KEY_MUTED, audioMutedByDefault)
            .putBoolean(KEY_FULL_SCREEN, fullScreen)
            .commit()
    }

    companion object {
        private const val FILE = "session_preferences"
        private const val KEY_CLIPBOARD = "clipboard.mode"
        private const val KEY_NATURAL = "input.naturalScrolling"
        private const val KEY_SPEED = "input.pointerSpeed"
        private const val KEY_RELATIVE = "input.relativeByDefault"
        private const val KEY_MUTED = "audio.muted"
        private const val KEY_FULL_SCREEN = "session.fullScreen"

        fun load(context: Context): SessionPreferences {
            val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            return SessionPreferences(
                clipboardMode = runCatching {
                    ClipboardMode.valueOf(prefs.getString(KEY_CLIPBOARD, ClipboardMode.EXPLICIT.name)!!)
                }.getOrDefault(ClipboardMode.EXPLICIT),
                naturalScrolling = prefs.getBoolean(KEY_NATURAL, false),
                pointerSpeed = prefs.getFloat(KEY_SPEED, 1f).coerceIn(0.25f, 3f),
                relativeByDefault = prefs.getBoolean(KEY_RELATIVE, false),
                audioMutedByDefault = prefs.getBoolean(KEY_MUTED, false),
                fullScreen = prefs.getBoolean(KEY_FULL_SCREEN, false),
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
