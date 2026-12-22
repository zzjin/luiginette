// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package dev.luiginette.interaction

import kotlin.math.abs

/** Gesture distances in device pixels; times are monotonic milliseconds. */
data class Thresholds(val density: Float, val slop: Float, val longPressMs: Long, val doubleTapMs: Long)

/** Direct touch, relative trackpad and hardware pointer share a cursor and one RFB button mask. */
class PointerInput(
    initial: Viewport,
    private val thresholds: Thresholds,
    private val send: (x: Int, y: Int, mask: Int) -> Unit,
) {
    var view = initial
        private set
    var cursor = initial.pixel(initial.layout.centre)
        private set
    var trackpad = false
        private set
    /** Natural scrolling inverts vertical wheel direction (contents follow the fingers). */
    var naturalScrolling = false
    /** Trackpad speed multiplier from settings (1 = the reference default curve). */
    var pointerSpeed = 1f
    private var writable = false
    private var buttons = 0
    private var ignoreMousePress = false
    private var lastClick: Click? = null
    private var wheelX = 0f
    private var wheelY = 0f
    private val dp get() = thresholds.density

    private data class Click(val time: Long, val point: Point, val pixel: Pixel)
    private enum class Motion { Pending, Move, Drag, Pan, Scroll, Zoom }
    private data class Stroke(
        val start: Point, val time: Long, val span: Float? = null,
        var last: Point = start, var distance: Float? = span, var motion: Motion = Motion.Pending,
    )
    private var stroke: Stroke? = null
    val dragging get() = stroke?.motion == Motion.Drag && !trackpad

    fun configure(layout: Layout, relative: Boolean, allowInput: Boolean) {
        if (layout == view.layout && trackpad == relative && writable == allowInput) return
        cancel()
        val keyboardAppeared = layout.availableHeight < view.layout.availableHeight
        val changedFrame = layout.frameWidth != view.layout.frameWidth || layout.frameHeight != view.layout.frameHeight
        view = view.resized(layout)
        if (changedFrame) cursor = view.pixel(layout.centre)
        if (keyboardAppeared || relative) view = view.reveal(cursor, 24 * dp)
        trackpad = relative
        writable = allowInput
    }

    /** Move the origin of the next relative gesture without sending input or disturbing a local drag. */
    fun remoteCursor(position: Pixel): Boolean {
        if (buttons != 0 || (writable && stroke != null) || view.layout.clamp(position) != position) return false
        cursor = position
        return true
    }

    fun zoom(mode: Zoom) {
        cancel()
        view = view.withZoom(mode)
        if (trackpad) view = view.reveal(cursor, 24 * dp)
    }

    fun cancel() {
        if (buttons != 0) {
            if (stroke == null) ignoreMousePress = true
            point(cursor, 0)
        }
        stroke = null
        lastClick = null
        wheelX = 0f
        wheelY = 0f
    }

    fun begin(at: Point, time: Long) {
        if (buttons != 0) cancel()
        stroke = Stroke(at, time)
    }

    fun pair(first: Point, second: Point, time: Long) {
        cancel()
        stroke = Stroke((first + second) * 0.5f, time, (first - second).length)
    }

    fun move(at: Point, time: Long) {
        val s = stroke ?: return
        if (s.span != null) return
        if (s.motion == Motion.Pending) {
            val slop = if (trackpad && writable) 4 * dp else thresholds.slop
            if ((at - s.start).length < slop) return
            lastClick = null
            s.motion = when {
                writable && time - s.time >= thresholds.longPressMs && (trackpad || view.contains(s.start)) -> {
                    point(target(s.start), 1)
                    Motion.Drag
                }
                (!trackpad || !writable) && view.pannable -> Motion.Pan
                else -> Motion.Move
            }
        }
        val delta = at - s.last
        s.last = at
        when {
            s.motion == Motion.Pan -> view = view.pan(delta)
            !writable -> return
            trackpad -> {
                val step = delta * (pointerSpeed / view.scale.coerceAtMost(1f))
                point(view.layout.clamp(Pixel(cursor.x + step.x, cursor.y + step.y)), buttons)
                view = view.reveal(cursor, 24 * dp)
            }
            buttons != 0 || view.contains(at) -> point(view.pixel(at), buttons)
        }
    }

    /** Continue a primary drag even when the finger is stationary next to an edge. */
    fun advanceDrag(elapsedMs: Long) {
        val s = stroke ?: return
        if (!dragging || !view.pannable) return
        fun delta(p: Float, extent: Int): Float {
            val band = minOf(32 * dp, extent / 2f)
            return (p.coerceIn(band, extent - band) - p).coerceIn(-band, band) * elapsedMs.coerceIn(0, 50) / 70f
        }
        val next = view.pan(Point(delta(s.last.x, view.layout.width), delta(s.last.y, view.layout.availableHeight)))
        if (next.origin != view.origin) {
            view = next
            point(view.pixel(s.last), buttons)
        }
    }

    fun movePair(first: Point, second: Point) {
        val s = stroke ?: return
        val startSpan = s.span ?: return
        val centre = (first + second) * 0.5f
        val span = (first - second).length
        if (s.motion == Motion.Pending) {
            s.motion = when {
                abs(span - startSpan) >= 16 * dp -> Motion.Zoom
                (centre - s.start).length >= 8 * dp -> if (writable) Motion.Scroll else Motion.Pan
                else -> return
            }
        }
        val delta = centre - s.last
        when (s.motion) {
            Motion.Zoom -> view = view.pinch(span / (s.distance ?: span).coerceAtLeast(1f), s.last, centre)
            Motion.Pan -> view = view.pan(delta)
            Motion.Scroll -> if (trackpad || view.contains(s.start)) {
                wheel(target(s.start), -delta.x / (32 * dp), delta.y / (32 * dp))
            }
            else -> Unit
        }
        s.last = centre
        s.distance = span
    }

    /** Called at the first lift. Ignore any remaining finger until all fingers lift. */
    fun end(time: Long) {
        val s = stroke ?: return
        stroke = null
        if (buttons != 0) point(cursor, 0)
        if (!writable || s.motion != Motion.Pending || (!trackpad && !view.contains(s.start))) return
        if (s.span != null && time - s.time > thresholds.doubleTapMs) return
        val right = s.span != null || time - s.time >= thresholds.longPressMs
        val previous = lastClick
        val double = !right && previous != null && s.time - previous.time in 0..thresholds.doubleTapMs &&
            (previous.point - s.start).length <= 24 * dp
        val pixel = if (double) previous.pixel else target(s.start)
        point(pixel, if (right) 4 else 1)
        point(pixel, 0)
        lastClick = if (right || double) null else Click(time, s.start, pixel)
    }

    /** A drag may leave the desktop, but a press in a letterbox cannot start one. */
    fun mouse(at: Point, mask: Int, horizontal: Float = 0f, vertical: Float = 0f) {
        if (mask == 0) ignoreMousePress = false
        if (!writable || stroke != null || (!view.contains(at) && buttons == 0)) {
            if (mask != 0) ignoreMousePress = true
            return
        }
        if (ignoreMousePress) return
        lastClick = null
        point(view.pixel(at), mask)
        wheel(cursor, horizontal, vertical)
    }

    fun clickCursor(right: Boolean) {
        if (!writable || buttons != 0) return
        point(cursor, if (right) 4 else 1)
        point(cursor, 0)
    }

    private fun target(at: Point) = if (trackpad) cursor else view.pixel(at)
    private fun point(pixel: Pixel, mask: Int) {
        if (!writable) return
        cursor = pixel
        buttons = mask
        send(pixel.x.toInt(), pixel.y.toInt(), mask)
    }

    private fun wheel(at: Pixel, horizontal: Float, vertical: Float) {
        fun pulses(value: Float, positive: Int, negative: Int): Float {
            if (!value.isFinite()) return 0f
            val steps = value.toInt()
            repeat(abs(steps.coerceIn(-16, 16))) {
                val held = buttons
                point(at, held or (if (steps > 0) positive else negative))
                point(at, held)
            }
            return value - steps
        }
        if (naturalScrolling) {
            wheelY = pulses(wheelY - vertical, 8, 16)
        } else {
            wheelY = pulses(wheelY + vertical, 8, 16)
        }
        wheelX = pulses(wheelX + horizontal, 64, 32)
    }
}
