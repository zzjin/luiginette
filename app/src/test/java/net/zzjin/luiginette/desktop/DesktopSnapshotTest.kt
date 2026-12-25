// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.desktop

import android.graphics.Bitmap
import android.graphics.Color
import net.zzjin.luiginette.ThumbnailEncoder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36, 37])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DesktopSnapshotTest {
    @Test fun snapshotIsNullBeforeTheFirstFrame() {
        val image = DesktopImage()
        assertNull(image.snapshot())
        image.update(2, 2, IntArray(4) { Color.RED })
        assertNotNull(image.snapshot())
        image.clear()
        assertNull(image.snapshot())
    }

    @Test fun snapshotScalesDownAndIsIndependentOfLaterFrames() {
        val image = DesktopImage()
        val pixels = IntArray(8 * 4) { Color.RED }
        image.update(8, 4, pixels)
        val snapshot = image.snapshot(4)
        assertNotNull(snapshot)
        assertEquals(4, snapshot!!.width)
        assertEquals(2, snapshot.height)
        assertEquals(Color.RED, snapshot.getPixel(0, 0))

        image.update(8, 4, IntArray(8 * 4) { Color.BLUE })
        image.clear()
        assertEquals(Color.RED, snapshot.getPixel(3, 1))
    }

    @Test fun snapshotKeepsSmallFramesAndEncodesAsJPEG() {
        val image = DesktopImage()
        image.update(2, 1, intArrayOf(Color.RED, Color.BLUE))
        val snapshot = image.snapshot(ThumbnailEncoder.MAX_PIXEL_DIMENSION)
        assertNotNull(snapshot)
        assertEquals(2, snapshot!!.width)
        assertEquals(1, snapshot.height)
        val jpeg = ThumbnailEncoder.jpegData(snapshot)
        assertNotNull(jpeg)
        assertEquals(0xFF.toByte(), jpeg!![0])
        assertEquals(0xD8.toByte(), jpeg[1])
        assertArrayEquals(byteArrayOf(0xFF.toByte(), 0xD8.toByte()), jpeg.copyOfRange(0, 2))
    }
}
