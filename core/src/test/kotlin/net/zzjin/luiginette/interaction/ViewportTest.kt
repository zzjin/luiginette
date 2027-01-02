// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package net.zzjin.luiginette.interaction

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewportTest {
    private val window = Layout(400, 900, 900, 1600, 1000)

    @Test fun fitExcludesBlackBarsAndRefitsAfterRotation() {
        val fit = Viewport(window)
        assertEquals(Point(0f, 325f), fit.origin)
        assertFalse(fit.contains(Point(25f, 324f)))
        assertTrue(fit.contains(Point(25f, 325f)))
        assertFalse(fit.contains(Point(400f, 350f)))
        assertFalse(fit.contains(Point(20f, 575f)))
        assertEquals(Pixel(100f, 100f), fit.pixel(Point(25f, 350f)))
        val landscape = fit.resized(Layout(900, 400, 400, 1600, 1000))
        assertEquals(0.4f, landscape.scale, 0.001f)
        assertEquals(Point(130f, 0f), landscape.origin)
        assertFalse(landscape.pannable)
    }

    @Test fun actualSizeAllowsBothExtremesEvenUnderTheKeyboard() {
        val actual = Viewport(window).withZoom(Zoom.Actual)
        val typing = actual.resized(window.copy(availableHeight = 240))
        assertEquals(1f, typing.scale, 0f)
        assertEquals(Point(0f, 0f), typing.pan(Point(5000f, 5000f)).origin)
        assertEquals(Point(-1200f, -760f), typing.pan(Point(-5000f, -5000f)).origin)
        assertEquals(Pixel(1599f, 999f), typing.pixel(Point(2000f, 2000f)))
        val fit = typing.withZoom(Zoom.Fit)
        assertEquals(0.25f, fit.scale, 0f)
        assertTrue(fit.pannable)
    }

    @Test fun enlargingPaneKeepsZoomedModeAndCentredRemotePoint() {
        val small = Layout(400, 700, 700, 1600, 1000)
        val zoomed = Viewport(small).withZoom(Zoom.Actual).pan(Point(80f, -40f))
        val centre = zoomed.pixel(small.centre)
        val fullScreen = Layout(500, 900, 900, 1600, 1000)
        val resized = zoomed.resized(fullScreen)
        assertEquals(Zoom.Actual, resized.zoom)
        assertEquals(1f, resized.scale, 0f)
        assertEquals(centre, resized.pixel(fullScreen.centre))
        val fit = Viewport(small).resized(fullScreen)
        assertEquals(Zoom.Fit, fit.zoom)
        assertEquals(fullScreen.fit, fit.scale, 0.0001f)
        assertEquals(Point(0f, 293.75f), fit.origin)
    }

    @Test fun resizedWithExplicitAnchorKeepsZoomedContentAtTheSameViewPoint() {
        val small = Layout(400, 700, 700, 1600, 1000)
        val zoomed = Viewport(small).withZoom(Zoom.Actual).pan(Point(80f, -40f))
        val centre = zoomed.pixel(small.centre)
        val fullScreen = Layout(500, 900, 900, 1600, 1000)
        // The caller converts the old safe-area centre into the new safe-area's local coordinates.
        val oldCentreOnNewPane = Point(20f + 200f, 100f + 350f)
        val resized = zoomed.resized(fullScreen, small.centre, oldCentreOnNewPane)
        assertEquals(centre, resized.pixel(oldCentreOnNewPane))
        assertEquals(oldCentreOnNewPane.y - centre.y, resized.origin.y)
    }

    @Test fun zoomTransitionInterpolatesScaleAndOriginBetweenFrames() {
        val from = Viewport(window).withZoom(Zoom.Actual)
        val to = from.withZoom(Zoom.Fit)
        val mid = from.interpolatedTo(to, 0.5f)
        assertEquals((from.scale + to.scale) / 2f, mid.scale, 0.0001f)
        assertEquals((from.origin.x + to.origin.x) / 2f, mid.origin.x, 0.0001f)
        assertEquals((from.origin.y + to.origin.y) / 2f, mid.origin.y, 0.0001f)
        assertEquals(from.scale, from.interpolatedTo(to, 0f).scale, 0f)
        assertEquals(to.scale, from.interpolatedTo(to, 1f).scale, 0f)
    }

    @Test fun revealKeepsTheSameViewportWhileTheCursorIsAlreadyInView() {
        val fit = Viewport(window)
        val visible = fit.pixel(Point(200f, 450f))
        assertTrue(fit === fit.reveal(visible, 24f))
        val zoomed = fit.withZoom(Zoom.Actual).pan(Point(-100f, -100f))
        val away = zoomed.pixel(Point(900f, 500f))
        assertTrue(zoomed !== zoomed.reveal(away, 24f))
        assertTrue(zoomed === zoomed.pan(Point(0f, 0f)))
    }

    @Test fun zoomPreservesTheRemotePointUnderTheMovingCentroid() {
        val view = Viewport(window).withZoom(Zoom.Actual)
        val from = Point(90f, 240f)
        val to = Point(115f, 260f)
        val zoom = view.pinch(2f, from, to)
        assertEquals(view.pixel(from), zoom.pixel(to))
        assertEquals(to, zoom.project(zoom.pixel(to)))
        assertEquals(zoom, zoom.pinch(Float.NaN, from, to))
    }
}
