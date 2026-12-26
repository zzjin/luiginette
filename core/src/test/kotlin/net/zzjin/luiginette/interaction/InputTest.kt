// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package net.zzjin.luiginette.interaction

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InputTest {
    private val layout = Layout(400, 400, 400, 800, 400)
    private val events = mutableListOf<Triple<Int, Int, Int>>()
    private val centre = Point(200f, 200f)
    private val pointer = PointerInput(Viewport(layout), Thresholds(1f, 8f, 450, 300)) { x, y, mask ->
        events.add(Triple(x, y, mask))
    }.apply { configure(layout, false, true) }

    @Test fun doubleTapUsesFirstPixelAndTapInLetterboxDoesNothing() {
        pointer.begin(Point(40f, 40f), 0)
        pointer.end(50)
        pointer.begin(centre, 200)
        pointer.end(260)
        pointer.begin(Point(205f, 204f), 330)
        pointer.end(400)
        assertEquals(listOf(1, 0, 1, 0), events.map { it.third })
        assertTrue(events.all { it.first == 400 && it.second == 200 })
    }

    @Test fun longPressAndTwoFingerTapUseTheRfbRightButton() {
        pointer.begin(centre, 0)
        pointer.end(500)
        pointer.pair(Point(160f, 200f), Point(240f, 200f), 800)
        pointer.end(900)
        assertEquals(listOf(4, 0, 4, 0), events.map { it.third })
        assertTrue(events.all { it.first == 400 && it.second == 200 })
    }

    @Test fun longPressDragPansAtTheEdgeAndReleasesOnLayoutChange() {
        pointer.zoom(Zoom.Actual)
        pointer.begin(centre, 0)
        pointer.move(Point(399f, 200f), 500)
        val origin = pointer.view.origin
        pointer.advanceDrag(16)
        assertTrue(pointer.view.origin.x < origin.x)
        pointer.configure(layout.copy(availableHeight = 170), false, true)
        assertFalse(pointer.dragging)
        assertEquals(0, events.last().third)
        assertEquals(1, events.count { it.third == 0 })
        val count = events.size
        pointer.move(centre, 700)
        pointer.end(800)
        assertEquals(count, events.size)
    }

    @Test fun aScrollCannotBecomeAPinchAndAPinchCannotScroll() {
        pointer.pair(Point(100f, 200f), Point(300f, 200f), 0)
        pointer.movePair(Point(100f, 232f), Point(300f, 232f))
        pointer.movePair(Point(40f, 232f), Point(360f, 232f))
        pointer.end(100)
        assertEquals(listOf(8, 0), events.map { it.third })
        assertEquals(Zoom.Fit, pointer.view.zoom)
        events.clear()
        pointer.pair(Point(100f, 200f), Point(300f, 200f), 150)
        pointer.movePair(Point(50f, 200f), Point(350f, 200f))
        pointer.movePair(Point(50f, 250f), Point(350f, 250f))
        pointer.end(250)
        assertTrue(events.isEmpty())
        assertEquals(Zoom.Manual, pointer.view.zoom)
    }

    @Test fun configuringInputUsesThePreparedAnchoredViewport() {
        val small = Layout(400, 700, 700, 1600, 1000)
        val zoomed = Viewport(small).withZoom(Zoom.Actual).pan(Point(80f, -40f))
        val anchor = zoomed.pixel(small.centre)
        val full = Layout(500, 900, 900, 1600, 1000)
        val placed = Point(220f, 450f)
        val resized = zoomed.resized(full, small.centre, placed)
        val fresh = PointerInput(zoomed, Thresholds(1f, 8f, 450, 300)) { _, _, _ -> }
        fresh.configure(full, false, true, resized)
        assertEquals(anchor, fresh.view.pixel(placed))
        assertEquals(resized.origin, fresh.view.origin)
    }

    @Test fun pinchingOutwardAtFitStaysFitWithoutAManualFlash() {
        pointer.pair(Point(100f, 200f), Point(300f, 200f), 0)
        pointer.movePair(Point(150f, 200f), Point(250f, 200f))
        assertEquals(Zoom.Fit, pointer.view.zoom)
        pointer.end(100)
        assertEquals(Zoom.Fit, pointer.view.zoom)
    }

    @Test fun pinchBackToFitSnapsToFitWhenTheGestureEnds() {
        pointer.pair(Point(100f, 200f), Point(300f, 200f), 0)
        pointer.movePair(Point(50f, 200f), Point(350f, 200f))
        assertEquals(Zoom.Manual, pointer.view.zoom)
        pointer.movePair(Point(100f, 200f), Point(300f, 200f))
        assertEquals(Zoom.Manual, pointer.view.zoom)
        pointer.end(100)
        assertEquals(Zoom.Fit, pointer.view.zoom)
    }

    @Test fun trackpadTapsTargetTheCursorAndMovesFollowIt() {
        pointer.configure(layout, true, true)
        pointer.zoom(Zoom.Actual)
        pointer.begin(Point(10f, 30f), 0)
        pointer.move(Point(360f, 30f), 100)
        pointer.end(150)
        pointer.begin(Point(20f, 30f), 200)
        pointer.end(260)
        assertEquals(Triple(750, 200, 1), events[1])
        assertTrue(pointer.view.contains(pointer.view.project(pointer.cursor)))
    }

    @Test fun trackpadPinchZoomsLocalViewportWhenForwardedMagnifyIsUnwired() {
        pointer.configure(layout, true, true)
        pointer.pair(Point(150f, 200f), Point(250f, 200f), 0)
        pointer.movePair(Point(100f, 200f), Point(300f, 200f))
        assertEquals(Zoom.Manual, pointer.view.zoom)
        assertTrue(pointer.view.scale > layout.fit)
        pointer.movePair(Point(150f, 200f), Point(250f, 200f))
        pointer.end(100)
        assertEquals(Zoom.Fit, pointer.view.zoom)
        assertTrue(events.isEmpty())
    }

    @Test fun viewOnlyAllowsLocalPanButNoRemoteInput() {
        pointer.configure(layout, true, false)
        pointer.zoom(Zoom.Actual)
        pointer.begin(centre, 0)
        pointer.move(Point(300f, 200f), 120)
        pointer.end(150)
        assertEquals(-100f, pointer.view.origin.x, 0f)
        pointer.mouse(centre, 1)
        pointer.clickCursor(true)
        assertTrue(events.isEmpty())
    }

    @Test fun aMousePressInALetterboxDoesNotStartADragOnEntry() {
        pointer.mouse(Point(100f, 40f), 1)
        pointer.mouse(centre, 1)
        pointer.mouse(centre, 0)
        assertTrue(events.all { it.third == 0 })
        pointer.mouse(centre, 1)
        pointer.cancel()
        pointer.mouse(centre, 1)
        assertEquals(0, events.last().third)
    }

    @Test fun wheelPreservesTheHeldButtonAndOutsideReleaseIsClamped() {
        pointer.mouse(centre, 1, vertical = -1f)
        pointer.mouse(Point(700f, 600f), 0)
        assertEquals(listOf(1, 17, 1, 0), events.map { it.third })
        assertEquals(Triple(799, 399, 0), events.last())
    }

    @Test fun touchpadScrollEmitsSmoothPhasesAccumulatesSubPixelDeltasAndRespectsNaturalDirection() {
        val scrolls = mutableListOf<List<Int>>()
        val smooth = PointerInput(Viewport(layout), Thresholds(2f, 8f, 450, 300)) { x, y, mask ->
            events.add(Triple(x, y, mask))
        }.apply {
            configure(layout, relative = false, allowInput = true)
            naturalScrolling = true
            onScroll = { x, y, dx, dy, phase, momentum, flags ->
                scrolls += listOf(x, y, dx, dy, phase, momentum, flags)
            }
        }
        events.clear()
        smooth.pointerScrollBegin(centre)
        // Sub-dp movement (< 2px at density 2) holds began until a whole point accumulates.
        smooth.pointerScrollMove(Point(0f, 1f))
        assertTrue(scrolls.isEmpty())
        // Accumulating another +1px crosses 1 point downward (natural: content moves down -> +dy).
        smooth.pointerScrollMove(Point(0f, 1f))
        smooth.pointerScrollMove(Point(-4f, -6f))
        smooth.pointerScrollEnd()

        assertEquals(listOf(1, 2, 4), scrolls.map { it[4] })
        assertEquals(listOf(0, 1), listOf(scrolls[0][2], scrolls[0][3]))
        assertEquals(listOf(-2, -3), listOf(scrolls[1][2], scrolls[1][3]))
        assertEquals(listOf(0, 0), listOf(scrolls[2][2], scrolls[2][3]))
        // Cursor stays anchored at centre without drifting during the scroll.
        assertEquals(listOf(Triple(400, 200, 0)), events)
        assertTrue(scrolls.all { it[0] == 400 && it[1] == 200 })

        // Inverting naturalScrolling flips both X and Y.
        scrolls.clear()
        smooth.naturalScrolling = false
        smooth.pointerScrollBegin(centre)
        smooth.pointerScrollMove(Point(4f, 6f))
        smooth.pointerScrollEnd(cancelled = true)
        assertEquals(listOf(-2, -3, 1), listOf(scrolls[0][2], scrolls[0][3], scrolls[0][4]))
        assertEquals(8, scrolls[1][4])
    }

    @Test fun touchpadScrollWithoutMovementEmitsNoScrollEvents() {
        val scrolls = mutableListOf<Int>()
        pointer.onScroll = { _, _, _, _, phase, _, _ -> scrolls += phase }
        pointer.pointerScrollBegin(centre)
        pointer.pointerScrollEnd()
        assertTrue(scrolls.isEmpty())
    }

    @Test fun touchpadPinchZoomsLocalViewportAndSnapsBackToFit() {
        pointer.pointerMagnify(1.5f, centre)
        assertEquals(Zoom.Manual, pointer.view.zoom)
        assertTrue(pointer.view.scale > layout.fit)
        pointer.pointerMagnify(1f / 1.5f, centre)
        pointer.pointerMagnifyEnd()
        assertEquals(Zoom.Fit, pointer.view.zoom)
        assertTrue(events.isEmpty())
    }

    @Test fun zoomedExternalPointerPansOnlyWhenPushingIntoEdge() {
        pointer.zoom(Zoom.Actual)
        val initialOrigin = pointer.view.origin
        // Hover near right edge moving outward -> pans right (origin.x decreases).
        pointer.mouse(Point(380f, 200f), 0)
        assertEquals(initialOrigin, pointer.view.origin)
        pointer.mouse(Point(392f, 200f), 0)
        val pannedOrigin = pointer.view.origin
        assertTrue(pannedOrigin.x < initialOrigin.x)
        // Moving back inward inside the edge band does not pan further.
        pointer.mouse(Point(388f, 200f), 0)
        assertEquals(pannedOrigin, pointer.view.origin)
    }

    @Test fun commandIsReleasedAfterOneShortcutButLockedShiftIsNot() {
        val keys = mutableListOf<Pair<Int, Boolean>>()
        val keyboard = Keyboard({ key, down -> keys.add(key to down) }, { error("Not a text event") })
        keyboard.tap(Auxiliary.Shift)
        keyboard.tap(Auxiliary.Shift)
        keyboard.tap(Auxiliary.Command)
        keyboard.commit("c")
        assertEquals(listOf(0xffe1 to true, 0xffeb to true, 67 to true, 67 to false, 0xffeb to false), keys)
        assertEquals(Latch.Locked, keyboard.state(Auxiliary.Shift))
        keyboard.tap(Auxiliary.Shift)
        assertEquals(0xffe1 to false, keys.last())
    }

    @Test fun functionIsLocalAndTheSameKeysymIsReleasedAfterARepeat() {
        val keys = mutableListOf<Pair<Int, Boolean>>()
        val text = mutableListOf<String>()
        val keyboard = Keyboard({ key, down -> keys.add(key to down) }, { text.add(it) })
        keyboard.tap(Auxiliary.Function)
        keyboard.stroke(Keys.Backspace)
        keyboard.down(1, 'A'.code)
        keyboard.down(1, 'a'.code)
        keyboard.up(1)
        keyboard.commit("你好👋")
        assertEquals(listOf(0xffff to true, 0xffff to false, 65 to true, 65 to true, 65 to false), keys)
        assertEquals(listOf("你好👋"), text)
    }

    @Test fun subPixelMotionEmitsEachWireCoordinateOnce() {
        pointer.configure(layout, true, true)
        pointer.zoom(Zoom.Actual)
        pointer.pointerSpeed = 0.25f
        pointer.begin(Point(100f, 100f), 0)
        // Cross the 4 px trackpad move slop once: step = 4 * 0.25 = +1.0 -> (401, 200).
        pointer.move(Point(104f, 100f), 10)
        // Two 1 px moves add +0.25 each (401.25, 401.5) -> same integer wire pixel 401, no duplicate packet.
        pointer.move(Point(105f, 100f), 20)
        pointer.move(Point(106f, 100f), 30)
        // Crossing to 402.0 emits once more.
        pointer.move(Point(108f, 100f), 40)
        pointer.end(50)
        assertEquals(listOf(Triple(401, 200, 0), Triple(402, 200, 0)), events)
    }

    @Test fun trackpadAccelerationScalesFromOneToThreeTimesWithFingerSpeed() {
        pointer.configure(layout, true, true)
        pointer.zoom(Zoom.Actual)
        pointer.pointerAcceleration = true
        // Slow move: 10 dp in 100 ms = 100 dp/s (<= 150 dp/s) -> 1× gain (+10 px).
        pointer.begin(Point(100f, 100f), 0)
        pointer.move(Point(110f, 100f), 100)
        assertEquals(Triple(410, 200, 0), events.last())
        // Fast sweep: 30 dp in 20 ms = 1500 dp/s -> 3× gain (+90 px -> 500).
        pointer.move(Point(140f, 100f), 120)
        pointer.end(130)
        assertEquals(Triple(500, 200, 0), events.last())
    }

    @Test fun onScreenKeyHoldRepeatsAndConsumesOneShotModifierOnRelease() {
        val keys = mutableListOf<Pair<Int, Boolean>>()
        val keyboard = Keyboard({ key, down -> keys.add(key to down) }, {})
        keyboard.tap(Auxiliary.Command)
        keyboard.onScreenDown(42, Keys.Backspace)
        assertTrue(keyboard.onScreenRepeat(42))
        assertTrue(keyboard.onScreenUp(42))
        assertEquals(
            listOf(
                Keys.Command to true,
                Keys.Backspace to true,
                Keys.Backspace to true,
                Keys.Backspace to false,
                Keys.Command to false,
            ),
            keys,
        )
    }
}
