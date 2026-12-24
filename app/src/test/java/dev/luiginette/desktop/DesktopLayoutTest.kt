// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette.desktop

import dev.luiginette.interaction.Layout
import dev.luiginette.interaction.Viewport
import dev.luiginette.interaction.Zoom
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopLayoutTest {
    @Test fun windowedAreaExcludesBarsWhileFullScreenUsesWholeWindow() {
        val windowed = desktopBounds(2520, 1680, left = 0, top = 105, right = 0, bottom = 18)
        assertEquals(DesktopArea(0, 105, 2520, 1557), windowed)

        val fullScreen = desktopBounds(2520, 1680, left = 0, top = 0, right = 0, bottom = 0)
        assertEquals(DesktopArea(0, 0, 2520, 1680), fullScreen)

        val fitWindowed = Viewport(Layout(windowed!!.width, windowed.height, windowed.height, 2520, 1680))
        assertTrue(fitWindowed.scale < 1f)
        assertFalse(fitWindowed.pannable)

        val fitFullScreen = Viewport(Layout(fullScreen!!.width, fullScreen.height, fullScreen.height, 2520, 1680))
        assertEquals(1f, fitFullScreen.scale, 0.0001f)
        assertFalse(fitFullScreen.pannable)

        // The same Mac frame becomes larger locally in full screen without any frame change.
        val actualWindowed = fitWindowed.withZoom(Zoom.Actual)
        assertEquals(1f, actualWindowed.scale, 0.0001f)
        assertTrue(actualWindowed.scale > fitWindowed.scale)
        assertTrue(actualWindowed.pannable)
    }

    @Test fun keyboardSizedFitAreaDoesNotCreateASecondLocalScroll() {
        // Column.imePadding() has already reduced the available height by the keyboard.
        val area = desktopBounds(2520, 900, left = 0, top = 105, right = 0, bottom = 18)
        val layout = Layout(area!!.width, area.height, area.height, 2520, 1680)
        val fit = Viewport(layout)
        assertFalse(fit.pannable)
        assertEquals(area.height.toFloat(), fit.height, 0.5f)
        assertEquals((layout.width - fit.width) / 2f, fit.origin.x, 0.5f)
        assertEquals(0f, fit.origin.y, 0.5f)

        // The visible fit changes only locally when the keyboard opens.
        val beforeKeyboard = Viewport(Layout(2520, 1557, 1557, 2520, 1680))
        assertTrue(fit.scale < beforeKeyboard.scale)
    }

    @Test fun collapsedWindowLeavesNoUsableDesktopArea() {
        assertNull(desktopBounds(100, 100, left = 0, top = 60, right = 0, bottom = 50))
        assertNull(desktopBounds(0, 100, left = 0, top = 0, right = 0, bottom = 0))
    }
}
