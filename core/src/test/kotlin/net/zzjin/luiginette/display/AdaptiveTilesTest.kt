// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's ARDProtocol AdaptiveTilesTests. The hand-built streams
// follow the MIT-licensed decoder in andrewtheguy/remotex, © 2026 Andrew Chen.

package net.zzjin.luiginette.display

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveTilesTest {
    /** The Mac's menu bar clock, captured on macOS 27.0 by marionettectl. */
    @Test fun theMacsRectanglesMatchTheOriginalDecodedPicture() {
        val resource = checkNotNull(javaClass.classLoader?.getResource("fixtures/adaptive")) {
            "Missing fixtures/adaptive test resources"
        }
        val directory = File(resource.toURI())
        val files = directory.listFiles()!!.filter { it.extension == "bin" }.sortedBy { it.name }
        assertEquals(4, files.size)
        val picture = Picture(2048, 64, withTables = false)
        files.forEachIndexed { index, file ->
            val (x, y, w, h) = file.nameWithoutExtension.split('-').takeLast(4).map { it.toInt() }
            assertEquals(index != 0, picture.decode(file.readBytes(), Bounds(x, y, x + w, y + h)))
        }
        // Swift hashes the little-endian UInt32 backing store, including unpainted black pixels.
        val bytes = ByteBuffer.allocate(2048 * 64 * 4).order(ByteOrder.LITTLE_ENDIAN)
        bytes.asIntBuffer().put(picture.pixels)
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes.array())
        assertEquals(
            "f39cbc17c9377392ebc929922f5dba500187ff331320e2884f513fe704ba2680",
            digest.joinToString("") { "%02x".format(it) },
        )
    }

    @Test fun aRepeatCoversTilesInRowsAndClipsBothEdges() {
        val picture = Picture(24, 16)
        assertTrue(picture.decode(full("000 1 0011 000 0"), Bounds(1, 2, 21, 14)))
        for (y in 0 until 16) for (x in 0 until 24) {
            val expected = if (x in 1..20 && y in 2..13) WHITE else BLACK
            assertEquals("($x,$y)", expected, picture.pixels[y * 24 + x])
        }
    }

    @Test fun longRepeatsCountInSevenBitGroups() {
        val bits = AdaptiveBits(pack("0 1 0011 1 1111 00000011 1 1111 10000101 00000010 1 1111 10000000 10000000 00000001"), 0)
        assertEquals(1, bits.tilesCovered())
        assertEquals(5, bits.tilesCovered())
        assertEquals(20, bits.tilesCovered())
        assertEquals(17 + 256 + 5, bits.tilesCovered())
        assertEquals(17 + 16384, bits.tilesCovered())
    }

    @Test fun signedNumbersCoverEveryLengthAndRejectAnEndlessPrefix() {
        val bits = AdaptiveBits(pack("00 010 011 1010 110101 11101010 111101111"), 0)
        assertArrayEquals(intArrayOf(0, 1, -1, 3, -6, 13, -23), IntArray(7) { bits.signedNumber() })
        assertThrows(IllegalArgumentException::class.java) { AdaptiveBits(ByteArray(16) { -1 }, 0).signedNumber() }
    }

    @Test fun aBlackAndWhiteTileIsARowMaskThenItsPixels() {
        val picture = Picture(8, 8)
        picture.decode(full("011 0", "01111111 10000001"))
        assertArrayEquals(intArrayOf(WHITE, BLACK, BLACK, BLACK, BLACK, BLACK, BLACK, WHITE), picture.pixels.copyOf(8))
        assertTrue(picture.pixels.drop(8).all { it == WHITE })
    }

    @Test fun singleAndPairedColoursCanBeReusedIndependently() {
        val picture = Picture(32, 8)
        val grey = "00 01001100 100000 100000"
        val pair = "10 01001100 010101 111111 00011101 111111 011010"
        picture.decode(full("100 1 0010", "$grey $pair 00000000 " + "11110000".repeat(8) + " 01 11 11111111"))
        val red = 0xfffa0300.toInt()
        val blue = 0xff0003f9.toInt()
        assertTrue(picture.tile(0).all { it == 0xff4c4c4c.toInt() })
        assertArrayEquals(IntArray(64) { if (it % 8 < 4) red else blue }, picture.tile(8))
        assertArrayEquals(picture.tile(0), picture.tile(16))
        assertTrue(picture.tile(24).all { it == red })
    }

    @Test fun reusingColoursBeforeReadingAnyUsesTheViewersOwnPair() {
        val picture = Picture(8, 8)
        picture.decode(full("100 0", "11 00000000 " + "10101010".repeat(8)))
        assertArrayEquals(IntArray(64) { if (it % 2 == 0) WHITE else 0xfffed5b5.toInt() }, picture.pixels)
    }

    @Test fun copiesTakeTheTileBeforeAndTheTileAbove() {
        val picture = Picture(16, 16)
        picture.decode(full("000 0 001 0 010 0 011 0", "0".repeat(72)))
        assertTrue(picture.tile(0).all { it == WHITE })
        assertTrue(picture.tile(8).all { it == WHITE })
        assertTrue(picture.tile(0, 8).all { it == WHITE })
        assertTrue(picture.tile(8, 8).all { it == BLACK })
    }

    @Test fun aPartialCopyUsesTheOldSourceOnlyUntilAnotherFullUpdate() {
        val picture = Picture(16, 8)
        picture.decode(full("000 0 001 0"))
        picture.pixels[8] = BLACK
        picture.pixels[0] = 0xff010203.toInt()
        picture.decode(partial("00 10"))
        assertEquals(0xff010203.toInt(), picture.pixels[8])
        picture.decode(full("000 0"), LEFT)
        picture.decode(partial("00 10"))
        assertEquals(0xff010203.toInt(), picture.pixels[8])
    }

    @Test fun aRefinedTileCanBeDrawnByIndexOrAsTheNextCachedTile() {
        val picture = Picture(16, 8)
        picture.decode(full("101 0 000 0", FLAT))
        assertTrue(picture.tile(0).all { it == GREY })
        assertTrue(picture.decode(partial(REFINE), LEFT))
        assertTrue(picture.tile(0).all { it == GREY })
        assertTrue(picture.tile(8).all { it == WHITE })
        picture.decode(full("111 0"), RIGHT)
        assertTrue(picture.tile(8).all { it == GREY })
        picture.decode(full("000 0"), LEFT)
        picture.decode(full("110 0", "0000000000000001"), LEFT)
        assertTrue(picture.tile(0).all { it == GREY })
        picture.decode(full("000 0"), LEFT)
        picture.decode(full("110 0", "0000000000001001"), LEFT)
        assertTrue(picture.tile(0).all { it == WHITE })
    }

    @Test fun aResizeKeepsTablesAndRefinedCoefficientsButNotTheOldTileRecords() {
        val picture = Picture(16, 8)
        // The repeat bit copies the preceding DCT record as well as its picture.
        picture.decode(full("101 1 0000", "$FLAT 1"))
        picture.decode(partial("$REFINE $REFINE"))
        picture.decoder.resize(8, 16)
        picture.pixels.fill(BLACK)
        picture.decode(partial("110 0000000000000001 111"), Bounds(0, 0, 8, 16))
        assertTrue(picture.pixels.all { it == GREY })
        assertThrows(IllegalArgumentException::class.java) { picture.decode(partial(REFINE), LEFT) }
    }

    @Test fun aRefinementRestoresLowBitsAndDecodesChromaWithJpegHuffmanCodes() {
        val picture = Picture(8, 8)
        // First AC is +8 at precision 3. Restore three low bits and a negative second AC.
        picture.decode(full("101 0", "010 00 010 0010"))
        val coarse = picture.pixels.copyOf()
        // Cr's AC symbol 0x04 (code 1011) followed by +15; Cb's 0x04 followed by -15.
        picture.decode(partial("01 000010 111 110101 0 1011 1111 1010 0 1011 0000 1010"))
        assertFalse(coarse.contentEquals(picture.pixels))
        val refined = picture.pixels.copyOf()
        assertTrue(refined.any { (it ushr 16 and 255) > (it and 255) })
        assertTrue(refined.any { (it ushr 16 and 255) < (it and 255) })
        picture.pixels.fill(BLACK)
        picture.decode(partial("111"))
        assertArrayEquals(refined, picture.pixels)
    }

    @Test fun invalidBoundsHeadersOffsetsAndMarkersAreRefused() {
        val picture = Picture(8, 8, withTables = false)
        val white = full("000 0")
        assertThrows(IllegalArgumentException::class.java) { picture.decode(white) }
        assertFalse(picture.decode(TABLES, EMPTY))
        for (region in listOf(Bounds(0, 0, 16, 8), Bounds(8, 0, 8, 0), Bounds(-1, 0, 8, 8), Bounds(0, 0, 8, -1))) {
            assertThrows(IllegalArgumentException::class.java) { picture.decode(white, region) }
        }
        assertThrows(IllegalArgumentException::class.java) { picture.decoder.decode(white, LEFT, IntArray(63)) }
        assertThrows(IllegalArgumentException::class.java) { picture.decoder.resize(65535, 65535) }
        for (bad in listOf(
            byteArrayOf(), byteArrayOf(2, 1), byteArrayOf(7), byteArrayOf(0, 3, 5), byteArrayOf(1, 14),
            byteArrayOf(0, 3, 5, 1, 0, 0), byteArrayOf(0, 3, 5, 0, 0, 6, 0, 0), byteArrayOf(1, 14, 19, 0),
            white.copyOf().apply { this[lastIndex] = 0 }, white.copyOf().apply { this[6] = 0 },
            partial("00").copyOf().apply { this[lastIndex] = 0 },
        )) assertThrows(IllegalArgumentException::class.java) { picture.decode(bad) }
        picture.decode(white)
        assertThrows(IllegalArgumentException::class.java) { picture.decode(partial(REFINE)) }
    }

    @Test fun randomBodiesNeverWritePastTheFramebufferOrThrowAnIndexError() {
        val random = Random(3)
        repeat(300) {
            val picture = Picture(40, 24, guard = 320)
            repeat(6) {
                val body = ByteArray(1 + random.nextInt(400)).also(random::nextBytes)
                body[0] = random.nextInt(2).toByte()
                if (body.size > 6 && body[0].toInt() == 0) {
                    body[3] = 0
                    body[4] = 0
                    body[5] = (6 + random.nextInt(minOf(255, body.size) - 5)).toByte()
                }
                val x = random.nextInt(40)
                val y = random.nextInt(24)
                val region = Bounds(x, y, x + 1 + random.nextInt(40 - x), y + 1 + random.nextInt(24 - y))
                try {
                    picture.decode(body, region)
                } catch (_: IllegalArgumentException) {
                    // Malformed input may be refused, but must not escape the caller's bounds.
                }
            }
            assertTrue(picture.pixels.drop(40 * 24).all { it == GUARD })
        }
    }

    @Test fun theReferenceTransformRoundsAndLimitsItsOutput() {
        val transform = AdaptiveTransform()
        val samples = IntArray(64)
        val ones = IntArray(64) { 1 }
        for ((dc, expected) in listOf(80 to 138, 2000 to 255, -2000 to 0)) {
            transform.inverse(IntArray(64).apply { this[0] = dc }, ones, samples)
            assertTrue(samples.all { it == expected })
        }
        transform.inverse(IntArray(64).apply { this[1] = 100 }, ones, samples)
        assertTrue(samples[0] > samples[3] && samples[3] > 128)
        for (row in 0 until 8) {
            for (x in 0 until 8) assertEquals(samples[x], samples[row * 8 + x])
            for (x in 0 until 4) assertEquals(256, samples[row * 8 + x] + samples[row * 8 + 7 - x])
        }
    }

    private class Picture(private val width: Int, height: Int, withTables: Boolean = true, guard: Int = 0) {
        val decoder = AdaptiveTiles()
        val pixels = IntArray(width * height + guard) { if (it < width * height) BLACK else GUARD }
        val bounds = Bounds(0, 0, width, height)

        init {
            decoder.resize(width, height)
            if (withTables) decode(TABLES, EMPTY)
        }

        fun decode(body: ByteArray, region: Bounds = bounds) = decoder.decode(body, region, pixels)
        fun tile(x: Int, y: Int = 0) = IntArray(64) { pixels[(y + it / 8) * width + x + it % 8] }
    }

    private fun pack(text: String) = text.replace(" ", "").chunked(8).map { it.padEnd(8, '0').toInt(2).toByte() }.toByteArray()

    private fun full(commands: String, data: String = ""): ByteArray {
        val stream = pack("0 $commands 01101101")
        return byteArrayOf(0, 3, 5, 0, 0, (6 + stream.size).toByte()) + stream + pack("$data 01101101")
    }

    private fun partial(data: String) = byteArrayOf(1, 14, 19) + pack("$data 01101101 01110110 01110011")

    private companion object {
        val TABLES = byteArrayOf(2) + ByteArray(128) { 1 }
        val EMPTY = Bounds(0, 0, 0, 0)
        val LEFT = Bounds(0, 0, 8, 8)
        val RIGHT = Bounds(8, 0, 16, 8)
        const val WHITE = -1
        const val BLACK = -0x1000000
        val GREY = 0xff7f7f7f.toInt()
        const val GUARD = 0x12345678
        // DC -8, all other coefficients zero, with unit quantisation: a flat grey of 127.
        const val FLAT = "000 00 00 11100000 0010"
        const val REFINE = "01 000000 0 1010 0 1010"
    }
}
