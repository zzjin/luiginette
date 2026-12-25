// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette

import android.graphics.drawable.ColorDrawable
import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UiShellConsistencyTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private fun waitFor(tag: String) {
        app.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            app.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitUntilGone(tag: String) {
        app.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            app.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun themeInjectsShapesAndSharesOneAccentBetweenLightAndDark() {
        var dark by mutableStateOf(false)
        var shapes: Shapes? = null
        var primary = Color.Unspecified
        var buttonContainer = Color.Unspecified
        var onPrimary = Color.Unspecified
        app.runOnUiThread {
            app.activity.setContent {
                LuiginetteTheme(darkTheme = dark) {
                    shapes = MaterialTheme.shapes
                    primary = MaterialTheme.colorScheme.primary
                    buttonContainer = prominentButtonColors().containerColor
                    onPrimary = MaterialTheme.colorScheme.onPrimary
                }
            }
        }
        app.waitForIdle()
        app.runOnIdle {
            val current = shapes
            assertNotNull(current)
            current!!
            assertEquals(RoundedCornerShape(8.dp), current.extraSmall)
            assertEquals(RoundedCornerShape(12.dp), current.small)
            assertEquals(InsetShape, current.medium)
            assertEquals(CardShape, current.large)
            assertEquals(CardShapeLarge, current.extraLarge)
            assertEquals(ProminentFillLight, primary)
            assertEquals(primary, buttonContainer)
            assertEquals(Color.White, onPrimary)
        }
        app.runOnUiThread { dark = true }
        app.waitForIdle()
        app.runOnIdle {
            assertEquals(ProminentFillDark, primary)
            assertEquals(primary, buttonContainer)
            assertEquals(Color.White, onPrimary)
            assertEquals(Color.White, luiginetteDarkColors().onError)
        }
    }

    @Test
    fun sessionThemeKeepsDialogsDarkUnderLightSystemTheme() {
        var outerDark: Boolean? = null
        var innerDark: Boolean? = null
        var dialogDark: Boolean? = null
        var innerPrimary = Color.Unspecified
        app.runOnUiThread {
            app.activity.setContent {
                LuiginetteTheme(darkTheme = false) {
                    outerDark = isDarkColors()
                    LuiginetteSessionTheme {
                        innerDark = isDarkColors()
                        innerPrimary = MaterialTheme.colorScheme.primary
                        AppAlertDialog(
                            onDismissRequest = {},
                            title = "Session dialog",
                            content = { dialogDark = isDarkColors() },
                        )
                    }
                }
            }
        }
        app.waitForIdle()
        app.runOnIdle {
            assertEquals(false, outerDark)
            assertEquals(true, innerDark)
            assertEquals(ProminentFillDark, innerPrimary)
            assertEquals(true, dialogDark)
        }
    }

    @Test
    fun librarySettingsAndSshKeyDialogsStayOnUnifiedShells() {
        waitFor("library-more")
        app.onNodeWithTag("library-more").performClick()
        waitFor("library-settings")
        app.onNodeWithTag("library-settings").performClick()
        waitFor("close-settings")
        app.onNodeWithTag("close-settings").performClick()
        waitUntilGone("close-settings")

        app.onNodeWithTag("library-more").performClick()
        waitFor("library-ssh-keys")
        app.onNodeWithTag("library-ssh-keys").performClick()
        waitFor("close-ssh-keys")
        app.onNodeWithTag("new-ssh-key").performClick()
        waitFor("cancel-new-key")
        waitFor("ssh-keys-back")
        assertEquals(1, app.onAllNodesWithTag("close-ssh-keys").fetchSemanticsNodes().size)
        assertEquals(1, app.onAllNodesWithTag("ssh-keys-back").fetchSemanticsNodes().size)
        app.onNodeWithTag("ssh-keys-back").performClick()
        waitUntilGone("cancel-new-key")
        waitFor("new-ssh-key")
        app.onNodeWithTag("new-ssh-key").performClick()
        waitFor("cancel-new-key")
        app.onNodeWithTag("cancel-new-key").performClick()
        waitUntilGone("cancel-new-key")
        waitFor("new-ssh-key")
        app.onNodeWithTag("paste-ssh-key").performClick()
        waitFor("cancel-import-key")
        app.onNodeWithTag("cancel-import-key").performClick()
        waitUntilGone("cancel-import-key")
        waitFor("new-ssh-key")
        app.onNodeWithTag("close-ssh-keys").performClick()
        waitUntilGone("close-ssh-keys")
    }

    private fun assertManifestTheme(expectedBackground: Int, expectedLightBars: Boolean) {
        val application = RuntimeEnvironment.getApplication()
        assertEquals(R.style.Theme_Luiginette, application.applicationInfo.theme)
        val theme = application.resources.newTheme()
        theme.applyStyle(R.style.Theme_Luiginette, true)
        val background = theme.obtainStyledAttributes(intArrayOf(android.R.attr.windowBackground))
        try {
            val drawable = background.getDrawable(0)
            assertNotNull(drawable)
            assertTrue(drawable is ColorDrawable)
            assertEquals(expectedBackground, (drawable as ColorDrawable).color)
        } finally {
            background.recycle()
        }
        val bars = theme.obtainStyledAttributes(intArrayOf(android.R.attr.windowLightStatusBar))
        try {
            assertEquals(expectedLightBars, bars.getBoolean(0, !expectedLightBars))
        } finally {
            bars.recycle()
        }
    }

    @Test
    fun manifestThemeResolvesLightWindowInDayMode() {
        assertManifestTheme(0xFFF2F2F7.toInt(), expectedLightBars = true)
    }

    @Test
    @Config(sdk = [36], qualifiers = "night")
    fun manifestThemeResolvesDarkWindowAtNight() {
        assertManifestTheme(0xFF0B0B0D.toInt(), expectedLightBars = false)
    }
}
