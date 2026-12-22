// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package dev.luiginette.vnc

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.zip.Deflater
import org.junit.Assert.assertEquals
import org.junit.Test

class VncEncodingsTest {
    private val red = 0xffff0000.toInt()
    private val green = 0xff00ff00.toInt()
    private val blue = 0xff0000ff.toInt()

    private fun framebuffer(width: Int, height: Int) = VncFramebuffer(width, height)

    private fun input(build: DataOutputStream.() -> Unit): DataInputStream {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).apply(build)
        return DataInputStream(ByteArrayInputStream(bytes.toByteArray()))
    }

    private fun DataOutputStream.pixelBgrx(color: Int) {
        writeByte(color and 0xff)          // B
        writeByte(color shr 8 and 0xff)    // G
        writeByte(color shr 16 and 0xff)   // R
        writeByte(color shr 24 and 0xff)   // X
    }

    @Test fun rawWritesBgrxAsArgb() {
        val fb = framebuffer(2, 1)
        val input = input {
            pixelBgrx(red); pixelBgrx(green)
        }
        VncEncodings.decode(input, fb, 0, 0, 2, 1, VncEncodings.RAW)
        assertEquals(red, fb.pixels[0])
        assertEquals(green, fb.pixels[1])
    }

    @Test fun copyRectCopiesFromSource() {
        val fb = framebuffer(4, 2)
        fb.pixels[0] = red
        fb.pixels[1] = green
        val input = input {
            writeShort(0); writeShort(0)
        }
        VncEncodings.decode(input, fb, 2, 1, 2, 1, VncEncodings.COPY_RECT)
        assertEquals(red, fb.pixels[1 * 4 + 2])
        assertEquals(green, fb.pixels[1 * 4 + 3])
    }

    @Test fun rreFillsBackgroundThenSubrects() {
        val fb = framebuffer(4, 4)
        val input = input {
            writeInt(1) // one subrect
            pixelBgrx(blue) // background
            pixelBgrx(red) // subrect colour
            writeShort(1); writeShort(1); writeShort(2); writeShort(2)
        }
        VncEncodings.decode(input, fb, 0, 0, 4, 4, VncEncodings.RRE)
        assertEquals(blue, fb.pixels[0])
        assertEquals(red, fb.pixels[1 * 4 + 1])
        assertEquals(red, fb.pixels[2 * 4 + 2])
        assertEquals(blue, fb.pixels[0 * 4 + 3])
    }

    @Test fun correUsesSingleByteCoordinates() {
        val fb = framebuffer(4, 4)
        val input = input {
            writeInt(1)
            pixelBgrx(blue)
            pixelBgrx(green)
            writeByte(2); writeByte(2); writeByte(0); writeByte(0) // x=2, y=2, w=1, h=1
        }
        VncEncodings.decode(input, fb, 0, 0, 4, 4, VncEncodings.CORRE)
        assertEquals(green, fb.pixels[2 * 4 + 2])
        assertEquals(blue, fb.pixels[0])
    }

    @Test fun hextileBackgroundTile() {
        val fb = framebuffer(4, 4)
        val input = input {
            writeByte(2) // background specified, no raw, no foreground, no subrects
            pixelBgrx(red)
        }
        VncEncodings.decode(input, fb, 0, 0, 4, 4, VncEncodings.HEXTILE)
        assertEquals(red, fb.pixels[0])
        assertEquals(red, fb.pixels[4 * 3 + 3])
    }

    @Test fun hextileRawTile() {
        val fb = framebuffer(2, 2)
        val input = input {
            writeByte(1) // raw
            repeat(4) { pixelBgrx(green) }
        }
        VncEncodings.decode(input, fb, 0, 0, 2, 2, VncEncodings.HEXTILE)
        assertEquals(green, fb.pixels[3])
    }

    @Test fun zlibInflatesRawPixels() {
        val fb = framebuffer(2, 1)
        val plain = ByteArrayOutputStream().apply {
            DataOutputStream(this).apply {
                pixelBgrx(red); pixelBgrx(blue)
            }
        }.toByteArray()
        val deflater = Deflater().apply {
            setInput(plain)
            finish()
        }
        val compressed = ByteArray(plain.size + 64)
        val length = deflater.deflate(compressed)
        deflater.end()
        val input = input {
            writeInt(length)
            write(compressed, 0, length)
        }
        VncEncodings.decode(input, fb, 0, 0, 2, 1, VncEncodings.ZLIB)
        assertEquals(red, fb.pixels[0])
        assertEquals(blue, fb.pixels[1])
    }

    @Test fun zrleSolidTile() {
        val fb = framebuffer(4, 3)
        // One tile: subencoding 1 (solid) then one pixel, zlib-compressed.
        val tile = ByteArrayOutputStream().apply {
            write(1)
            DataOutputStream(this).apply { pixelBgrx(green) }
        }.toByteArray()
        val deflater = Deflater().apply {
            setInput(tile)
            finish()
        }
        val compressed = ByteArray(tile.size + 64)
        val length = deflater.deflate(compressed)
        deflater.end()
        val input = input {
            writeInt(length)
            write(compressed, 0, length)
        }
        VncEncodings.decode(input, fb, 0, 0, 4, 3, VncEncodings.ZRLE)
        for (pixel in fb.pixels) assertEquals(green, pixel)
    }

    @Test fun zrlePaletteTile() {
        val fb = framebuffer(2, 2)
        // Tile palette of 2 colours, 1 bit per pixel, rows MSB first: 10 01.
        val tile = ByteArrayOutputStream().apply {
            write(2)
            DataOutputStream(this).apply { pixelBgrx(red); pixelBgrx(blue) }
            write(0b10010000) // pixels 1,0,0,1
        }.toByteArray()
        val deflater = Deflater().apply {
            setInput(tile)
            finish()
        }
        val compressed = ByteArray(tile.size + 64)
        val length = deflater.deflate(compressed)
        deflater.end()
        val input = input {
            writeInt(length)
            write(compressed, 0, length)
        }
        VncEncodings.decode(input, fb, 0, 0, 2, 2, VncEncodings.ZRLE)
        assertEquals(blue, fb.pixels[0])
        assertEquals(red, fb.pixels[1])
        assertEquals(red, fb.pixels[2])
        assertEquals(blue, fb.pixels[3])
    }
}
