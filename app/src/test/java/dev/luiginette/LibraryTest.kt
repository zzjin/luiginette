// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette

import android.os.Looper
import android.view.WindowManager
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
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
            app.onNodeWithTag("open-files").performScrollTo().performClick()
            app.onNodeWithTag("sftp-sign-in").performScrollTo().assertIsEnabled()
            app.onNodeWithTag("close-files").performClick()
            app.onNodeWithTag("more-menu").performClick()
            app.onNodeWithTag("session-details").performScrollTo().performClick()
            app.onNodeWithTag("close-session-details").performClick()
            app.onNodeWithTag("more-menu").performClick()
            app.onNodeWithTag("disconnect").performScrollTo().performClick()
            app.onNodeWithTag("confirm-disconnect").performClick()
            waitFor("computer-library")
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
            // A new session starts in full screen by default.
            waitForFullScreen(true)

            // Opening and closing a dialog window must not drop the default full screen.
            app.onNodeWithTag("more-menu").performClick()
            app.onNodeWithTag("session-details").performScrollTo().performClick()
            app.onNodeWithTag("close-session-details").performClick()
            waitForFullScreen(true)

            // Leaving full screen stays off across dialogs until toggled back on.
            app.onNodeWithTag("more-menu").performClick()
            app.onNodeWithTag("toggle-full-screen").performScrollTo().performClick()
            waitForFullScreen(false)

            app.onNodeWithTag("more-menu").performClick()
            app.onNodeWithTag("session-details").performScrollTo().performClick()
            app.onNodeWithTag("close-session-details").performClick()
            waitForFullScreen(false)

            app.onNodeWithTag("more-menu").performClick()
            app.onNodeWithTag("toggle-full-screen").performScrollTo().performClick()
            waitForFullScreen(true)

            app.onNodeWithTag("more-menu").performClick()
            app.onNodeWithTag("disconnect").performScrollTo().performClick()
            app.onNodeWithTag("confirm-disconnect").performClick()
            waitFor("computer-library")
            peer.get(5, TimeUnit.SECONDS)
        }
    }

    private fun waitForFullScreen(enabled: Boolean) {
        app.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            val flags = app.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_FULLSCREEN
            (flags != 0) == enabled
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
            app.onNodeWithTag("disconnect").performScrollTo().performClick()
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
