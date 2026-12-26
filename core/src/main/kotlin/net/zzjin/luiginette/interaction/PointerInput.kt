// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package net.zzjin.luiginette.interaction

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
    /** Optional trackpad rotation callback emitting Apple event2 rotate gestures. */
    var onRotate: ((x: Int, y: Int, degrees: Double, phase: Long) -> Unit)? = null
    /** Optional trackpad two-finger double tap callback emitting an Apple event2 smart magnify. */
    var onSmartMagnify: ((x: Int, y: Int) -> Unit)? = null
    /** Optional trackpad three-finger tap callback emitting an Apple event2 look up. */
    var onLookUp: ((x: Int, y: Int) -> Unit)? = null
    /** Optional trackpad three-finger swipe callback with a [ShortcutCatalog] id. */
    var onShortcut: ((id: String) -> Unit)? = null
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
    /** Mac-style trackpad pointer acceleration (1× up to 150 dp/s, rising to 3× at 1500 dp/s). */
    var pointerAcceleration = false
    private var writable = false
    private var buttons = 0
    private var lastSentX = Int.MIN_VALUE
    private var lastSentY = Int.MIN_VALUE
    private var lastSentMask = -1
    private var ignoreMousePress = false
    private var lastClick: Click? = null
    private var wheelX = 0f
    private var wheelY = 0f
    private val touchScroll = SmoothScroll()
    private val pointerScroll = SmoothScroll()
    private var lastMouseAt: Point? = null
    private var magnifyActive = false
    private var magnifyAnchor: Pixel? = null
    private var rotateActive = false
    private var rotateAnchor: Pixel? = null
    private var pendingSecondary: PendingSecondary? = null
    private var three: ThreeFinger? = null
    private val dp get() = thresholds.density

    private class SmoothScroll {
        var active = false
        var pending = false
        var anchor: Pixel? = null
        var remX = 0f
        var remY = 0f

        fun reset() {
            active = false
            pending = false
            anchor = null
            remX = 0f
            remY = 0f
        }
    }
    private data class Click(val time: Long, val point: Point, val pixel: Pixel)
    private data class PendingSecondary(val time: Long, val pixel: Pixel)
    private data class ThreeFinger(val start: Point, val time: Long, var maxTravel: Float = 0f, var latched: Boolean = false)
    private enum class Motion { Pending, Move, Drag, Pan, Scroll, Zoom, Rotate }
    private data class Stroke(
        val start: Point, val time: Long, val span: Float? = null,
        var last: Point = start, var lastTime: Long = time, var distance: Float? = span,
        var motion: Motion = Motion.Pending, var lastVector: Point? = null, var rotation: Float = 0f,
    )
    private var stroke: Stroke? = null
    val dragging get() = stroke?.motion == Motion.Drag && !trackpad
    /** When a delayed two-finger tap click is due, in the event clock of the platform. */
    val pendingDeadline: Long? get() = pendingSecondary?.let { it.time + thresholds.doubleTapMs }

    fun configure(layout: Layout, relative: Boolean, allowInput: Boolean, prepared: Viewport? = null) {
        if (layout == view.layout && trackpad == relative && writable == allowInput &&
            (prepared == null || prepared == view)) return
        cancel()
        val keyboardAppeared = layout.availableHeight < view.layout.availableHeight
        val changedFrame = layout.frameWidth != view.layout.frameWidth || layout.frameHeight != view.layout.frameHeight
        view = if (prepared != null && prepared.layout == layout) prepared
        else if (layout != view.layout) view.resized(layout) else view
        if (changedFrame) cursor = view.pixel(layout.centre)
        if (keyboardAppeared || relative) view = view.reveal(cursor, 24 * dp)
        trackpad = relative
        writable = allowInput
        resetLastSent()
    }

    /** Move the origin of the next relative gesture without sending input or disturbing a local drag. */
    fun remoteCursor(position: Pixel): Boolean {
        if (buttons != 0 || (writable && stroke != null) || view.layout.clamp(position) != position) return false
        cursor = position
        resetLastSent()
        return true
    }

    fun zoom(mode: Zoom) {
        cancel()
        view = view.withZoom(mode)
        if (trackpad) view = view.reveal(cursor, 24 * dp)
    }

    /** Install an interpolated viewport frame while a local zoom animation is running. */
    fun adoptViewport(next: Viewport) {
        if (next.layout == view.layout) view = next
    }

    fun cancel() {
        stopStroke(cancelled = true)
        pendingSecondary = null
    }

    private fun stopStroke(cancelled: Boolean) {
        if (buttons != 0) {
            if (stroke == null) ignoreMousePress = true
            point(cursor, 0)
        }
        endActiveGestures(cancelled)
        stroke = null
        three = null
        lastClick = null
        wheelX = 0f
        wheelY = 0f
        lastMouseAt = null
    }

    private fun endActiveGestures(cancelled: Boolean) {
        endSmoothScroll(touchScroll, cancelled)
        endSmoothScroll(pointerScroll, cancelled)
        if (magnifyActive) {
            val anchor = magnifyAnchor ?: cursor
            onMagnify?.invoke(anchor.x.toInt(), anchor.y.toInt(), 0.0, if (cancelled) 8L else 4L)
            magnifyActive = false
            magnifyAnchor = null
        }
        if (rotateActive) {
            val anchor = rotateAnchor ?: cursor
            onRotate?.invoke(anchor.x.toInt(), anchor.y.toInt(), 0.0, if (cancelled) 8L else 4L)
            rotateActive = false
            rotateAnchor = null
        }
    }

    /** Fires a delayed two-finger tap click once its double-tap window passes. */
    fun advance(time: Long) {
        val pending = pendingSecondary ?: return
        if (time >= pending.time + thresholds.doubleTapMs) {
            pendingSecondary = null
            firePendingSecondary(pending)
        }
    }

    fun begin(at: Point, time: Long) {
        if (buttons != 0) cancel()
        stroke = Stroke(at, time)
    }

    fun pair(first: Point, second: Point, time: Long) {
        val pending = pendingSecondary
        stopStroke(cancelled = true)
        if (pending != null && time >= pending.time + thresholds.doubleTapMs) {
            pendingSecondary = null
            firePendingSecondary(pending)
        }
        stroke = Stroke(
            (first + second) * 0.5f,
            time,
            (first - second).length,
            lastVector = second - first,
        )
    }

    /** Starts a three-finger gesture when the first two fingers are still undecided. */
    fun thirdDown(first: Point, second: Point, third: Point, time: Long): Boolean {
        if (!writable) return false
        val gesture = stroke ?: return false
        if (gesture.span == null || gesture.motion != Motion.Pending) return false
        stopStroke(cancelled = true)
        three = ThreeFinger((first + second + third) * (1f / 3f), time)
        return true
    }

    /** Moves all three fingers of a forwarded trackpad gesture. */
    fun moveTriple(first: Point, second: Point, third: Point) {
        val gesture = three ?: return
        val travel = (first + second + third) * (1f / 3f) - gesture.start
        gesture.maxTravel = maxOf(gesture.maxTravel, travel.length)
        if (gesture.latched || travel.length < 36 * dp) return
        gesture.latched = true
        firePendingSecondary()
        lastClick = null
        val id = if (abs(travel.x) > abs(travel.y)) {
            // Fingers going left bring in the space on the right, as on a Mac trackpad.
            if (travel.x < 0f) "system.spaceRight" else "system.spaceLeft"
        } else {
            if (travel.y < 0f) "system.missionControl" else "system.appWindows"
        }
        onShortcut?.invoke(id)
    }

    /** Ends a three-finger gesture when its first finger lifts; a still tap looks up under the cursor. */
    fun endTriple(time: Long) {
        val gesture = three ?: return
        three = null
        if (gesture.latched || gesture.maxTravel > thresholds.slop) return
        if (time < gesture.time || time - gesture.time > thresholds.doubleTapMs) return
        firePendingSecondary()
        lastClick = null
        val pixel = if (trackpad) cursor else view.pixel(gesture.start)
        onLookUp?.invoke(pixel.x.toInt(), pixel.y.toInt())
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
                    firePendingSecondary()
                    point(target(s.start), 1)
                    Motion.Drag
                }
                (!trackpad || !writable) && view.pannable -> Motion.Pan
                else -> Motion.Move
            }
        }
        val delta = at - s.last
        val elapsedMs = (time - s.lastTime).coerceAtLeast(0L)
        s.last = at
        s.lastTime = time
        when {
            s.motion == Motion.Pan -> view = view.pan(delta)
            !writable -> return
            trackpad -> {
                val gain = if (pointerAcceleration && elapsedMs > 0L && dp > 0f) {
                    val speedDpPerSec = (delta.length / dp) * 1000f / elapsedMs
                    pointerSpeed * trackpadAcceleration(speedDpPerSec)
                } else {
                    pointerSpeed
                }
                val step = delta * (gain / view.scale.coerceAtMost(1f))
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
        val vector = second - first
        var turn = 0f
        s.lastVector?.let { previous ->
            if (previous.length > 1f && vector.length > 1f) {
                turn = (previous.x * vector.y - previous.y * vector.x) / (previous.length * vector.length)
                s.rotation += turn
            }
        }
        s.lastVector = vector
        if (s.motion == Motion.Pending) {
            val pinch = abs(span - startSpan)
            val travel = (centre - s.start).length
            val turned = abs(s.rotation) * startSpan
            if (trackpad && writable && (onMagnify != null || onRotate != null)) {
                // Forwarded trackpad gestures (only when a caller wires onMagnify/onRotate).
                val scroll = travel / (8 * dp)
                val magnify = pinch / (16 * dp)
                val rotate = if (onRotate != null) turned / (16 * dp) else 0f
                if (maxOf(scroll, magnify, rotate) >= 1f) {
                    firePendingSecondary()
                    s.motion = when {
                        travel > maxOf(pinch, turned) -> Motion.Scroll
                        onRotate != null && turned > pinch -> Motion.Rotate
                        else -> Motion.Zoom
                    }
                }
            } else {
                s.motion = when {
                    pinch >= 16 * dp -> {
                        firePendingSecondary()
                        Motion.Zoom
                    }
                    travel >= 8 * dp -> {
                        firePendingSecondary()
                        if (writable) Motion.Scroll else Motion.Pan
                    }
                    else -> Motion.Pending
                }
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
            Motion.Rotate -> {
                // The Mac counts counter-clockwise as positive; on screen, y grows downwards.
                val degrees = -turn * 180 / Math.PI
                if (writable && trackpad && degrees != 0.0) {
                    val anchor = rotateAnchor ?: cursor
                    val phase = if (!rotateActive) {
                        rotateActive = true
                        rotateAnchor = anchor
                        1L
                    } else 2L
                    onRotate?.invoke(anchor.x.toInt(), anchor.y.toInt(), degrees, phase)
                }
            }
            Motion.Pan -> view = view.pan(delta)
            Motion.Scroll -> if (trackpad || view.contains(s.start)) {
                emitSmoothScroll(touchScroll, touchScroll.anchor ?: target(s.start), delta)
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
        if (s.motion == Motion.Zoom) view = view.settled()
        endActiveGestures(cancelled = false)
        if (buttons != 0) point(cursor, 0)
        if (!writable || s.motion != Motion.Pending || (!trackpad && !view.contains(s.start))) return
        if (s.span != null && time - s.time > thresholds.doubleTapMs) return
        if (s.span != null && trackpad) {
            // Wait for a possible second two-finger tap (smart zoom) before clicking secondary.
            val pending = pendingSecondary
            if (pending != null && time >= pending.time && time - pending.time <= thresholds.doubleTapMs) {
                pendingSecondary = null
                lastClick = null
                onSmartMagnify?.invoke(cursor.x.toInt(), cursor.y.toInt())
            } else {
                if (pending != null) firePendingSecondary()
                pendingSecondary = PendingSecondary(time, cursor)
            }
            return
        }
        if (s.span == null) firePendingSecondary()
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
            if (mask == 0) lastMouseAt = null
            return
        }
        if (ignoreMousePress) return
        pointerScrollEnd(cancelled = false)
        lastClick = null
        panZoomedAtEdge(at)
        lastMouseAt = at
        point(view.pixel(at), mask)
        val scroll = onScroll
        if (scroll != null && (horizontal != 0f || vertical != 0f)) {
            val dx = ((if (naturalScrolling) horizontal else -horizontal) * 10f).toInt()
            val dy = ((if (naturalScrolling) -vertical else vertical) * 10f).toInt()
            val flags = if (naturalScrolling) SCROLL_INVERTED else 0
            if (dx != 0 || dy != 0) scroll(cursor.x.toInt(), cursor.y.toInt(), dx, dy, 0, 0, flags)
        } else {
            wheel(cursor, horizontal, vertical)
        }
    }

    /** Clears edge-pan tracking when the OS pointer leaves the view. */
    fun mouseHoverExit() {
        lastMouseAt = null
    }

    /** Starts a smooth two-finger scroll from an external touchpad, anchored at [at]. */
    fun pointerScrollBegin(at: Point) {
        if (!writable || stroke != null || !view.contains(at)) return
        endSmoothScroll(pointerScroll, cancelled = true)
        val anchor = view.pixel(at)
        if (anchor.x.toInt() != lastSentX || anchor.y.toInt() != lastSentY) {
            point(anchor, buttons)
        }
        pointerScroll.anchor = anchor
        pointerScroll.pending = true
    }

    /** Continues an external touchpad scroll with finger-direction view-pixel [delta]. */
    fun pointerScrollMove(delta: Point, at: Point? = null) {
        if (!writable || stroke != null) return
        if (!pointerScroll.pending && !pointerScroll.active) {
            if (at != null && view.contains(at)) pointerScrollBegin(at) else return
        }
        emitSmoothScroll(pointerScroll, pointerScroll.anchor ?: cursor, delta)
    }

    /** Ends an external touchpad scroll, emitting a balanced ended/cancelled phase if it began. */
    fun pointerScrollEnd(cancelled: Boolean = false) = endSmoothScroll(pointerScroll, cancelled)

    private fun continuousScrollFlags() = SCROLL_CONTINUOUS or if (naturalScrolling) SCROLL_INVERTED else 0

    private fun emitSmoothScroll(state: SmoothScroll, anchor: Pixel, delta: Point) {
        val dxPx = if (delta.x.isFinite()) delta.x else 0f
        val dyPx = if (delta.y.isFinite()) delta.y else 0f
        val scroll = onScroll
        if (scroll == null) {
            wheel(anchor, -dxPx / (32 * dp), dyPx / (32 * dp))
            return
        }
        val sign = if (naturalScrolling) 1f else -1f
        state.remX += dxPx * sign / dp
        state.remY += dyPx * sign / dp
        val dx = state.remX.toInt()
        val dy = state.remY.toInt()
        state.remX -= dx
        state.remY -= dy
        if (dx == 0 && dy == 0) return
        val phase = if (!state.active) {
            state.active = true
            state.pending = false
            state.anchor = anchor
            1
        } else 2
        scroll(anchor.x.toInt(), anchor.y.toInt(), dx, dy, phase, 0, continuousScrollFlags())
    }

    private fun endSmoothScroll(state: SmoothScroll, cancelled: Boolean) {
        if (state.active) {
            val anchor = state.anchor ?: cursor
            onScroll?.invoke(anchor.x.toInt(), anchor.y.toInt(), 0, 0, if (cancelled) 8 else 4, 0, continuousScrollFlags())
        }
        state.reset()
    }

    /** Zooms the local viewport around [at] for an external touchpad pinch. */
    fun pointerMagnify(factor: Float, at: Point) {
        if (!factor.isFinite() || factor <= 0f || !at.x.isFinite() || !at.y.isFinite()) return
        pointerScrollEnd(cancelled = true)
        view = view.pinch(factor, at, at)
    }

    /** Settles a finished external touchpad pinch, snapping back to Fit when within 3%. */
    fun pointerMagnifyEnd() {
        view = view.settled()
    }

    /** Gently pans a zoomed viewport when an external pointer pushes into its edge. */
    private fun panZoomedAtEdge(at: Point) {
        if (!view.pannable) return
        val previous = lastMouseAt ?: return
        val margin = minOf(16 * dp, view.layout.width / 4f, view.layout.availableHeight / 4f)
        if (margin <= 0f) return
        val dx = when {
            at.x < margin && at.x <= previous.x -> margin - at.x
            at.x > view.layout.width - margin && at.x >= previous.x -> (view.layout.width - margin) - at.x
            else -> 0f
        }
        val dy = when {
            at.y < margin && at.y <= previous.y -> margin - at.y
            at.y > view.layout.availableHeight - margin && at.y >= previous.y -> (view.layout.availableHeight - margin) - at.y
            else -> 0f
        }
        if (dx != 0f || dy != 0f) view = view.pan(Point(dx, dy))
    }

    fun clickCursor(right: Boolean) {
        if (!writable || buttons != 0) return
        point(cursor, if (right) 4 else 1)
        point(cursor, 0)
    }

    private fun firePendingSecondary() {
        val pending = pendingSecondary ?: return
        pendingSecondary = null
        firePendingSecondary(pending)
    }

    private fun firePendingSecondary(pending: PendingSecondary) {
        if (!writable) return
        point(pending.pixel, 4)
        point(pending.pixel, 0)
    }

    private fun resetLastSent() {
        lastSentX = Int.MIN_VALUE
        lastSentY = Int.MIN_VALUE
        lastSentMask = -1
    }

    private fun target(at: Point) = if (trackpad) cursor else view.pixel(at)
    private fun point(pixel: Pixel, mask: Int) {
        if (!writable) return
        cursor = pixel
        buttons = mask
        val wireX = pixel.x.toInt()
        val wireY = pixel.y.toInt()
        if (wireX == lastSentX && wireY == lastSentY && mask == lastSentMask) return
        lastSentX = wireX
        lastSentY = wireY
        lastSentMask = mask
        send(wireX, wireY, mask)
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

        /** Matches Marionette GestureEngine.acceleration: 1× up to 150 dp/s, rising linearly to 3× at 1500 dp/s. */
        fun trackpadAcceleration(speedDpPerSec: Float): Float {
            if (!speedDpPerSec.isFinite()) return 1f
            return 1f + 2f * ((speedDpPerSec - 150f) / 1350f).coerceIn(0f, 1f)
        }
    }
}
