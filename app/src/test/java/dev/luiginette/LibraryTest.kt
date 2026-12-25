// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette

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
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import dev.luiginette.library.ComputerStore
import dev.luiginette.media.HevcPicture
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import dev.luiginette.session.ScriptedMac
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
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
            app.onNodeWithTag("more-menu").performClick()
            app.onNodeWithTag("more-clipboard").performClick()
            app.onNodeWithTag("open-files").performScrollTo().performClick()
            app.onNodeWithTag("sftp-sign-in").performScrollTo().assertIsEnabled()
            app.onNodeWithTag("more-back").performClick()
            app.onNodeWithTag("more-back").performClick()
            waitForEnabled("keyboard-shortcuts")
            app.onNodeWithTag("keyboard-shortcuts").performClick()
            app.onNodeWithTag("shortcut-system-spotlight")
                .assertIsDisplayed()
                .assertContentDescriptionContains("聚焦搜索", substring = true)
            app.onNodeWithTag("more-back").performClick()
            app.onNodeWithTag("session-details").performScrollTo().performClick()
            app.onNodeWithTag("more-back").performClick()
            app.onNodeWithTag("disconnect").performClick()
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
            var saved: dev.luiginette.library.SavedComputer? = null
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
            // A new session follows the reference default and does not start full screen.
            waitForFullScreen(false)
            waitFor("session-toolbar")
            app.onNodeWithTag("close-session").assertIsDisplayed()
            app.onNodeWithTag("enter-full-screen").assertIsDisplayed()

            // Quick disconnect asks before ending the session.
            app.onNodeWithTag("close-session").performClick()
            waitFor("confirm-disconnect")
            app.onNodeWithTag("cancel-disconnect").performClick()
            waitForFullScreen(false)

            // Opening and closing the More sheet must not change the default non-full-screen state.
            app.onNodeWithTag("more-menu").performClick()
            app.onNodeWithTag("session-details").performScrollTo().performClick()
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
            app.onNodeWithTag("session-details").performScrollTo().performClick()
            app.onNodeWithTag("more-back").performClick()
            closeMoreSheet()
            waitForFullScreen(true)
            app.onNodeWithTag("exit-full-screen").assertIsDisplayed()

            // Zooming in full screen and then leaving it returns to the standard Fit view.
            app.onNodeWithTag("more-menu").performClick()
            app.onNodeWithTag("more-display").performClick()
            app.onNodeWithTag("actual-size").performScrollTo().performClick()
            waitUntilGone("actual-size")
            waitFor("scale-to-fit")
            app.onNodeWithTag("exit-full-screen").performClick()
            waitForFullScreen(false)
            waitFor("enter-full-screen")
            waitUntilGone("scale-to-fit")
            app.onAllNodesWithTag("exit-full-screen").assertCountEquals(0)
            assertEquals(false, SessionPreferences.load(activeModel.getApplication()).fullScreen)

            app.onNodeWithTag("more-menu").performClick()
            app.onNodeWithTag("disconnect").performClick()
            app.onNodeWithTag("confirm-disconnect").performClick()
            waitFor("computer-library")
            peer.get(5, TimeUnit.SECONDS)
        }
    }

    @Config(sdk = [36, 37])
    @Test fun zoomLivesInMoreAndFitAppearsOnlyAfterLeavingFit() {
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

            // Both zoom actions live in More; the strip stays clean while Fit is active.
            app.onAllNodesWithTag("actual-size").assertCountEquals(0)
            app.onAllNodesWithTag("scale-to-fit").assertCountEquals(0)
            app.onNodeWithTag("more-menu").performClick()
            app.onNodeWithTag("more-display").performClick()
            app.onNodeWithTag("scale-to-fit").performScrollTo().assertIsNotEnabled()
            app.onNodeWithTag("actual-size").performScrollTo().performClick()
            waitUntilGone("actual-size")
            waitFor("scale-to-fit")

            // Entering full screen keeps the current zoom; only leaving full screen resets it.
            app.onNodeWithTag("enter-full-screen").performClick()
            waitForFullScreen(true)
            waitFor("scale-to-fit")
            waitFor("exit-full-screen")
            app.onNodeWithTag("scale-to-fit").performClick()
            waitUntilGone("scale-to-fit")
            app.onNodeWithTag("exit-full-screen").performClick()
            waitForFullScreen(false)
            waitFor("enter-full-screen")

            // Leaving Fit reveals the contextual Fit button; tapping it returns to Fit and hides it.
            app.onNodeWithTag("more-menu").performClick()
            app.onNodeWithTag("more-display").performClick()
            app.onNodeWithTag("actual-size").performScrollTo().performClick()
            waitUntilGone("actual-size")
            waitFor("scale-to-fit")
            app.mainClock.autoAdvance = false
            app.onNodeWithTag("scale-to-fit").performClick()
            app.mainClock.advanceTimeByFrame()
            app.mainClock.advanceTimeBy(80)
            app.onAllNodesWithTag("scale-to-fit").assertCountEquals(1)
            app.mainClock.advanceTimeBy(600)
            app.onAllNodesWithTag("scale-to-fit").assertCountEquals(0)
            app.mainClock.autoAdvance = true
            app.onNodeWithTag("more-menu").performClick()
            app.onNodeWithTag("disconnect").performClick()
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
            app.onNodeWithTag("expand-controls").performClick()
            app.mainClock.advanceTimeByFrame()
            app.mainClock.advanceTimeBy(600)
            app.mainClock.autoAdvance = true

            app.onNodeWithTag("more-menu").performClick()
            app.onNodeWithTag("disconnect").performClick()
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
                app.onNodeWithText("Remember full screen").performClick()
                waitFor("login-account")
                app.onNodeWithTag("login-account").performTextInput("dev")
                app.onNodeWithTag("login-password").performTextInput("test-only")
                app.onNodeWithTag("login-submit").performClick()
                waitFor("session-ask")
                app.onNodeWithTag("session-ask").performClick()
                waitFor("remote-display")
            }

            connect()
            waitForFullScreen(false)
            app.onNodeWithTag("enter-full-screen").performClick()
            waitForFullScreen(true)
            app.onNodeWithTag("more-menu").performClick()
            app.onNodeWithTag("disconnect").performClick()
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
            app.onNodeWithTag("more-menu").performClick()
            app.onAllNodesWithTag("toggle-high-performance").assertCountEquals(0)
            app.onNodeWithTag("more-display").performClick()
            app.onAllNodesWithTag("all-displays").assertCountEquals(0)
            app.onAllNodesWithTag("display-0").assertCountEquals(0)
            app.onAllNodesWithTag("display-1").assertCountEquals(0)
            app.onNodeWithTag("more-back").performClick()
            app.onNodeWithTag("more-input").assertIsDisplayed()
            app.onNodeWithTag("disconnect").performClick()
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
