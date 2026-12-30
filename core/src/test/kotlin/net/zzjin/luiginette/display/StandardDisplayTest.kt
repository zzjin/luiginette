// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's ARDProtocol ServerParserTests for Standard mode.

package net.zzjin.luiginette.display

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.util.Random
import java.util.zip.Deflater
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class StandardDisplayTest {
    private val sent = mutableListOf<ByteArray>()
    private val received = mutableListOf<DesktopFrame>()

    private fun StandardDisplay.read(message: ByteArray) {
        // Every bulk read splits at a byte boundary, including lengths, pixels and flushes.
        val input = DataInputStream(object : ByteArrayInputStream(message) {
            override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, minOf(1, len))
        })
        readMessage(input, { sent += it }, { received += it.copy(pixels = it.pixels.copyOf()) })
        assertEquals(0, input.available())
    }

    @Test fun fullQualityAsksForAllScreensAndRearmsAfterEveryLayout() {
        StandardDisplay(100).use { display ->
            assertArrayEquals(hex(
                "00000000 20180001 00ff00ff00ff 100800000000 " +
                    "0200000b 00000000 0000044c 0000044d 0000044f 00000450 00000451 " +
                    "00000453 00000455 ffffff21 ffffff20 00000006 0d010000 00000000",
            ), display.setup())
            assertArrayEquals(hex("0d000000 00000003"), display.selectDisplay(3))
            val request = hex("0300 00000000 00040002 09000001 00000000 00000000 00040002")
            val disable = hex("09000001 ffffffff 00000000 00040002")
            repeat(2) { display.read(update(layout())) }
            assertEquals(2, sent.size)
            sent.forEach { assertArrayEquals(request, it) }
            assertTrue(display.assumeLayout(1000, 1000).isEmpty())
            assertArrayEquals(disable, display.pause())
            display.read(update(layout(), rect(0, 4, 2, ByteArray(32))))
            assertArrayEquals(disable, sent.last())
            assertTrue(received.isEmpty())
            assertArrayEquals(request, display.resume())
            display.read(update(rect(0, 4, 2, ByteArray(32))))
            assertEquals(1, received.size)
        }
    }

    @Test fun brokenAdaptivePicturesFallBackToACompleteLosslessRefresh() {
        StandardDisplay(8).use { display ->
            var fallback = false
            display.onQualityFallback = { fallback = true }
            display.read(update(layout()))
            val full = display.quality(false)
            val adaptive = display.quality(true)
            assertEquals(full.size + 4, adaptive.size)
            display.read(update(rect(0x3f3, 4, 2, counted(byteArrayOf(0)))))
            assertTrue(fallback)
            assertTrue(received.isEmpty())
            assertArrayEquals(full, sent.last())
            display.read(update(rect(0, 4, 2, ByteArray(32))))
            assertEquals(1, received.size)
        }
    }

    @Test fun inFlightAdaptiveRectanglesAfterSwitchingToFullDoNotRearmForever() {
        StandardDisplay(8).use { display ->
            var fallback = false
            display.onQualityFallback = { fallback = true }
            display.read(update(layout()))
            display.read(update(rect(0, 4, 2, ByteArray(32))))
            assertEquals(1, received.size)
            display.quality(true)
            display.quality(false)
            val sentBefore = sent.size
            // A rectangle the Mac had already encoded before it saw the Full-quality list.
            display.read(update(rect(0x3f3, 4, 2, counted(byteArrayOf(0)))))
            assertFalse(fallback)
            assertEquals(sentBefore, sent.size)
            // Lossless pixels resume without waiting for another encodings refresh.
            display.read(update(rect(0, 4, 2, ByteArray(32))))
            assertEquals(2, received.size)
        }
    }

    @Test fun theFirstPictureNeedsEveryScreenButNotTheGapBetweenThem() {
        StandardDisplay(8).use { display ->
            val next = layout(
                screen(9, 2, 4, 1, flags = 0),
                screen(3, 0, 2, 2, flags = 3),
                screen(5, 0, 2, 2, flags = 2),
                screen(6, 0, 0, 0, flags = 0),
            )
            display.read(update(next))
            val parsed = requireNotNull(display.layout)
            assertEquals(4, parsed.flags)
            assertEquals(listOf(3, 9), parsed.screens.map { it.id })
            assertEquals(-2, parsed.screens.first().points.left)
            assertEquals(2.0, parsed.screens.first().density, 0.0)
            val main = rect(0, 2, 2, hex("33221100 33221180 332211ff 33221100"))
            repeat(2) { display.read(update(main)) }
            assertTrue(received.isEmpty())
            display.read(update(rect(0, 2, 1, hex("0000ff00 01020300"), x = 2)))
            val first = received.single()
            val colour = 0xff112233.toInt()
            val black = 0xff000000.toInt()
            assertArrayEquals(intArrayOf(
                colour, colour, 0xffff0000.toInt(), 0xff030201.toInt(), colour, colour, black, black,
            ), first.pixels)
            display.read(update(rect(0, 1, 2, hex("ffffff00 ffffff00"), x = 1)))
            val changed = first.pixels.copyOf().apply { this[1] = -1; this[5] = -1 }
            assertArrayEquals(changed, received.last().pixels)
            assertEquals(first.generation, received.last().generation)
        }
    }

    @Test fun aSelectionInvalidatesEvenASameSizePictureAndOverridesDesktopSize() {
        StandardDisplay(8).use { display ->
            display.read(update(layout(), rect(0, 4, 2, ByteArray(32))))
            val selected = layout(screen(7, 2, 4, 1, flags = 1), selection = 7)
            display.read(update(selected, rect(-223, 1, 1), rect(0, 2, 2, ByteArray(16))))
            assertEquals(Bounds(0, 0, 4, 2), display.layout?.screens?.single()?.pixels)
            assertEquals(1, received.size)
            display.read(update(rect(0, 2, 2, ByteArray(16), x = 2)))
            assertEquals(2, received.size)
            assertTrue(received.last().generation > received.first().generation)
        }
    }

    @Test fun zlibHistorySpansRawUpdatesResizeAndBlockBoundaries() {
        StandardDisplay(50000).use { display ->
            val pattern = ByteArray(20000).also { Random(42).nextBytes(it) }
            val large = ByteArray(257 * 160 * 4).also { Random(51).nextBytes(it) }
            pattern.copyInto(large, large.size - pattern.size)
            val chunks = deflate(large, pattern)
            assertTrue(chunks[1].size < 1000)
            assertTrue(display.assumeLayout(257, 160).isNotEmpty())
            display.read(update(rect(6, 257, 160, counted(chunks[0]))))
            display.read(update(rect(0, 1, 1, ByteArray(4))))
            display.read(update(rect(-223, 100, 50), rect(6, 100, 50, counted(chunks[1]))))
            assertEquals(3, received.size)
            assertArrayEquals(colours(large), received.first().pixels)
            assertArrayEquals(colours(pattern), received.last().pixels)
        }
    }

    @Test fun serverInitIsOnlyAFallbackAndNeverPublishesEarly() {
        StandardDisplay(8).use { display ->
            display.setup(4, 2)
            display.read(update(rect(0, 1, 1, ByteArray(4))))
            assertEquals(1, sent.size)
            assertTrue(received.isEmpty())
            display.read(update(layout(), rect(0, 4, 2, ByteArray(32))))
            assertEquals(1, received.size)
            assertEquals(2, sent.size)
        }
    }

    @Test fun aLastRectangleEndsAnOpenUpdateBeforeTheNextMessage() {
        StandardDisplay(5).use { display ->
            val stream = hex("0000 ffff") + rect(-223, 1, 1) + rect(0, 1, 1, ByteArray(4)) +
                rect(-224) + hex("1400 0004 0001 000a")
            val input = DataInputStream(stream.inputStream())
            val statuses = mutableListOf<Int>()
            display.onStatus = { statuses += it }
            display.readMessage(input, {}, { received += it })
            assertEquals(1, received.size)
            assertTrue(statuses.isEmpty())
            display.readMessage(input, {}, {})
            assertEquals(listOf(10), statuses)
            assertEquals(0, input.available())
        }
    }

    @Test fun independentCursorStreamsUseTheirAlphaPlaneAndReuseCachedShapes() {
        StandardDisplay(1).use { display ->
            val shapes = mutableListOf<CursorState>()
            display.onCursor = { shapes += it }
            fun image(id: Int, raw: String) = rect(
                0x450, 2, 1, bytes { writeInt(id); write(counted(deflate(hex(raw)).single())) }, x = 1,
            )
            display.read(update(image(11, "33221100 ffffffff 8000"), rect(0x44c, x = 7, y = 9)))
            val first = requireNotNull(display.cursor.image)
            assertEquals(1, first.hotspotX)
            assertArrayEquals(intArrayOf(0x80112233.toInt(), 0xffffff), first.pixels)
            display.read(update(image(12, "00000000 00000000 0000"), rect(0x450, body = hex("0000000b 00000000"))))
            display.read(update(rect(0x450, 1, 1, hex("0000000b 00000002 0000"))))
            assertSame(first, display.cursor.image)
            display.read(hex("1400 0004 0001 000b"))
            assertFalse(shapes.last().visible)
            display.read(hex("1400 0004 0001 000c"))
            assertEquals(CursorState(7, 9, true, first), shapes.last())
            assertTrue(received.isEmpty())
        }
    }

    @Test fun lengthFramedMetadataDoesNotConsumeTheFollowingMessage() {
        StandardDisplay(8).use { display ->
            val statuses = mutableListOf<Int>()
            display.onStatus = { statuses += it }
            val sequence = listOf(
                "02", "1400 0002 0001", "1400 0006 0001 0002 ffff",
                "15 01000000 02000000 03000000 0200 6178", "2300 0002 0001 00000009 00000000 00000000",
                "5100 00000003 aabbcc", "1e000000 00000001 00000001 61", "20000000 00000001 00000000 00000000",
                "2200 00000008 00010002 00000001", "1400 0004 0001 0004",
            )
            val input = DataInputStream(hex(sequence.joinToString("")).inputStream())
            repeat(sequence.size) { display.readMessage(input, {}, {}) }
            assertEquals(listOf(2, 4), statuses)
            display.read(update(
                rect(0x451, body = hex("0002 0001")), rect(0x44d, body = ByteArray(10)),
                rect(0x453, body = hex("0001 aa")), rect(0x455, body = hex("0008 0001 00000001 0000")),
                rect(0x455, body = hex("0008 0001 00000000 ffff")), layout(),
            ))
            assertEquals(1, sent.size)
            assertTrue(display.secureInput)
            assertTrue(received.isEmpty())
        }
    }

    @Test fun clipboardReceivesOnlyTheTypeAndAnUntouchedPayload() {
        StandardDisplay(1).use { display ->
            val input = DataInputStream(hex("03 ab 1f cd").inputStream())
            val seen = mutableListOf<Pair<Int, Int>>()
            repeat(2) {
                display.readMessage(input, {}, {}) { type, body -> seen += type to body.readUnsignedByte() }
            }
            assertEquals(listOf(3 to 0xab, 31 to 0xcd), seen)
        }
    }

    @Test fun refusesInvalidSizesAndEncodingsBeforeWaitingForThePayload() {
        val invalid = listOf(
            hex("7f"), hex("5100 ffffffff"), update(rect(5)), update(rect(0x44f)),
            update(rect(-223, 65535, 65535)), update(rect(-223, 4, 3)),
            update(rect(0, 4, 1, x = 1)), update(rect(6, 1, 1, hex("ffffffff"))),
            update(rect(0x450, 1, 1, hex("00000007 40000000"))), update(rect(6, 1, 1, counted(hex("aaaa")))),
            update(rect(6, 1, 1, counted(deflate(ByteArray(4096)).single()))),
            update(rect(6, 2, 1, counted(deflate(ByteArray(4)).single()))),
        )
        for (message in invalid) {
            StandardDisplay(8).use { display ->
                display.assumeLayout(4, 2)
                assertThrows(IllegalArgumentException::class.java) { display.read(message) }
            }
        }
        assertTrue(received.isEmpty())
    }

    @Test fun seededMutationsRejectBadFieldsWithoutIndexingOutsideThePicture() {
        val random = Random(2026)
        val seed = update(layout(), rect(0, 4, 2, ByteArray(32)), rect(0x450, body = ByteArray(8)))
        repeat(500) {
            val changed = seed.copyOf()
            changed[random.nextInt(seed.size)] = random.nextInt(256).toByte()
            StandardDisplay(8).use { display ->
                try {
                    display.readMessage(DataInputStream(changed.inputStream()), {}, { picture ->
                        assertEquals(picture.width * picture.height, picture.pixels.size)
                        assertTrue(picture.pixels.size <= 8)
                    })
                } catch (_: IllegalArgumentException) {
                    // Invalid geometry, length or encoding.
                } catch (_: EOFException) {
                    // A valid length that asks for more than the fixture has.
                }
            }
        }
    }

    @Test fun aTruncatedUpdateNeverPublishesItsEarlierRectangles() {
        val message = update(layout(), rect(0, 4, 2, ByteArray(32)), rect(0, 1, 1, ByteArray(4)))
        for (end in message.indices) {
            StandardDisplay(8).use { display ->
                assertThrows(EOFException::class.java) { display.read(message.copyOf(end)) }
            }
        }
        assertTrue(received.isEmpty())
    }

    @Test fun autoPasteboardUsesOneToEnableAndTwoToDisable() {
        StandardDisplay(8).use { display ->
            assertArrayEquals(hex("15000001 00000000"), display.autoPasteboard(true))
            assertArrayEquals(hex("15000002 00000000"), display.autoPasteboard(false))
        }
    }

    @Test fun initialAdaptiveAndClipboardSwitchesShapeTheFirstRequests() {
        StandardDisplay(8).use { display ->
            display.initialAdaptive = true
            assertArrayEquals(hex(
                "00000000 20180001 00ff00ff00ff 100800000000 " +
                    "0200000c 00000000 0000044c 0000044d 0000044f 00000450 00000451 " +
                    "00000453 00000455 ffffff21 ffffff20 000003f3 00000006 0d010000 00000000",
            ), display.setup())
        }
        StandardDisplay(8).use { display ->
            display.highPerformance = true
            display.watchesPasteboard = false
            display.read(update(layout()))
            // SetPixelFormat(20) + FBURequest(10) + AutoFBU(16), without AutoPasteboard(8).
            assertEquals(46, sent.single().size)
            assertEquals(0, sent.single()[0].toInt())
        }
    }

    @Test fun virtualDisplayLayoutsKeepTheMacsScreenOrderAndUnclippedGeometry() {
        val sessionVirtual = requireNotNull(DesktopLayout.parse(layoutPayload(
            0x01000000,
            listOf(screen(11, 0, 2, 2, flags = 0), screen(12, 2, 4, 2, flags = 1)),
        )))
        assertEquals(listOf(11, 12), sessionVirtual.screens.map { it.id })

        val screenFlagged = requireNotNull(DesktopLayout.parse(layoutPayload(
            0x04000000,
            listOf(screen(21, 0, 2, 2, flags = 0x200), screen(22, 2, 4, 2, flags = 1)),
        )))
        assertEquals(listOf(21, 22), screenFlagged.screens.map { it.id })

        val standard = requireNotNull(DesktopLayout.parse(layoutPayload(
            0x04000000,
            listOf(screen(31, 0, 2, 2, flags = 0), screen(32, 2, 4, 2, flags = 1)),
        )))
        assertEquals(listOf(32, 31), standard.screens.map { it.id })

        val clipped = bytes {
            writeDouble(2.0)
            writeDouble(1.0)
            writeInt(41)
            listOf(0, -2, 4, 2).forEach { writeShort(it) } // points
            listOf(-2, -2, 4, 2).forEach { writeShort(it) } // pixels
            writeInt(1)
            write(ByteArray(16))
        }
        val outside = requireNotNull(DesktopLayout.parse(
            layoutPayload(0x04000000, listOf(clipped), width = 4, height = 4),
        ))
        val only = outside.screens.single()
        assertEquals(Bounds(-2, -2, 2, 4), only.wirePixels)
        assertEquals(Bounds(0, 0, 2, 4), only.pixels)

        assertNull(DesktopLayout.parse(bytes {
            write(hex("0005 ffff ffff ffff ffff"))
            writeInt(-1)
            writeInt(0x04000000)
            writeShort(1)
            write(screen(51, 0, 2, 2, flags = 1))
        }))
    }

    @Test fun brokenAdaptiveFallbackKeepsExistingPictureAndSkipsReArming() {
        StandardDisplay(8).use { display ->
            var fallback = false
            display.onQualityFallback = { fallback = true }
            display.read(update(layout(), rect(0, 4, 2, hex("11223300".repeat(8)))))
            assertEquals(1, received.size)
            val before = received.single().pixels.copyOf()
            assertTrue(before.all { it == 0xff332211.toInt() })
            display.quality(true)
            display.read(update(rect(0x3f3, 4, 2, counted(byteArrayOf(0)))))
            assertTrue(fallback)
            assertEquals(1, received.size)
            assertArrayEquals(before, received.single().pixels)
            assertArrayEquals(hex(
                "0200000b 00000000 0000044c 0000044d 0000044f 00000450 00000451 " +
                    "00000453 00000455 ffffff21 ffffff20 00000006 " +
                    "0300 00000000 00040002",
            ), sent.last())
            display.read(update(rect(0, 1, 1, hex("ffffffff"))))
            assertEquals(2, received.size)
            val after = received.last().pixels
            assertEquals(-1, after[0])
            assertArrayEquals(before.copyOfRange(1, before.size), after.copyOfRange(1, after.size))
        }
    }

    @Test fun failedAdaptiveDecodeKeepsLoadedTablesAndExistingPixels() {
        Framebuffer().use { framebuffer ->
            framebuffer.resize(DesktopLayout.single(4, 2))
            framebuffer.read(DataInputStream(ByteArray(32) { 0x11 }.inputStream()), Bounds(0, 0, 4, 2), null)
            val painted = requireNotNull(framebuffer.takeFrame())
            assertTrue(painted.pixels.all { it == 0xff111111.toInt() })
            framebuffer.tiles(byteArrayOf(2) + ByteArray(128) { 1 }, Bounds(0, 0, 4, 2))
            assertThrows(IllegalArgumentException::class.java) {
                framebuffer.tiles(byteArrayOf(0, 3, 5, 0, 0, 6, 0, 0), Bounds(0, 0, 4, 2))
            }
            // A valid full Adaptive frame still decodes without the tables being re-sent.
            framebuffer.tiles(
                byteArrayOf(0, 3, 5, 0, 0, 8, 0x03, 0x68, 0x6d),
                Bounds(0, 0, 4, 2),
            )
            val adaptive = requireNotNull(framebuffer.takeFrame())
            assertTrue(adaptive.pixels.all { it == -1 })
        }
    }

    @Test fun cursorStreamsAllowTrailingBytesAndAssignFreshIds() {
        val cache = CursorCache()
        val raw = byteArrayOf(0x33, 0x22, 0x11, 0x00, 0xff.toByte())
        val first = requireNotNull(
            cache.apply(9, Bounds(1, 2, 2, 3), zlib(raw) + byteArrayOf(0x7f, 0x00, 0x55)),
        )
        assertTrue(first.id != 0L)
        assertEquals(0xff112233.toInt(), first.pixels.single())
        assertEquals(1.0, first.scale.toDouble(), 0.0)
        assertSame(first, cache.apply(9, Bounds(1, 2, 2, 3), ByteArray(0)))
        val second = requireNotNull(cache.apply(9, Bounds(1, 2, 2, 3), zlib(raw)))
        assertTrue(second.id > first.id)
    }

    @Test fun cursorUpdatesDuringPauseAreReplayedOnResume() {
        StandardDisplay(8).use { display ->
            val states = mutableListOf<CursorState>()
            display.onCursor = { states += it }
            display.read(update(layout(), rect(0, 4, 2, ByteArray(32))))
            display.pause()
            display.read(update(rect(0x44c, x = 5, y = 6)))
            display.read(update(rect(0x44c, x = 7, y = 8)))
            assertTrue(states.isEmpty())
            assertEquals(7, display.cursor.x)
            assertEquals(8, display.cursor.y)
            display.resume()
            assertEquals(listOf(CursorState(7, 8)), states)
            // Resuming without a change while paused does not repeat the callback.
            display.pause()
            display.resume()
            assertEquals(1, states.size)
        }
    }

    private fun screen(id: Int, left: Int, right: Int, bottom: Int, flags: Int) = bytes {
        writeDouble(0.0)
        writeDouble(0.5)
        writeInt(id)
        listOf(0, left - 2, bottom, right - 2, 0, left, bottom, right).forEach { writeShort(it) }
        writeInt(flags)
        write(ByteArray(16))
    }

    private fun layoutPayload(
        flags: Int,
        screens: List<ByteArray>,
        width: Int = 4,
        height: Int = 2,
        selection: Int = -1,
    ) = bytes {
        write(hex("0005"))
        writeShort(width)
        writeShort(height)
        writeShort(width)
        writeShort(height)
        writeInt(selection)
        writeInt(flags)
        writeShort(screens.size)
        screens.forEach { write(it) }
    }

    private fun layout(vararg screens: ByteArray, selection: Int = -1): ByteArray {
        val records = screens.ifEmpty { arrayOf(screen(1, 0, 4, 2, flags = 1)) }
        val payload = layoutPayload(0x04000000, records.toList(), selection = selection)
        return rect(0x451, body = bytes { writeShort(payload.size); write(payload) })
    }

    private fun zlib(data: ByteArray): ByteArray {
        val deflater = Deflater()
        try {
            deflater.setInput(data)
            deflater.finish()
            val output = ByteArray(data.size * 2 + 128)
            val size = deflater.deflate(output)
            return output.copyOf(size)
        } finally {
            deflater.end()
        }
    }

    private fun rect(
        encoding: Int, width: Int = 0, height: Int = 0, body: ByteArray = byteArrayOf(), x: Int = 0, y: Int = 0,
    ) = bytes {
        listOf(x, y, width, height).forEach { writeShort(it) }
        writeInt(encoding)
        write(body)
    }

    private fun update(vararg rectangles: ByteArray) = bytes {
        writeShort(0)
        writeShort(rectangles.size)
        rectangles.forEach { write(it) }
    }

    private fun counted(body: ByteArray) = bytes { writeInt(body.size); write(body) }

    private fun bytes(block: DataOutputStream.() -> Unit): ByteArray {
        val output = ByteArrayOutputStream()
        DataOutputStream(output).block()
        return output.toByteArray()
    }

    private fun deflate(vararg chunks: ByteArray): List<ByteArray> {
        val stream = Deflater()
        try {
            return chunks.map {
                stream.setInput(it)
                val block = ByteArray(it.size * 2 + 128)
                block.copyOf(stream.deflate(block, 0, block.size, Deflater.SYNC_FLUSH))
            }
        } finally {
            stream.end()
        }
    }

    private fun colours(bytes: ByteArray) = IntArray(bytes.size / 4) { index ->
        val offset = index * 4
        -0x1000000 or (bytes[offset].toInt() and 255) or
            ((bytes[offset + 1].toInt() and 255) shl 8) or ((bytes[offset + 2].toInt() and 255) shl 16)
    }

    private fun hex(text: String) = text.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
