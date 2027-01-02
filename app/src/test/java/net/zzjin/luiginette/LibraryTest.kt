// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette

import android.app.Application
import android.os.Looper
import android.view.ViewGroup
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import net.zzjin.luiginette.library.Computer
import net.zzjin.luiginette.library.ComputerStore
import net.zzjin.luiginette.library.LibraryUpdates
import net.zzjin.luiginette.library.SavedComputer
import net.zzjin.luiginette.library.saveThumbnail
import net.zzjin.luiginette.media.HevcPicture
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.geometry.Offset
import net.zzjin.luiginette.session.ScriptedMac
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@Suppress("DEPRECATION")
class LibraryTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    /** The library database is shared by this class's tests; each starts from an empty one. */
    @org.junit.After
    fun clearLibrary() {
        ComputerStore(app.activity).use { store ->
            store.records().forEach { store.delete(it.computer.id) }
        }
        app.activity.deleteDatabase("ssh.db")
        ViewModelProvider(app.activity)[ConnectionModel::class.java].getApplication<Application>()
            .getSharedPreferences("session_preferences", 0).edit().clear().commit()
    }

    private fun waitFor(tag: String) {
        app.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            app.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForText(text: String) {
        app.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            app.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitUntilGone(tag: String) {
        app.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            app.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun waitForDisabled(tag: String) {
        app.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            app.onAllNodes(hasTestTag(tag) and !isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForEnabled(tag: String) {
        app.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            app.onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun closeMoreSheet() {
        app.waitForIdle()
        androidx.test.espresso.Espresso.pressBack()
        waitUntilGone("session-details")
    }

    /** Sessions start with the control strip collapsed; reveal its handle if faded, then open it. */
    private fun expandControls() {
        app.waitForIdle()
        if (app.onAllNodes(hasTestTag("expand-controls")).fetchSemanticsNodes().isEmpty()) {
            app.onRoot().performTouchInput {
                down(Offset(10f, 10f))
                up()
            }
        }
        waitFor("expand-controls")
        app.onNodeWithTag("expand-controls").performClick()
        waitFor("control-strip")
    }

    @Config(sdk = [36, 37])
    @Test fun aSavedComputerCanOpenAndCloseAnEncryptedSession() {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { listener ->
            listener.soTimeout = 15_000
            val peer = CompletableFuture.runAsync {
                listener.accept().use { socket ->
                    socket.soTimeout = 15_000
                    val mac = ScriptedMac(offerSelect = true)
                    mac.handshake(socket)
                    mac.sendFrame()
                    while (socket.getInputStream().read() != -1) { /* Drain until the viewer closes. */ }
                }
            }
            app.onNodeWithTag("add-computer").performClick()
            app.onNodeWithTag("computer-name").performTextInput("Test desktop")
            app.onNodeWithTag("computer-host").performTextInput("localhost")
            app.onNodeWithTag("computer-port").performScrollTo().performTextReplacement(listener.localPort.toString())
            app.onNodeWithTag("save-computer").performClick()
            waitFor("computer-library")
            waitForText("Test desktop")
            app.onNodeWithText("Test desktop").performClick()
            waitFor("login-account")
            app.onNodeWithTag("login-account").performTextInput("dev")
            app.onNodeWithTag("login-password").performTextInput("test-only")
            app.onNodeWithTag("login-submit").performClick()
            waitFor("session-ask")
            app.onNodeWithTag("session-ask").performClick()
            waitFor("remote-display")
            expandControls()
            // Files live inside the More sheet instead of occupying a dedicated control-strip button.
            app.onAllNodesWithTag("files-menu").assertCountEquals(0)
            waitForEnabled("more-menu")
            app.onNodeWithTag("more-menu").performClick()
            waitFor("open-files")
            app.onNodeWithTag("send-file").performScrollTo().assertIsDisplayed()
            app.onNodeWithTag("send-folder").performScrollTo().assertIsDisplayed()
            app.onAllNodesWithTag("send-clipboard").assertCountEquals(0)
            app.onAllNodesWithTag("fetch-clipboard").assertCountEquals(0)
            app.onNodeWithTag("open-files").performScrollTo().performClick()
            app.onNodeWithTag("sftp-sign-in").performScrollTo().assertIsEnabled()
            app.onNodeWithTag("more-back").performClick()
            waitFor("open-files")
            app.waitForIdle()
            androidx.test.espresso.Espresso.pressBack()
            waitUntilGone("open-files")

            // The control-strip keyboard button is the only entry; repeated presses cycle modes.
            waitForEnabled("input-panel")
            app.onNodeWithTag("input-panel").performClick()
            waitFor("system-keyboard-panel")
            app.onNodeWithTag("input-panel").performClick()
            waitFor("mac-keyboard-deck")
            app.onNodeWithTag("input-panel").performClick()
            waitFor("shortcut-system-spotlight")
            app.onNodeWithTag("shortcut-system-spotlight")
                .assertIsDisplayed()
                .assertContentDescriptionContains("聚焦搜索", substring = true)
            app.onNodeWithTag("hide-keyboard").performClick()
            waitUntilGone("keyboard-panel")

            // Session details open from the header info button.
            app.onNodeWithTag("more-menu").performClick()
            waitFor("session-details")
            app.onNodeWithTag("session-details").performClick()
            waitFor("more-back")
            app.onNodeWithTag("more-back").performClick()
            waitFor("session-details")
            closeMoreSheet()
            app.onNodeWithTag("close-session").performClick()
            app.onNodeWithTag("confirm-disconnect").performClick()
            waitFor("computer-library")
            peer.get(5, TimeUnit.SECONDS)
        }
    }

    @Config(sdk = [36, 37])
    @Test fun disconnectingSavesTheLastFrameAsTheLibraryThumbnail() {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { listener ->
            listener.soTimeout = 15_000
            val peer = CompletableFuture.runAsync {
                listener.accept().use { socket ->
                    socket.soTimeout = 15_000
                    val mac = ScriptedMac(offerSelect = true)
                    mac.handshake(socket)
                    mac.sendFrame()
                    while (socket.getInputStream().read() != -1) { /* Drain until the viewer closes. */ }
                }
            }
            app.onNodeWithTag("add-computer").performClick()
            app.onNodeWithTag("computer-name").performTextInput("Thumbnail desktop")
            app.onNodeWithTag("computer-host").performTextInput("localhost")
            app.onNodeWithTag("computer-port").performScrollTo().performTextReplacement(listener.localPort.toString())
            app.onNodeWithTag("save-computer").performClick()
            waitFor("computer-library")
            waitForText("Thumbnail desktop")
            app.onNodeWithText("Thumbnail desktop").performClick()
            waitFor("login-account")
            app.onNodeWithTag("login-account").performTextInput("dev")
            app.onNodeWithTag("login-password").performTextInput("test-only")
            app.onNodeWithTag("login-submit").performClick()
            waitFor("session-ask")
            app.onNodeWithTag("session-ask").performClick()
            waitFor("remote-display")
            val model = ViewModelProvider(app.activity)[ConnectionModel::class.java]
            app.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                model.active?.image?.snapshot() != null
            }
            app.onNodeWithTag("close-session").performClick()
            app.onNodeWithTag("confirm-disconnect").performClick()
            waitFor("computer-library")
            var saved: net.zzjin.luiginette.library.SavedComputer? = null
            app.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                saved = ComputerStore(app.activity).use { it.records().singleOrNull() }
                saved?.thumbnail != null
            }
            val thumbnail = saved!!.thumbnail!!
            assertEquals(0xFF.toByte(), thumbnail[0])
            assertEquals(0xD8.toByte(), thumbnail[1])
            val id = saved!!.computer.id
            app.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                app.onAllNodes(hasTestTag("thumbnail-$id"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            peer.get(5, TimeUnit.SECONDS)
        }
    }

    @Config(sdk = [36, 37])
    @Test fun fullScreenToggleDrivesTheWindowAndSurvivesOtherDialogs() {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { listener ->
            listener.soTimeout = 15_000
            val peer = CompletableFuture.runAsync {
                listener.accept().use { socket ->
                    socket.soTimeout = 15_000
                    val mac = ScriptedMac(offerSelect = true)
                    mac.handshake(socket)
                    mac.sendFrame()
                    while (socket.getInputStream().read() != -1) { /* Drain until the viewer closes. */ }
                }
            }
            app.onNodeWithTag("add-computer").performClick()
            app.onNodeWithTag("computer-name").performTextInput("Full screen desktop")
            app.onNodeWithTag("computer-host").performTextInput("localhost")
            app.onNodeWithTag("computer-port").performScrollTo().performTextReplacement(listener.localPort.toString())
            app.onNodeWithTag("save-computer").performClick()
            waitFor("computer-library")
            waitForText("Full screen desktop")
            app.onNodeWithText("Full screen desktop").performClick()
            waitFor("login-account")
            app.onNodeWithTag("login-account").performTextInput("dev")
            app.onNodeWithTag("login-password").performTextInput("test-only")
            app.onNodeWithTag("login-submit").performClick()
            waitFor("session-ask")
            app.onNodeWithTag("session-ask").performClick()
            waitFor("remote-display")
            expandControls()
            // A new session follows the reference default and does not start full screen.
            waitForFullScreen(false)
            waitFor("session-toolbar")
            app.onNodeWithTag("close-session").assertIsDisplayed()
            app.onNodeWithTag("enter-full-screen").assertIsDisplayed()
            val fullButton = app.onNodeWithTag("enter-full-screen").fetchSemanticsNode().boundsInRoot
            val closeButton = app.onNodeWithTag("close-session").fetchSemanticsNode().boundsInRoot
            assertTrue(
                "Expected full-screen button ($fullButton) left of close button ($closeButton)",
                fullButton.right <= closeButton.left,
            )

            // Quick disconnect asks before ending the session.
            app.onNodeWithTag("close-session").performClick()
            waitFor("confirm-disconnect")
            app.onNodeWithTag("cancel-disconnect").performClick()
            waitForFullScreen(false)

            // Opening and closing the More sheet must not change the default non-full-screen state.
            app.onNodeWithTag("more-menu").performClick()
            app.onNodeWithTag("session-details").performClick()
            app.onNodeWithTag("more-back").performClick()
            closeMoreSheet()
            waitForFullScreen(false)

            // Entering full screen hides the toolbar and puts Exit Full Screen on the control strip.
            app.onNodeWithTag("enter-full-screen").performClick()
            waitForFullScreen(true)
            app.onAllNodesWithTag("session-toolbar").assertCountEquals(0)
            waitFor("exit-full-screen")
            app.onAllNodesWithTag("enter-full-screen").assertCountEquals(0)
            val activeModel = ViewModelProvider(app.activity)[ConnectionModel::class.java]
            assertEquals(true, activeModel.active?.preferences?.fullScreen)
            assertEquals(true, SessionPreferences.load(activeModel.getApplication()).fullScreen)

            app.onNodeWithTag("more-menu").performClick()
            app.onNodeWithTag("session-details").performClick()
            app.onNodeWithTag("more-back").performClick()
            closeMoreSheet()
            waitForFullScreen(true)
            app.onNodeWithTag("exit-full-screen").assertIsDisplayed()

            // The picture keeps its geometry across full-screen changes, so leaving full screen
            // preserves the current zoom instead of resetting to Fit.
            pinchOut()
            waitForEnabled("scale-to-fit")
            app.onNodeWithTag("exit-full-screen").performClick()
            waitForFullScreen(false)
            waitFor("enter-full-screen")
            waitForEnabled("scale-to-fit")
            app.onAllNodesWithTag("exit-full-screen").assertCountEquals(0)
            app.onNodeWithTag("scale-to-fit").performClick()
            waitForDisabled("scale-to-fit")
            assertEquals(false, SessionPreferences.load(activeModel.getApplication()).fullScreen)

            app.onNodeWithTag("close-session").performClick()
            app.onNodeWithTag("confirm-disconnect").performClick()
            waitFor("computer-library")
            peer.get(5, TimeUnit.SECONDS)
        }
    }

    @Config(sdk = [36, 37])
    @Test fun fullScreenQuickDisconnectConfirmsAndCancelKeepsFullScreen() {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { listener ->
            listener.soTimeout = 15_000
            val peer = CompletableFuture.runAsync {
                listener.accept().use { socket ->
                    socket.soTimeout = 15_000
                    val mac = ScriptedMac(offerSelect = true)
                    mac.handshake(socket)
                    mac.sendFrame()
                    while (socket.getInputStream().read() != -1) { /* Drain until the viewer closes. */ }
                }
            }
            app.onNodeWithTag("add-computer").performClick()
            app.onNodeWithTag("computer-name").performTextInput("Full screen close desktop")
            app.onNodeWithTag("computer-host").performTextInput("localhost")
            app.onNodeWithTag("computer-port").performScrollTo().performTextReplacement(listener.localPort.toString())
            app.onNodeWithTag("save-computer").performClick()
            waitFor("computer-library")
            waitForText("Full screen close desktop")
            app.onNodeWithText("Full screen close desktop").performClick()
            waitFor("login-account")
            app.onNodeWithTag("login-account").performTextInput("dev")
            app.onNodeWithTag("login-password").performTextInput("test-only")
            app.onNodeWithTag("login-submit").performClick()
            waitFor("session-ask")
            app.onNodeWithTag("session-ask").performClick()
            waitFor("remote-display")
            expandControls()
            waitForFullScreen(false)
            app.onNodeWithTag("enter-full-screen").performClick()
            waitForFullScreen(true)
            app.onAllNodesWithTag("session-toolbar").assertCountEquals(0)
            waitFor("exit-full-screen")
            waitFor("full-screen-close")
            app.onNodeWithTag("exit-full-screen").assertIsDisplayed()
            app.onNodeWithTag("full-screen-close").assertIsDisplayed()

            // The full-screen X shares the disconnect confirmation and does not force-disconnect.
            app.onNodeWithTag("full-screen-close").performClick()
            waitFor("confirm-disconnect")
            app.onNodeWithTag("cancel-disconnect").assertIsDisplayed().performClick()
            waitUntilGone("confirm-disconnect")
            waitForFullScreen(true)
            app.onAllNodesWithTag("session-toolbar").assertCountEquals(0)
            app.onNodeWithTag("exit-full-screen").assertIsDisplayed()

            // Reopening and confirming from the same full-screen X ends the session back to the library.
            app.onNodeWithTag("full-screen-close").performClick()
            waitFor("confirm-disconnect")
            app.onNodeWithTag("confirm-disconnect").performClick()
            waitFor("computer-library")
            peer.get(5, TimeUnit.SECONDS)
        }
    }

    @Config(sdk = [36, 37], qualifiers = "w320dp-h640dp")
    @Test fun narrowFullScreenControlStripKeepsEveryActionInsideBounds() {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { listener ->
            listener.soTimeout = 15_000
            val peer = CompletableFuture.runAsync {
                listener.accept().use { socket ->
                    socket.soTimeout = 15_000
                    val mac = ScriptedMac(offerSelect = true)
                    mac.handshake(socket)
                    mac.sendFrame()
                    while (socket.getInputStream().read() != -1) { /* Drain until the viewer closes. */ }
                }
            }
            app.onNodeWithTag("add-computer").performClick()
            app.onNodeWithTag("computer-name").performTextInput("Narrow desktop")
            app.onNodeWithTag("computer-host").performTextInput("localhost")
            app.onNodeWithTag("computer-port").performScrollTo().performTextReplacement(listener.localPort.toString())
            app.onNodeWithTag("save-computer").performClick()
            waitFor("computer-library")
            waitForText("Narrow desktop")
            app.onNodeWithText("Narrow desktop").performClick()
            waitFor("login-account")
            app.onNodeWithTag("login-account").performTextInput("dev")
            app.onNodeWithTag("login-password").performTextInput("test-only")
            app.onNodeWithTag("login-submit").performClick()
            waitFor("session-ask")
            app.onNodeWithTag("session-ask").performClick()
            waitFor("remote-display")
            expandControls()
            waitForFullScreen(false)
            app.onNodeWithTag("enter-full-screen").performClick()
            waitForFullScreen(true)
            waitFor("exit-full-screen")
            waitFor("full-screen-close")

            val display = app.onNodeWithTag("remote-display").fetchSemanticsNode().boundsInRoot
            val density = app.activity.resources.displayMetrics.density
            assertTrue("expected narrow 320dp display, was ${display.width / density}dp",
                display.width / density <= 321f)
            val strip = app.onNodeWithTag("control-strip").fetchSemanticsNode().boundsInRoot
            assertTrue("control strip out of display: $strip vs $display",
                strip.left >= display.left - 0.5f && strip.right <= display.right + 0.5f &&
                    strip.top >= display.top - 0.5f && strip.bottom <= display.bottom + 0.5f)
            for (tag in listOf("paste-text", "scale-to-fit", "more-menu", "exit-full-screen", "full-screen-close")) {
                val node = app.onNodeWithTag(tag)
                node.performScrollTo()
                node.assertIsDisplayed()
                val bounds = node.fetchSemanticsNode().boundsInRoot
                assertTrue("$tag out of control strip: $bounds vs $strip",
                    bounds.left >= strip.left - 0.5f && bounds.right <= strip.right + 0.5f &&
                        bounds.top >= strip.top - 0.5f && bounds.bottom <= strip.bottom + 0.5f)
                assertTrue("$tag out of display: $bounds vs $display",
                    bounds.left >= display.left - 0.5f && bounds.right <= display.right + 0.5f &&
                        bounds.top >= display.top - 0.5f && bounds.bottom <= display.bottom + 0.5f)
            }

            app.onNodeWithTag("full-screen-close").performClick()
            waitFor("confirm-disconnect")
            app.onNodeWithTag("confirm-disconnect").performClick()
            waitFor("computer-library")
            peer.get(5, TimeUnit.SECONDS)
        }
    }

    @Config(sdk = [36, 37])
    @Test fun libraryCardsRenderWithAndWithoutThumbnailAndKeepTheirActionsMenu() {
        val plainId = "previewless-card"
        val thumbId = "thumbnail-card"
        val jpeg = java.util.Base64.getDecoder().decode(
            "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAoHBwgHBgoICAgLCgoLDhgQDg0NDh0VFhEYIx8lJCIfIiEmKzcvJik0KSEiMEExNDk7Pj4+JS5ESUM8SDc9Pjv/2wBDAQoLCw4NDhwQEBw7KCIoOzs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozv/wAARCAAIAAgDASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwDOooor7I+ZP//Z",
        )
        app.runOnIdle {
            ComputerStore(app.activity).use { store ->
                store.save(SavedComputer(Computer(id = plainId, name = "Previewless Mac", host = "192.0.2.20")), null)
                store.save(SavedComputer(Computer(id = thumbId, name = "Thumbnail Mac", host = "192.0.2.21")), null)
            }
            saveThumbnail(app.activity, thumbId, jpeg)
            LibraryUpdates.notifyChanged()
        }
        waitFor("computer-$plainId")
        app.onNodeWithTag("computer-library").performScrollToNode(hasTestTag("computer-$plainId"))
        app.onNodeWithTag("computer-$plainId").assertIsDisplayed()
        app.onAllNodes(hasTestTag("thumbnail-$plainId"), useUnmergedTree = true).assertCountEquals(0)

        // The top-right menu stays usable on the default artwork card.
        app.onNodeWithTag("computer-actions-$plainId", useUnmergedTree = true).performClick()
        waitFor("connect-$plainId")
        waitFor("edit-$plainId")
        waitFor("delete-$plainId")
        app.onNodeWithTag("delete-$plainId").assertIsDisplayed().performClick()
        waitFor("library-confirm")
        app.onNodeWithTag("library-cancel").assertIsDisplayed().performClick()
        waitUntilGone("library-confirm")

        // The saved JPEG fills the card preview edge to edge, and the menu opens edit.
        app.onNodeWithTag("computer-library").performScrollToNode(hasTestTag("computer-$thumbId"))
        app.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            app.onAllNodes(hasTestTag("thumbnail-$thumbId"), useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        app.onNodeWithTag("computer-$thumbId").assertIsDisplayed()
        val card = app.onNodeWithTag("computer-$thumbId").fetchSemanticsNode().boundsInRoot
        val thumbnail = app.onAllNodes(hasTestTag("thumbnail-$thumbId"), useUnmergedTree = true)
            .fetchSemanticsNodes().single().boundsInRoot
        assertEquals(card.left, thumbnail.left, 1f)
        assertEquals(card.right, thumbnail.right, 1f)
        assertEquals(card.top, thumbnail.top, 1f)
        assertEquals(thumbnail.width / 1.6f, thumbnail.height, 2f)

        app.onNodeWithTag("computer-actions-$thumbId", useUnmergedTree = true).performClick()
        waitFor("edit-$thumbId")
        app.onNodeWithTag("edit-$thumbId").assertIsDisplayed().performClick()
        waitFor("cancel-edit")
        app.onNodeWithTag("cancel-edit").performClick()
        waitUntilGone("cancel-edit")
        waitFor("computer-$thumbId")
    }

    private fun pinchOut() {
        app.onNodeWithTag("remote-display").performTouchInput {
            val cx = width / 2f
            val cy = height / 2f
            pinch(
                start0 = Offset(cx - width * 0.08f, cy),
                end0 = Offset(cx - width * 0.36f, cy),
                start1 = Offset(cx + width * 0.08f, cy),
                end1 = Offset(cx + width * 0.36f, cy),
            )
        }
    }

    @Config(sdk = [36, 37])
    @Test fun zoomLivesInPinchAndFitAppearsOnlyAfterLeavingFit() {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { listener ->
            listener.soTimeout = 15_000
            val peer = CompletableFuture.runAsync {
                listener.accept().use { socket ->
                    socket.soTimeout = 15_000
                    val mac = ScriptedMac(offerSelect = true)
                    mac.handshake(socket)
                    mac.sendFrame()
                    while (socket.getInputStream().read() != -1) { /* Drain until the viewer closes. */ }
                }
            }
            app.onNodeWithTag("add-computer").performClick()
            app.onNodeWithTag("computer-name").performTextInput("Zoom desktop")
            app.onNodeWithTag("computer-host").performTextInput("localhost")
            app.onNodeWithTag("computer-port").performScrollTo().performTextReplacement(listener.localPort.toString())
            app.onNodeWithTag("mode-standard").performScrollTo().performClick()
            app.onNodeWithTag("save-computer").performClick()
            waitFor("computer-library")
            waitForText("Zoom desktop")
            app.onNodeWithText("Zoom desktop").performClick()
            waitFor("login-account")
            app.onNodeWithTag("login-account").performTextInput("dev")
            app.onNodeWithTag("login-password").performTextInput("test-only")
            app.onNodeWithTag("login-submit").performClick()
            waitFor("session-ask")
            app.onNodeWithTag("session-ask").performClick()
            waitFor("remote-display")
            expandControls()

            // Zoom controls no longer live in More; Fit stays visible on the strip and is disabled while at Fit.
            app.onNodeWithTag("scale-to-fit").assertIsDisplayed().assertIsNotEnabled()
            app.onNodeWithTag("more-menu").performClick()
            app.onAllNodesWithTag("more-display").assertCountEquals(0)
            app.onAllNodesWithTag("actual-size").assertCountEquals(0)
            closeMoreSheet()

            // Pinching out leaves Fit and enables the Fit button on the strip.
            pinchOut()
            waitForEnabled("scale-to-fit")

            // Entering and leaving full screen keep the current zoom; only Fit resets the scale.
            app.onNodeWithTag("enter-full-screen").performClick()
            waitForFullScreen(true)
            waitForEnabled("scale-to-fit")
            waitFor("exit-full-screen")
            app.onNodeWithTag("scale-to-fit").performClick()
            waitForDisabled("scale-to-fit")
            pinchOut()
            waitForEnabled("scale-to-fit")
            app.onNodeWithTag("exit-full-screen").performClick()
            waitForFullScreen(false)
            waitFor("enter-full-screen")
            waitForEnabled("scale-to-fit")

            // Tapping Fit animates back to Fit and disables it.
            app.onNodeWithTag("scale-to-fit").performClick()
            waitForDisabled("scale-to-fit")
            app.onNodeWithTag("scale-to-fit").assertIsDisplayed()
            app.onNodeWithTag("close-session").performClick()
            app.onNodeWithTag("confirm-disconnect").performClick()
            waitFor("computer-library")
            peer.get(5, TimeUnit.SECONDS)
        }
    }

    @Config(sdk = [36, 37])
    @Test fun controlStripAndKeyboardPanelAnimateWithTheRemoteResize() {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { listener ->
            listener.soTimeout = 15_000
            val peer = CompletableFuture.runAsync {
                listener.accept().use { socket ->
                    socket.soTimeout = 15_000
                    val mac = ScriptedMac(offerSelect = true)
                    mac.handshake(socket)
                    mac.sendFrame()
                    while (socket.getInputStream().read() != -1) { /* Drain until the viewer closes. */ }
                }
            }
            app.onNodeWithTag("add-computer").performClick()
            app.onNodeWithTag("computer-name").performTextInput("Animated desktop")
            app.onNodeWithTag("computer-host").performTextInput("localhost")
            app.onNodeWithTag("computer-port").performScrollTo().performTextReplacement(listener.localPort.toString())
            app.onNodeWithTag("mode-standard").performScrollTo().performClick()
            app.onNodeWithTag("save-computer").performClick()
            waitFor("computer-library")
            waitForText("Animated desktop")
            app.onNodeWithText("Animated desktop").performClick()
            waitFor("login-account")
            app.onNodeWithTag("login-account").performTextInput("dev")
            app.onNodeWithTag("login-password").performTextInput("test-only")
            app.onNodeWithTag("login-submit").performClick()
            waitFor("session-ask")
            app.onNodeWithTag("session-ask").performClick()
            waitFor("remote-display")
            expandControls()
            waitForEnabled("input-panel")

            val fullHeight = app.onNodeWithTag("remote-display").fetchSemanticsNode().boundsInRoot.height
            val arrowBefore = app.onNodeWithTag("collapse-controls").fetchSemanticsNode().boundsInRoot
            val content = app.activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
            val imeInsets = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, 120))
                .setVisible(WindowInsetsCompat.Type.ime(), true)
                .build()
            ViewCompat.dispatchApplyWindowInsets(content, imeInsets)
            app.waitForIdle()
            val arrowWithIme = app.onNodeWithTag("collapse-controls").fetchSemanticsNode().boundsInRoot
            assertEquals(arrowBefore.right, arrowWithIme.right, 0.5f)
            assertEquals(arrowBefore.left, arrowWithIme.left, 0.5f)
            ViewCompat.dispatchApplyWindowInsets(
                content,
                WindowInsetsCompat.Builder()
                    .setInsets(WindowInsetsCompat.Type.ime(), Insets.NONE)
                    .setVisible(WindowInsetsCompat.Type.ime(), false)
                    .build(),
            )
            app.waitForIdle()
            app.mainClock.autoAdvance = false

            // Collapsing and expanding the strip keeps the outgoing/incoming bar alive mid-transition.
            app.onNodeWithTag("collapse-controls").performClick()
            app.mainClock.advanceTimeByFrame()
            app.mainClock.advanceTimeBy(80)
            app.onAllNodesWithTag("control-strip").assertCountEquals(1)
            app.mainClock.advanceTimeBy(600)
            app.onAllNodesWithTag("control-strip").assertCountEquals(0)
            app.onNodeWithTag("expand-controls").performClick()
            app.mainClock.advanceTimeByFrame()
            app.mainClock.advanceTimeBy(80)
            app.onAllNodesWithTag("control-strip").assertCountEquals(1)
            app.mainClock.advanceTimeBy(600)

            // The keyboard accessory bar grows in and the picture follows it frame by frame.
            app.onNodeWithTag("input-panel").performClick()
            app.mainClock.advanceTimeByFrame()
            app.mainClock.advanceTimeBy(80)
            val opening = app.onNodeWithTag("remote-display").fetchSemanticsNode().boundsInRoot.height
            app.mainClock.advanceTimeBy(600)
            val keyboardHeight = app.onNodeWithTag("remote-display").fetchSemanticsNode().boundsInRoot.height
            assert(opening < fullHeight) { "remote display should shrink mid-animation, was $opening/$fullHeight" }
            assert(opening > keyboardHeight) { "remote display should keep shrinking after 80ms: $opening -> $keyboardHeight" }
            app.onNodeWithTag("hide-keyboard").performClick()
            app.mainClock.advanceTimeByFrame()
            app.mainClock.advanceTimeBy(80)
            val closing = app.onNodeWithTag("remote-display").fetchSemanticsNode().boundsInRoot.height
            assert(closing > keyboardHeight && closing < fullHeight) {
                "remote display should grow mid-animation: $keyboardHeight -> $closing -> $fullHeight"
            }
            app.mainClock.advanceTimeBy(600)
            val settled = app.onNodeWithTag("remote-display").fetchSemanticsNode().boundsInRoot.height
            assertEquals(fullHeight, settled, 0.5f)
            app.onNodeWithTag("control-strip").assertIsDisplayed()
            app.mainClock.autoAdvance = true

            app.onNodeWithTag("close-session").performClick()
            app.onNodeWithTag("confirm-disconnect").performClick()
            waitFor("computer-library")
            peer.get(5, TimeUnit.SECONDS)
        }
    }

    @Config(sdk = [36, 37])
    @Test fun theLastFullScreenChoiceIsRestoredByTheNextSession() {
        ServerSocket(0, 2, InetAddress.getLoopbackAddress()).use { listener ->
            listener.soTimeout = 15_000
            val peer = CompletableFuture.runAsync {
                repeat(2) {
                    listener.accept().use { socket ->
                        socket.soTimeout = 15_000
                        val mac = ScriptedMac(offerSelect = true)
                        mac.handshake(socket)
                        mac.sendFrame()
                        while (socket.getInputStream().read() != -1) { /* Drain until the viewer closes. */ }
                    }
                }
            }
            app.onNodeWithTag("add-computer").performClick()
            app.onNodeWithTag("computer-name").performTextInput("Remember full screen")
            app.onNodeWithTag("computer-host").performTextInput("localhost")
            app.onNodeWithTag("computer-port").performScrollTo().performTextReplacement(listener.localPort.toString())
            app.onNodeWithTag("mode-standard").performScrollTo().performClick()
            app.onNodeWithTag("save-computer").performClick()
            waitFor("computer-library")
            waitForText("Remember full screen")

            fun connect() {
                val model = ViewModelProvider(app.activity)[ConnectionModel::class.java]
                app.waitUntil(10_000) {
                    // The saved card stays non-clickable for a short closing window after disconnect.
                    shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(250))
                    model.closingComputerIds.isEmpty()
                }
                app.onNodeWithText("Remember full screen").performClick()
                waitFor("login-account")
                app.onNodeWithTag("login-account").performTextInput("dev")
                app.onNodeWithTag("login-password").performTextInput("test-only")
                app.onNodeWithTag("login-submit").performClick()
                waitFor("session-ask")
                app.onNodeWithTag("session-ask").performClick()
                waitFor("remote-display")
                expandControls()
            }

            connect()
            waitForFullScreen(false)
            app.onNodeWithTag("enter-full-screen").performClick()
            waitForFullScreen(true)
            app.onNodeWithTag("full-screen-close").performClick()
            waitFor("confirm-disconnect")
            app.onNodeWithTag("confirm-disconnect").performClick()
            waitFor("computer-library")

            connect()
            waitForFullScreen(true)
            waitFor("exit-full-screen")
            app.onAllNodesWithTag("session-toolbar").assertCountEquals(0)
            app.onNodeWithTag("exit-full-screen").performClick()
            waitForFullScreen(false)
            app.onNodeWithTag("close-session").performClick()
            waitFor("confirm-disconnect")
            app.onNodeWithTag("confirm-disconnect").performClick()
            waitFor("computer-library")
            peer.get(10, TimeUnit.SECONDS)
        }
    }

    private fun waitForFullScreen(enabled: Boolean) {
        app.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            val exit = app.onAllNodes(hasTestTag("exit-full-screen")).fetchSemanticsNodes().isNotEmpty()
            val enter = app.onAllNodes(hasTestTag("enter-full-screen")).fetchSemanticsNodes().isNotEmpty()
            if (enabled) exit && !enter else enter && !exit
        }
    }

    @Config(sdk = [36, 37])
    @Test fun aHighPerformanceSessionNegotiatesAndShowsItsSurface() {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { listener ->
            listener.soTimeout = 15_000
            val peer = CompletableFuture.runAsync {
                listener.accept().use { socket ->
                    socket.soTimeout = 15_000
                    val mac = ScriptedMac(offerSelect = true, highPerformance = true)
                    mac.handshake(socket)
                    mac.sendFrame()
                    // The viewer asks for a virtual display; echo it as the Mac's layout.
                    val config = mac.nextMessage(0x1d)
                    val pixelW = java.nio.ByteBuffer.wrap(config, 12 + 0x9c, 4).int
                    val pixelH = java.nio.ByteBuffer.wrap(config, 12 + 0x9c + 4, 4).int
                    mac.sendMediaPorts(audio = 61_010, video = 61_011)
                    mac.sendLayout(pixelW, pixelH)
                    mac.sendRawPixel()
                    mac.readMediaOffer()
                    mac.sendMediaAnswer(videoLegs = 1)
                    while (socket.getInputStream().read() != -1) { /* Drain until the viewer closes. */ }
                }
            }
            app.onNodeWithTag("add-computer").performClick()
            app.onNodeWithTag("computer-name").performTextInput("HP desktop")
            app.onNodeWithTag("computer-host").performTextInput("localhost")
            app.onNodeWithTag("computer-port").performScrollTo().performTextReplacement(listener.localPort.toString())
            app.onNodeWithTag("save-computer").performClick()
            waitFor("computer-library")
            waitForText("HP desktop")
            app.onNodeWithText("HP desktop").performClick()
            waitFor("login-account")
            app.onNodeWithTag("login-account").performTextInput("dev")
            app.onNodeWithTag("login-password").performTextInput("test-only")
            app.onNodeWithTag("login-submit").performClick()
            waitFor("session-ask")
            app.onNodeWithTag("session-ask").performClick()
            val model = ViewModelProvider(app.activity)[ConnectionModel::class.java]
            app.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                model.active?.session?.mediaAnswered() == true
            }
            // Until the first High Performance picture decodes, the connecting screen stays up.
            // The desktop surface stays mounted behind it so the decoder can produce that frame,
            // but its controls and semantics are hidden until the session is live.
            app.onAllNodesWithTag("starting-high-performance").assertCountEquals(1)
            app.onAllNodes(hasTestTag("remote-display")).assertCountEquals(0)
            app.onAllNodes(hasTestTag("high-performance-surface")).assertCountEquals(0)
            app.runOnIdle {
                model.active!!.session.decoded(
                    0,
                    HevcPicture(
                        nalUnits = emptyList(),
                        timestamp = 1L,
                        ssrc = 1L,
                        isKeyframe = true,
                        isRefresh = false,
                        wantsAcknowledgement = false,
                    ),
                )
            }
            waitFor("high-performance-surface")
            app.onAllNodesWithTag("starting-high-performance").assertCountEquals(0)
            expandControls()
            app.onNodeWithTag("more-menu").performClick()
            app.onAllNodesWithTag("toggle-high-performance").assertCountEquals(0)
            app.onAllNodesWithTag("more-display").assertCountEquals(0)
            app.onAllNodesWithTag("more-input").assertCountEquals(0)
            app.onAllNodesWithTag("all-displays").assertCountEquals(0)
            app.onAllNodesWithTag("display-0").assertCountEquals(0)
            app.onAllNodesWithTag("display-1").assertCountEquals(0)
            // High Performance has the audio icon and HDR, but no curtain shortcut.
            waitFor("audio-toggle")
            waitFor("high-dynamic-range")
            app.onAllNodesWithTag("curtain-mode").assertCountEquals(0)
            app.onNodeWithTag("audio-toggle").assertContentDescriptionContains("静音")
            app.onNodeWithTag("audio-toggle").performClick()
            assertTrue(model.active?.isAudioMuted() == true)
            app.onNodeWithTag("audio-toggle").assertContentDescriptionContains("取消静音")
            app.onNodeWithTag("audio-toggle").performClick()
            assertTrue(model.active?.isAudioMuted() == false)
            app.onNodeWithTag("audio-toggle").assertContentDescriptionContains("静音")
            // Curtain is only offered in Standard mode, shown as unavailable in Details.
            app.onNodeWithTag("session-details").performClick()
            waitFor("details-curtain")
            waitForText("仅标准模式可用")
            app.onNodeWithTag("more-back").performClick()
            closeMoreSheet()
            app.onNodeWithTag("close-session").performClick()
            app.onNodeWithTag("confirm-disconnect").performClick()
            waitFor("computer-library")
            peer.get(10, TimeUnit.SECONDS)
        }
    }

    @Test fun missingSshAccountIsAskedBeforeConnectingAndFailureAllowsDirectRetry() {
        val port = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        app.onNodeWithTag("add-computer").performClick()
        app.onNodeWithTag("computer-name").performTextInput("Tunnel test")
        app.onNodeWithTag("computer-host").performTextInput("localhost")
        app.onNodeWithTag("computer-tunnel").performScrollTo().performClick()
        app.onNodeWithTag("tunnel-port").performScrollTo().performTextReplacement("65536")
        app.onNodeWithTag("save-computer").assertIsNotEnabled()
        app.onNodeWithTag("tunnel-port").performTextReplacement(port.toString())
        app.onNodeWithTag("save-computer").assertIsEnabled()
        app.onNodeWithTag("save-computer").performClick()
        waitFor("computer-library")
        waitForText("Tunnel test")
        app.onNodeWithText("Tunnel test").performClick()
        waitFor("login-account")
        app.onNodeWithTag("login-account").performTextInput("dev")
        app.onNodeWithTag("login-password").performTextInput("test-only")
        app.onNodeWithTag("login-submit").performClick()
        waitFor("ssh-error")
        app.onNodeWithTag("retry-without-tunnel").assertIsEnabled()
        app.onNodeWithTag("cancel-connection").performClick()
        waitFor("computer-library")
    }

    @Config(sdk = [36, 37])
    @Test fun theLauncherOpensTheEditorAndSavesAValidAddress() {
        app.onNodeWithTag("add-computer").assertIsDisplayed().performClick()
        app.onNodeWithTag("save-computer").assertIsNotEnabled()
        app.onNodeWithTag("computer-name").performTextInput("Saved display")
        app.onNodeWithTag("computer-host").performTextInput("192.0.2.10")
        app.onNodeWithTag("computer-port").performScrollTo().performTextReplacement("65536")
        app.onNodeWithTag("save-computer").assertIsNotEnabled()
        app.onNodeWithTag("computer-port").performTextReplacement("5900")
        app.onNodeWithTag("save-computer").assertIsEnabled().performClick()
        waitFor("computer-library")
        app.onNodeWithTag("computer-library").performScrollToNode(hasText("Saved display"))
        app.onNodeWithText("Saved display").assertIsDisplayed()
    }
}
