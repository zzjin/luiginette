// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's Framebuffer and ARDProtocol InflateStream.

package net.zzjin.luiginette.display

import java.io.DataInput
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.BitSet
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/** Complete, tightly packed opaque ARGB. [pixels] is read-only and borrowed until the callback returns. */
data class DesktopFrame(
    val width: Int,
    val height: Int,
    val pixels: IntArray,
    val generation: Long = 0,
    val dirty: Bounds? = null,
)

/** The pixel budget is checked on the combined desktop, not separately for each display. */
class DisplayTooLargeException(val width: Int, val height: Int) : IllegalArgumentException("Desktop exceeds pixel budget")

/** One connection's working picture. Resizing replaces the pixels, never the zlib dictionary. */
internal class Framebuffer : AutoCloseable {
    private val stream = Inflater()
    private val compressed = ByteArray(32 * 1024)
    private val block = ByteArray(64 * 1024)
    private val bgrx = ByteBuffer.wrap(block).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer()
    private var missing = BitSet()
    private var frame = DesktopFrame(0, 0, IntArray(0))
    private var dirty = false
    private var dirtyBounds: Bounds? = null
    private var adaptive: AdaptiveTiles? = null

    fun resize(layout: DesktopLayout) {
        val count = layout.width * layout.height
        val generation = frame.generation + 1
        // Drop the old buffer before allocating another desktop's worth of memory.
        if (count != frame.pixels.size) frame = DesktopFrame(0, 0, IntArray(0))
        val pixels = if (frame.pixels.size == count) frame.pixels else IntArray(count)
        pixels.fill(OPAQUE_BLACK)
        frame = DesktopFrame(layout.width, layout.height, pixels, generation)
        adaptive?.resize(layout.width, layout.height)
        dirty = false
        dirtyBounds = Bounds(0, 0, layout.width, layout.height)

        // The Mac may split the initial picture across updates. Overlapping strips must not
        // count twice and gaps between displays may never have a corresponding rectangle.
        missing = BitSet(count)
        for (screen in layout.screens) {
            val region = screen.pixels
            val left = maxOf(0, region.left)
            val top = maxOf(0, region.top)
            val right = minOf(frame.width, region.right)
            val bottom = minOf(frame.height, region.bottom)
            if (left < right && top < bottom) {
                for (row in top until bottom) {
                    val start = row * frame.width + left
                    missing.set(start, start + (right - left))
                }
            }
        }
    }

    fun tiles(body: ByteArray, region: Bounds) {
        require(frame.width > 0 && region.right <= frame.width && region.bottom <= frame.height)
        val decoder = adaptive ?: AdaptiveTiles().also {
            it.resize(frame.width, frame.height)
            adaptive = it
        }
        // Keep the decoder and its quantisation tables after a failed picture: the Mac only sends
        // the tables once, and a later Adaptive request could not decode without them.
        if (!decoder.decode(body, region, frame.pixels)) return
        for (row in region.top until region.bottom) {
            val start = row * frame.width + region.left
            missing.clear(start, start + region.width)
        }
        markDirty(region)
    }

    fun takeFrame(): DesktopFrame? {
        if (!dirty || !missing.isEmpty) return null
        val changed = dirtyBounds
        dirty = false
        dirtyBounds = null
        return frame.copy(dirty = changed)
    }

    private fun markDirty(region: Bounds) {
        if (region.empty) return
        dirty = true
        val existing = dirtyBounds
        dirtyBounds = if (existing == null) {
            region
        } else {
            Bounds(
                left = minOf(existing.left, region.left),
                top = minOf(existing.top, region.top),
                right = maxOf(existing.right, region.right),
                bottom = maxOf(existing.bottom, region.bottom),
            )
        }
    }

    /** Consumes a rectangle in small blocks, without a rectangle-sized compressed or raw copy. */
    fun read(input: DataInput, region: Bounds, compressedLength: Int?) {
        require(region.right <= frame.width && region.bottom <= frame.height) { "Rectangle outside desktop" }
        var remaining = region.width * region.height
        var row = region.top
        var column = 0
        var pending = compressedLength ?: 0
        while (remaining > 0) {
            val count = minOf(remaining, bgrx.capacity())
            if (compressedLength == null) {
                input.readFully(block, 0, count * 4)
            } else {
                pending = inflate(input, pending, count * 4)
            }
            var source = 0
            while (source < count) {
                val run = minOf(region.width - column, count - source)
                val start = row * frame.width + region.left + column
                bgrx.position(source)
                bgrx.get(frame.pixels, start, run)
                // X is not alpha, even when the Mac writes zero there.
                for (i in start until start + run) frame.pixels[i] = frame.pixels[i] or OPAQUE_BLACK
                if (!missing.isEmpty) missing.clear(start, start + run)
                source += run
                column += run
                if (column == region.width) {
                    column = 0
                    row++
                }
            }
            remaining -= count
        }
        if (compressedLength != null) inflate(input, pending, 0)
        markDirty(region)
    }

    /** A zero count drains the sync flush and probes for even one excess pixel byte. */
    private fun inflate(input: DataInput, pending: Int, count: Int): Int {
        var unread = pending
        var written = 0
        while (true) {
            if (stream.needsInput() && unread > 0) {
                val size = minOf(unread, compressed.size)
                input.readFully(compressed, 0, size)
                stream.setInput(compressed, 0, size)
                unread -= size
            }
            val n = try {
                stream.inflate(block, written, if (count == 0) 1 else count - written)
            } catch (e: DataFormatException) {
                throw IllegalArgumentException("Invalid zlib rectangle", e)
            }
            if (n > 0) {
                require(count != 0) { "Excess zlib pixels" }
                written += n
                if (written == count) return unread
            } else {
                require(!stream.needsDictionary() && stream.needsInput()) { "Invalid zlib stream" }
                if (unread == 0) {
                    require(count == 0) { "Short zlib rectangle" }
                    return 0
                }
            }
        }
    }

    fun discard(input: DataInput, length: Int) {
        var remaining = length
        while (remaining > 0) {
            val size = minOf(remaining, block.size)
            input.readFully(block, 0, size)
            remaining -= size
        }
    }

    override fun close() {
        adaptive = null
        stream.end()
        compressed.fill(0)
        block.fill(0)
        frame.pixels.fill(0)
        frame = DesktopFrame(0, 0, IntArray(0))
        dirty = false
        dirtyBounds = null
        missing = BitSet()
    }

    private companion object {
        const val OPAQUE_BLACK = -0x1000000
    }
}
