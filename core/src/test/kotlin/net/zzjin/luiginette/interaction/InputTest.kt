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
        // Each new click position is hovered with mask 0 before the press/release pair.
        assertEquals(listOf(0, 1, 0, 1, 0), events.map { it.third })
        assertTrue(events.all { it.first == 400 && it.second == 200 })
    }

    @Test fun longPressAndTwoFingerTapUseTheRfbRightButton() {
        pointer.begin(centre, 0)
        pointer.end(500)
        pointer.pair(Point(160f, 200f), Point(240f, 200f), 800)
        pointer.end(900)
        assertEquals(listOf(0, 4, 0, 4, 0), events.map { it.third })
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

    @Test fun repeatConfigureWithAnEquivalentPreparedViewportKeepsAnActiveTrackpadSwipe() {
        pointer.configure(layout, true, true)
        pointer.begin(Point(100f, 200f), 0)
        pointer.move(Point(110f, 200f), 10)
        val moved = events.size
        assertTrue(moved > 0)
        // A recomposition passes a freshly constructed but geometrically identical viewport.
        val prepared = pointer.view.resized(layout)
        pointer.configure(layout, true, true, prepared)
        pointer.move(Point(130f, 200f), 20)
        pointer.end(30)
        assertTrue(events.size > moved)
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
            // Keep the viewport at 1:1 so this test isolates sub-dp accumulation; scaling is
            // covered separately by scrollSpeedViewportScaleAndRemoteScaleConvertScrollDistance.
            zoom(Zoom.Actual)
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
        // Continuous scroll only: direction has already been applied to the deltas.
        assertTrue(scrolls.all { it[6] == 2 })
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
        assertTrue(scrolls.all { it[6] == 2 })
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

    @Test fun trackpadPointerMotionScalesByZoomAboveActualSize() {
        pointer.configure(layout, true, true)
        pointer.pointerMagnify(4f, centre)
        assertEquals(2f, pointer.view.scale, 0.001f)
        assertTrue(pointer.remoteCursor(Pixel(100f, 100f)))
        events.clear()
        pointer.begin(Point(100f, 100f), 0)
        // 4px of finger travel at 2x zoom moves the remote cursor 2px, not 4px.
        pointer.move(Point(104f, 100f), 10)
        assertEquals(Triple(102, 100, 0), events.last())
        pointer.end(20)
    }

    @Test fun secondFingerDuringPrimaryDragDoesNotCancelIt() {
        pointer.zoom(Zoom.Actual)
        pointer.begin(centre, 0)
        pointer.move(Point(350f, 200f), 500)
        assertTrue(pointer.dragging)
        val count = events.size
        pointer.pair(Point(160f, 200f), Point(240f, 200f), 600)
        assertTrue(pointer.dragging)
        assertEquals(count, events.size)
        pointer.move(Point(340f, 220f), 700)
        assertTrue(pointer.dragging)
        assertTrue(events.size > count)
        pointer.end(800)
        assertEquals(0, events.last().third)
    }

    @Test fun fastTwoFingerFlickCoastsWithMomentumPhasesAndStopsOnTouch() {
        val scrolls = mutableListOf<List<Int>>()
        val p = PointerInput(Viewport(layout), Thresholds(1f, 8f, 450, 300)) { _, _, _ -> }.apply {
            configure(layout, false, true)
            onScroll = { x, y, dx, dy, phase, momentum, flags ->
                scrolls += listOf(x, y, dx, dy, phase, momentum, flags)
            }
        }
        p.pair(Point(100f, 200f), Point(300f, 200f), time = 0L)
        p.movePair(Point(100f, 212f), Point(300f, 212f), time = 10L)
        p.movePair(Point(100f, 228f), Point(300f, 228f), time = 20L)
        p.end(time = 30L)
        assertTrue(p.momentumActive)
        assertEquals(listOf(1, 2, 4), scrolls.map { it[4] })
        assertTrue(scrolls.all { it[6] == 2 })

        scrolls.clear()
        var time = 46L
        var guard = 0
        while (p.advanceMomentum(time) && guard++ < 300) time += 100L
        assertFalse(p.momentumActive)
        val momentum = scrolls.map { it[5] }
        assertEquals(1, momentum.first())
        assertTrue(momentum.contains(2))
        assertEquals(4, momentum.last())
        assertTrue(scrolls.all { it[4] == 0 })
        assertTrue(scrolls.dropLast(1).any { it[2] != 0 || it[3] != 0 })
        assertEquals(listOf(0, 0), listOf(scrolls.last()[2], scrolls.last()[3]))

        // A new touch immediately terminates a running coast with a momentum ENDED frame.
        scrolls.clear()
        p.pair(Point(100f, 200f), Point(300f, 200f), time = 2000L)
        p.movePair(Point(100f, 212f), Point(300f, 212f), time = 2010L)
        p.movePair(Point(100f, 228f), Point(300f, 228f), time = 2020L)
        p.end(time = 2030L)
        scrolls.clear()
        assertTrue(p.advanceMomentum(2046L))
        assertEquals(listOf(1), scrolls.map { it[5] })
        scrolls.clear()
        p.begin(Point(50f, 50f), 2050L)
        assertFalse(p.momentumActive)
        assertEquals(listOf(4), scrolls.map { it[5] })
        assertEquals(listOf(0, 0), listOf(scrolls.single()[2], scrolls.single()[3]))
    }

    @Test fun scrollSpeedViewportScaleAndRemoteScaleConvertScrollDistance() {
        val scrolls = mutableListOf<List<Int>>()
        val p = PointerInput(Viewport(layout), Thresholds(1f, 8f, 450, 300)) { _, _, _ -> }.apply {
            configure(layout, false, true)
            onScroll = { x, y, dx, dy, phase, momentum, flags ->
                scrolls += listOf(x, y, dx, dy, phase, momentum, flags)
            }
        }
        // Fit scale is 0.5, so 1px of finger motion scrolls 2 remote points.
        p.pointerScrollBegin(centre)
        p.pointerScrollMove(Point(0f, 1f))
        p.pointerScrollEnd()
        assertEquals(-2, scrolls.first()[3])

        scrolls.clear()
        p.remoteScale = 2f
        p.pointerScrollBegin(centre)
        p.pointerScrollMove(Point(0f, 2f))
        p.pointerScrollEnd()
        assertEquals(-2, scrolls.first()[3])

        scrolls.clear()
        p.remoteScale = 1f
        p.scrollSpeed = 0.5f
        p.pointerScrollBegin(centre)
        p.pointerScrollMove(Point(0f, 2f))
        p.pointerScrollEnd()
        assertEquals(-2, scrolls.first()[3])
    }

    @Test fun mouseDiscreteScrollUsesZeroFlags() {
        val flags = mutableListOf<Int>()
        pointer.configure(layout, false, true)
        pointer.onScroll = { _, _, _, _, _, _, f -> flags += f }
        pointer.mouse(centre, 0, horizontal = 1f)
        assertTrue(flags.isNotEmpty())
        assertTrue(flags.all { it == 0 })
    }

    @Test fun edgePushFiresAfter48DpAndResets() {
        val pushes = mutableListOf<Int>()
        pointer.configure(layout, true, true)
        pointer.zoom(Zoom.Actual)
        assertTrue(pointer.remoteCursor(Pixel(795f, 100f)))
        pointer.onEdgePush = { direction ->
            pushes += direction
            true
        }
        events.clear()
        pointer.begin(Point(100f, 100f), 0)
        pointer.move(Point(140f, 100f), 10) // 40px push right; clamped at 799
        assertTrue(pushes.isEmpty())
        pointer.move(Point(148f, 100f), 20) // 8px more reaches 48dp
        assertEquals(listOf(1), pushes)
        pointer.move(Point(150f, 100f), 30) // threshold reset, no second push yet
        assertEquals(1, pushes.size)
        pointer.end(40)
    }

    @Test fun trackpadDoubleTapClicksInPlaceRegardlessOfFingerPosition() {
        pointer.configure(layout, true, true)
        pointer.zoom(Zoom.Actual)
        assertTrue(pointer.remoteCursor(Pixel(300f, 150f)))
        events.clear()
        pointer.begin(Point(100f, 100f), 0)
        pointer.end(50)
        pointer.begin(Point(140f, 130f), 100)
        pointer.end(160)
        assertEquals(listOf(0, 1, 0, 1, 0), events.map { it.third })
        assertTrue(events.all { it.first == 300 && it.second == 150 })
    }

    @Test fun hidKeyCodesMapKeysymsAndUsCharacters() {
        assertEquals(HidKeyCodes.A, HidKeyCodes.hidForKeysym('a'.code))
        assertEquals(HidKeyCodes.A, HidKeyCodes.hidForKeysym('A'.code))
        assertEquals(HidKeyCodes.DIGIT_1, HidKeyCodes.hidForKeysym('1'.code))
        assertEquals(HidKeyCodes.DIGIT_1, HidKeyCodes.hidForKeysym('!'.code))
        assertEquals(HidKeyCodes.SPACE, HidKeyCodes.hidForKeysym(' '.code))
        assertEquals(HidKeyCodes.ESCAPE, HidKeyCodes.hidForKeysym(Keys.Escape))
        assertEquals(HidKeyCodes.LEFT_SHIFT, HidKeyCodes.hidForKeysym(Keys.Shift))
        assertEquals(HidKeyCodes.RIGHT_COMMAND, HidKeyCodes.hidForKeysym(Keys.CommandRight))
        assertEquals(HidKeyCodes.F1, HidKeyCodes.hidForKeysym(Keys.F1))
        assertEquals(HidKeyCodes.F13, HidKeyCodes.hidForKeysym(Keys.F13))
        assertEquals(HidKeyCodes.KEYPAD_ENTER, HidKeyCodes.hidForKeysym(Keys.NumpadEnter))
        assertEquals(HidKeyCodes.KEYPAD_5, HidKeyCodes.hidForKeysym(Keys.Numpad0 + 5))
        assertEquals('1' to '!', HidKeyCodes.usCharacters(HidKeyCodes.DIGIT_1))
        assertEquals('a' to 'A', HidKeyCodes.usCharacters(HidKeyCodes.A))
        assertEquals('-' to '_', HidKeyCodes.usCharacters(HidKeyCodes.MINUS))
        assertEquals(Triple(HidKeyCodes.DIGIT_1, '1', true), HidKeyCodes.usKeyForChar('!'))
        assertEquals(Triple(HidKeyCodes.A, 'a', true), HidKeyCodes.usKeyForChar('A'))
        assertEquals(Triple(HidKeyCodes.A, 'a', false), HidKeyCodes.usKeyForChar('a'))
        assertEquals(Triple(HidKeyCodes.SLASH, '/', false), HidKeyCodes.usKeyForChar('/'))
    }

    @Test fun functionLayerMapsNumberRowReturnAndShiftedSymbols() {
        assertEquals(Keys.NumpadEnter, Keys.functionLayer(Keys.Return))
        for (i in 0..8) assertEquals(Keys.F1 + i, Keys.functionLayer('1'.code + i))
        assertEquals(Keys.F1 + 9, Keys.functionLayer('0'.code))
        assertEquals(Keys.F1 + 10, Keys.functionLayer('-'.code))
        assertEquals(Keys.F1 + 11, Keys.functionLayer('='.code))
        assertEquals(Keys.F1, Keys.functionLayer('!'.code))
        assertEquals(Keys.F1 + 5, Keys.functionLayer('^'.code))
        assertEquals(Keys.F1 + 10, Keys.functionLayer('_'.code))
        assertEquals(Keys.F1 + 11, Keys.functionLayer('+'.code))
    }

    @Test fun fnLayerAppliesToStrokesAndReturn() {
        val keys = mutableListOf<Pair<Int, Boolean>>()
        val keyboard = Keyboard({ key, down -> keys.add(key to down) }, {})
        keyboard.tap(Auxiliary.Function)
        keyboard.tap(Auxiliary.Function)
        keyboard.stroke('1'.code)
        keyboard.stroke('0'.code)
        keyboard.stroke('-'.code)
        keyboard.stroke('='.code)
        keyboard.stroke('!'.code)
        keyboard.stroke(Keys.Return)
        keyboard.stroke('a'.code)
        assertEquals(
            listOf(Keys.F1, Keys.F1 + 9, Keys.F1 + 10, Keys.F1 + 11, Keys.F1, Keys.NumpadEnter, 'a'.code),
            keys.filter { it.second }.map { it.first },
        )
    }

    @Test fun shiftLatchConvertsNumberRowAndPunctuationToShiftedSymbols() {
        val keys = mutableListOf<Pair<Int, Boolean>>()
        val keyboard = Keyboard({ key, down -> keys.add(key to down) }, {})
        keyboard.tap(Auxiliary.Shift)
        keyboard.tap(Auxiliary.Shift)
        keys.clear()
        keyboard.stroke('1'.code)
        keyboard.stroke('`'.code)
        keyboard.stroke('['.code)
        keyboard.stroke(';'.code)
        keyboard.stroke('\''.code)
        keyboard.stroke(','.code)
        keyboard.stroke('/'.code)
        keyboard.stroke('a'.code)
        assertEquals(
            listOf('!'.code, '~'.code, '{'.code, ':'.code, '"'.code, '<'.code, '?'.code, 'A'.code),
            keys.filter { it.second }.map { it.first },
        )
    }

    @Test fun synthesizedKeysCarryHidKeyCharactersAndModifiersWhenEventIsWired() {
        val raw = mutableListOf<Pair<Int, Boolean>>()
        val events = mutableListOf<KeyEvent>()
        val keyboard = Keyboard({ key, down -> raw += key to down }, {}, { events += it })
        keyboard.tap(Auxiliary.Shift)
        keyboard.stroke('1'.code)
        assertEquals(4, events.size)
        val shiftDown = events[0]
        assertEquals(Keys.Shift, shiftDown.symbol)
        assertEquals(HidKeyCodes.LEFT_SHIFT, shiftDown.key)
        assertTrue(shiftDown.down)
        assertEquals(KeyModifiers.NONE, shiftDown.modifiers)
        val oneDown = events[1]
        assertEquals('!'.code, oneDown.symbol)
        assertEquals(HidKeyCodes.DIGIT_1, oneDown.key)
        assertEquals("!", oneDown.characters)
        assertEquals("!", oneDown.charactersIgnoringModifiers)
        assertEquals(KeyModifiers.LeftShift, oneDown.modifiers)
        assertTrue(oneDown.down)
        assertFalse(events[2].down)
        assertEquals(KeyModifiers.LeftShift, events[2].modifiers)
        val shiftUp = events[3]
        assertEquals(Keys.Shift, shiftUp.symbol)
        assertEquals(HidKeyCodes.LEFT_SHIFT, shiftUp.key)
        assertFalse(shiftUp.down)
        assertEquals(KeyModifiers.NONE, shiftUp.modifiers)
        assertTrue(raw.isEmpty())
    }

    @Test fun commitWithCommandAndShiftedCharacterSendsShiftAroundTheKey() {
        val events = mutableListOf<KeyEvent>()
        val texts = mutableListOf<String>()
        val keyboard = Keyboard({ _, _ -> error("raw keysym unexpectedly used") }, { texts += it }, { events += it })
        keyboard.tap(Auxiliary.Command)
        keyboard.commit("!")
        assertEquals(
            listOf(Keys.Command, Keys.Shift, '!'.code, '!'.code, Keys.Shift, Keys.Command),
            events.map { it.symbol },
        )
        assertEquals(listOf(true, true, true, false, false, false), events.map { it.down })
        val shiftDown = events[1]
        assertEquals(HidKeyCodes.LEFT_SHIFT, shiftDown.key)
        assertEquals(KeyModifiers.LeftCommand, shiftDown.modifiers)
        val charDown = events[2]
        assertEquals(HidKeyCodes.DIGIT_1, charDown.key)
        assertEquals("!", charDown.characters)
        assertEquals("!", charDown.charactersIgnoringModifiers)
        assertEquals(KeyModifiers.LeftShift or KeyModifiers.LeftCommand, charDown.modifiers)
        assertTrue(texts.isEmpty())
    }

    @Test fun synchronizeHardwareModifiersReleasesStuckPhysicalModifiers() {
        val keys = mutableListOf<Pair<Int, Boolean>>()
        val keyboard = Keyboard({ key, down -> keys.add(key to down) }, {})
        keyboard.hardware(59, KeyEvent(Keys.Shift, true, key = HidKeyCodes.LEFT_SHIFT))
        keyboard.hardware(60, KeyEvent(Keys.Control, true, key = HidKeyCodes.LEFT_CONTROL))
        assertEquals(listOf(Keys.Shift to true, Keys.Control to true), keys)
        keys.clear()
        keyboard.synchronizeHardwareModifiers(KeyModifiers.LeftShift or KeyModifiers.LeftControl)
        assertTrue(keys.isEmpty())
        keyboard.synchronizeHardwareModifiers(KeyModifiers.RightShift)
        assertEquals(listOf(Keys.Control to false), keys)
        keys.clear()
        keyboard.synchronizeHardwareModifiers(KeyModifiers.NONE)
        assertEquals(listOf(Keys.Shift to false), keys)
    }

    @Test fun macKeyboardLayoutProvidesShiftedLabelsAndHidKeys() {
        val keys = MacKeyboardLayout.rows.flatMap { it.keys }
        val one = keys.first { it.id == "1" }
        assertEquals("!", one.shiftedLabel)
        assertEquals("1", one.displayLabel(false))
        assertEquals("!", one.displayLabel(true))
        assertEquals(HidKeyCodes.DIGIT_1, one.hidKey)
        val q = keys.first { it.id == "q" }
        assertEquals("Q", q.shiftedLabel)
        assertEquals(HidKeyCodes.Q, q.hidKey)
        assertEquals("?", keys.first { it.id == "/" }.shiftedLabel)
        assertEquals("|", keys.first { it.id == "\\" }.shiftedLabel)
        assertEquals("~", keys.first { it.id == "`" }.shiftedLabel)
        assertEquals(HidKeyCodes.ESCAPE, keys.first { it.id == "esc" }.hidKey)
        assertEquals(HidKeyCodes.F1, keys.first { it.id == "f1" }.hidKey)
        assertEquals(HidKeyCodes.UP, keys.first { it.id == "up" }.hidKey)
        assertEquals(HidKeyCodes.LEFT_SHIFT, keys.first { it.id == "mod-shift" }.hidKey)
        assertEquals(HidKeyCodes.LEFT_COMMAND, keys.first { it.id == "mod-command" }.hidKey)
        assertEquals(null, keys.first { it.id == "mod-function" }.hidKey)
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
