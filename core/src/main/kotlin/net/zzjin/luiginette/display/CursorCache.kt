// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's ARDProtocol CursorCache.

package net.zzjin.luiginette.display

import java.util.zip.DataFormatException
import java.util.zip.Inflater

/** Shape and hotspot in Mac points. Read-only straight ARGB for Android's Bitmap.setPixels. */
class CursorImage(
    val width: Int,
    val height: Int,
    val hotspotX: Int,
    val hotspotY: Int,
    val pixels: IntArray,
    val id: Long = 0L,
    val scale: Float = 1f,
)

/** Only moves of the Mac's own mouse report coordinates, in framebuffer pixels. */
data class CursorState(
    val x: Int? = null,
    val y: Int? = null,
    val visible: Boolean = true,
    val image: CursorImage? = null,
)

/** Cache hits carry no shape bytes. The same key can also acquire an entirely new shape. */
internal class CursorCache {
    private val shapes = LinkedHashMap<Int, CursorImage>(16, 0.75f, true)
    private var stored = 0
    private var nextGeneration = 0L

    fun apply(id: Int, header: Bounds, payload: ByteArray): CursorImage? {
        if (payload.isEmpty()) return shapes[id]
        if (header.width !in 1..256 || header.height !in 1..256) return null
        val size = header.width * header.height
        // Each shape is a separate stream, not part of the framebuffer's zlib history.
        val raw = ByteArray(size * 5 + 1)
        val inflater = Inflater()
        try {
            inflater.setInput(payload)
            var written = 0
            while (written < raw.size) {
                val n = inflater.inflate(raw, written, raw.size - written)
                if (n == 0) break
                written += n
            }
            // A finished zlib stream may carry padding bytes after its end marker.
            if (written != size * 5 || inflater.needsDictionary()) return null
        } catch (_: DataFormatException) {
            return null
        } finally {
            inflater.end()
        }
        // The fourth byte is padding. Alpha occupies a separate plane after all the colours.
        val pixels = IntArray(size) { i ->
            (raw[size * 4 + i].toInt() shl 24) or
                ((raw[4 * i + 2].toInt() and 255) shl 16) or
                ((raw[4 * i + 1].toInt() and 255) shl 8) or
                (raw[4 * i].toInt() and 255)
        }
        val image = CursorImage(
            header.width,
            header.height,
            header.left,
            header.top,
            pixels,
            id = (++nextGeneration shl 32) or (id.toLong() and 0xffff_ffffL),
            scale = 1f,
        )
        val replaced = shapes.put(id, image)
        stored += size - (replaced?.pixels?.size ?: 0)
        // Cap both the number of keys and their combined decoded size (16 MiB).
        while (shapes.size > 256 || stored > 4 * 1024 * 1024) {
            val oldest = shapes.entries.iterator()
            stored -= oldest.next().value.pixels.size
            oldest.remove()
        }
        return image
    }

    fun clear() {
        shapes.clear()
        stored = 0
    }
}
