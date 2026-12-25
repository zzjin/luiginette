// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette

import android.graphics.Bitmap
import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36, 37])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ThumbnailTest {
    @Test fun fitScalesDownToTheMaximumSideKeepingAspectRatio() {
        assertEquals(960 to 480, ThumbnailEncoder.fit(2000, 1000))
        assertEquals(480 to 960, ThumbnailEncoder.fit(1000, 2000))
        assertEquals(800 to 600, ThumbnailEncoder.fit(800, 600))
        assertEquals(960 to 1, ThumbnailEncoder.fit(2000, 1))
    }

    @Test fun jpegDataEncodesAJPEG() {
        val bitmap = Bitmap.createBitmap(16, 8, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.RED)
        }
        val data = ThumbnailEncoder.jpegData(bitmap)
        assertNotNull(data)
        assertTrue(data!!.size > 2)
        assertEquals(0xFF.toByte(), data[0])
        assertEquals(0xD8.toByte(), data[1])
    }
}
