// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.desktop

import net.zzjin.luiginette.display.CursorImage
import net.zzjin.luiginette.display.CursorState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CursorUpdateTest {
    @Test fun onlyPositionChangesCountAsMovesEvenWhenTheReaderOutrunsTheView() {
        val image = DesktopImage()
        val first = CursorState(30, 40)
        image.cursor(first)
        val moves = image.remoteCursor.value.moves
        val arrow = first.copy(image = CursorImage(2, 1, 1, 0, intArrayOf(0, -1)))
        image.cursor(arrow)
        val bitmap = image.remoteCursor.value.bitmap
        assertNotNull(bitmap)
        image.cursor(arrow.copy(visible = false))
        assertEquals(moves, image.remoteCursor.value.moves)
        image.cursor(arrow.copy(x = 80))
        image.cursor(arrow)
        assertEquals(moves + 2, image.remoteCursor.value.moves)
        assertSame(bitmap, image.remoteCursor.value.bitmap)
        image.clear()
        assertEquals(CursorUpdate(), image.remoteCursor.value)
    }
}
