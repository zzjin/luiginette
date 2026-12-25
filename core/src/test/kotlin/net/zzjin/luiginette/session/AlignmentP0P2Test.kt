// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package net.zzjin.luiginette.session

import net.zzjin.luiginette.clipboard.ClipboardContent
import net.zzjin.luiginette.clipboard.MacClipboard
import net.zzjin.luiginette.crypto.DiffieHellmanLogin
import net.zzjin.luiginette.display.DesktopLayout
import net.zzjin.luiginette.display.StandardDisplay
import net.zzjin.luiginette.interaction.Auxiliary
import net.zzjin.luiginette.interaction.Layout
import net.zzjin.luiginette.interaction.MacKeyboardLayout
import net.zzjin.luiginette.interaction.Point
import net.zzjin.luiginette.interaction.PointerInput
import net.zzjin.luiginette.interaction.Thresholds
import net.zzjin.luiginette.interaction.Viewport
import net.zzjin.luiginette.media.MediaFailure
import net.zzjin.luiginette.media.MediaNegotiation
import net.zzjin.luiginette.transfer.TransferQueue
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AlignmentP0P2Test {
    @Test fun diffieHellmanLoginRoundTripsCredentialsAndWrapKey() {
        // 512-bit odd test prime (not for real security, only wire round-trip testing).
        val primeHex = "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD1" +
            "29024E088A67CC74020BBEA63B139B22514A08798E3404DD" +
            "EF9519B3CD3A431B302B0A6DF25F14374FE1356D6D51C245" +
            "E485B576625E7EC6F44C42E9A63A3620FFFFFFFFFFFFFFFF"
        val prime = BigInteger(primeHex, 16)
        val generator = 2
        val keyLength = 96
        val serverPriv = BigInteger.valueOf(12345678901234567L)
        val serverPub = BigInteger.valueOf(generator.toLong()).modPow(serverPriv, prime)

        val challenge = DiffieHellmanLogin.Challenge(
            generator = generator,
            primeBytes = DiffieHellmanLogin.leftPad(prime, keyLength),
            serverPublicBytes = DiffieHellmanLogin.leftPad(serverPub, keyLength),
        )
        val response = DiffieHellmanLogin.respond(challenge, "dev", "secret".toCharArray())
        try {
            assertEquals(128 + keyLength, response.message.size)
            val clientPub = BigInteger(1, response.message.copyOfRange(128, 128 + keyLength))
            val shared = clientPub.modPow(serverPriv, prime)
            val expectedWrap = MessageDigest.getInstance("MD5").digest(DiffieHellmanLogin.leftPad(shared, keyLength))
            assertArrayEquals(expectedWrap, response.wrapKey)
            val cipher = Cipher.getInstance("AES/ECB/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(expectedWrap, "AES"))
            }
            val block = cipher.doFinal(response.message, 0, 128)
            assertEquals("dev", String(block, 0, block.indexOf(0), Charsets.UTF_8))
            val pwEnd = block.copyOfRange(64, 128).indexOf(0)
            assertEquals("secret", String(block, 64, pwEnd, Charsets.UTF_8))
        } finally {
            response.close()
        }

        val bad = DiffieHellmanLogin.Challenge(
            generator = 2,
            primeBytes = ByteArray(64) { 2 }, // even prime must be rejected
            serverPublicBytes = ByteArray(64) { 3 },
        )
        assertThrows(IllegalArgumentException::class.java) {
            DiffieHellmanLogin.respond(bad, "dev", "secret".toCharArray())
        }
    }

    @Test fun standardDisplayArmsHighPerformanceAndEmitsDiagnosticNotices() {
        StandardDisplay(4_000_000).use { display ->
            val notices = mutableListOf<String>()
            display.onNotice = { notices += it }
            display.assumeLayout(640, 480)
            val armed = display.armForHighPerformance(wantsClipboard = true)
            // SetPixelFormat(20) + FBURequest(10) + AutoFBU(16) + AutoPasteboard(8) = 54 bytes.
            assertEquals(54, armed.size)
            assertEquals(0, armed[0].toInt()) // SetPixelFormat
            assertEquals(3, armed[20].toInt()) // FramebufferUpdateRequest
            assertEquals(1, armed[21].toInt()) // incremental
            assertEquals(9, armed[30].toInt()) // AutoFramebufferUpdate
            assertEquals(0x15, armed[46].toInt()) // AutoPasteboard
            assertEquals(1, armed[49].toInt()) // enabled

            // Accessibility (0x15, little-endian fields)
            val acc = ByteBuffer.allocate(16).apply {
                put(0x15)
                putInt(java.lang.Integer.reverseBytes(1))
                putInt(java.lang.Integer.reverseBytes(2))
                putInt(java.lang.Integer.reverseBytes(3))
                put(1); put(0) // length = 1 LE
                put(0x42)
            }.array()
            display.readMessage(DataInputStream(ByteArrayInputStream(acc)), {}, {})
            assertTrue(notices.single().startsWith("accessibility: feature=1 message=2 replyTo=3 bytes=1"))

            // UserRequest (0x23)
            val req = ByteBuffer.allocate(18).apply {
                put(0x23); put(0); putShort(14)
                putShort(1); putInt(9); putInt(8); putInt(7)
            }.array()
            display.readMessage(DataInputStream(ByteArrayInputStream(req)), {}, {})
            assertTrue(notices.last().startsWith("userRequest: version=1 request=9 first=8 second=7"))

            // SystemInfo (0x51)
            val info = ByteBuffer.allocate(26).apply {
                put(0x51); put(0); putInt(20)
                putShort(1); putInt(5); putInt(1); putInt(10); putInt(2)
                put(0xaa.toByte()); put(0xbb.toByte())
            }.array()
            display.readMessage(DataInputStream(ByteArrayInputStream(info)), {}, {})
            assertTrue(notices.last().startsWith("systemInfo: version=1 token=5 flags=0x1"))
        }
    }

    @Test fun highPerformanceControllerPreservesTypedHeldByAnotherViewerFailure() {
        val config = MediaNegotiation.setDisplayConfiguration(800, 600)
        HighPerformanceController({}).use { hp ->
            hp.start(config)
            val busy = ByteBuffer.allocate(16)
                .putShort(3).putShort(0).putInt(0)
                .putInt(1).putInt(1).array()
            val outcome = hp.mediaReply(busy) as HighPerformanceController.Outcome.Failed
            assertEquals(MediaFailure.HeldByAnotherViewer, outcome.failure)
        }
    }

    @Test fun pointerInputEmitsSmoothScrollAndTrackpadMagnifyPhases() {
        val scrolls = mutableListOf<List<Int>>()
        val magnifies = mutableListOf<Pair<Double, Long>>()
        val layout = Layout(width = 400, height = 400, availableHeight = 400, frameWidth = 800, frameHeight = 800)
        val input = PointerInput(
            initial = Viewport(layout),
            thresholds = Thresholds(density = 1f, slop = 6f, longPressMs = 400L, doubleTapMs = 250L),
            send = { _, _, _ -> },
        ).apply {
            onScroll = { x, y, dx, dy, phase, momentum, flags ->
                scrolls += listOf(x, y, dx, dy, phase, momentum, flags)
            }
            onMagnify = { _, _, delta, phase -> magnifies += delta to phase }
        }
        input.configure(layout, relative = true, allowInput = true)
        input.naturalScrolling = true

        // Two-finger vertical scroll emits began -> changed -> ended with continuous + inverted flags.
        input.pair(Point(100f, 100f), Point(140f, 100f), time = 0L)
        input.movePair(Point(100f, 120f), Point(140f, 120f))
        input.movePair(Point(100f, 135f), Point(140f, 135f))
        input.end(time = 50L)
        assertEquals(listOf(1, 2, 4), scrolls.map { it[4] })
        assertTrue(scrolls.all { it[6] == (MacEvents.SCROLL_FLAG_CONTINUOUS or MacEvents.SCROLL_FLAG_DIRECTION_INVERTED) })

        // Trackpad pinch emits magnify began -> ended.
        input.pair(Point(100f, 100f), Point(150f, 100f), time = 100L)
        input.movePair(Point(80f, 100f), Point(170f, 100f))
        input.end(time = 150L)
        assertEquals(listOf(1L, 4L), magnifies.map { it.second })
        assertTrue(magnifies.first().first > 0.0)
    }

    @Test fun clipboardRoundTripsTextAndPngFlavor() {
        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 1, 2, 3, 4)
        val content = ClipboardContent("caption", "<b>caption</b>", pngBytes)
        assertTrue(MacClipboard.canSend(content))
        val wire = MacClipboard.send(content)
        val input = DataInputStream(ByteArrayInputStream(wire))
        val decoded = MacClipboard.receiveContent(input.readUnsignedByte(), input, expectedToken = 0)
        assertEquals(content, decoded)

        val pngOnly = ClipboardContent("", png = pngBytes)
        val input2 = DataInputStream(ByteArrayInputStream(MacClipboard.send(pngOnly)))
        assertEquals(pngOnly, MacClipboard.receiveContent(input2.readUnsignedByte(), input2, expectedToken = 0))
    }

    @Test fun transferQueueTransitionsAndClearsCompletedItems() {
        val queue = TransferQueue()
        val first = queue.enqueue("a.bin", TransferQueue.Direction.DOWNLOAD)
        val second = queue.enqueue("b.bin", TransferQueue.Direction.UPLOAD)
        queue.start(first.id)
        queue.progress(first.id, 0.5)
        assertEquals(0.5, queue.items.value.first().progress, 0.001)
        queue.complete(first.id)
        queue.cancel(second.id)
        assertEquals(TransferQueue.State.COMPLETED, queue.items.value[0].state)
        assertEquals(TransferQueue.State.CANCELLED, queue.items.value[1].state)
        queue.clearCompleted()
        assertTrue(queue.items.value.isEmpty())
    }

    @Test fun macKeyboardLayoutIncludesModifiersArrowsAndFunctionRow() {
        assertEquals(6, MacKeyboardLayout.rows.size)
        val ids = MacKeyboardLayout.rows.flatMap { it.keys }.map { it.id }.toSet()
        for (expected in listOf("esc", "f1", "f12", "left", "right", "up", "down", "backspace", "return", "space")) {
            assertTrue("missing $expected", expected in ids)
        }
        val mods = MacKeyboardLayout.rows.flatMap { it.keys }
            .mapNotNull { (it.action as? MacKeyboardLayout.KeyAction.Modifier)?.auxiliary }
            .toSet()
        assertEquals(Auxiliary.entries.toSet(), mods)
    }
}
