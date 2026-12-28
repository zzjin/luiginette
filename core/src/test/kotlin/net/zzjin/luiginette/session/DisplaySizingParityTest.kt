// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package net.zzjin.luiginette.session

import net.zzjin.luiginette.display.DesktopFrame
import net.zzjin.luiginette.media.MediaNegotiation
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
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
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplaySizingParityTest {
    private fun observer() = object : SessionObserver {
        override suspend fun login() = Login("dev", "test-only".toCharArray())
        override suspend fun choose(choices: Set<Choice>) = Choice.ASK
        override fun frame(frame: DesktopFrame) {}
    }

    @Test fun serverMaxVirtualDisplaysCapsRequestedVirtualDisplayCount() = runBlocking {
        withTimeout(10_000) {
            ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { listener ->
                listener.soTimeout = 5_000
                val session = StandardSession(observer(), timing = Timing(inputGraceMs = 0, displayChangeHoldMs = 0))
                val checked = CompletableDeferred<Unit>()
                coroutineScope {
                    val peer = async(Dispatchers.IO) {
                        listener.accept().use { socket ->
                            socket.soTimeout = 5_000
                            val mac = ScriptedMac(highPerformance = true, maxVirtualDisplays = 1)
                            mac.handshake(socket)
                            mac.sendFrame()
                            val config = mac.nextMessage(0x1d)
                            val count = ByteBuffer.wrap(config).getShort(6).toInt() and 0xffff
                            assertEquals(1, count)
                            mac.sendMediaPorts(audio = 61_200, video = 61_201)
                            mac.sendLayout(1600, 1200)
                            val offer = MediaNegotiation.parseOffer(mac.readMediaOffer())
                            assertEquals(1, offer.videos.size)
                            assertEquals(1600 to 1200, offer.video.width to offer.video.height)
                            checked.complete(Unit)
                            while (socket.getInputStream().read() != -1) { /* Drain until disconnect. */ }
                        }
                    }
                    val client = async {
                        session.run(Socket()) { InetSocketAddress(listener.inetAddress, listener.localPort) }
                    }
                    try {
                        session.state.first { it.stage == Stage.LIVE }
                        assertEquals(1, session.state.value.maxVirtualDisplays)
                        assertEquals(1, session.displayLimits().maximumVirtualDisplays)
                        assertTrue(
                            session.startHighPerformance(
                                windowWidth = 800,
                                windowHeight = 600,
                                scale = 2,
                                legs = 2,
                                audio = false,
                                explicitRequests = listOf(
                                    MediaNegotiation.DisplayRequest(800, 600, scale = 2),
                                    MediaNegotiation.DisplayRequest(800, 600, scale = 2),
                                ),
                            ),
                        )
                        checked.await()
                        session.disconnect()
                        peer.await()
                    } finally {
                        client.cancelAndJoin()
                    }
                }
            }
        }
    }

    @Test fun constrainedOpeningFallbackSendsFixedOpeningMode() = runBlocking {
        withTimeout(10_000) {
            ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { listener ->
                listener.soTimeout = 5_000
                val session = StandardSession(observer(), timing = Timing(inputGraceMs = 0, displayChangeHoldMs = 0))
                val checked = CompletableDeferred<Unit>()
                coroutineScope {
                    val peer = async(Dispatchers.IO) {
                        listener.accept().use { socket ->
                            socket.soTimeout = 5_000
                            val mac = ScriptedMac(highPerformance = true)
                            mac.handshake(socket)
                            mac.sendFrame()
                            val config = ByteBuffer.wrap(mac.nextMessage(0x1d))
                            assertEquals(2, config.getShort(6).toInt() and 0xffff)
                            // Opening displays are not dynamic.
                            assertEquals(0, config.getInt(12 + 122))
                            // Fixed opening mode: 3840 × 2160 px at 1920 × 1080 pt @2x.
                            val mode = 12 + 0x9c
                            assertEquals(3840, config.getInt(mode))
                            assertEquals(2160, config.getInt(mode + 4))
                            assertEquals(1920, config.getInt(mode + 8))
                            assertEquals(1080, config.getInt(mode + 12))
                            checked.complete(Unit)
                            while (socket.getInputStream().read() != -1) { /* Drain until disconnect. */ }
                        }
                    }
                    val client = async {
                        session.run(Socket()) { InetSocketAddress(listener.inetAddress, listener.localPort) }
                    }
                    try {
                        session.state.first { it.stage == Stage.LIVE }
                        assertTrue(
                            session.startHighPerformance(
                                windowWidth = 800,
                                windowHeight = 600,
                                scale = 1,
                                legs = 2,
                                audio = false,
                                bandwidthProfile = 5,
                                // Opening displays stay fixed even when the caller allows dynamic changes.
                                dynamic = true,
                                opening = true,
                            ),
                        )
                        checked.await()
                        session.disconnect()
                        peer.await()
                    } finally {
                        client.cancelAndJoin()
                    }
                }
            }
        }
    }

    @Test fun physicalDisplaysOrderMainFirstAndIgnoreSelectDisplayDuringHighPerformance() = runBlocking {
        withTimeout(10_000) {
            ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { listener ->
                listener.soTimeout = 5_000
                val session = StandardSession(observer(), timing = Timing(inputGraceMs = 0, displayChangeHoldMs = 0))
                val standardSelected = CompletableDeferred<Int>()
                val hpChecked = CompletableDeferred<Unit>()
                coroutineScope {
                    val peer = async(Dispatchers.IO) {
                        listener.accept().use { socket ->
                            socket.soTimeout = 5_000
                            val mac = ScriptedMac(highPerformance = true)
                            mac.handshake(socket)
                            mac.sendDualPhysicalFrame(secondaryId = 202, mainId = 101)

                            // Standard mode: standalone SetDisplay(202) record arrives.
                            val chosen = mac.nextMessage(0x0d)
                            assertEquals(0, chosen[1].toInt())
                            standardSelected.complete(ByteBuffer.wrap(chosen).getInt(4))

                            // High Performance starts via 0x1d.
                            mac.nextMessage(0x1d)
                            mac.sendMediaPorts(audio = 61_210, video = 61_211)
                            mac.sendLayout(800, 600)
                            mac.sendRawPixel()
                            mac.readMediaOffer()
                            mac.sendMediaAnswer(videoLegs = 1)
                            hpChecked.complete(Unit)

                            // Verify the next control message after HP selectDisplay attempts is
                            // SetMode (0x0a), proving no SetDisplay (0x0d) was emitted in HP.
                            val modeMsg = mac.nextMessage(0x0a)
                            assertEquals(2, ByteBuffer.wrap(modeMsg).getShort(2).toInt())
                            while (socket.getInputStream().read() != -1) { /* Drain until disconnect. */ }
                        }
                    }
                    val client = async {
                        session.run(Socket()) { InetSocketAddress(listener.inetAddress, listener.localPort) }
                    }
                    try {
                        val live = session.state.first { it.stage == Stage.LIVE && it.displays.size == 2 }
                        // Main display (101) is listed first even though 202 appeared first on the wire.
                        assertEquals(listOf(101, 202), live.displays)

                        session.selectDisplay(202)
                        assertEquals(202, standardSelected.await())

                        assertTrue(session.startHighPerformance(800, 600, 1, audio = false))
                        withTimeout(5_000) {
                            while (!session.mediaAnswered()) delay(20)
                        }
                        hpChecked.await()
                        delay(80)
                        // Virtual layout + pixel in HP must not overwrite physical display IDs,
                        // and selectDisplay in HP is a no-op.
                        assertEquals(listOf(101, 202), session.state.value.displays)
                        session.selectDisplay(101)
                        session.selectDisplay(null)
                        session.setControlMode(ControlMode.EXCLUSIVE)
                        delay(50)
                        session.disconnect()
                        peer.await()
                    } finally {
                        client.cancelAndJoin()
                    }
                }
            }
        }
    }
}
