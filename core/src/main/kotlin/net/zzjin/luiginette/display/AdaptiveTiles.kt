// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's ARDProtocol AdaptiveTiles, following the MIT-licensed
// decoder in andrewtheguy/remotex, © 2026 Andrew Chen.

package net.zzjin.luiginette.display

import net.zzjin.luiginette.display.AdaptiveBits.Companion.natural
import net.zzjin.luiginette.display.AdaptiveBits.Companion.omittedBits

/** One connection's Standard-mode 0x3f3 decoder. Feed rectangles in order, on a single reader. */
internal class AdaptiveTiles {
    private var width = 0
    private var height = 0
    private var across = 0
    private var update = 0
    private var drawnAt = IntArray(0)
    private var copyTile = IntArray(0)
    private var copyPixel = IntArray(0)
    private var coded = PackedTiles(0, CODED_SIZE)

    private val cache = PackedTiles(CACHE_LIMIT + 1, CACHE_SIZE)
    private var cachedCount = 0
    private var lastWritten = 0
    private var lastDrawn = 0

    private var hasTables = false
    private val luminance = IntArray(64)
    private val chrominance = IntArray(64)
    private val transform = AdaptiveTransform()
    private val previous = Block()
    private val refined = Block()
    private val y = IntArray(64)
    private val cr = IntArray(64)
    private val cb = IntArray(64)
    private val tile = IntArray(64)

    /** Discards the old desktop's tile history. Quantisation tables and the refined cache survive. */
    fun resize(width: Int, height: Int) {
        require(width in 0..65535 && height in 0..65535 && width.toLong() * height <= (1 shl 26)) {
            "Invalid adaptive desktop size"
        }
        this.width = width
        this.height = height
        across = (width + 7) / 8
        val count = across * ((height + 7) / 8)
        coded = PackedTiles(count, CODED_SIZE)
        drawnAt = IntArray(count)
        copyTile = IntArray(count) { -1 }
        copyPixel = IntArray(count)
    }

    /**
     * Paints [body] (after its length) onto the full, tightly packed opaque ARGB framebuffer.
     * Tables may precede a resize and return false. A failed picture can have painted some tiles;
     * request a whole desktop at Full quality on [IllegalArgumentException], keeping the decoder's
     * tables for a later Adaptive switch.
     */
    fun decode(body: ByteArray, region: Bounds, pixels: IntArray): Boolean {
        require(body.size in 1..(96 shl 20)) { "Invalid adaptive payload length" }
        val kind = body.unsigned(0)
        if (kind == 2) {
            require(body.size == 129) { "Invalid adaptive tables" }
            for (i in 0 until 64) {
                luminance[i] = body.unsigned(i + 1)
                chrominance[i] = body.unsigned(i + 65)
            }
            hasTables = true
            return false
        }
        require(kind == 0 || kind == 1) { "Unknown adaptive update" }
        require(hasTables) { "Adaptive picture before tables" }
        require(region.left >= 0 && region.left < region.right && region.right <= width &&
            region.top >= 0 && region.top < region.bottom && region.bottom <= height &&
            pixels.size >= width * height) { "Adaptive rectangle outside desktop" }
        if (kind == 0) full(body, region, pixels) else partial(body, region, pixels)
        return true
    }

    private fun full(body: ByteArray, region: Bounds, pixels: IntArray) {
        require(body.size >= 6) { "Short adaptive header" }
        val offset = (body.unsigned(3) shl 16) or (body.unsigned(4) shl 8) or body.unsigned(5)
        val commands = AdaptiveBits(body, 6, offset)
        val data = AdaptiveBits(body, offset)
        commands.get(1) // Reserved bit before the first command.
        update++
        var command = 0
        var remaining = 0
        var single = BLACK
        var first = WHITE
        var second = 0xfffed5b5.toInt()
        var before = region.top * width + region.left
        var lastCoded = -1
        previous.clear()
        paint(region, pixels) { index, here ->
            if (remaining == 0) {
                command = commands.get(3)
                remaining = commands.tilesCovered()
            }
            remaining--
            drawnAt[index] = update
            copyTile[index] = -1
            val source = before
            before = here
            when (command) {
                0 -> tile.fill(WHITE)
                1 -> {
                    copyTile[index] = index - 1
                    copyPixel[index] = source
                    copy(pixels, source, here)
                }
                2 -> {
                    val above = here - 8 * width
                    if (index >= across) {
                        copyTile[index] = index - across
                        copyPixel[index] = above
                    }
                    copy(pixels, above, here)
                }
                3 -> masked(data, WHITE, BLACK)
                4 -> {
                    val two = data.bit()
                    val reuse = data.bit()
                    if (two) {
                        if (!reuse) {
                            first = colour(data)
                            second = colour(data)
                        }
                        masked(data, first, second)
                    } else {
                        if (!reuse) single = colour(data)
                        tile.fill(single)
                    }
                }
                5 -> {
                    if (data.bit()) {
                        if (lastCoded >= 0) {
                            coded.copy(lastCoded, index)
                            drawnAt[index] = drawnAt[lastCoded]
                            copyTile[index] = copyTile[lastCoded]
                            copyPixel[index] = copyPixel[lastCoded]
                        }
                    } else {
                        val keepChroma = data.bit()
                        val precision = body.unsigned(if (data.bit()) 2 else 1)
                        if (!keepChroma) {
                            previous.cb[0] = chromaDC(previous.cb[0], data)
                            previous.cr[0] = chromaDC(previous.cr[0], data)
                        }
                        previous.y[0] = (previous.y[0] - data.signedNumber()).toShort().toInt()
                        previous.y.fill(0, 1)
                        if (data.luminance(previous.y, precision)) remember(index, precision)
                    }
                    lastCoded = index
                    inverse(previous)
                }
                6 -> return@paint cached(data.get(16))
                7 -> return@paint cached(lastDrawn + 1)
            }
            true
        }
        require(commands.get(8) == 0x6d && data.get(8) == 0x6d) { "Missing adaptive full markers" }
    }

    private fun partial(body: ByteArray, region: Bounds, pixels: IntArray) {
        require(body.size >= 3) { "Short adaptive refinement header" }
        val crCount = minOf(64, body.unsigned(1))
        val cbCount = minOf(64, body.unsigned(2))
        val data = AdaptiveBits(body, 3)
        paint(region, pixels) { index, here ->
            when (data.get(2)) {
                0 -> return@paint false
                1 -> {
                    refine(data, index, crCount, cbCount)
                    inverse(refined)
                    store()
                }
                2 -> {
                    // A later full update to the source invalidates the original copy.
                    val source = copyTile[index]
                    if (source < 0 || drawnAt[source] != drawnAt[index]) return@paint false
                    copy(pixels, copyPixel[index], here)
                }
                3 -> return@paint cached(if (data.bit()) lastDrawn + 1 else data.get(16))
            }
            true
        }
        require(data.get(24) == 0x6d7673) { "Missing adaptive refinement marker" }
    }

    /** Coarse Y in zigzag order, two chroma DCs and the precision, all truncated to one byte. */
    private fun remember(index: Int, precision: Int) {
        val bytes = coded.page(index)
        val base = coded.base(index)
        for (k in 0 until 64) bytes[base + k] = previous.y[natural[k]].toByte()
        bytes[base + 64] = previous.cr[0].toByte()
        bytes[base + 65] = previous.cb[0].toByte()
        bytes[base + 66] = precision.toByte()
        bytes[base + 67] = 1
    }

    private fun refine(data: AdaptiveBits, index: Int, crCount: Int, cbCount: Int) {
        val bytes = coded.page(index)
        val base = coded.base(index)
        require(bytes[base + 67].toInt() != 0) { "Adaptive tile has no coefficients" }
        val precision = bytes.unsigned(base + 66)
        val count = data.get(6) + 1
        refined.y.fill(0)
        refined.y[0] = bytes[base].toInt()
        for (k in 1 until count) {
            refined.y[natural[k]] = data.refine(bytes[base + k].toInt(), omittedBits(k, precision))
        }
        data.chroma(refined.cr, bytes[base + 64].toInt(), crCount)
        data.chroma(refined.cb, bytes[base + 65].toInt(), cbCount)
    }

    /** The viewer writes entries 1 to 64,999 but accepts reads up to 65,000. */
    private fun store() {
        if (cachedCount < CACHE_LIMIT) cachedCount++
        lastWritten = if (lastWritten == CACHE_LIMIT - 1) 1 else lastWritten + 1
        val bytes = cache.page(lastWritten)
        val base = cache.base(lastWritten)
        for (k in 0 until 64) bytes[base + k] = refined.y[natural[k]].toByte()
        for (k in 0 until 15) bytes[base + 64 + k] = refined.cr[natural[k]].toByte()
        for (k in 0 until 20) bytes[base + 79 + k] = refined.cb[natural[k]].toByte()
    }

    private fun cached(entry: Int): Boolean {
        if (entry !in 1..cachedCount) return false
        val bytes = cache.page(entry)
        val base = cache.base(entry)
        refined.cr.fill(0)
        refined.cb.fill(0)
        for (k in 0 until 64) refined.y[natural[k]] = bytes[base + k].toInt()
        for (k in 0 until 15) refined.cr[natural[k]] = bytes[base + 64 + k].toInt()
        for (k in 0 until 20) refined.cb[natural[k]] = bytes[base + 79 + k].toInt()
        inverse(refined)
        lastDrawn = entry
        return true
    }

    private fun inverse(block: Block) {
        transform.inverse(block.y, luminance, y)
        transform.inverse(block.cb, chrominance, cb)
        transform.inverse(block.cr, chrominance, cr)
        for (i in 0 until 64) tile[i] = pixel(y[i], cb[i], cr[i])
    }

    private fun masked(data: AdaptiveBits, set: Int, clear: Int) {
        val rows = data.get(8)
        for (row in 0 until 8) {
            val mask = if (rows and (128 shr row) != 0) 255 else data.get(8)
            for (column in 0 until 8) {
                tile[row * 8 + column] = if (mask and (128 shr column) != 0) set else clear
            }
        }
    }

    /** A copy reads the desktop as one run of rows. Off-screen samples keep their old values. */
    private fun copy(pixels: IntArray, from: Int, here: Int) {
        val end = width * height
        for (row in 0 until 8) {
            val start = from + row * width
            for (column in 0 until 8) {
                val source = if (start >= 0 && start + column < end) start + column else here + row * width + column
                tile[row * 8 + column] = if (source < end) pixels[source] else BLACK
            }
        }
    }

    /** The tile grid starts at the rectangle's origin, not necessarily on a desktop tile boundary. */
    private inline fun paint(region: Bounds, pixels: IntArray, draw: (index: Int, here: Int) -> Boolean) {
        for (top in region.top until region.bottom step 8) {
            val rows = minOf(8, region.bottom - top)
            var index = (top / 8) * across + region.left / 8
            for (left in region.left until region.right step 8) {
                val here = top * width + left
                if (!draw(index++, here)) continue
                val columns = minOf(8, region.right - left)
                for (row in 0 until rows) {
                    tile.copyInto(pixels, here + row * width, row * 8, row * 8 + columns)
                }
            }
        }
    }

    private class Block {
        val y = IntArray(64)
        val cb = IntArray(64)
        val cr = IntArray(64)

        fun clear() {
            y.fill(0)
            cb.fill(0)
            cr.fill(0)
        }
    }

    /** Allocate only touched pages, never a JVM object per tile or a full second picture. */
    private class PackedTiles(count: Int, private val stride: Int) {
        private val pages = arrayOfNulls<ByteArray>((count + 255) / 256)

        fun base(index: Int) = (index and 255) * stride

        fun page(index: Int): ByteArray {
            val number = index ushr 8
            return pages[number] ?: ByteArray(256 * stride).also { pages[number] = it }
        }

        fun copy(from: Int, to: Int) {
            page(from).copyInto(page(to), base(to), base(from), base(from) + stride)
        }
    }

    private companion object {
        const val WHITE = -1
        const val BLACK = -0x1000000
        const val CODED_SIZE = 64 + 2 + 1 + 1
        const val CACHE_LIMIT = 65_000
        const val CACHE_SIZE = 64 + 15 + 20

        fun ByteArray.unsigned(index: Int): Int = this[index].toInt() and 255

        fun chromaDC(dc: Int, data: AdaptiveBits) = ((dc / 2 - data.signedNumber()) * 2).toShort().toInt()

        fun colour(data: AdaptiveBits) = pixel(data.get(8), data.get(6) shl 2, data.get(6) shl 2)

        /** JPEG's fixed-point YCbCr to RGB conversion, with opaque alpha. */
        fun pixel(y: Int, cb: Int, cr: Int): Int {
            val u = cb - 128
            val v = cr - 128
            val red = y + ((91_881 * v + 32_768) shr 16)
            val green = y + ((-46_802 * v - 22_554 * u + 32_768) shr 16)
            val blue = y + ((116_130 * u + 32_768) shr 16)
            return BLACK or (red.coerceIn(0, 255) shl 16) or (green.coerceIn(0, 255) shl 8) or blue.coerceIn(0, 255)
        }
    }
}
