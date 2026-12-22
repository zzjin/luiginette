// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package dev.luiginette.interaction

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
