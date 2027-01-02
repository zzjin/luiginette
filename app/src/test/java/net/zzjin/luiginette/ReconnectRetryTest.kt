// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import net.zzjin.luiginette.library.Computer
import net.zzjin.luiginette.media.HevcPicture
import net.zzjin.luiginette.session.HighPerformanceController
import net.zzjin.luiginette.session.ScriptedMac
import net.zzjin.luiginette.session.Stage
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ReconnectRetryTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    @Before fun configureUnmeteredWifi() {
        val context = RuntimeEnvironment.getApplication()
        val cm = context.getSystemService(ConnectivityManager::class.java)!!
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
    }

    private fun waitFor(tag: String) {
        app.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            app.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun freshPorts(): Pair<Int, Int> = DatagramSocket(0).use { a ->
        DatagramSocket(0).use { v -> a.localPort to v.localPort }
    }

    private fun readConfig(mac: ScriptedMac): Pair<Int, Int> {
        val config = mac.nextMessage(0x1d)
        val width = ByteBuffer.wrap(config, 12 + 0x9c, 4).int
        val height = ByteBuffer.wrap(config, 12 + 0x9c + 4, 4).int
        return width to height
    }

    private fun hevcKeyframe() = HevcPicture(
        nalUnits = emptyList(),
        timestamp = 1L,
        ssrc = 1L,
        isKeyframe = true,
        isRefresh = false,
        wantsAcknowledgement = false,
    )

    @Test fun liveHighPerformanceFallbackReconnectsInAutomaticMode() {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { listener ->
            listener.soTimeout = 15_000
            val peer = CompletableFuture.runAsync {
                listener.accept().use { socket ->
                    socket.soTimeout = 15_000
                    val mac = ScriptedMac(highPerformance = true)
                    mac.handshake(socket)
                    mac.sendFrame()
                    val (width, height) = readConfig(mac)
                    val (audio, video) = freshPorts()
                    mac.sendMediaPorts(audio = audio, video = video)
                    mac.sendLayout(width, height)
                    mac.sendRawPixel()
                    mac.readMediaOffer()
                    mac.sendMediaAnswer(videoLegs = 1)

                    // Returning from the background reasserts the displays; the Mac refuses this
                    // reconfigure, which used to reconnect in Standard only.
                    readConfig(mac)
                    val (audio2, video2) = freshPorts()
                    mac.sendMediaPorts(audio = audio2, video = video2)
                    mac.sendLayout(width, height)
                    mac.sendRawPixel()
                    mac.readMediaOffer()
                    mac.sendMediaFailure(kind = 1, subCode = 1)
                    while (socket.getInputStream().read() != -1) { /* Drain until reconnect. */ }
                }
                // The automatic reconnect tries High Performance again on a fresh connection.
                listener.accept().use { socket ->
                    socket.soTimeout = 15_000
                    val mac = ScriptedMac(highPerformance = true)
                    mac.handshake(socket)
                    mac.sendFrame()
                    val (width, height) = readConfig(mac)
                    val (audio, video) = freshPorts()
                    mac.sendMediaPorts(audio = audio, video = video)
                    mac.sendLayout(width, height)
                    mac.sendRawPixel()
                    mac.readMediaOffer()
                    mac.sendMediaAnswer(videoLegs = 1)
                    while (socket.getInputStream().read() != -1) { /* Drain until disconnect. */ }
                }
            }
            val model = ViewModelProvider(app.activity)[ConnectionModel::class.java]
            try {
                app.runOnIdle {
                    model.connect(Computer(name = "Automatic Mac", host = "localhost", port = listener.localPort))
                }
                waitFor("login-account")
                app.onNodeWithTag("login-account").performTextInput("dev")
                app.onNodeWithTag("login-password").performTextInput("test-only")
                app.onNodeWithTag("login-submit").performClick()
                app.waitUntil(10_000) {
                    shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100))
                    model.active?.session?.mediaAnswered() == true
                }
                val first = model.active!!
                app.runOnIdle { first.session.decoded(0, hevcKeyframe()) }
                app.waitUntil(5_000) {
                    shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))
                    first.session.state.value.let {
                        it.stage == Stage.LIVE && it.mediaState == HighPerformanceController.State.STARTED
                    }
                }
                app.runOnIdle { model.visible(false) }
                Thread.sleep(1_100)
                app.runOnIdle { model.visible(true) }
                app.waitUntil(15_000) {
                    shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100))
                    val current = model.active
                    current != null && current !== first
                }
                // The new attempt signs in again (the test computer stores no password).
                waitFor("login-account")
                app.onNodeWithTag("login-account").performTextInput("dev")
                app.onNodeWithTag("login-password").performTextInput("test-only")
                app.onNodeWithTag("login-submit").performClick()
                app.waitUntil(15_000) {
                    shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100))
                    val current = model.active
                    current != null && current !== first && current.session.mediaAnswered()
                }
                app.runOnIdle { model.active!!.session.decoded(0, hevcKeyframe()) }
                app.waitUntil(5_000) {
                    shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))
                    model.active?.session?.state?.value?.let {
                        it.stage == Stage.LIVE &&
                            it.mediaState == HighPerformanceController.State.STARTED &&
                            it.highPerformance && it.mediaError == null
                    } == true
                }
            } finally {
                app.runOnIdle { model.stop() }
                peer.get(10, TimeUnit.SECONDS)
            }
        }
    }

    @Test fun heldByAnotherViewerDuringReconnectRetriesHighPerformanceBeforeFallback() {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { listener ->
            listener.soTimeout = 15_000
            val peer = CompletableFuture.runAsync {
                listener.accept().use { socket ->
                    socket.soTimeout = 15_000
                    val mac = ScriptedMac(highPerformance = true)
                    mac.handshake(socket)
                    mac.sendFrame()
                    val (pixelW, pixelH) = readConfig(mac)
                    val (audioPort, videoPort) = freshPorts()
                    mac.sendMediaPorts(audio = audioPort, video = videoPort)
                    mac.sendLayout(pixelW, pixelH)
                    mac.sendRawPixel()
                    mac.readMediaOffer()
                    // The Mac is still releasing the previous connection's stream.
                    mac.sendMediaFailure(kind = 1, subCode = 1)

                    // The automatic attempt retries High Performance on this same connection.
                    val (retryW, retryH) = readConfig(mac)
                    val (retryAudio, retryVideo) = freshPorts()
                    mac.sendMediaPorts(audio = retryAudio, video = retryVideo)
                    mac.sendLayout(retryW, retryH)
                    mac.sendRawPixel()
                    mac.readMediaOffer()
                    mac.sendMediaAnswer(videoLegs = 1)
                    while (socket.getInputStream().read() != -1) { /* Drain until disconnect. */ }
                }
            }
            val model = ViewModelProvider(app.activity)[ConnectionModel::class.java]
            try {
                app.runOnIdle {
                    model.connect(Computer(name = "Retry Mac", host = "localhost", port = listener.localPort))
                }
                waitFor("login-account")
                app.onNodeWithTag("login-account").performTextInput("dev")
                app.onNodeWithTag("login-password").performTextInput("test-only")
                app.onNodeWithTag("login-submit").performClick()
                app.waitUntil(10_000) {
                    // Advance Robolectric's paused clock so the retry delay elapses.
                    shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(250))
                    model.active?.session?.mediaAnswered() == true
                }
                app.runOnIdle {
                    val attempt = model.active!!
                    val state = attempt.session.state.value
                    assertTrue(state.highPerformance)
                    assertNull(state.mediaError)
                    assertEquals(Stage.STARTING_MEDIA, state.stage)
                    attempt.session.decoded(0, hevcKeyframe())
                }
                waitFor("high-performance-surface")
                app.waitUntil(5_000) {
                    shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))
                    model.active?.session?.state?.value?.let {
                        it.stage == Stage.LIVE &&
                            it.mediaState == HighPerformanceController.State.STARTED &&
                            it.highPerformance && it.mediaError == null
                    } == true
                }
            } finally {
                app.runOnIdle { model.stop() }
                peer.get(10, TimeUnit.SECONDS)
            }
        }
    }
}
