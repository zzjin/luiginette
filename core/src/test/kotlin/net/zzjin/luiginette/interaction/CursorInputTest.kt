// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package net.zzjin.luiginette.interaction

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CursorInputTest {
    private val layout = Layout(400, 400, 400, 800, 400)
    private val events = mutableListOf<Triple<Int, Int, Int>>()
    private val pointer = PointerInput(Viewport(layout), Thresholds(1f, 8f, 450, 300)) { x, y, mask ->
        events.add(Triple(x, y, mask))
    }

    @Test fun observingAMoveSetsTheNextTrackpadTargetWithoutSendingInput() {
        pointer.configure(layout, true, false)
        assertTrue(pointer.remoteCursor(Pixel(80f, 120f)))
        assertEquals(Point(40f, 160f), pointer.view.project(pointer.cursor))
        pointer.configure(layout, true, true)
        assertTrue(events.isEmpty())
        pointer.begin(Point(100f, 100f), 0)
        pointer.move(Point(110f, 100f), 100)
        assertFalse(pointer.remoteCursor(Pixel(700f, 300f)))
        pointer.move(Point(120f, 100f), 110)
        pointer.end(150)
        assertEquals(listOf(Triple(100, 120, 0), Triple(120, 120, 0)), events)
    }

    @Test fun remoteMotionDoesNotRedirectTheReleaseOfALocalButton() {
        pointer.configure(layout, false, true)
        pointer.mouse(Point(200f, 200f), 1)
        assertFalse(pointer.remoteCursor(Pixel(50f, 50f)))
        pointer.cancel()
        assertEquals(listOf(Triple(400, 200, 1), Triple(400, 200, 0)), events)
    }
}
