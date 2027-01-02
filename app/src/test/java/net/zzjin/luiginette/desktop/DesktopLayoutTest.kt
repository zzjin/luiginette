// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.desktop

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import net.zzjin.luiginette.interaction.Layout
import net.zzjin.luiginette.interaction.Point
import net.zzjin.luiginette.interaction.Viewport
import net.zzjin.luiginette.interaction.Zoom
import net.zzjin.luiginette.ssh.SftpAttrs
import net.zzjin.luiginette.ssh.SftpEntry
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
        // Actual top/bottom bars are kept: 105px above, 18px below.
        assertEquals(105f, windowed.top + fitWindowed.origin.y, 0.5f)
        assertEquals(18f, 1680f - (windowed.top + fitWindowed.origin.y + fitWindowed.height), 0.5f)

        val fitFullScreen = Viewport(Layout(fullScreen!!.width, fullScreen.height, fullScreen.height, 2520, 1680))
        assertEquals(1f, fitFullScreen.scale, 0.0001f)
        assertFalse(fitFullScreen.pannable)

        // The same Mac frame becomes larger locally in full screen without any frame change.
        val actualWindowed = fitWindowed.withZoom(Zoom.Actual)
        assertEquals(1f, actualWindowed.scale, 0.0001f)
        assertTrue(actualWindowed.scale > fitWindowed.scale)
        assertTrue(actualWindowed.pannable)
    }

    @Test fun asymmetricInsetsFitMaxInTheActualSafeRectangle() {
        // L=96, R=89 (total 185), top=105, bottom=18: keep each side's actual inset.
        val split = desktopBounds(2520, 1680, left = 96, top = 105, right = 89, bottom = 18)
        assertEquals(DesktopArea(96, 105, 2335, 1557), split)

        // Mirrored sensors/bars keep the same safe rectangle size but shift its origin.
        val flipped = desktopBounds(2520, 1680, left = 89, top = 18, right = 96, bottom = 105)
        assertEquals(DesktopArea(89, 18, 2335, 1557), flipped)

        val fit = Viewport(Layout(split!!.width, split.height, split.height, 2520, 1680))
        assertEquals(0.9266f, fit.scale, 0.0002f)
        assertEquals(0f, fit.origin.x, 0.5f)
        assertEquals(105f, split.top + fit.origin.y, 0.5f)
        assertEquals(96f, split.left + fit.origin.x, 0.5f)
        assertEquals(89f, 2520f - (split.left + fit.origin.x + fit.width), 0.5f)
    }

    @Test fun fullScreenFitUsesWholeDisplayAndPreservesRemoteAspect() {
        // True full screen ignores the camera cutout and uses the whole 2520x1680 display.
        val fullScreen = desktopBounds(2520, 1680, 0, 0, 0, 0)!!
        // The 4480x2520 test Mac display is remote, not a local constant; Fit scales it by width
        // and centres it vertically, leaving only aspect-ratio letterboxing.
        val remote = Viewport(Layout(fullScreen.width, fullScreen.height, fullScreen.height, 4480, 2520))
        assertEquals(0.5625f, remote.scale, 0.0001f)
        assertEquals(2520f, remote.width, 0.5f)
        assertEquals(1417.5f, remote.height, 0.5f)
        assertEquals(0f, remote.origin.x, 0.5f)
        assertEquals(131.25f, remote.origin.y, 0.5f)

        // A remote frame with the device's own aspect fills the full screen in Fit mode.
        val matching = Viewport(Layout(fullScreen.width, fullScreen.height, fullScreen.height, 2520, 1680))
        assertEquals(1f, matching.scale, 0.0001f)
        assertEquals(0f, matching.origin.x, 0.0001f)
        assertEquals(0f, matching.origin.y, 0.0001f)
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
        val full = desktopBounds(2520, 1680, left = 0, top = 105, right = 0, bottom = 18)!!
        val beforeKeyboard = Viewport(Layout(full.width, full.height, full.height, 2520, 1680))
        assertTrue(fit.scale < beforeKeyboard.scale)
    }

    @Test fun softKeyboardKeepsFitScaleAndPansInsideAvailableHeight() {
        val windowWidth = 2520
        val windowHeight = 1680
        val fullArea = desktopBounds(windowWidth, windowHeight, left = 0, top = 105, right = 0, bottom = 18)!!
        val visibleArea = desktopBounds(windowWidth, 900, left = 0, top = 105, right = 0, bottom = 18)!!
        val fullHeight = fullArea.height.coerceAtLeast(visibleArea.height)
        assertTrue(fullHeight > visibleArea.height)

        val keyboardFree = Layout(fullArea.width, fullHeight, fullHeight, 2520, 1680)
        val keyboardOpen = Layout(visibleArea.width, fullHeight, visibleArea.height, 2520, 1680)
        assertEquals(visibleArea.height, keyboardOpen.availableHeight)
        assertEquals(fullHeight, keyboardOpen.height)
        assertEquals(keyboardFree.fit, keyboardOpen.fit, 0f)
        assertEquals(Viewport(keyboardFree).scale, Viewport(keyboardOpen).scale, 0f)

        // The cursor near the bottom of the visible pane is revealed by panning, not by scaling.
        val view = Viewport(keyboardOpen)
        val cursor = view.pixel(Point(keyboardOpen.width / 2f, visibleArea.height - 1f))
        val revealed = view.reveal(cursor, 24f)
        assertEquals(view.scale, revealed.scale, 0f)
        assertTrue(revealed.origin.y < view.origin.y)
    }

    @Test fun sftpEntriesSortDirectoriesFirstThenNaturalNumericOrder() {
        fun directory(name: String) = SftpEntry(name, SftpAttrs(mode = 0x4000))
        fun file(name: String) = SftpEntry(name, SftpAttrs(size = 1L, mode = 0x81A4))
        val entries = listOf(
            file("file10.txt"),
            file("file2.txt"),
            directory("zeta"),
            file("Chapter 10"),
            file("Chapter 9"),
            directory("alpha"),
        )
        val sorted = sortSftpEntries(entries).map { it.name }
        assertEquals(
            listOf("alpha", "zeta", "Chapter 9", "Chapter 10", "file2.txt", "file10.txt"),
            sorted,
        )
        assertEquals(
            listOf("file1.txt", "file01.txt", "file2.txt", "file10.txt"),
            sortSftpEntries(listOf(
                file("file10.txt"), file("file2.txt"), file("file01.txt"), file("file1.txt"),
            )).map { it.name },
        )
        assertEquals(
            listOf("File2.txt", "file2.txt"),
            sortSftpEntries(listOf(file("file2.txt"), file("File2.txt"))).map { it.name },
        )
    }

    @Test fun collapsedWindowLeavesNoUsableDesktopArea() {
        assertNull(desktopBounds(100, 100, left = 0, top = 60, right = 0, bottom = 50))
        assertNull(desktopBounds(0, 100, left = 0, top = 0, right = 0, bottom = 0))
    }

    @Test fun controlStripStaysVerticalInLandscape() {
        assertTrue(controlStripVertical(800.dp, 400.dp))
        assertFalse(controlStripVertical(400.dp, 800.dp))
        assertFalse(controlStripVertical(800.dp, 267.dp))
    }

    @Test fun floatingKeyboardClearanceAccountsForLandscapeEndInsetAndStripHeight() {
        val density = Density(2f)
        val paddingAndTool = (8 + 48 + 8) * 2f
        // Portrait: bottom navigation inset + strip padding/tool + gap.
        val portrait = controlStripClearancePx(WindowInsets(bottom = 48), density, LayoutDirection.Ltr)
        assertEquals(48f + paddingAndTool, portrait, 0.01f)
        // Landscape: the strip pads its bottom by the larger end inset, so the keyboard must too.
        val landscape = controlStripClearancePx(WindowInsets(right = 48), density, LayoutDirection.Ltr)
        assertEquals(48f + paddingAndTool, landscape, 0.01f)
        val rtl = controlStripClearancePx(WindowInsets(left = 48), density, LayoutDirection.Rtl)
        assertEquals(landscape, rtl, 0.01f)
    }

    @Test fun floatingOverlayBoundsDoNotDoubleCountInsetsAndReleaseHiddenStrip() {
        val density = Density(2.625f)
        val margin = 8 * 2.625f
        // Full-screen landscape: floating overlays only avoid the left cutout; the control strip
        // still reports the right gesture strip (78px) for its own clearance.
        val overlayInsets = WindowInsets(left = 105)
        val stripInsets = WindowInsets(right = 78)
        val expanded = floatingOverlayBounds(
            screenWidth = 2520f, screenHeight = 1680f, insets = overlayInsets,
            density = density, direction = LayoutDirection.Ltr, verticalStrip = true,
            stripExpanded = true, stripVisible = true, imeBottomPx = 0f, marginPx = margin,
            stripInsets = stripInsets,
        )
        // Clearance already includes the end inset: max(0, 78) + 64dp * 2.625.
        val clearance = 78f + 64f * 2.625f
        assertEquals(2520f - clearance, expanded.right, 0.01f)
        assertEquals(105f + margin, expanded.left, 0.01f)
        // Full-screen top/bottom are symmetric 8dp margins.
        assertEquals(margin, expanded.top, 0.01f)
        assertEquals(1680f - margin, expanded.bottom, 0.01f)

        // Collapsed/hidden landscape strip releases the right edge: only the 8dp margin remains.
        val collapsed = floatingOverlayBounds(
            screenWidth = 2520f, screenHeight = 1680f, insets = overlayInsets,
            density = density, direction = LayoutDirection.Ltr, verticalStrip = true,
            stripExpanded = false, stripVisible = true, imeBottomPx = 0f, marginPx = margin,
            stripInsets = stripInsets,
        )
        assertEquals(2520f - margin, collapsed.right, 0.01f)
        val hidden = floatingOverlayBounds(
            screenWidth = 2520f, screenHeight = 1680f, insets = overlayInsets,
            density = density, direction = LayoutDirection.Ltr, verticalStrip = true,
            stripExpanded = false, stripVisible = false, imeBottomPx = 0f, marginPx = margin,
            stripInsets = stripInsets,
        )
        assertEquals(2520f - margin, hidden.right, 0.01f)

        // Portrait: the horizontal strip keeps clearing the bottom while its handle is visible,
        // and releases the bottom once hidden.
        val portraitOverlayInsets = WindowInsets(top = 105)
        val portraitStripInsets = WindowInsets(bottom = 18)
        val portraitVisible = floatingOverlayBounds(
            screenWidth = 1680f, screenHeight = 2520f, insets = portraitOverlayInsets,
            density = density, direction = LayoutDirection.Ltr, verticalStrip = false,
            stripExpanded = false, stripVisible = true, imeBottomPx = 0f, marginPx = margin,
            stripInsets = portraitStripInsets,
        )
        assertEquals(2520f - (18f + 64f * 2.625f), portraitVisible.bottom, 0.01f)
        val portraitHidden = floatingOverlayBounds(
            screenWidth = 1680f, screenHeight = 2520f, insets = portraitOverlayInsets,
            density = density, direction = LayoutDirection.Ltr, verticalStrip = false,
            stripExpanded = false, stripVisible = false, imeBottomPx = 0f, marginPx = margin,
            stripInsets = portraitStripInsets,
        )
        assertEquals(2520f - margin, portraitHidden.bottom, 0.01f)
        assertEquals(105f + margin, portraitHidden.top, 0.01f)
    }
}
