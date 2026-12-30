// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.desktop

import android.app.Activity
import android.net.Uri
import android.text.InputType
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PointerIcon
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import net.zzjin.luiginette.interaction.Auxiliary
import net.zzjin.luiginette.interaction.HidKeyCodes
import net.zzjin.luiginette.interaction.Keyboard
import net.zzjin.luiginette.interaction.KeyModifiers
import net.zzjin.luiginette.interaction.KeyEvent as RemoteKeyEvent
import net.zzjin.luiginette.interaction.Keys
import net.zzjin.luiginette.interaction.Latch
import net.zzjin.luiginette.interaction.Layout
import net.zzjin.luiginette.interaction.Point
import net.zzjin.luiginette.interaction.Thresholds
import net.zzjin.luiginette.interaction.Viewport
import net.zzjin.luiginette.interaction.Zoom
import net.zzjin.luiginette.session.Finger
import net.zzjin.luiginette.session.SessionState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36, 37])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DesktopInputTest {
    private class RecordingActions : DesktopActions {
        override val options: StateFlow<SessionState> = MutableStateFlow(SessionState())
        data class Gesture(val kind: Int, val x: Int, val y: Int, val value: Double, val phase: Long)
        val keys = mutableListOf<Pair<Int, Boolean>>()
        val texts = mutableListOf<String>()
        val pointers = mutableListOf<Triple<Int, Int, Int>>()
        val scrolls = mutableListOf<List<Int>>()
        val gestures = mutableListOf<Gesture>()
        var touches = 0
        var releases = 0

        override fun touch(fingers: List<Finger>) { touches++ }
        override fun quality(adaptive: Boolean) = Unit
        override fun attachVideoSurface(surface: Surface, width: Int, height: Int) = Unit
        override fun detachVideoSurface(surface: Surface) = Unit
        override fun selectDisplay(id: Int?) = Unit
        override fun selectedDocument(uri: Uri) = Unit
        override fun key(keysym: Int, down: Boolean) { keys += keysym to down }
        override fun pointer(x: Int, y: Int, mask: Int) { pointers += Triple(x, y, mask) }
        override fun scroll(x: Int, y: Int, deltaX: Int, deltaY: Int, phase: Int, momentumPhase: Int, flags: Int) {
            scrolls += listOf(x, y, deltaX, deltaY, phase, momentumPhase, flags)
        }
        override fun gesture(kind: Int, x: Int, y: Int, value: Double, phase: Long, mask: Long) {
            gestures += Gesture(kind, x, y, value, phase)
        }
        override fun text(text: String) { texts += text }
        override fun sendClipboard(text: String) = Unit
        override fun fetchClipboard() = Unit
        override fun disconnect() = Unit
        override fun releaseInput() { releases++ }
    }

    @Test fun imePaneResizeInHighPerformancePreservesModifiersZoomAndInFlightInput() {
        val actions = RecordingActions()
        val viewport = MutableStateFlow<Viewport?>(null)
        val input = DesktopInput(actions, viewport)
        val thresholds = Thresholds(2f, 8f, 450L, 300L)

        val fullLayout = Layout(width = 1080, height = 2200, availableHeight = 2200, frameWidth = 1920, frameHeight = 1080)
        input.configure(
            layout = fullLayout,
            thresholds = thresholds,
            relative = false,
            enabled = true,
            main = DisplayArea(Point(0f, 0f), fullLayout, left = 0, top = 0),
            second = null,
        )
        assertEquals(0, actions.releases)

        input.pointer?.zoom(Zoom.Actual)
        input.publish()
        input.modifier(Auxiliary.Command)
        assertEquals(Latch.Once, input.modifiers[Auxiliary.Command])
        assertEquals(Zoom.Actual, input.zoom)

        // Simulate IME opening and then the IME candidate bar expanding when typing begins.
        for (available in listOf(1200, 1080)) {
            val imeLayout = fullLayout.copy(availableHeight = available)
            input.configure(
                layout = imeLayout,
                thresholds = thresholds,
                relative = false,
                enabled = true,
                main = DisplayArea(Point(0f, 0f), imeLayout, left = 0, top = 0),
                second = null,
            )
        }

        assertEquals(0, actions.releases)
        assertEquals(Latch.Once, input.modifiers[Auxiliary.Command])
        assertEquals(Zoom.Actual, input.zoom)
    }

    @Test fun renderSnapshotMatchesTheConfiguredAreaAndKeepsZoomOnResize() {
        val actions = RecordingActions()
        val input = DesktopInput(actions, MutableStateFlow(null))
        val thresholds = Thresholds(2f, 8f, 450L, 300L)
        val windowed = Layout(1080, 1800, 1800, 1920, 1080)
        val windowedArea = DisplayArea(Point(0f, 105f), windowed, 0, 0)
        input.configure(windowed, thresholds, false, true, windowedArea, null)
        input.pointer?.zoom(Zoom.Actual)
        input.publish()
        val centre = input.pointer!!.view.pixel(windowed.centre)

        val full = Layout(1080, 2000, 2000, 1920, 1080)
        val fullArea = DisplayArea(Point(0f, 0f), full, 0, 0)
        input.configure(full, thresholds, false, true, fullArea, null)

        val frame = input.renderFrame.value!!
        assertEquals(fullArea, frame.area)
        assertEquals(full, frame.viewport.layout)
        assertEquals(frame.viewport, input.renderViewport)
        assertEquals(Zoom.Actual, frame.viewport.zoom)
        assertEquals(centre, frame.viewport.pixel(full.centre))
    }

    @Test fun fullScreenInsetChangeKeepsPinchZoomedContentFixedOnScreen() {
        val actions = RecordingActions()
        val input = DesktopInput(actions, MutableStateFlow(null))
        val thresholds = Thresholds(2f, 8f, 450L, 300L)
        val windowed = Layout(1000, 480, 480, 1000, 600)
        val windowedArea = DisplayArea(Point(0f, 100f), windowed, 0, 0)
        input.configure(windowed, thresholds, false, true, windowedArea, null)
        val pointer = input.pointer!!
        pointer.zoom(Zoom.Actual)
        pointer.pair(Point(450f, 240f), Point(550f, 240f), 0)
        pointer.movePair(Point(400f, 240f), Point(600f, 240f))
        pointer.end(100)
        input.publish()
        val before = input.pointer!!.view
        assertEquals(Zoom.Manual, before.zoom)
        val globalTop = windowedArea.origin.y + before.origin.y

        val full = Layout(1000, 600, 600, 1000, 600)
        val fullArea = DisplayArea(Point(0f, 0f), full, 0, 0)
        input.configure(full, thresholds, false, true, fullArea, null)
        val frame = input.renderFrame.value!!
        assertEquals(fullArea, frame.area)
        assertEquals(full, frame.viewport.layout)
        assertEquals(Zoom.Manual, frame.viewport.zoom)
        assertEquals(before.scale, frame.viewport.scale, 0.001f)
        assertEquals(globalTop, fullArea.origin.y + frame.viewport.origin.y, 0.001f)
    }

    @Test fun remoteEditorRemainsActiveWhenSiblingViewTakesFocusInSameWindow() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val actions = RecordingActions()
        val input = DesktopInput(actions, MutableStateFlow(null))
        val inputView = InputView(activity, input)
        val sibling = View(activity).apply { isFocusable = true; isFocusableInTouchMode = true }
        val root = FrameLayout(activity).apply {
            addView(inputView, FrameLayout.LayoutParams(400, 400))
            addView(sibling, FrameLayout.LayoutParams(100, 50))
        }
        activity.setContentView(root)
        controller.windowFocusChanged(true)
        shadowOf(activity.mainLooper).idle()

        val layout = Layout(width = 400, height = 400, availableHeight = 220, frameWidth = 1280, frameHeight = 800)
        inputView.update(
            layout = layout,
            relative = false,
            enabled = true,
            keyboard = true,
            native = false,
            main = DisplayArea(Point(0f, 0f), layout, 0, 0),
            second = null,
        )
        shadowOf(activity.mainLooper).idle()

        val attrs = EditorInfo()
        val connection = inputView.onCreateInputConnection(attrs) as? RemoteEditor
        assertNotNull(connection)
        assertTrue(attrs.inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0)
        assertTrue(inputView.hasWindowFocus())

        // Simulate a sibling Compose control (such as KeyRow) briefly claiming View focus.
        sibling.requestFocus()
        assertTrue(connection!!.isValid)
        assertEquals(0, actions.releases)

        // Pre-edit stays local; committing while or after reclaiming focus delivers text once.
        assertTrue(connection.setComposingText("ni", 1))
        assertEquals("ni", input.composingText)
        assertTrue(actions.texts.isEmpty())
        assertTrue(connection.beginBatchEdit())
        assertTrue(connection.commitText("你好", 1))
        assertFalse(connection.endBatchEdit())
        assertEquals("", input.composingText)
        assertEquals(listOf("你好"), actions.texts)
        shadowOf(activity.mainLooper).idle()
        assertTrue(connection.isValid)
        assertTrue(inputView.hasFocus())
    }

    @Test fun externalKeyboardsAndStylusesAreDetectedBySource() {
        val keyboard = InputDevice.SOURCE_KEYBOARD or InputDevice.SOURCE_DPAD
        assertTrue(isHardwareKeyboardDevice(keyboard, false, InputDevice.KEYBOARD_TYPE_ALPHABETIC))
        assertFalse(isHardwareKeyboardDevice(keyboard, true, InputDevice.KEYBOARD_TYPE_ALPHABETIC))
        assertFalse(isHardwareKeyboardDevice(keyboard, false, InputDevice.KEYBOARD_TYPE_NONE))
        assertFalse(isHardwareKeyboardDevice(keyboard, false, InputDevice.KEYBOARD_TYPE_NON_ALPHABETIC))
        assertFalse(isHardwareKeyboardDevice(InputDevice.SOURCE_TOUCHSCREEN, false, InputDevice.KEYBOARD_TYPE_ALPHABETIC))
        assertTrue(isStylusDevice(InputDevice.SOURCE_STYLUS))
        assertTrue(isStylusDevice(InputDevice.SOURCE_BLUETOOTH_STYLUS))
        assertFalse(isStylusDevice(InputDevice.SOURCE_MOUSE))
        assertTrue(isHardwarePointerDevice(InputDevice.SOURCE_MOUSE, false))
        assertTrue(isHardwarePointerDevice(InputDevice.SOURCE_TOUCHPAD, false))
        assertTrue(isHardwarePointerDevice(InputDevice.SOURCE_MOUSE or InputDevice.SOURCE_TOUCHPAD, false))
        assertFalse(isHardwarePointerDevice(InputDevice.SOURCE_MOUSE, true))
        assertFalse(isHardwarePointerDevice(InputDevice.SOURCE_TOUCHSCREEN, false))
    }

    @Test fun externalTouchpadTwoFingerSwipeScrollsWithoutMovingCursorAndWorksInBothTouchModes() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val actions = RecordingActions()
        val input = DesktopInput(actions, MutableStateFlow(null))
        val inputView = InputView(activity, input)
        activity.setContentView(inputView, ViewGroup.LayoutParams(400, 400))
        controller.windowFocusChanged(true)
        shadowOf(activity.mainLooper).idle()
        val layout = Layout(width = 400, height = 400, availableHeight = 400, frameWidth = 800, frameHeight = 800)

        for (relative in listOf(false, true)) {
            actions.pointers.clear()
            actions.scrolls.clear()
            inputView.update(
                layout = layout,
                relative = relative,
                enabled = true,
                keyboard = false,
                native = !relative,
                main = DisplayArea(Point(0f, 0f), layout, 0, 0),
                second = null,
            )
            shadowOf(activity.mainLooper).idle()

            fun swipeEvent(
                action: Int,
                x: Float,
                y: Float,
                scrollX: Float = 0f,
                scrollY: Float = 0f,
                time: Long,
            ): MotionEvent {
                val props = arrayOf(MotionEvent.PointerProperties().apply {
                    id = 0
                    toolType = MotionEvent.TOOL_TYPE_FINGER
                })
                val coords = arrayOf(MotionEvent.PointerCoords().apply {
                    this.x = x
                    this.y = y
                    setAxisValue(MotionEvent.AXIS_GESTURE_SCROLL_X_DISTANCE, scrollX)
                    setAxisValue(MotionEvent.AXIS_GESTURE_SCROLL_Y_DISTANCE, scrollY)
                })
                return MotionEvent.obtain(
                    100, time, action, 1, props, coords,
                    0, 0, 1f, 1f, 0, 0,
                    InputDevice.SOURCE_MOUSE, 0, 0,
                    MotionEvent.CLASSIFICATION_TWO_FINGER_SWIPE,
                )!!
            }

            // Two fingers swipe UP on touchpad -> fake finger moves up (y decreases), AXIS_GESTURE_SCROLL_Y_DISTANCE > 0.
            val down = swipeEvent(MotionEvent.ACTION_DOWN, 200f, 200f, time = 100)
            val move1 = swipeEvent(MotionEvent.ACTION_MOVE, 200f, 180f, scrollY = 20f, time = 116)
            val move2 = swipeEvent(MotionEvent.ACTION_MOVE, 190f, 165f, scrollX = 10f, scrollY = 15f, time = 132)
            val up = swipeEvent(MotionEvent.ACTION_UP, 190f, 165f, time = 148)
            try {
                assertTrue(inputView.dispatchTouchEvent(down))
                assertTrue(inputView.dispatchTouchEvent(move1))
                assertTrue(inputView.dispatchTouchEvent(move2))
                assertTrue(inputView.dispatchTouchEvent(up))
            } finally {
                down.recycle()
                move1.recycle()
                move2.recycle()
                up.recycle()
            }

            // Cursor stays anchored at (400, 400), never dragged to fake swipe coords and never clicks.
            assertTrue(actions.pointers.all { it.first == 400 && it.second == 400 && it.third == 0 })
            assertEquals(listOf(1, 2, 4), actions.scrolls.map { it[4] })
            assertTrue(actions.scrolls[0][3] < 0) // Scrolling down page sends negative Mac deltaY
            assertTrue(actions.scrolls[1][2] < 0) // Swiping content left sends negative Mac deltaX
            assertEquals(0, actions.touches)
        }
    }

    @Test fun externalTouchpadPinchZoomsViewportWithoutSendingRemotePointerOrTouch() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val actions = RecordingActions()
        val input = DesktopInput(actions, MutableStateFlow(null))
        val inputView = InputView(activity, input)
        activity.setContentView(inputView, ViewGroup.LayoutParams(400, 400))
        controller.windowFocusChanged(true)
        shadowOf(activity.mainLooper).idle()
        val layout = Layout(width = 400, height = 400, availableHeight = 400, frameWidth = 800, frameHeight = 800)
        inputView.update(
            layout = layout,
            relative = false,
            enabled = true,
            keyboard = false,
            native = true,
            main = DisplayArea(Point(0f, 0f), layout, 0, 0),
            second = null,
        )
        shadowOf(activity.mainLooper).idle()

        fun pinchEvent(action: Int, scaleFactor: Float, time: Long): MotionEvent {
            val props = arrayOf(MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_FINGER
            })
            val coords = arrayOf(MotionEvent.PointerCoords().apply {
                x = 200f
                y = 200f
                setAxisValue(MotionEvent.AXIS_GESTURE_PINCH_SCALE_FACTOR, scaleFactor)
            })
            return MotionEvent.obtain(
                100, time, action, 1, props, coords,
                0, 0, 1f, 1f, 0, 0,
                InputDevice.SOURCE_MOUSE, 0, 0,
                MotionEvent.CLASSIFICATION_PINCH,
            )!!
        }

        val down = pinchEvent(MotionEvent.ACTION_DOWN, 1f, 100)
        val zoomIn = pinchEvent(MotionEvent.ACTION_MOVE, 1.5f, 116)
        val up = pinchEvent(MotionEvent.ACTION_UP, 1f, 132)
        try {
            assertTrue(inputView.dispatchTouchEvent(down))
            assertTrue(inputView.dispatchTouchEvent(zoomIn))
            assertTrue(inputView.dispatchTouchEvent(up))
        } finally {
            down.recycle()
            zoomIn.recycle()
            up.recycle()
        }

        assertEquals(Zoom.Manual, input.zoom)
        assertTrue(actions.pointers.isEmpty())
        assertTrue(actions.scrolls.isEmpty())
        assertEquals(0, actions.touches)
    }

    @Test fun externalTouchpadTapToClickAndPointerIconHideOnlyOverDesktop() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val actions = RecordingActions()
        val input = DesktopInput(actions, MutableStateFlow(null))
        val inputView = InputView(activity, input)
        activity.setContentView(inputView, ViewGroup.LayoutParams(400, 400))
        controller.windowFocusChanged(true)
        shadowOf(activity.mainLooper).idle()
        // 800x400 desktop fitted into 400x400 view leaves 100px letterbox top & bottom (y in [100, 300)).
        val layout = Layout(width = 400, height = 400, availableHeight = 400, frameWidth = 800, frameHeight = 400)
        inputView.update(
            layout = layout,
            relative = false,
            enabled = true,
            keyboard = false,
            native = true,
            main = DisplayArea(Point(0f, 0f), layout, 0, 0),
            second = null,
        )
        shadowOf(activity.mainLooper).idle()

        fun mouseEvent(action: Int, x: Float, y: Float, buttonState: Int = 0, time: Long = 100): MotionEvent {
            val props = arrayOf(MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_FINGER
            })
            val coords = arrayOf(MotionEvent.PointerCoords().apply {
                this.x = x
                this.y = y
            })
            return MotionEvent.obtain(
                100, time, action, 1, props, coords,
                0, buttonState, 1f, 1f, 0, 0,
                InputDevice.SOURCE_MOUSE, 0, 0,
                MotionEvent.CLASSIFICATION_NONE,
            )!!
        }

        // System cursor is hidden over the desktop picture, but kept visible in the letterbox.
        val overDesktop = mouseEvent(MotionEvent.ACTION_HOVER_MOVE, 200f, 200f)
        val overLetterbox = mouseEvent(MotionEvent.ACTION_HOVER_MOVE, 200f, 20f)
        try {
            val hiddenIcon = inputView.onResolvePointerIcon(overDesktop, 0)
            val letterboxIcon = inputView.onResolvePointerIcon(overLetterbox, 0)
            assertEquals(PointerIcon.getSystemIcon(activity, PointerIcon.TYPE_NULL), hiddenIcon)
            assertFalse(PointerIcon.getSystemIcon(activity, PointerIcon.TYPE_NULL) == letterboxIcon)
        } finally {
            overDesktop.recycle()
            overLetterbox.recycle()
        }

        // Tap-to-click with buttonState == 0 still sends primary click press + release.
        val down = mouseEvent(MotionEvent.ACTION_DOWN, 200f, 200f, buttonState = 0, time = 100)
        val up = mouseEvent(MotionEvent.ACTION_UP, 200f, 200f, buttonState = 0, time = 120)
        try {
            assertTrue(inputView.dispatchTouchEvent(down))
            assertTrue(inputView.dispatchTouchEvent(up))
        } finally {
            down.recycle()
            up.recycle()
        }
        assertEquals(listOf(Triple(400, 200, 1), Triple(400, 200, 0)), actions.pointers)
    }

    @Test fun stylusTipDragsAsAnAbsolutePrimaryPointer() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val actions = RecordingActions()
        val input = DesktopInput(actions, MutableStateFlow(null))
        val inputView = InputView(activity, input)
        activity.setContentView(inputView, ViewGroup.LayoutParams(400, 400))
        controller.windowFocusChanged(true)
        shadowOf(activity.mainLooper).idle()
        val layout = Layout(width = 400, height = 400, availableHeight = 400, frameWidth = 1280, frameHeight = 800)
        inputView.update(
            layout = layout,
            relative = false,
            enabled = true,
            keyboard = false,
            native = false,
            main = DisplayArea(Point(0f, 0f), layout, 0, 0),
            second = null,
        )
        shadowOf(activity.mainLooper).idle()

        fun event(action: Int, x: Float, y: Float, time: Long): MotionEvent {
            val properties = arrayOf(MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_STYLUS
            })
            val coordinates = arrayOf(MotionEvent.PointerCoords().apply {
                this.x = x
                this.y = y
                pressure = 1f
            })
            return MotionEvent.obtain(
                100, time, action, 1, properties, coordinates,
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0,
            )
        }

        val down = event(MotionEvent.ACTION_DOWN, 100f, 100f, 100)
        val move = event(MotionEvent.ACTION_MOVE, 200f, 100f, 120)
        val up = event(MotionEvent.ACTION_UP, 200f, 100f, 140)
        try {
            assertTrue(inputView.dispatchTouchEvent(down))
            assertTrue(inputView.dispatchTouchEvent(move))
            assertTrue(inputView.dispatchTouchEvent(up))
        } finally {
            down.recycle()
            move.recycle()
            up.recycle()
        }

        assertEquals(3, actions.pointers.size)
        assertEquals(1, actions.pointers[0].third)
        assertEquals(1, actions.pointers[1].third)
        assertEquals(0, actions.pointers[2].third)
        assertTrue(actions.pointers[1].first > actions.pointers[0].first)
        assertEquals(0, actions.touches)
    }

    @Test fun desktopImageDirtyBoundsUpdatesOnlyChangedSubregion() {
        val image = DesktopImage()
        val red = 0xffff0000.toInt()
        val green = 0xff00ff00.toInt()
        val blue = 0xff0000ff.toInt()
        val pixels = IntArray(4 * 4) { red }
        image.update(4, 4, pixels)

        // Mutate the whole backing buffer to blue, except the dirty 2×2 patch at (1, 1) which is green,
        // so we can verify outside pixels were not re-copied when dirty bounds are supplied.
        pixels.fill(blue)
        for (y in 1..2) for (x in 1..2) pixels[y * 4 + x] = green
        image.update(4, 4, pixels, net.zzjin.luiginette.display.Bounds(1, 1, 3, 3))

        val out = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888)
        val layout = Layout(4, 4, 4, 4, 4)
        val frame = DisplayFrame(DisplayArea(Point(0f, 0f), layout, 0, 0), Viewport(layout))
        image.draw(android.graphics.Canvas(out), frame)
        assertEquals(red, out.getPixel(0, 0))
        assertEquals(red, out.getPixel(3, 3))
        assertEquals(green, out.getPixel(1, 1))
        assertEquals(green, out.getPixel(2, 2))
    }

    @Test fun trackpadPinchZoomsStageByDefaultAndForwardsMagnifyAndRotateWhenEnabled() {
        val actions = RecordingActions()
        val input = DesktopInput(actions, MutableStateFlow(null))
        val thresholds = Thresholds(2f, 8f, 450L, 300L)
        val layout = Layout(width = 400, height = 400, availableHeight = 400, frameWidth = 800, frameHeight = 800)
        val area = DisplayArea(Point(0f, 0f), layout, left = 0, top = 0)
        input.configure(
            layout = layout,
            thresholds = thresholds,
            relative = true,
            enabled = true,
            main = area,
            second = null,
        )

        val pointer = input.pointer!!
        val start = 1000L
        // Stage trackpad (touches on the remote picture itself) keeps local pinch-to-zoom.
        pointer.pair(Point(190f, 200f), Point(210f, 200f), start)
        pointer.movePair(Point(140f, 200f), Point(260f, 200f), start + 16)
        pointer.end(start + 32)
        input.publish()
        assertEquals(Zoom.Manual, input.zoom)
        assertTrue(actions.gestures.isEmpty())

        // Reset zoom and enable dedicated trackpad gesture forwarding.
        input.zoomTo(Zoom.Fit, animate = false)
        input.forwardsPinchRotate = true

        pointer.pair(Point(190f, 200f), Point(210f, 200f), start + 50)
        pointer.movePair(Point(140f, 200f), Point(260f, 200f), start + 66)
        pointer.end(start + 82)
        input.publish()
        assertEquals(Zoom.Fit, input.zoom)
        assertTrue(actions.gestures.any { it.kind == 3 && it.phase == 1L && it.value > 0.0 })
        assertTrue(actions.gestures.any { it.kind == 3 && it.phase == 4L && it.value == 0.0 })

        actions.gestures.clear()
        pointer.pair(Point(150f, 200f), Point(250f, 200f), start + 100)
        pointer.movePair(Point(200f, 150f), Point(200f, 250f), start + 116)
        pointer.end(start + 132)
        input.publish()
        assertEquals(Zoom.Fit, input.zoom)
        assertTrue(actions.gestures.any { it.kind == 5 && it.phase == 1L && it.value != 0.0 })
        assertTrue(actions.gestures.any { it.kind == 5 && it.phase == 4L && it.value == 0.0 })
        assertTrue(actions.pointers.isEmpty())
        assertTrue(actions.scrolls.isEmpty())
        assertEquals(0, actions.touches)
    }

    @Test fun directTouchPinchZoomsLocalViewportWithoutForwardingMagnify() {
        val actions = RecordingActions()
        val input = DesktopInput(actions, MutableStateFlow(null))
        val thresholds = Thresholds(2f, 8f, 450L, 300L)
        val layout = Layout(width = 400, height = 400, availableHeight = 400, frameWidth = 800, frameHeight = 800)
        val area = DisplayArea(Point(0f, 0f), layout, left = 0, top = 0)
        input.configure(layout, thresholds, relative = false, enabled = true, main = area, second = null)
        val pointer = input.pointer!!
        pointer.pair(Point(190f, 200f), Point(210f, 200f), 1000L)
        pointer.movePair(Point(140f, 200f), Point(260f, 200f), 1016L)
        pointer.end(1032L)
        input.publish()
        assertTrue(actions.gestures.isEmpty())
        assertEquals(Zoom.Manual, input.zoom)
        assertEquals(0, actions.touches)
    }

    @Test fun externalTouchpadPinchForwardsMagnifyInTrackpadMode() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val actions = RecordingActions()
        val input = DesktopInput(actions, MutableStateFlow(null))
        val inputView = InputView(activity, input)
        activity.setContentView(inputView, ViewGroup.LayoutParams(400, 400))
        controller.windowFocusChanged(true)
        shadowOf(activity.mainLooper).idle()
        val layout = Layout(width = 400, height = 400, availableHeight = 400, frameWidth = 800, frameHeight = 800)
        inputView.update(
            layout = layout,
            relative = true,
            enabled = true,
            keyboard = false,
            native = false,
            main = DisplayArea(Point(0f, 0f), layout, 0, 0),
            second = null,
        )
        shadowOf(activity.mainLooper).idle()

        fun pinchEvent(action: Int, scaleFactor: Float, time: Long): MotionEvent {
            val props = arrayOf(MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_FINGER
            })
            val coords = arrayOf(MotionEvent.PointerCoords().apply {
                x = 200f
                y = 200f
                setAxisValue(MotionEvent.AXIS_GESTURE_PINCH_SCALE_FACTOR, scaleFactor)
            })
            return MotionEvent.obtain(
                100, time, action, 1, props, coords,
                0, 0, 1f, 1f, 0, 0,
                InputDevice.SOURCE_MOUSE, 0, 0,
                MotionEvent.CLASSIFICATION_PINCH,
            )!!
        }

        val down = pinchEvent(MotionEvent.ACTION_DOWN, 1f, 100)
        val zoomIn = pinchEvent(MotionEvent.ACTION_MOVE, 1.5f, 116)
        val up = pinchEvent(MotionEvent.ACTION_UP, 1f, 132)
        try {
            assertTrue(inputView.dispatchTouchEvent(down))
            assertTrue(inputView.dispatchTouchEvent(zoomIn))
            assertTrue(inputView.dispatchTouchEvent(up))
        } finally {
            down.recycle()
            zoomIn.recycle()
            up.recycle()
        }

        assertEquals(Zoom.Fit, input.zoom)
        assertTrue(actions.gestures.any { it.kind == 3 && it.phase == 1L && it.value > 0.0 })
        assertTrue(actions.gestures.any { it.kind == 3 && it.phase == 4L && it.value == 0.0 })
        assertTrue(actions.pointers.isEmpty())
        assertEquals(0, actions.touches)
    }

    @Test fun remoteEditorHandlesCompoundEmojiBackspaceAndAutoCorrectByGraphemeCluster() {
        assertEquals(0, countGraphemes(""))
        assertEquals(3, countGraphemes("abc"))
        assertEquals(1, countGraphemes("\uD83D\uDC4D\uD83C\uDFFD"))
        assertEquals(1, countGraphemes("\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67\u200D\uD83D\uDC66"))

        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val actions = RecordingActions()
        val input = DesktopInput(actions, MutableStateFlow(null))
        val inputView = InputView(activity, input)
        activity.setContentView(inputView, ViewGroup.LayoutParams(400, 400))
        controller.windowFocusChanged(true)
        shadowOf(activity.mainLooper).idle()
        val layout = Layout(width = 400, height = 400, availableHeight = 400, frameWidth = 1280, frameHeight = 800)
        inputView.update(
            layout = layout,
            relative = false,
            enabled = true,
            keyboard = true,
            native = false,
            main = DisplayArea(Point(0f, 0f), layout, 0, 0),
            second = null,
        )
        shadowOf(activity.mainLooper).idle()
        val attrs = EditorInfo()
        val connection = inputView.onCreateInputConnection(attrs) as? RemoteEditor
        assertNotNull(connection)
        connection!!
        assertEquals(0, attrs.initialSelStart)
        assertEquals(0, attrs.initialSelEnd)

        // A skin-tone emoji is one grapheme cluster, so Android's partial UTF-16 deletion is one Backspace.
        assertTrue(connection.commitText("\uD83D\uDC4D\uD83C\uDFFD", 1))
        actions.keys.clear()
        assertTrue(connection.deleteSurroundingText(1, 0))
        assertEquals(1, actions.keys.count { it.first == Keys.Backspace && it.second })

        // A ZWJ family sequence is also one cluster even when only one UTF-16 unit is requested.
        assertTrue(connection.commitText("\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67\u200D\uD83D\uDC66", 1))
        actions.keys.clear()
        assertTrue(connection.deleteSurroundingText(1, 0))
        assertEquals(1, actions.keys.count { it.first == Keys.Backspace && it.second })

        // Backspace still reaches the Mac when the local stand-in buffer is empty.
        actions.keys.clear()
        assertTrue(connection.deleteSurroundingText(1, 0))
        assertEquals(1, actions.keys.count { it.first == Keys.Backspace && it.second })

        // Swipe typing / auto-correct: re-composing the already committed word deletes only the differing suffix.
        assertTrue(connection.commitText("teh", 1))
        actions.keys.clear()
        actions.texts.clear()
        assertTrue(connection.setComposingRegion(0, 3))
        assertEquals("", input.composingText)
        assertTrue(connection.commitText("the", 1))
        assertEquals(2, actions.keys.count { it.first == Keys.Backspace && it.second })
        assertEquals(listOf("he"), actions.texts)
        assertEquals("", input.composingText)

        // Active pinyin pre-edit stays local and never sends Backspace to the Mac.
        actions.keys.clear()
        actions.texts.clear()
        assertTrue(connection.setComposingText("ni", 1))
        assertEquals("ni", input.composingText)
        assertTrue(connection.deleteSurroundingText(1, 0))
        assertEquals("n", input.composingText)
        assertTrue(actions.keys.isEmpty())
        assertTrue(actions.texts.isEmpty())

        // The sliding context keeps only the most recent 64 grapheme clusters for the IME.
        assertTrue(connection.commitText("a".repeat(70), 1))
        assertEquals(64, connection.getTextBeforeCursor(200, 0)?.length ?: -1)
    }

    @Test fun hardwareShortcutsIgnoreOptionAndCapsLockCharacters() {
        val events = mutableListOf<RemoteKeyEvent>()
        val keyboard = Keyboard(send = { _, _ -> }, text = {}, event = { events += it })

        val optionCommandV = KeyEvent(
            0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_V, 0,
            KeyEvent.META_META_ON or KeyEvent.META_ALT_ON,
        )
        assertTrue(keyboard.handle(optionCommandV))
        val v = events.last()
        assertEquals('v'.code, v.symbol)
        assertEquals("v", v.charactersIgnoringModifiers)
        assertEquals("v", v.characters)
        assertTrue(v.modifiers and KeyModifiers.LeftCommand != 0)
        assertTrue(v.modifiers and KeyModifiers.LeftOption != 0)
        assertTrue(keyboard.handle(KeyEvent(0L, 0L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_V, 0, 0)))

        events.clear()
        val capsCommandC = KeyEvent(
            0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_C, 0,
            KeyEvent.META_META_ON or KeyEvent.META_CAPS_LOCK_ON,
        )
        assertTrue(keyboard.handle(capsCommandC))
        val c = events.last()
        assertEquals('c'.code, c.symbol)
        assertEquals("c", c.charactersIgnoringModifiers)
        assertEquals("c", c.characters)
        assertTrue(c.modifiers and KeyModifiers.CapsLock != 0)
        assertTrue(keyboard.handle(KeyEvent(0L, 0L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_C, 0, 0)))
    }

    @Test fun hardwareKeyDownReleasesStaleModifiersAfterFocusLoss() {
        val events = mutableListOf<RemoteKeyEvent>()
        val keyboard = Keyboard(send = { _, _ -> }, text = {}, event = { events += it })
        assertTrue(
            keyboard.handle(
                KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ALT_LEFT, 0, KeyEvent.META_ALT_ON),
            ),
        )
        assertEquals(Keys.Option, events.last().symbol)
        assertTrue(events.last().down)

        events.clear()
        assertTrue(
            keyboard.handle(
                KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_V, 0, KeyEvent.META_META_ON),
            ),
        )
        assertTrue(events.any { it.symbol == Keys.Option && !it.down })
        val v = events.last()
        assertEquals('v'.code, v.symbol)
        assertTrue(v.down)
        assertTrue(keyboard.handle(KeyEvent(0L, 0L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_V, 0, 0)))
    }

    @Test fun hardwareExtendedFunctionAndJapaneseKeysMapToKeysymAndHid() {
        val events = mutableListOf<RemoteKeyEvent>()
        val keyboard = Keyboard(send = { _, _ -> }, text = {}, event = { events += it })

        assertTrue(keyboard.handle(KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_F13, 0, 0)))
        assertEquals(Keys.F13, events.last().symbol)
        assertEquals(HidKeyCodes.F13, events.last().key)
        assertTrue(keyboard.handle(KeyEvent(0L, 0L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_F13, 0, 0)))

        assertTrue(keyboard.handle(KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MENU, 0, 0)))
        assertEquals(0xff67, events.last().symbol)
        assertEquals(HidKeyCodes.APPLICATION, events.last().key)
        assertTrue(keyboard.handle(KeyEvent(0L, 0L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MENU, 0, 0)))

        assertTrue(keyboard.handle(KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_RO, 0, 0)))
        assertEquals(HidKeyCodes.INTERNATIONAL1, events.last().key)
        assertTrue(keyboard.handle(KeyEvent(0L, 0L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_RO, 0, 0)))

        assertTrue(keyboard.handle(KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_YEN, 0, 0)))
        assertEquals(HidKeyCodes.INTERNATIONAL3, events.last().key)
        assertTrue(keyboard.handle(KeyEvent(0L, 0L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_YEN, 0, 0)))

        assertTrue(keyboard.handle(KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_KANA, 0, 0)))
        assertEquals(HidKeyCodes.LANG1, events.last().key)
        assertTrue(keyboard.handle(KeyEvent(0L, 0L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_KANA, 0, 0)))

        assertTrue(keyboard.handle(KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_HENKAN, 0, 0)))
        assertEquals(HidKeyCodes.LANG1, events.last().key)
        assertTrue(keyboard.handle(KeyEvent(0L, 0L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_HENKAN, 0, 0)))

        assertTrue(keyboard.handle(KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MUHENKAN, 0, 0)))
        assertEquals(HidKeyCodes.LANG2, events.last().key)
        assertTrue(keyboard.handle(KeyEvent(0L, 0L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MUHENKAN, 0, 0)))

        assertTrue(keyboard.handle(KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ZENKAKU_HANKAKU, 0, 0)))
        assertEquals(HidKeyCodes.LANG2, events.last().key)
        assertTrue(keyboard.handle(KeyEvent(0L, 0L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ZENKAKU_HANKAKU, 0, 0)))
    }
}
