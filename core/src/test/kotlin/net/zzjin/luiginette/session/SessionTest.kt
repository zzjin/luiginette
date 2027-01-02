// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package net.zzjin.luiginette.session

import net.zzjin.luiginette.display.DesktopFrame
import net.zzjin.luiginette.media.HevcPicture
import net.zzjin.luiginette.media.MediaNegotiation
import java.io.DataInputStream
import java.io.EOFException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionTest {
    private class Viewer(password: String = "test-only") : SessionObserver {
        val secret = password.toCharArray()
        val picture = CompletableDeferred<IntArray>()
        var asked = false
        var selected = false
        override suspend fun login(): Login {
            check(!asked)
            asked = true
            return Login("dev", secret)
        }
        override suspend fun choose(choices: Set<Choice>): Choice {
            assertEquals(setOf(Choice.ASK, Choice.OWN), choices)
            selected = true
            return Choice.ASK
        }
        override fun frame(frame: DesktopFrame) {
            picture.complete(frame.pixels.copyOf())
        }
    }

    private fun runLoopback(
        observer: SessionObserver,
        server: suspend (Socket) -> Unit,
        timing: Timing = Timing(inputGraceMs = 0, displayChangeHoldMs = 0),
        client: suspend (StandardSession, CompletableDeferred<Failure?>) -> Unit,
    ) = runBlocking {
        withTimeout(10_000) {
            ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { listener ->
                listener.soTimeout = 5000
                coroutineScope {
                    val peer = async(Dispatchers.IO) {
                        listener.accept().use { socket ->
                            socket.soTimeout = 5000
                            server(socket)
                        }
                    }
                    val session = StandardSession(observer, timing = timing)
                    val end = CompletableDeferred<Failure?>()
                    val job = async {
                        try {
                            session.run(Socket()) { InetSocketAddress(listener.inetAddress, listener.localPort) }
                            end.complete(null)
                        } catch (failure: SessionException) {
                            end.complete(failure.reason)
                        }
                    }
                    try {
                        client(session, end)
                        peer.await()
                    } finally {
                        job.cancelAndJoin()
                    }
                }
            }
        }
    }

    private fun loopback(
        viewer: Viewer = Viewer(),
        server: suspend (Socket) -> Unit,
        client: suspend (StandardSession, Viewer, CompletableDeferred<Failure?>) -> Unit,
    ) = runLoopback(viewer, server) { session, end -> client(session, viewer, end) }

    @Test fun highPerformanceOfferWaitsForTheLayoutAndUsesItsSize() {
        val offerSeen = CompletableDeferred<Unit>()
        loopback(server = { socket ->
            val peer = ScriptedMac(highPerformance = true)
            peer.handshake(socket)
            peer.sendFrame()
            // Wait for the viewer's display configuration before announcing ports.
            peer.nextMessage(0x1d)
            peer.sendMediaPorts(audio = 61_000, video = 61_001)
            // The port announcement alone is not enough: the offer waits for the layout.
            peer.sendLayout(400, 300)
            peer.sendRawPixel()
            val offer = peer.readMediaOffer()
            val parsed = net.zzjin.luiginette.media.MediaNegotiation.parseOffer(offer)
            assertEquals(400, parsed.video.width)
            assertEquals(300, parsed.video.height)
            offerSeen.complete(Unit)
            while (socket.getInputStream().read() != -1) { /* Drain until the viewer closes. */ }
        }) { session, _, end ->
            session.state.first { it.stage == Stage.LIVE }
            assertTrue(session.startHighPerformance(400, 300, 1, audio = false))
            withTimeout(5_000) { offerSeen.await() }
            assertEquals(HighPerformanceController.State.OFFER_SENT, session.state.value.mediaState)
            session.disconnect()
            assertEquals(null, end.await())
        }
    }

    @Test fun substitutedLayoutIsOfferedImmediatelyWithTheLayoutsOwnSize() {
        val offered = CompletableDeferred<Pair<Int, Int>>()
        loopback(server = { socket ->
            val peer = ScriptedMac(highPerformance = true)
            peer.handshake(socket)
            peer.sendFrame()
            peer.nextMessage(0x1d)
            peer.sendMediaPorts(audio = 61_010, video = 61_011)
            // The Mac substitutes a slightly larger mode than requested (400 × 300).
            peer.sendLayout(402, 300)
            val parsed = net.zzjin.luiginette.media.MediaNegotiation.parseOffer(peer.readMediaOffer())
            offered.complete(parsed.video.width to parsed.video.height)
            while (socket.getInputStream().read() != -1) { /* Drain until the viewer closes. */ }
        }) { session, _, end ->
            session.state.first { it.stage == Stage.LIVE }
            assertTrue(session.startHighPerformance(400, 300, 1, audio = false))
            // No two-second layout grace: a layout arriving after the display change is already
            // the Mac's substituted size, as Swift offerIfReady offers it at once.
            assertEquals(402 to 300, withTimeout(1_500) { offered.await() })
            session.disconnect()
            assertEquals(null, end.await())
        }
    }

    @Test fun highPerformanceMismatchedPictureIsLoggedAndPublished() {
        val notices = mutableListOf<String>()
        val viewer = object : SessionObserver {
            override suspend fun login() = Login("dev", "test-only".toCharArray())
            override suspend fun choose(choices: Set<Choice>) = Choice.ASK
            override fun modePreference() = ModePreference.AUTOMATIC
            override fun frame(frame: DesktopFrame) {}
            override fun notice(message: String) { notices += message }
        }
        runLoopback(viewer, server = { socket ->
            val peer = ScriptedMac(highPerformance = true)
            peer.handshake(socket)
            peer.nextMessage(0x1d)
            peer.sendMediaPorts(audio = 61_050, video = 61_051)
            peer.sendLayout(400, 300)
            peer.sendRawPixel()
            peer.readMediaOffer()
            peer.sendMediaAnswer(videoLegs = 1)
            while (socket.getInputStream().read() != -1) { /* Drain until the viewer closes. */ }
        }) { session, end ->
            withTimeout(5_000) { while (!session.state.value.canHighPerformance) delay(10) }
            assertTrue(session.startHighPerformance(400, 300, 1, audio = false))
            withTimeout(5_000) { while (!session.mediaAnswered()) delay(20) }
            session.decoded(0, HevcPicture(emptyList(), 1L, 1L, true, false, false), 402, 300)
            withTimeout(5_000) {
                session.state.first { it.stage == Stage.LIVE && it.mediaState == HighPerformanceController.State.STARTED }
            }
            assertTrue(notices.any { "402x300" in it && "400x300" in it && "publishing" in it })
            session.disconnect()
            assertEquals(null, end.await())
        }
    }

    @Test fun automaticHighPerformanceFallsBackToStandardWhenNoPictureArrives() {
        lateinit var sessionRef: StandardSession
        val notices = mutableListOf<String>()
        val viewer = object : SessionObserver {
            override suspend fun login() = Login("dev", "test-only".toCharArray())
            override suspend fun choose(choices: Set<Choice>) = Choice.ASK
            override fun modePreference() = ModePreference.AUTOMATIC
            override fun frame(frame: DesktopFrame) {}
            override fun notice(message: String) { notices += message }
            override fun mediaState(state: HighPerformanceController.State) {
                if (state == HighPerformanceController.State.FAILED) {
                    sessionRef.stopHighPerformance()
                    sessionRef.showStandard()
                }
            }
        }
        runLoopback(
            viewer,
            timing = Timing(firstFrameMs = 1_000, inputGraceMs = 0, displayChangeHoldMs = 0),
            server = { socket ->
                val peer = ScriptedMac(highPerformance = true)
                peer.handshake(socket)
                peer.sendFrame()
                peer.nextMessage(0x1d)
                peer.sendMediaPorts(audio = 61_060, video = 61_061)
                peer.sendLayout(400, 300)
                peer.sendRawPixel()
                peer.readMediaOffer()
                peer.sendMediaAnswer(videoLegs = 1)
                while (socket.getInputStream().read() != -1) { /* Drain until the viewer closes. */ }
            },
        ) { session, end ->
            withTimeout(5_000) {
                while (!session.state.value.canHighPerformance || session.state.value.generation == 0L) delay(10)
            }
            sessionRef = session
            assertTrue(session.startHighPerformance(400, 300, 1, audio = false))
            withTimeout(5_000) {
                session.state.first { it.stage == Stage.LIVE && !it.highPerformance }
            }
            assertTrue(notices.any { "no visible picture" in it && "falling back to Standard" in it })
            assertFalse(end.isCompleted)
            session.disconnect()
            assertEquals(null, end.await())
        }
    }

    @Test fun automaticHighPerformanceHoldsStandardFramesUntilMediaIsReady() {
        var frames = 0
        val viewer = object : SessionObserver {
            override suspend fun login() = Login("dev", "test-only".toCharArray())
            override suspend fun choose(choices: Set<Choice>) = Choice.ASK
            override fun modePreference() = ModePreference.AUTOMATIC
            override fun frame(frame: DesktopFrame) { frames++ }
        }
        val offerSeen = CompletableDeferred<Unit>()
        runLoopback(viewer, server = { socket ->
            val peer = ScriptedMac(highPerformance = true)
            peer.handshake(socket)
            peer.sendFrame()
            peer.nextMessage(0x1d)
            peer.sendMediaPorts(audio = 61_020, video = 61_021)
            peer.sendLayout(400, 300)
            peer.sendRawPixel()
            peer.readMediaOffer()
            peer.sendMediaAnswer(videoLegs = 1)
            offerSeen.complete(Unit)
            while (socket.getInputStream().read() != -1) { /* Drain until disconnect. */ }
        }) { session, end ->
            withTimeout(5_000) {
                while (frames == 0 || !session.state.value.canHighPerformance) delay(10)
            }
            // The Standard frame arrived but stays hidden behind the connecting screen.
            assertEquals(Stage.PREPARING, session.state.value.stage)
            assertTrue(session.startHighPerformance(400, 300, 1, audio = false))
            assertEquals(Stage.STARTING_MEDIA, session.state.value.stage)
            withTimeout(5_000) { offerSeen.await() }
            assertEquals(Stage.STARTING_MEDIA, session.state.value.stage)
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
            withTimeout(5_000) {
                session.state.first { it.stage == Stage.LIVE && it.mediaState == HighPerformanceController.State.STARTED }
            }
            session.disconnect()
            assertEquals(null, end.await())
        }
    }

    @Test fun highPerformanceFirstPictureSatisfiesTheInitialDeadline() {
        val viewer = object : SessionObserver {
            override suspend fun login() = Login("dev", "test-only".toCharArray())
            override suspend fun choose(choices: Set<Choice>) = Choice.ASK
            override fun modePreference() = ModePreference.AUTOMATIC
            override fun frame(frame: DesktopFrame) {}
        }
        val offerSeen = CompletableDeferred<Unit>()
        runLoopback(viewer, server = { socket ->
            val peer = ScriptedMac(highPerformance = true)
            peer.handshake(socket)
            peer.nextMessage(0x1d)
            peer.sendMediaPorts(audio = 61_040, video = 61_041)
            peer.sendLayout(400, 300)
            peer.readMediaOffer()
            peer.sendMediaAnswer(videoLegs = 1)
            offerSeen.complete(Unit)
            // Keep the control connection alive while media stays active, as a Mac does, but send
            // no Standard frame; the High Performance picture alone must satisfy the deadline.
            repeat(4) {
                Thread.sleep(100)
                peer.sendHeartbeat()
            }
            while (socket.getInputStream().read() != -1) { /* Drain until disconnect. */ }
        }, timing = Timing(
            inputGraceMs = 0,
            displayChangeHoldMs = 0,
            firstFrameMs = 200,
            silenceMs = 5_000,
        )) { session, end ->
            withTimeout(5_000) {
                while (!session.state.value.canHighPerformance) delay(10)
            }
            assertTrue(session.startHighPerformance(400, 300, 1, audio = false))
            withTimeout(5_000) { offerSeen.await() }
            withTimeout(5_000) { while (!session.mediaAnswered()) delay(10) }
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
            withTimeout(5_000) {
                session.state.first { it.mediaState == HighPerformanceController.State.STARTED }
            }
            delay(350)
            assertFalse(end.isCompleted)
            assertEquals(Stage.LIVE, session.state.value.stage)
            session.disconnect()
            assertEquals(null, end.await())
        }
    }

    @Test fun highPerformanceLayoutEnablesTouchWithoutAStandardFrame() {
        val touchMessage = CompletableDeferred<ByteArray>()
        val viewer = object : SessionObserver {
            override suspend fun login() = Login("dev", "test-only".toCharArray())
            override suspend fun choose(choices: Set<Choice>) = Choice.ASK
            override fun modePreference() = ModePreference.HIGH_PERFORMANCE
            override fun frame(frame: DesktopFrame) {}
        }
        runLoopback(viewer, timing = Timing(inputGraceMs = 0, displayChangeHoldMs = 0, firstFrameMs = 5_000, silenceMs = 5_000), server = { socket ->
            val peer = ScriptedMac(touch = true, highPerformance = true)
            peer.handshake(socket)
            // No Standard layout or pixel frame: the High Performance layout is the first layout.
            peer.nextMessage(0x1d)
            peer.sendMediaPorts(audio = 61_070, video = 61_071)
            peer.sendLayout(400, 300)
            peer.readMediaOffer()
            peer.sendMediaAnswer(videoLegs = 1)
            touchMessage.complete(peer.nextMessage(0x26))
            while (socket.getInputStream().read() != -1) { /* Drain until disconnect. */ }
        }) { session, end ->
            withTimeout(5_000) { while (!session.state.value.canHighPerformance) delay(10) }
            assertFalse(session.state.value.canTouch)
            assertTrue(session.startHighPerformance(400, 300, 1, audio = false))
            withTimeout(5_000) { while (!session.state.value.canTouch) delay(10) }
            withTimeout(5_000) { while (!session.mediaAnswered()) delay(10) }
            session.decoded(0, HevcPicture(emptyList(), 1L, 1L, true, false, false), 400, 300)
            withTimeout(5_000) { session.state.first { it.stage == Stage.LIVE && it.inputReady } }
            session.touch(listOf(Finger(0, 399f, 0f, true)))
            val message = withTimeout(5_000) { touchMessage.await() }
            assertEquals(78, message.size)
            val fields = ByteBuffer.wrap(message).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(77, fields.getInt(14))
            assertEquals(9, message[20].toInt())
            assertEquals(0xc0, message[23].toInt() and 0xff)
            assertEquals(0xffff, fields.getShort(24).toInt() and 0xffff)
            assertEquals(0, fields.getShort(26).toInt())
            session.disconnect()
            assertEquals(null, end.await())
        }
    }

    @Test fun highPerformanceTouchesRouteToTheDisplayUnderTheFinger() {
        val touches = CompletableDeferred<List<ByteArray>>()
        val viewer = object : SessionObserver {
            override suspend fun login() = Login("dev", "test-only".toCharArray())
            override suspend fun choose(choices: Set<Choice>) = Choice.ASK
            override fun modePreference() = ModePreference.HIGH_PERFORMANCE
            override fun frame(frame: DesktopFrame) {}
        }
        runLoopback(viewer, timing = Timing(inputGraceMs = 0, displayChangeHoldMs = 0, firstFrameMs = 5_000, silenceMs = 5_000), server = { socket ->
            val peer = ScriptedMac(touch = true, highPerformance = true)
            peer.handshake(socket)
            peer.nextMessage(0x1d)
            peer.sendMediaPorts(audio = 61_080, video = 61_081, secondVideo = 61_082)
            peer.sendLayout(
                listOf(
                    ScriptedMac.Screen(id = 77, left = 0, top = 0, width = 400, height = 300, main = true),
                    ScriptedMac.Screen(id = 78, left = 400, top = 0, width = 400, height = 300),
                ),
            )
            peer.readMediaOffer()
            peer.sendMediaAnswer(videoLegs = 2)
            val received = List(3) { peer.nextMessage(0x26) }
            touches.complete(received)
            while (socket.getInputStream().read() != -1) { /* Drain until disconnect. */ }
        }) { session, end ->
            withTimeout(5_000) { while (!session.state.value.canHighPerformance) delay(10) }
            assertTrue(
                session.startHighPerformance(
                    400, 300, 1,
                    legs = 2,
                    audio = false,
                    explicitRequests = List(2) { MediaNegotiation.DisplayRequest(400, 300, 1) },
                ),
            )
            withTimeout(5_000) { while (!session.state.value.canTouch) delay(10) }
            withTimeout(5_000) { while (!session.mediaAnswered()) delay(10) }
            session.decoded(0, HevcPicture(emptyList(), 1L, 1L, true, false, false), 400, 300)
            session.decoded(1, HevcPicture(emptyList(), 2L, 2L, true, false, false), 400, 300)
            withTimeout(5_000) { session.state.first { it.stage == Stage.LIVE && it.inputReady } }

            // The second virtual display starts at x=400 in desktop pixels.
            session.touch(listOf(Finger(0, 600f, 150f, true)))
            session.touch(listOf(Finger(0, 600f, 150f, false)))
            // Fingers arrive out of contact-id order; reports keep the stable ids sorted in slots.
            session.touch(listOf(Finger(1, 300f, 100f, true), Finger(0, 100f, 50f, true)))
            val received = withTimeout(5_000) { touches.await() }

            val secondDown = ByteBuffer.wrap(received[0]).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(78, secondDown.getInt(14))
            assertEquals(9, received[0][20].toInt())
            assertEquals(0xc0, received[0][23].toInt() and 0xff)
            assertEquals((200.0 / 399 * 65535).toInt(), secondDown.getShort(24).toInt() and 0xffff)
            assertEquals((150.0 / 299 * 65535).toInt(), secondDown.getShort(26).toInt() and 0xffff)
            val secondUp = ByteBuffer.wrap(received[1]).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(78, secondUp.getInt(14))
            assertEquals(0x00, received[1][23].toInt() and 0xff)

            val firstPair = ByteBuffer.wrap(received[2]).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(77, firstPair.getInt(14))
            assertEquals(2, received[2][21].toInt())
            assertEquals(0xc0, received[2][23].toInt() and 0xff)
            assertEquals((100.0 / 399 * 65535).toInt(), firstPair.getShort(24).toInt() and 0xffff)
            assertEquals((50.0 / 299 * 65535).toInt(), firstPair.getShort(26).toInt() and 0xffff)
            assertEquals(0xc1, received[2][28].toInt() and 0xff)
            assertEquals((300.0 / 399 * 65535).toInt(), firstPair.getShort(29).toInt() and 0xffff)
            assertEquals((100.0 / 299 * 65535).toInt(), firstPair.getShort(31).toInt() and 0xffff)
            session.disconnect()
            assertEquals(null, end.await())
        }
    }

    @Test fun automaticHighPerformanceFailureRevealsBufferedStandard() {
        var frames = 0
        val viewer = object : SessionObserver {
            override suspend fun login() = Login("dev", "test-only".toCharArray())
            override suspend fun choose(choices: Set<Choice>) = Choice.ASK
            override fun modePreference() = ModePreference.AUTOMATIC
            override fun frame(frame: DesktopFrame) { frames++ }
        }
        runLoopback(viewer, server = { socket ->
            val peer = ScriptedMac(highPerformance = true)
            peer.handshake(socket)
            peer.sendFrame()
            peer.nextMessage(0x1d)
            peer.sendMediaPorts(audio = 61_030, video = 61_031)
            peer.sendLayout(400, 300)
            peer.sendRawPixel()
            peer.readMediaOffer()
            peer.sendMediaFailure(kind = 1, subCode = 1)
            while (socket.getInputStream().read() != -1) { /* Drain until disconnect. */ }
        }) { session, end ->
            withTimeout(5_000) {
                while (frames == 0 || !session.state.value.canHighPerformance) delay(10)
            }
            assertEquals(Stage.PREPARING, session.state.value.stage)
            assertTrue(session.startHighPerformance(400, 300, 1, audio = false))
            withTimeout(5_000) {
                session.state.first { it.mediaState == HighPerformanceController.State.FAILED }
            }
            assertTrue(session.state.value.mediaFailure is net.zzjin.luiginette.media.MediaFailure.HeldByAnotherViewer)
            // The app's fallback path: drop media, then reveal the buffered Standard frame.
            session.stopHighPerformance()
            assertTrue(session.state.value.mediaError == null)
            assertTrue(session.state.value.mediaFailure == null)
            session.showStandard()
            assertEquals(Stage.LIVE, session.state.value.stage)
            assertFalse(session.state.value.highPerformance)
            assertTrue(session.state.value.mediaError == null)
            session.disconnect()
            assertEquals(null, end.await())
        }
    }

    @Test fun explicitHighPerformanceFailsWhenTheServerDoesNotOfferIt() {
        val viewer = object : SessionObserver {
            override suspend fun login() = Login("dev", "test-only".toCharArray())
            override suspend fun choose(choices: Set<Choice>) = Choice.ASK
            override fun modePreference() = ModePreference.HIGH_PERFORMANCE
            override fun frame(frame: DesktopFrame) {}
        }
        runLoopback(viewer, server = { socket ->
            val peer = ScriptedMac()
            peer.handshake(socket)
            while (socket.getInputStream().read() != -1) { /* Drain until the viewer closes. */ }
        }) { _, end ->
            assertEquals(Failure.HIGH_PERFORMANCE_UNAVAILABLE, end.await())
        }
    }

    @Test fun consoleSharingOpensAnEncryptedDesktopAndSendsClicksAndCommittedText() {
        val received = CompletableDeferred<Unit>()
        loopback(server = { socket ->
            val peer = ScriptedMac(offerSelect = true)
            peer.handshake(socket)
            peer.sendFrame()
            for (mask in listOf(1, 0, 2, 0)) {
                val pointer = peer.readInput()
                assertEquals(0xff.toByte(), pointer[10])
                assertEquals(mask, pointer[11].toInt())
                assertEquals(1, ByteBuffer.wrap(pointer).getShort(12).toInt())
            }
            for (symbol in listOf(0x01004e2d, 0x01006587, 0x0100d83d, 0x0100dc4d, 0xff0d)) {
                for (down in listOf(1, 0)) {
                    val event = ByteBuffer.wrap(peer.readInput())
                    assertEquals(0xff.toByte(), event.get())
                    assertEquals(down, event.get().toInt())
                    assertEquals(symbol, event.int)
                }
            }
            assertEquals(1, peer.readInput()[1].toInt())
            received.complete(Unit)
            assertEquals(0, peer.readInput()[1].toInt()) // Disconnect releases held Command.
        }) { session, viewer, end ->
            assertArrayEquals(intArrayOf(0xffff0000.toInt(), 0xff0000ff.toInt()), viewer.picture.await())
            session.state.first { it.inputReady }
            assertTrue(viewer.selected)
            assertTrue(viewer.secret.all { it == '\u0000' })
            for (mask in listOf(1, 0, 4, 0)) session.pointer(1, 0, mask)
            session.text("中文👍\r\n")
            session.key(0xffeb, true)
            received.await()
            session.disconnect()
            assertEquals(null, end.await())
        }
    }

    @Test fun negotiatedTouchAndASingleFileTravelInsideTheRecordLayer() {
        val payload = ByteArray(80000) { (it % 251).toByte() }
        loopback(server = { socket ->
            val peer = ScriptedMac(touch = true)
            peer.handshake(socket)
            peer.sendFrame()
            val touch = peer.nextMessage(0x26)
            assertEquals(78, touch.size)
            assertEquals(77, touch[14].toInt())
            assertEquals(9, touch[20].toInt())
            val header = ByteBuffer.wrap(peer.nextMessage(0x22))
            assertEquals(2, header.getShort(8).toInt())
            val token = header.getInt(10)
            var offset = 0
            while (offset < payload.size) {
                val piece = ByteBuffer.wrap(peer.nextMessage(0x22))
                assertEquals(102, piece.getShort(8).toInt())
                assertEquals(token, piece.getInt(10))
                val length = piece.getInt(14)
                assertTrue(length in 1..65536)
                assertArrayEquals(payload.copyOfRange(offset, offset + length), piece.array().copyOfRange(18, 18 + length))
                offset += length
            }
            assertEquals(104, ByteBuffer.wrap(peer.nextMessage(0x22)).getShort(8).toInt())
            peer.acknowledgeFile(token)
            while (socket.getInputStream().read() != -1) { /* Drain the final releases. */ }
        }) { session, _, end ->
            val state = session.state.first { it.inputReady }
            assertTrue(state.canTouch && state.canUpload)
            session.touch(listOf(Finger(0, 1f, 0f, true)))
            session.touch(listOf(Finger(0, 1f, 0f, false)))
            val progress = mutableListOf<Long>()
            val receipt = session.upload("a.txt", payload.size.toLong(), payload.inputStream(), { progress += it })
            assertEquals(listOf(65536L, 80000L), progress)
            assertTrue(receipt.success)
            assertEquals("a.txt", receipt.name)
            session.disconnect()
            assertEquals(null, end.await())
        }
    }

    @Test fun observeOnlyBlocksAllRemoteWrites() {
        loopback(server = { socket ->
            val peer = ScriptedMac(readOnly = true)
            peer.handshake(socket)
            peer.sendFrame()
            try {
                peer.readInput()
                error("Observer sent an event")
            } catch (_: EOFException) { /* Expected clean close. */ }
        }) { session, _, end ->
            val state = session.state.first { it.stage == Stage.LIVE }
            assertTrue(state.readOnly)
            assertFalse(state.inputReady)
            session.text("ignored")
            session.pointer(1, 0, 1)
            session.key(0xffeb, true)
            session.disconnect()
            assertEquals(null, end.await())
        }
    }

    @Test fun observeModeKeepsControlAvailableAndCanSwitchBack() {
        val modes = mutableListOf<Int>()
        loopback(server = { socket ->
            val peer = ScriptedMac()
            peer.handshake(socket)
            peer.sendFrame()
            repeat(2) {
                val message = peer.nextMessage(0x0a)
                modes += ByteBuffer.wrap(message).getShort(2).toInt()
            }
            while (socket.getInputStream().read() != -1) { /* Drain until the viewer closes. */ }
        }) { session, _, end ->
            val live = session.state.first { it.stage == Stage.LIVE }
            assertTrue(live.canControl)
            assertFalse(live.readOnly)
            assertEquals(ControlMode.CONTROL, live.controlMode)

            session.setControlMode(ControlMode.OBSERVE)
            val observing = session.state.value
            assertTrue(observing.readOnly)
            assertTrue("observation must not revoke the ability to control", observing.canControl)
            assertEquals(ControlMode.OBSERVE, observing.controlMode)

            session.setControlMode(ControlMode.CONTROL)
            val controlling = session.state.value
            assertFalse(controlling.readOnly)
            assertTrue(controlling.canControl)
            assertEquals(ControlMode.CONTROL, controlling.controlMode)

            withTimeout(5_000) { while (modes.size < 2) delay(10) }
            assertEquals(listOf(0, 1), modes)
            session.disconnect()
            assertEquals(null, end.await())
        }
    }

    @Test fun readOnlyComputerStaysInObserveWithoutControlPermission() {
        loopback(server = { socket ->
            val peer = ScriptedMac(readOnly = true)
            peer.handshake(socket)
            peer.sendFrame()
            while (socket.getInputStream().read() != -1) { /* Drain until the viewer closes. */ }
        }) { session, _, end ->
            val live = session.state.first { it.stage == Stage.LIVE }
            assertTrue(live.readOnly)
            assertFalse(live.canControl)
            assertEquals(ControlMode.OBSERVE, live.controlMode)
            assertFalse(live.canTouch)
            session.setControlMode(ControlMode.CONTROL)
            delay(50)
            assertEquals(ControlMode.OBSERVE, session.state.value.controlMode)
            assertTrue(session.state.value.readOnly)
            session.disconnect()
            assertEquals(null, end.await())
        }
    }

    @Test fun remoteControlRefusalAndRestoreUpdateCapabilitiesAndTouch() {
        val refuse = CompletableDeferred<Unit>()
        val allow = CompletableDeferred<Unit>()
        loopback(server = { socket ->
            val peer = ScriptedMac(touch = true)
            peer.handshake(socket)
            peer.sendFrame()
            refuse.await()
            peer.sendStatus(10)
            allow.await()
            peer.sendStatus(9)
            while (socket.getInputStream().read() != -1) { /* Drain until the viewer closes. */ }
        }) { session, _, end ->
            val live = session.state.first { it.stage == Stage.LIVE }
            assertTrue(live.canControl)
            assertTrue(live.canTouch)

            refuse.complete(Unit)
            val refused = session.state.first { !it.canControl }
            assertTrue(refused.readOnly)
            assertFalse(refused.canTouch)
            session.setControlMode(ControlMode.EXCLUSIVE)
            delay(50)
            assertEquals(ControlMode.CONTROL, session.state.value.controlMode)

            allow.complete(Unit)
            val restored = session.state.first { it.canControl }
            assertFalse(restored.readOnly)
            assertTrue(restored.canTouch)
            session.disconnect()
            assertEquals(null, end.await())
        }
    }

    @Test fun anotherProtocolIsRejectedBeforeRequestingCredentials() {
        loopback(server = { socket ->
            socket.getOutputStream().write("RFB 003.008\n".toByteArray())
            assertEquals(-1, socket.getInputStream().read())
        }) { _, viewer, end ->
            assertEquals(Failure.NOT_APPLE, end.await())
            assertFalse(viewer.asked)
        }
    }

    @Test fun securityFailuresAreTerminalAndDoNotPublishPixels() {
        for ((peer, reason) in listOf(
            ScriptedMac() to Failure.AUTHENTICATION,
            ScriptedMac(badProof = true) to Failure.INVALID_PROOF,
            ScriptedMac(allowEncryption = false) to Failure.NO_ENCRYPTION,
            ScriptedMac() to Failure.INTEGRITY,
        )) {
            val viewer = if (reason == Failure.AUTHENTICATION) Viewer("wrong") else Viewer()
            loopback(viewer, server = { socket ->
                peer.handshake(socket)
                if (reason == Failure.INTEGRITY) {
                    peer.sendDamagedRecord()
                    while (socket.getInputStream().read() != -1) { /* Keep the damaged record readable. */ }
                }
            }) { _, observer, end ->
                assertEquals(reason, end.await())
                assertFalse(observer.picture.isCompleted)
                assertTrue(observer.secret.all { it == '\u0000' })
            }
        }
    }

    @Test fun cancellingAnUnansweredGreetingUnblocksTheReader() = runBlocking {
        withTimeout(5000) {
            ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { listener ->
                val client = StandardSession(Viewer())
                val task = async { client.run(Socket()) { InetSocketAddress(listener.inetAddress, listener.localPort) } }
                val server = async(Dispatchers.IO) { listener.accept() }
                server.await().use { socket ->
                    socket.soTimeout = 2000
                    task.cancelAndJoin()
                    assertEquals(-1, socket.getInputStream().read())
                }
            }
        }
    }

    @Test fun rekeyConsumesExactlyOneRectangleEvenInABufferWithCiphertext() {
        val bytes = ByteBuffer.allocate(61).apply {
            putInt(0x14000004).putInt(0x00010004)
            putInt(1).putLong(0).putInt(0x44f).put(ByteArray(36)).put(12)
        }.array()
        val wire = DataInputStream(bytes.inputStream())
        assertArrayEquals(ByteArray(36), Opening.rekey(wire))
        assertEquals(12, wire.readUnsignedByte())
    }
    @Test fun earlyClearPasteboardBeforeRekeyIsAccepted() {
        loopback(server = { socket ->
            val peer = ScriptedMac(earlyPasteboard = true)
            peer.handshake(socket)
            peer.sendFrame()
            while (socket.getInputStream().read() != -1) { /* Drain until disconnect. */ }
        }) { session, viewer, end ->
            assertArrayEquals(intArrayOf(0xffff0000.toInt(), 0xff0000ff.toInt()), viewer.picture.await())
            session.state.first { it.stage == Stage.LIVE }
            session.disconnect()
            assertEquals(null, end.await())
        }
    }

    @Test fun highPerformanceLeavesOutDisplaysWithoutAStream() {
        val offered = CompletableDeferred<Pair<Int, Int>>()
        loopback(server = { socket ->
            val peer = ScriptedMac(highPerformance = true)
            peer.handshake(socket)
            peer.sendFrame()
            peer.nextMessage(0x1d)
            peer.sendMediaPorts(audio = 61_090, video = 61_091)
            // Another display is listed ahead of the session's own and carries no stream.
            peer.sendLayout(
                listOf(
                    ScriptedMac.Screen(id = 99, left = 0, top = 0, width = 200, height = 100, flags = 0),
                    ScriptedMac.Screen(id = 77, left = 200, top = 0, width = 400, height = 300, main = true, flags = 5),
                ),
                flags = 5,
            )
            peer.sendRawPixel()
            val parsed = MediaNegotiation.parseOffer(peer.readMediaOffer())
            offered.complete(parsed.video.width to parsed.video.height)
            while (socket.getInputStream().read() != -1) { /* Drain until disconnect. */ }
        }) { session, _, end ->
            session.state.first { it.stage == Stage.LIVE }
            assertTrue(session.startHighPerformance(400, 300, 1, audio = false))
            assertEquals(400 to 300, withTimeout(5_000) { offered.await() })
            session.disconnect()
            assertEquals(null, end.await())
        }
    }

}
