// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import net.zzjin.luiginette.display.DesktopFrame
import net.zzjin.luiginette.interaction.DisplayLimits
import net.zzjin.luiginette.interaction.DisplayZoom
import net.zzjin.luiginette.interaction.VirtualDisplaySizer
import net.zzjin.luiginette.library.Computer
import net.zzjin.luiginette.library.DisplayKind
import net.zzjin.luiginette.media.HevcPicture
import net.zzjin.luiginette.media.MediaNegotiation
import net.zzjin.luiginette.session.Choice
import net.zzjin.luiginette.session.HighPerformanceController
import net.zzjin.luiginette.session.Login
import net.zzjin.luiginette.session.ScriptedMac
import net.zzjin.luiginette.session.SessionObserver
import net.zzjin.luiginette.session.Stage
import net.zzjin.luiginette.session.StandardSession
import net.zzjin.luiginette.session.Timing
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

private fun readFirstMode(configMessage: ByteArray): Triple<Int, Int, Int> {
    val buf = ByteBuffer.wrap(configMessage)
    val count = buf.getShort(6).toInt() and 0xffff
    val pixelW = buf.getInt(12 + 0x9c)
    val pixelH = buf.getInt(12 + 0x9c + 4)
    return Triple(count, pixelW, pixelH)
}

private fun freshPorts(): Pair<Int, Int> = DatagramSocket(0).use { a ->
    DatagramSocket(0).use { v -> a.localPort to v.localPort }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HighPerformanceSizingTest {
    @Before
    fun configureUnmeteredWifi() {
        val app = RuntimeEnvironment.getApplication()
        val cm = app.getSystemService(ConnectivityManager::class.java)!!
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
    }
    private fun observer(onMediaState: (HighPerformanceController.State) -> Unit = {}) =
        object : SessionObserver {
            override suspend fun login() = Login("dev", "test-only".toCharArray())
            override suspend fun choose(choices: Set<Choice>) = Choice.ASK
            override fun frame(frame: DesktopFrame) {}
            override fun mediaState(state: HighPerformanceController.State) = onMediaState(state)
        }

    @Test fun threeXLandscapeUsesRetinaDevicePixelsAndRespectsEightPercentResizeTolerance() = runBlocking {
        withTimeout(10_000) {
            ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { listener ->
                listener.soTimeout = 5_000
                val app = RuntimeEnvironment.getApplication()
                lateinit var hp: HighPerformanceSession
                val session = StandardSession(
                    observer { state ->
                        if (state == HighPerformanceController.State.STARTED) hp.ready()
                    },
                    timing = Timing(inputGraceMs = 0, displayChangeHoldMs = 0),
                )
                val firstConfig = CompletableDeferred<Triple<Int, Int, Int>>()
                val secondConfig = CompletableDeferred<Triple<Int, Int, Int>>()
                coroutineScope {
                    hp = HighPerformanceSession(app, this, Computer(prefersRetina = true, audioEnabled = false), session) {}
                    val peer = async(Dispatchers.IO) {
                        listener.accept().use { socket ->
                            socket.soTimeout = 5_000
                            val mac = ScriptedMac(highPerformance = true)
                            mac.handshake(socket)
                            mac.sendFrame()

                            val first = readFirstMode(mac.nextMessage(0x1d))
                            firstConfig.complete(first)
                            val (audioPort, videoPort) = freshPorts()
                            mac.sendMediaPorts(audio = audioPort, video = videoPort)
                            mac.sendLayout(first.second, first.third)
                            mac.readMediaOffer()
                            mac.sendMediaAnswer(videoLegs = 1)

                            val second = readFirstMode(mac.nextMessage(0x1d))
                            secondConfig.complete(second)
                            while (socket.getInputStream().read() != -1) { /* Drain until disconnect. */ }
                        }
                    }
                    val client = async {
                        session.run(Socket()) { InetSocketAddress(listener.inetAddress, listener.localPort) }
                    }
                    try {
                        session.state.first { it.stage == Stage.LIVE }
                        // 874 × 402 dp on a 3x phone -> 1312 × 604 pt @2x (2624 × 1208 px), not 1748 × 804 @1x.
                        assertTrue(hp.start(874.0, 402.0, deviceScale = 3.0))
                        // Rotate away and back within 8% while negotiation is in flight: pending must clear.
                        hp.resize(402.0, 874.0, deviceScale = 3.0)
                        hp.resize(874.0, 390.0, deviceScale = 3.0)
                        assertEquals(Triple(1, 2624, 1208), firstConfig.await())
                        withTimeout(5_000) {
                            while (!session.mediaAnswered()) delay(20)
                        }
                        // Simulate first decoded frame making mediaState == STARTED -> hp.ready().
                        session.decoded(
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
                        delay(80)
                        assertTrue(!secondConfig.isCompleted)

                        // Minor system-bar height change (~5.5%, within 8%) does not renegotiate.
                        hp.resize(874.0, 380.0, deviceScale = 3.0)
                        delay(80)
                        assertTrue(!secondConfig.isCompleted)

                        // Actual rotation to portrait (402 × 874 dp @ 3x -> 804 × 1748 @1x) renegotiates.
                        hp.resize(402.0, 874.0, deviceScale = 3.0)
                        assertEquals(Triple(1, 804, 1748), secondConfig.await())
                        hp.close()
                        session.disconnect()
                        peer.await()
                    } finally {
                        hp.close()
                        client.cancelAndJoin()
                    }
                }
            }
        }
    }

    @Test fun remoteDisplaysWithoutPhysicalScreensFallsBackTo1440x900Retina() = runBlocking {
        withTimeout(10_000) {
            ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { listener ->
                listener.soTimeout = 5_000
                val app = RuntimeEnvironment.getApplication()
                val session = StandardSession(observer(), timing = Timing(inputGraceMs = 0, displayChangeHoldMs = 0))
                val configSeen = CompletableDeferred<Triple<Int, Int, Int>>()
                coroutineScope {
                    val computer = Computer(
                        displayKind = DisplayKind.REMOTE_DISPLAYS,
                        secondaryDisplay = true,
                        audioEnabled = false,
                    )
                    val hp = HighPerformanceSession(app, this, computer, session) {}
                    val peer = async(Dispatchers.IO) {
                        listener.accept().use { socket ->
                            socket.soTimeout = 5_000
                            val mac = ScriptedMac(highPerformance = true)
                            mac.handshake(socket)
                            // Layout lists only another viewer's dynamic virtual display (screenFlags = 5).
                            mac.sendLayout(1, 1, screenFlags = 5)
                            mac.sendRawPixel()
                            configSeen.complete(readFirstMode(mac.nextMessage(0x1d)))
                            while (socket.getInputStream().read() != -1) { /* Drain until disconnect. */ }
                        }
                    }
                    val client = async {
                        session.run(Socket()) { InetSocketAddress(listener.inetAddress, listener.localPort) }
                    }
                    try {
                        session.state.first { it.stage == Stage.LIVE }
                        assertTrue(hp.start(402.0, 874.0, deviceScale = 3.0, matchRemoteDisplays = true))
                        // 1440 × 900 pt @2x = 2880 × 1800 px (single virtual display), not phone size.
                        assertEquals(Triple(1, 2880, 1800), configSeen.await())
                        hp.close()
                        session.disconnect()
                        peer.await()
                    } finally {
                        hp.close()
                        client.cancelAndJoin()
                    }
                }
            }
        }
    }

    @Test fun displayZoomChangesVirtualDisplaySizeAndMoreSpaceFallsBackWhenRetinaIsCutShort() {
        fun proposal(width: Double, height: Double, deviceScale: Double, zoom: DisplayZoom) =
            requireNotNull(
                VirtualDisplaySizer.proposal(
                    paneWidth = width,
                    paneHeight = height,
                    deviceScale = deviceScale,
                    limits = DisplayLimits.MAC,
                    prefersRetina = true,
                    zoom = zoom,
                )
            ).request

        // 11-inch iPad landscape: Retina at every zoom, held short by the 4K pixel cap.
        val larger = proposal(1210.0, 834.0, 2.0, DisplayZoom.LARGER_TEXT)
        val standard = proposal(1210.0, 834.0, 2.0, DisplayZoom.STANDARD)
        val moreSpace = proposal(1210.0, 834.0, 2.0, DisplayZoom.MORE_SPACE)
        assertEquals(Triple(908, 626, 2), Triple(larger.width, larger.height, larger.scale))
        assertEquals(Triple(1210, 834, 2), Triple(standard.width, standard.height, standard.scale))
        assertEquals(Triple(1568, 1080, 2), Triple(moreSpace.width, moreSpace.height, moreSpace.scale))

        // 13-inch iPad in More Space: Retina cannot span 90% of the requested width under the
        // 4K pixel cap, so the sizer falls back to a 1x display with the full space.
        val wideMoreSpace = proposal(1376.0, 1032.0, 2.0, DisplayZoom.MORE_SPACE)
        assertEquals(Triple(1834, 1376, 1), Triple(wideMoreSpace.width, wideMoreSpace.height, wideMoreSpace.scale))

        // An upright phone gets a 1x display at every zoom.
        val phone = listOf(DisplayZoom.LARGER_TEXT, DisplayZoom.STANDARD, DisplayZoom.MORE_SPACE)
            .map { proposal(402.0, 874.0, 3.0, it) }
        assertEquals(listOf(604, 804, 994), phone.map { it.width })
        assertTrue(phone.all { it.scale == 1 })
    }

    @Test fun pixelSizeCloseEnoughAcceptsExactlyEightPercentAndRejectsOnePixelBeyond() {
        assertTrue(VirtualDisplaySizer.isPixelSizeCloseEnough(920, 920, 1000, 1000))
        assertTrue(VirtualDisplaySizer.isPixelSizeCloseEnough(1000, 1000, 920, 920))
        assertFalse(VirtualDisplaySizer.isPixelSizeCloseEnough(919, 1000, 1000, 1000))
        assertFalse(VirtualDisplaySizer.isPixelSizeCloseEnough(1000, 1000, 919, 919))
        assertFalse(VirtualDisplaySizer.isPixelSizeCloseEnough(920, 1000, 1000, 919))
        assertFalse(VirtualDisplaySizer.isPixelSizeCloseEnough(0, 1000, 1000, 1000))
    }

    @Test fun backgroundReassertReconfiguresTheSameMediaSessionOnTheSameConnection() = runBlocking {
        withTimeout(15_000) {
            ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { listener ->
                listener.soTimeout = 5_000
                val app = RuntimeEnvironment.getApplication()
                lateinit var hp: HighPerformanceSession
                val session = StandardSession(
                    observer { state ->
                        if (state == HighPerformanceController.State.STARTED) hp.ready()
                    },
                    timing = Timing(inputGraceMs = 0, displayChangeHoldMs = 0, silenceMs = 5_000, firstFrameMs = 5_000),
                )
                val firstConfig = CompletableDeferred<Triple<Int, Int, Int>>()
                val secondConfig = CompletableDeferred<Triple<Int, Int, Int>>()
                val firstSession = CompletableDeferred<UUID>()
                val secondSession = CompletableDeferred<UUID>()
                var fallbacks = 0
                coroutineScope {
                    hp = HighPerformanceSession(app, this, Computer(audioEnabled = false), session) { fallbacks++ }
                    val peer = async(Dispatchers.IO) {
                        listener.accept().use { socket ->
                            socket.soTimeout = 5_000
                            val mac = ScriptedMac(highPerformance = true)
                            mac.handshake(socket)
                            mac.sendFrame()

                            val first = readFirstMode(mac.nextMessage(0x1d))
                            firstConfig.complete(first)
                            val (audioPort, videoPort) = freshPorts()
                            mac.sendMediaPorts(audio = audioPort, video = videoPort)
                            mac.sendLayout(first.second, first.third)
                            firstSession.complete(MediaNegotiation.parseOffer(mac.readMediaOffer()).sessionId)
                            mac.sendMediaAnswer(videoLegs = 1)

                            // Returning from the background reasserts the displays on the same socket.
                            val second = readFirstMode(mac.nextMessage(0x1d))
                            secondConfig.complete(second)
                            mac.sendMediaPorts(audio = audioPort, video = videoPort)
                            mac.sendLayout(second.second, second.third)
                            secondSession.complete(MediaNegotiation.parseOffer(mac.readMediaOffer()).sessionId)
                            mac.sendMediaAnswer(videoLegs = 1)
                            while (socket.getInputStream().read() != -1) { /* Drain until disconnect. */ }
                        }
                    }
                    val client = async {
                        session.run(Socket()) { InetSocketAddress(listener.inetAddress, listener.localPort) }
                    }
                    try {
                        session.state.first { it.stage == Stage.LIVE }
                        assertTrue(hp.start(874.0, 402.0, deviceScale = 3.0))
                        assertEquals(Triple(1, 2624, 1208), firstConfig.await())
                        withTimeout(5_000) { while (!session.mediaAnswered()) delay(20) }
                        val picture = HevcPicture(
                            nalUnits = emptyList(),
                            timestamp = 1L,
                            ssrc = 1L,
                            isKeyframe = true,
                            isRefresh = false,
                            wantsAcknowledgement = false,
                        )
                        session.decoded(0, picture)
                        withTimeout(5_000) {
                            session.state.first { it.mediaState == HighPerformanceController.State.STARTED }
                        }

                        hp.setVisible(false)
                        Thread.sleep(HighPerformanceSession.RESUME_RESTART_NANOS / 1_000_000 + 20)
                        hp.setVisible(true)

                        assertEquals(Triple(1, 2624, 1208), secondConfig.await())
                        assertEquals(firstSession.await(), secondSession.await())
                        withTimeout(5_000) { while (!session.mediaAnswered()) delay(20) }
                        session.decoded(0, picture)
                        withTimeout(5_000) {
                            session.state.first {
                                it.stage == Stage.LIVE && it.mediaState == HighPerformanceController.State.STARTED
                            }
                        }
                        assertEquals(0, fallbacks)
                        hp.close()
                        session.disconnect()
                        peer.await()
                    } finally {
                        hp.close()
                        client.cancelAndJoin()
                    }
                }
            }
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ControlStripDisplayModeTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private fun waitFor(tag: String) {
        app.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            app.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun moreMenuHasNoModeSwitchAndHidesPhysicalDisplaysInHighPerformance() {
        val appContext = RuntimeEnvironment.getApplication()
        val cm = appContext.getSystemService(ConnectivityManager::class.java)!!
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)

        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { listener ->
            listener.soTimeout = 15_000
            val peer = CompletableFuture.runAsync {
                listener.accept().use { socket ->
                    socket.soTimeout = 15_000
                    val mac = ScriptedMac(highPerformance = true)
                    mac.handshake(socket)
                    mac.sendDualPhysicalFrame(secondaryId = 202, mainId = 101)
                    val (_, pixelW, pixelH) = readFirstMode(mac.nextMessage(0x1d))
                    val (audioPort, videoPort) = freshPorts()
                    mac.sendMediaPorts(audio = audioPort, video = videoPort)
                    mac.sendLayout(pixelW, pixelH)
                    mac.sendRawPixel()
                    mac.readMediaOffer()
                    mac.sendMediaAnswer(videoLegs = 1)
                    while (socket.getInputStream().read() != -1) { /* Drain until disconnect. */ }
                }
            }
            val model = ViewModelProvider(app.activity)[ConnectionModel::class.java]
            app.runOnIdle {
                model.connect(Computer(name = "Dual Mac", host = "localhost", port = listener.localPort))
            }
            waitFor("login-account")
            app.onNodeWithTag("login-account").performTextInput("dev")
            app.onNodeWithTag("login-password").performTextInput("test-only")
            app.onNodeWithTag("login-submit").performClick()
            app.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                model.active?.session?.mediaAnswered() == true
            }
            app.onAllNodesWithTag("starting-high-performance").assertCountEquals(1)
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

            // High Performance active on a dual-monitor Mac: there is no in-session mode
            // switch, the removed display page is gone, and standard-only physical display
            // chips stay hidden on the root page.
            app.waitForIdle()
            waitFor("expand-controls")
            app.onNodeWithTag("expand-controls").performClick()
            app.onNodeWithTag("more-menu").performClick()
            app.onAllNodesWithTag("toggle-high-performance").assertCountEquals(0)
            app.onAllNodesWithTag("more-display").assertCountEquals(0)
            app.onAllNodesWithTag("more-input").assertCountEquals(0)
            app.onAllNodesWithTag("all-displays").assertCountEquals(0)
            app.onAllNodesWithTag("display-0").assertCountEquals(0)
            app.onAllNodesWithTag("display-1").assertCountEquals(0)

            androidx.test.espresso.Espresso.pressBack()
            app.waitUntil(5_000) {
                shadowOf(Looper.getMainLooper()).idle()
                app.onAllNodes(hasTestTag("session-details")).fetchSemanticsNodes().isEmpty()
            }
            app.onNodeWithTag("close-session").performClick()
            app.onNodeWithTag("confirm-disconnect").performClick()
            waitFor("computer-library")
            peer.get(10, TimeUnit.SECONDS)
        }
    }
}
