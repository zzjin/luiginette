// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

/** Turns the last frame of a computer's screen into the JPEG the library shows. */
internal object ThumbnailEncoder {
    /** Neither side of a thumbnail exceeds this many pixels, matching the reference. */
    const val MAX_PIXEL_DIMENSION = 960
    const val JPEG_QUALITY = 80

    /** An aspect-preserving size for a [width]×[height] picture, scaled down to fit [maximumPixelDimension]. */
    fun fit(width: Int, height: Int, maximumPixelDimension: Int = MAX_PIXEL_DIMENSION): Pair<Int, Int> {
        require(width > 0 && height > 0)
        require(maximumPixelDimension > 0)
        val longest = maxOf(width, height)
        if (longest <= maximumPixelDimension) return width to height
        val scale = maximumPixelDimension.toDouble() / longest
        return (width * scale).roundToInt().coerceAtLeast(1) to
            (height * scale).roundToInt().coerceAtLeast(1)
    }

    /** JPEG bytes for [bitmap], or `null` when it cannot be encoded. */
    fun jpegData(bitmap: Bitmap, quality: Int = JPEG_QUALITY): ByteArray? {
        if (bitmap.width <= 0 || bitmap.height <= 0) return null
        val output = ByteArrayOutputStream()
        return if (bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)) output.toByteArray() else null
    }
}
