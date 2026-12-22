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
    /** Optional smooth/discrete scroll callback emitting Apple event2 fields. */
    var onScroll: ((x: Int, y: Int, deltaX: Int, deltaY: Int, phase: Int, momentumPhase: Int, flags: Int) -> Unit)? = null
    /** Optional trackpad pinch callback emitting Apple event2 magnify gestures. */
    var onMagnify: ((x: Int, y: Int, delta: Double, phase: Long) -> Unit)? = null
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
    private var scrollActive = false
    private var scrollAnchor: Pixel? = null
    private var magnifyActive = false
    private var magnifyAnchor: Pixel? = null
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
        endActiveGestures(cancelled = true)
        stroke = null
        lastClick = null
        wheelX = 0f
        wheelY = 0f
    }

    private fun endActiveGestures(cancelled: Boolean) {
        if (scrollActive) {
            val anchor = scrollAnchor ?: cursor
            val flags = SCROLL_CONTINUOUS or if (naturalScrolling) SCROLL_INVERTED else 0
            onScroll?.invoke(anchor.x.toInt(), anchor.y.toInt(), 0, 0, if (cancelled) 8 else 4, 0, flags)
            scrollActive = false
            scrollAnchor = null
        }
        if (magnifyActive) {
            val anchor = magnifyAnchor ?: cursor
            onMagnify?.invoke(anchor.x.toInt(), anchor.y.toInt(), 0.0, if (cancelled) 8L else 4L)
            magnifyActive = false
            magnifyAnchor = null
        }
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
            Motion.Zoom -> {
                val previous = (s.distance ?: span).coerceAtLeast(1f)
                val factor = span / previous
                val magnify = onMagnify
                if (writable && trackpad && magnify != null) {
                    val anchor = magnifyAnchor ?: cursor
                    val phase = if (!magnifyActive) {
                        magnifyActive = true
                        magnifyAnchor = anchor
                        1L
                    } else 2L
                    magnify(anchor.x.toInt(), anchor.y.toInt(), (factor - 1f).toDouble(), phase)
                } else {
                    view = view.pinch(factor, s.last, centre)
                }
            }
            Motion.Pan -> view = view.pan(delta)
            Motion.Scroll -> if (trackpad || view.contains(s.start)) {
                val scroll = onScroll
                if (scroll != null) {
                    val anchor = scrollAnchor ?: target(s.start)
                    val dx = ((if (naturalScrolling) delta.x else -delta.x) / dp).toInt()
                    val dy = ((if (naturalScrolling) -delta.y else delta.y) / dp).toInt()
                    val flags = SCROLL_CONTINUOUS or if (naturalScrolling) SCROLL_INVERTED else 0
                    val phase = if (!scrollActive) {
                        scrollActive = true
                        scrollAnchor = anchor
                        1
                    } else 2
                    if (dx != 0 || dy != 0 || phase == 1) {
                        scroll(anchor.x.toInt(), anchor.y.toInt(), dx, dy, phase, 0, flags)
                    }
                } else {
                    wheel(target(s.start), -delta.x / (32 * dp), delta.y / (32 * dp))
                }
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
        endActiveGestures(cancelled = false)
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
        val scroll = onScroll
        if (scroll != null && (horizontal != 0f || vertical != 0f)) {
            val dx = (horizontal * 10f).toInt()
            val dy = ((if (naturalScrolling) -vertical else vertical) * 10f).toInt()
            val flags = if (naturalScrolling) SCROLL_INVERTED else 0
            if (dx != 0 || dy != 0) scroll(cursor.x.toInt(), cursor.y.toInt(), dx, dy, 0, 0, flags)
        } else {
            wheel(cursor, horizontal, vertical)
        }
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

    private companion object {
        const val SCROLL_CONTINUOUS = 1 shl 1
        const val SCROLL_INVERTED = 1 shl 2
    }
}
