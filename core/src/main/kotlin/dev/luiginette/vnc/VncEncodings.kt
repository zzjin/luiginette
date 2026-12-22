// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Pure-Kotlin decoders for the RFB encodings this client requests (Raw, CopyRect, RRE, CoRRE,
// Hextile, Zlib, ZRLE) into ARGB pixels. Tight/Ultra are deliberately not requested: Tight
// needs a JPEG decoder, which Android's core module cannot supply.

package dev.luiginette.vnc

import java.io.DataInput
import java.util.zip.Inflater

/** The working VNC picture: packed ARGB, replaced (black) on resize like the reference. */
class VncFramebuffer(var width: Int, var height: Int) {
    var pixels: IntArray = IntArray(maxOf(1, width) * maxOf(1, height))
        private set
    var bpp: Int = 4
        private set

    fun resize(newWidth: Int, newHeight: Int) {
        width = newWidth
        height = newHeight
        pixels = IntArray(maxOf(1, width) * maxOf(1, height))
    }

    fun setPixelFormat8bpp() {
        bpp = 1
    }

    fun setPixelFormat32bpp() {
        bpp = 4
        // Reduce the existing picture into colour space next time it is read; pixels already
        // ARGB are kept (display only), matching the shim's keep-the-picture approach.
    }
}

object VncEncodings {
    const val RAW = 0
    const val COPY_RECT = 1
    const val RRE = 2
    const val CORRE = 4
    const val HEXTILE = 5
    const val ZLIB = 6
    const val ZRLE = 16

    const val RICH_CURSOR = -239
    const val X_CURSOR = -240
    const val POINTER_POS = -232
    const val NEW_FB_SIZE = -223
    const val LAST_RECT = -224

    /** Encodings requested, in preference order, followed by the pseudo-encodings we decode. */
    val requested: IntArray = intArrayOf(
        ZRLE, COPY_RECT, HEXTILE, ZLIB, CORRE, RRE, RAW,
        RICH_CURSOR, X_CURSOR, POINTER_POS, NEW_FB_SIZE, LAST_RECT,
    )

    private class Streams {
        val zlib = Inflater()
        val zrle = Inflater()
        var hextileBg = 0
        var hextileFg = 0
    }

    private val streams = ThreadLocal.withInitial { Streams() }

    /** 32bpp BGRX (LE, shifts 16/8/0) or 8bpp 3-3-2 expanded exactly like the reference shim. */
    fun pixel(input: DataInput, bpp: Int): Int = if (bpp == 4) {
        val b = input.readUnsignedByte()
        val g = input.readUnsignedByte()
        val r = input.readUnsignedByte()
        input.readUnsignedByte()
        (0xff shl 24) or (r shl 16) or (g shl 8) or b
    } else {
        val px = input.readUnsignedByte()
        val r = (px shr 5 and 7) * 255 / 7
        val g = (px shr 2 and 7) * 255 / 7
        val b = (px and 3) * 255 / 3
        (0xff shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun pixelFrom(bytes: ByteArray, offset: Int, bpp: Int): Int = if (bpp == 4) {
        val b = bytes[offset].toInt() and 0xff
        val g = bytes[offset + 1].toInt() and 0xff
        val r = bytes[offset + 2].toInt() and 0xff
        (0xff shl 24) or (r shl 16) or (g shl 8) or b
    } else {
        val px = bytes[offset].toInt() and 0xff
        val r = (px shr 5 and 7) * 255 / 7
        val g = (px shr 2 and 7) * 255 / 7
        val b = (px and 3) * 255 / 3
        (0xff shl 24) or (r shl 16) or (g shl 8) or b
    }

    fun decode(
        input: DataInput,
        framebuffer: VncFramebuffer,
        x: Int,
        y: Int,
        width: Int,
        height: Int,
        encoding: Int,
    ) {
        require(x + width <= framebuffer.width && y + height <= framebuffer.height) { "Rect outside framebuffer" }
        when (encoding) {
            RAW -> raw(input, framebuffer, x, y, width, height)
            COPY_RECT -> {
                val sx = input.readUnsignedShort()
                val sy = input.readUnsignedShort()
                for (row in 0 until height) {
                    val source = (sy + row) * framebuffer.width + sx
                    val dest = (y + row) * framebuffer.width + x
                    System.arraycopy(framebuffer.pixels, source, framebuffer.pixels, dest, width)
                }
            }
            RRE -> rre(input, framebuffer, x, y, width, height, corre = false)
            CORRE -> rre(input, framebuffer, x, y, width, height, corre = true)
            HEXTILE -> hextile(input, framebuffer, x, y, width, height)
            ZLIB -> zlib(input, framebuffer, x, y, width, height)
            ZRLE -> zrle(input, framebuffer, x, y, width, height)
            else -> throw IllegalArgumentException("Unknown rect encoding $encoding")
        }
    }

    private fun raw(input: DataInput, fb: VncFramebuffer, x: Int, y: Int, width: Int, height: Int) {
        for (row in 0 until height) {
            var index = (y + row) * fb.width + x
            repeat(width) { fb.pixels[index++] = pixel(input, fb.bpp) }
        }
    }

    private fun inflateRect(input: DataInput, inflater: Inflater, size: Int): ByteArray {
        val length = input.readInt()
        require(length in 0..(64 shl 20)) { "Compressed rect outside its bounds" }
        val compressed = ByteArray(length).also { input.readFully(it) }
        inflater.setInput(compressed)
        val out = ByteArray(size)
        var offset = 0
        while (offset < size) {
            val produced = inflater.inflate(out, offset, size - offset)
            if (produced <= 0) break
            offset += produced
        }
        require(offset == size) { "Decompressed rect is short" }
        return out
    }

    private fun zlib(input: DataInput, fb: VncFramebuffer, x: Int, y: Int, width: Int, height: Int) {
        val data = inflateRect(input, streams.get().zlib, width * height * fb.bpp)
        var offset = 0
        for (row in 0 until height) {
            var index = (y + row) * fb.width + x
            repeat(width) {
                fb.pixels[index++] = pixelFrom(data, offset, fb.bpp)
                offset += fb.bpp
            }
        }
    }

    private fun rre(input: DataInput, fb: VncFramebuffer, x: Int, y: Int, width: Int, height: Int, corre: Boolean) {
        val count = input.readInt()
        require(count >= 0 && count <= 1_000_000) { "Subrect count outside its bounds" }
        val background = pixel(input, fb.bpp)
        fillRect(fb, x, y, width, height, background)
        repeat(count) {
            val color = pixel(input, fb.bpp)
            val sx: Int
            val sy: Int
            val sw: Int
            val sh: Int
            if (corre) {
                sx = input.readUnsignedByte()
                sy = input.readUnsignedByte()
                sw = input.readUnsignedByte() + 1
                sh = input.readUnsignedByte() + 1
            } else {
                sx = input.readUnsignedShort()
                sy = input.readUnsignedShort()
                sw = input.readUnsignedShort()
                sh = input.readUnsignedShort()
            }
            require(sx + sw <= width && sy + sh <= height) { "Subrect outside its rect" }
            fillRect(fb, x + sx, y + sy, sw, sh, color)
        }
    }

    private fun fillRect(fb: VncFramebuffer, x: Int, y: Int, width: Int, height: Int, color: Int) {
        for (row in y until y + height) {
            var index = row * fb.width + x
            repeat(width) { fb.pixels[index++] = color }
        }
    }

    private fun hextile(input: DataInput, fb: VncFramebuffer, x: Int, y: Int, width: Int, height: Int) {
        val streams = streams.get()
        var tileY = 0
        while (tileY < height) {
            val tileH = minOf(16, height - tileY)
            var tileX = 0
            while (tileX < width) {
                val tileW = minOf(16, width - tileX)
                val flags = input.readUnsignedByte()
                if (flags and 1 != 0) {
                    rawTile(input, fb, x + tileX, y + tileY, tileW, tileH)
                } else {
                    if (flags and 2 != 0) streams.hextileBg = pixel(input, fb.bpp)
                    fillRect(fb, x + tileX, y + tileY, tileW, tileH, streams.hextileBg)
                    if (flags and 4 != 0) streams.hextileFg = pixel(input, fb.bpp)
                    if (flags and 8 != 0) {
                        val count = input.readUnsignedByte()
                        repeat(count) {
                            val xy = input.readUnsignedByte()
                            val wh = input.readUnsignedByte()
                            val sx = x + tileX + ((xy shr 4) and 0x0f)
                            val sy = y + tileY + (xy and 0x0f)
                            val sw = ((wh shr 4) and 0x0f) + 1
                            val sh = (wh and 0x0f) + 1
                            if (sx + sw <= x + tileX + tileW && sy + sh <= y + tileY + tileH) {
                                fillRect(fb, sx, sy, sw, sh, streams.hextileFg)
                            }
                        }
                    }
                }
                tileX += 16
            }
            tileY += 16
        }
    }

    private fun rawTile(input: DataInput, fb: VncFramebuffer, x: Int, y: Int, width: Int, height: Int) {
        raw(input, fb, x, y, width, height)
    }

    private fun zrle(input: DataInput, fb: VncFramebuffer, x: Int, y: Int, width: Int, height: Int) {
        val length = input.readInt()
        require(length in 0..(64 shl 20)) { "ZRLE rect outside its bounds" }
        val compressed = ByteArray(length).also { input.readFully(it) }
        val inflater = streams.get().zrle
        // A Mac keeps one zlib stream for the whole connection; a finished one (tests, or a
        // server that ends it) must be reset before new input.
        if (inflater.finished()) inflater.reset()
        inflater.setInput(compressed)
        val data = java.io.ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        while (!inflater.needsInput()) {
            val produced = inflater.inflate(chunk)
            if (produced <= 0) break
            data.write(chunk, 0, produced)
        }
        val bytes = data.toByteArray()
        var offset = 0
        fun nextByte(): Int {
            require(offset < bytes.size) { "ZRLE tile data is short" }
            return bytes[offset++].toInt() and 0xff
        }
        fun nextPixel(): Int {
            require(offset + fb.bpp <= bytes.size) { "ZRLE tile data is short" }
            return pixelFrom(bytes, offset.also { offset += fb.bpp }, fb.bpp)
        }
        var tileY = 0
        while (tileY < height) {
            val tileH = minOf(16, height - tileY)
            var tileX = 0
            while (tileX < width) {
                val tileW = minOf(16, width - tileX)
                val sub = nextByte()
                when {
                    sub == 0 -> { // plain
                        for (row in 0 until tileH) {
                            var index = (y + tileY + row) * fb.width + x + tileX
                            repeat(tileW) { fb.pixels[index++] = nextPixel() }
                        }
                    }
                    sub == 1 -> { // solid
                        fillRect(fb, x + tileX, y + tileY, tileW, tileH, nextPixel())
                    }
                    sub in 2..127 -> { // packed palette
                        val palette = IntArray(sub) { nextPixel() }
                        val bits = bitsForPalette(sub)
                        val mask = (1 shl bits) - 1
                        var bitBuffer = 0
                        var bitCount = 0
                        fun nextIndex(): Int {
                            while (bitCount < bits) {
                                bitBuffer = (bitBuffer shl 8) or nextByte()
                                bitCount += 8
                            }
                            val shift = bitCount - bits
                            val value = (bitBuffer shr shift) and mask
                            bitCount -= bits
                            bitBuffer = if (bitCount == 0) 0 else bitBuffer and ((1 shl bitCount) - 1)
                            return value
                        }
                        for (row in 0 until tileH) {
                            var index = (y + tileY + row) * fb.width + x + tileX
                            repeat(tileW) { fb.pixels[index++] = palette[nextIndex()] }
                        }
                    }
                    else -> throw IllegalArgumentException("Bad ZRLE subencoding $sub")
                }
                tileX += 16
            }
            tileY += 16
        }
    }

    private fun bitsForPalette(size: Int): Int = when {
        size <= 2 -> 1
        size <= 4 -> 2
        size <= 8 -> 3
        size <= 16 -> 4
        size <= 32 -> 5
        size <= 64 -> 6
        else -> 7
    }
}
