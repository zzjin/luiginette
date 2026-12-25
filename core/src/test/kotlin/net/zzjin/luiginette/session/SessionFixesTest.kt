// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package net.zzjin.luiginette.session

import net.zzjin.luiginette.crypto.InputCipher
import net.zzjin.luiginette.display.DesktopFrame
import net.zzjin.luiginette.display.StandardDisplay
import net.zzjin.luiginette.interaction.Keys
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionFixesTest {
    @Test fun serverInitParsesMaxVirtualDisplays() {
        val bitmap = ByteArray(16).also { it[0x12 / 8] = (0x80 ushr (0x12 % 8)).toByte() }
        val server2 = ServerInit(1280, 800, 0x51, bitmap)
        assertEquals(2, server2.maxVirtualDisplays)
        val server0 = ServerInit(1280, 800, 0x11, bitmap)
        assertEquals(0, server0.maxVirtualDisplays)
    }

    @Test fun selectOfferPreservesConsoleUserAndAnswerClampsUtf8OnBoundary() {
        val nameBytes = "Alice 🍎".toByteArray(Charsets.UTF_8)
        val body = ByteBuffer.allocate(10 + 64).apply {
            putShort(1)
            putInt((1 shl Choice.ASK.command) or (1 shl Choice.OWN.command))
            putInt(0)
            put(nameBytes)
        }.array()
        val wire = ByteBuffer.allocate(2 + body.size).putShort(body.size.toShort()).put(body).array()
        val offer = Opening.selectOffer(DataInputStream(ByteArrayInputStream(wire)))
        assertEquals(setOf(Choice.ASK, Choice.OWN), offer.choices)
        assertEquals("Alice 🍎", offer.consoleUser)

        val longName = "中".repeat(40) // 120 UTF-8 bytes; must truncate on char boundary with trailing NUL
        val answer = Opening.answer(Choice.ASK, ByteArray(0), longName)
        val field = answer.copyOfRange(10, 74)
        assertEquals(0.toByte(), field.last())
        val nul = field.indexOf(0)
        assertTrue(nul in 1..63)
        // 21 * 3 = 63 bytes
        assertEquals(63, nul)
        assertEquals("中".repeat(21), String(field, 0, nul, Charsets.UTF_8))
    }

    @Test fun macEventsScrollAndGesturesEncodeReferenceFields() {
        val sent = mutableListOf<ByteArray>()
        val events = MacEvents(cipher = null) { sent += it }
        events.scroll(
            Event.Scroll(
                x = 120,
                y = 240,
                deltaX = -3,
                deltaY = 12,
                phase = 2,
                momentumPhase = 1,
                flags = MacEvents.SCROLL_FLAG_CONTINUOUS or MacEvents.SCROLL_FLAG_DIRECTION_INVERTED,
            ),
        )
        assertEquals(1, sent.size)
        val scroll = ByteBuffer.wrap(sent[0])
        assertEquals(58, sent[0].size)
        assertEquals(0x17, scroll.get(0).toInt() and 0xff)
        assertEquals(54, scroll.getShort(2).toInt())
        assertEquals(11, scroll.getShort(6).toInt())
        assertEquals(2, scroll.getInt(38))
        assertEquals(1, scroll.getInt(42))
        assertEquals(
            MacEvents.SCROLL_FLAG_CONTINUOUS or MacEvents.SCROLL_FLAG_DIRECTION_INVERTED,
            scroll.getInt(50),
        )
        assertEquals(120, scroll.getShort(54).toInt())
        assertEquals(240, scroll.getShort(56).toInt())

        sent.clear()
        events.gesture(Event.Gesture(kind = 1, x = 10, y = 20, phase = 7))
        events.gesture(Event.Gesture(kind = 2, x = 10, y = 20, phase = 7))
        events.gesture(Event.Gesture(kind = 6, x = 30, y = 40, value = Double.NaN, phase = 2, mask = 3))
        assertEquals(3, sent.size)
        assertEquals(16, sent[0].size)
        assertEquals(1, ByteBuffer.wrap(sent[0]).getShort(6).toInt())
        assertEquals(16, sent[1].size)
        assertEquals(2, ByteBuffer.wrap(sent[1]).getShort(6).toInt())
        val swipe = ByteBuffer.wrap(sent[2])
        assertEquals(52, sent[2].size)
        assertEquals(6, swipe.getShort(6).toInt())
        assertEquals(0f, swipe.getFloat(16), 0.0f) // NaN sanitized to 0.0
    }

    @Test fun uploadOverloadRejectsReadOnlySession() {
        val observer = object : SessionObserver {
            override suspend fun login() = Login("u", "p".toCharArray())
            override suspend fun choose(choices: Set<Choice>) = Choice.ASK
            override fun frame(frame: DesktopFrame) {}
        }
        val session = StandardSession(observer, observe = true)
        assertThrows(IOException::class.java) {
            runBlocking {
                session.upload("a.txt", 3L, ByteArrayInputStream(byteArrayOf(1, 2, 3)), {})
            }
        }
    }

    @Test fun extendedKeysymsMatchX11Values() {
        assertEquals(0xffca, Keys.F13)
        assertEquals(0xff63, Keys.Insert)
        assertEquals(0xff61, Keys.PrintScreen)
        assertEquals(0xff14, Keys.ScrollLock)
        assertEquals(0xff13, Keys.Pause)
        assertEquals(0xffb0, Keys.Numpad0)
        assertEquals(0xff8d, Keys.NumpadEnter)
        assertEquals(0xff7f, Keys.NumLock)
    }

    @Test fun macEventsTextEmitsOneEncryptedMessagePerRecord() {
        val sent = mutableListOf<ByteArray>()
        val cipher = InputCipher(ByteArray(16) { (it + 1).toByte() })
        val events = MacEvents(cipher) { sent += it }
        events.text("a中") { true }
        assertEquals(4, sent.size)
        for (packet in sent) {
            assertEquals(18, packet.size)
            assertEquals(0x10, packet[0].toInt() and 0xff)
            assertEquals(0x00, packet[1].toInt() and 0xff)
        }
    }

    @Test fun highPerformanceDisplayStepsOverZrleAndKeepsInputReadyAfterLayoutUpdates() = runBlocking {
        StandardDisplay(4_000_000).use { display ->
            display.highPerformance = true
            var resizes = 0
            display.onResize = { resizes++ }
            val sent = mutableListOf<ByteArray>()
            display.assumeLayout(400, 300)
            resizes = 0
            // Encoding 16 (ZRLE) rectangle: 4 bytes length = 3, followed by 3 payload bytes.
            val zrleUpdate = ByteBuffer.allocate(4 + 12 + 4 + 3).apply {
                putShort(0); putShort(1)
                putShort(0); putShort(0); putShort(2); putShort(2)
                putInt(16)
                putInt(3); put(1); put(2); put(3)
            }.array()
            display.readMessage(DataInputStream(ByteArrayInputStream(zrleUpdate)), { sent += it }, {})
            assertEquals(0, resizes)
            assertTrue(sent.isEmpty())
        }

        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { listener ->
            listener.soTimeout = 5_000
            val typed = CompletableDeferred<List<Int>>()
            val observer = object : SessionObserver {
                override suspend fun login() = Login("dev", "test-only".toCharArray())
                override suspend fun choose(choices: Set<Choice>) = Choice.ASK
                override fun frame(frame: DesktopFrame) {}
            }
            val session = StandardSession(observer, timing = Timing(inputGraceMs = 0, displayChangeHoldMs = 0))
            coroutineScope {
                val peer = async(Dispatchers.IO) {
                    listener.accept().use { socket ->
                        socket.soTimeout = 5_000
                        val mac = ScriptedMac(highPerformance = true)
                        mac.handshake(socket)
                        mac.sendFrame()
                        mac.nextMessage(0x1d)
                        val (audioPort, videoPort) = java.net.DatagramSocket(0).use { a ->
                            java.net.DatagramSocket(0).use { v -> a.localPort to v.localPort }
                        }
                        mac.sendMediaPorts(audio = audioPort, video = videoPort)
                        mac.sendLayout(800, 600)
                        mac.readMediaOffer()
                        mac.sendMediaAnswer(videoLegs = 1)
                        // A post-answer virtual layout update must not lock inputReady = false.
                        mac.sendLayout(802, 600)
                        val symbols = List(4) {
                            ByteBuffer.wrap(mac.readInput()).apply { get(); get() }.int
                        }
                        typed.complete(symbols)
                        while (socket.getInputStream().read() != -1) { /* Drain until disconnect. */ }
                    }
                }
                val client = async {
                    session.run(Socket()) {
                        InetSocketAddress(listener.inetAddress, listener.localPort)
                    }
                }
                try {
                    session.state.first { it.inputReady }
                    assertTrue(session.startHighPerformance(800, 600, 1, audio = false))
                    withTimeout(5_000) {
                        while (!session.mediaAnswered()) delay(20)
                    }
                    // Give the post-answer layout time to arrive before typing.
                    delay(100)
                    assertTrue(session.state.value.highPerformance)
                    assertTrue(session.state.value.inputReady)
                    session.text("ok")
                    assertEquals(
                        listOf('o'.code, 'o'.code, 'k'.code, 'k'.code),
                        withTimeout(5_000) { typed.await() },
                    )
                    session.disconnect()
                    peer.await()
                } finally {
                    client.cancel()
                }
            }
        }
    }

    @Test fun clickReleaseDoesNotTriggerNudgeWhilePureMoveNudgesOnce() = runBlocking {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { listener ->
            listener.soTimeout = 5_000
            val pointerEvents = CompletableDeferred<List<Triple<Int, Int, Int>>>()
            val observer = object : SessionObserver {
                override suspend fun login() = Login("dev", "test-only".toCharArray())
                override suspend fun choose(choices: Set<Choice>) = Choice.ASK
                override fun frame(frame: DesktopFrame) {}
            }
            val session = StandardSession(
                observer,
                timing = Timing(inputGraceMs = 0, displayChangeHoldMs = 0, pointerNudgeDelayMs = 40),
            )
            coroutineScope {
                val peer = async(Dispatchers.IO) {
                    listener.accept().use { socket ->
                        socket.soTimeout = 5_000
                        val mac = ScriptedMac(highPerformance = true)
                        mac.handshake(socket)
                        mac.sendFrame()
                        mac.nextMessage(0x1d)
                        val (audioPort, videoPort) = java.net.DatagramSocket(0).use { a ->
                            java.net.DatagramSocket(0).use { v -> a.localPort to v.localPort }
                        }
                        mac.sendMediaPorts(audio = audioPort, video = videoPort)
                        mac.sendLayout(200, 100)
                        mac.readMediaOffer()
                        mac.sendMediaAnswer(videoLegs = 1)
                        // Expect: click down (50,50,1), click up (50,50,0), pure move (60,50,0),
                        // then one nudge (61,50,0) and return (60,50,0).
                        val decoded = List(5) {
                            val block = ByteBuffer.wrap(mac.readInput())
                            val mask = block.get(11).toInt() and 0xff
                            val x = block.getShort(12).toInt() and 0xffff
                            val y = block.getShort(14).toInt() and 0xffff
                            Triple(x, y, mask)
                        }
                        pointerEvents.complete(decoded)
                        while (socket.getInputStream().read() != -1) { /* Drain until disconnect. */ }
                    }
                }
                val client = async {
                    session.run(Socket()) {
                        InetSocketAddress(listener.inetAddress, listener.localPort)
                    }
                }
                try {
                    session.state.first { it.inputReady }
                    assertTrue(session.startHighPerformance(200, 100, 1, audio = false))
                    withTimeout(5_000) { while (!session.mediaAnswered()) delay(10) }
                    session.pointer(50, 50, 1)
                    session.pointer(50, 50, 0)
                    // Wait longer than pointerNudgeDelayMs (40 ms): no post-click nudge may fire.
                    delay(100)
                    session.pointer(60, 50, 0)
                    assertEquals(
                        listOf(
                            Triple(50, 50, 1),
                            Triple(50, 50, 0),
                            Triple(60, 50, 0),
                            Triple(61, 50, 0),
                            Triple(60, 50, 0),
                        ),
                        withTimeout(5_000) { pointerEvents.await() },
                    )
                    session.disconnect()
                    peer.await()
                } finally {
                    client.cancel()
                }
            }
        }
    }
}
