// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.desktop

import android.app.Activity
import android.net.Uri
import android.text.InputType
import android.view.InputDevice
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import net.zzjin.luiginette.interaction.Auxiliary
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
        val keys = mutableListOf<Pair<Int, Boolean>>()
        val texts = mutableListOf<String>()
        val pointers = mutableListOf<Triple<Int, Int, Int>>()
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
}
