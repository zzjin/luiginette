// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package dev.luiginette.interaction

import kotlin.math.hypot
import kotlin.math.round

/** Local device pixels, measured from the top left of the safe area. */
data class Point(val x: Float, val y: Float) {
    operator fun minus(other: Point) = Point(x - other.x, y - other.y)
    operator fun plus(other: Point) = Point(x + other.x, y + other.y)
    operator fun times(factor: Float) = Point(x * factor, y * factor)
    val length get() = hypot(x, y)
}

/** Framebuffer coordinates; fractional motion accumulates until the next pixel boundary. */
data class Pixel(val x: Float, val y: Float)

enum class Zoom { Fit, Actual, Manual }

/**
 * The canvas used for fitting/panning and the height currently not covered by the IME. They are
 * equal when the picture should scale to the visible pane and differ only when panning is desired.
 */
data class Layout(
    val width: Int,
    val height: Int,
    val availableHeight: Int,
    val frameWidth: Int,
    val frameHeight: Int,
) {
    init {
        require(width > 0 && availableHeight in 1..height && frameWidth > 0 && frameHeight > 0)
    }

    val centre get() = Point(width / 2f, availableHeight / 2f)
    val fit get() = minOf(width.toFloat() / frameWidth, height.toFloat() / frameHeight)
    val fill get() = maxOf(width.toFloat() / frameWidth, height.toFloat() / frameHeight)

    fun clamp(pixel: Pixel) = Pixel(
        pixel.x.coerceIn(0f, frameWidth - 1f), pixel.y.coerceIn(0f, frameHeight - 1f),
    )
}

/** One immutable transform for both rendering and input. */
class Viewport private constructor(val layout: Layout, val zoom: Zoom, factor: Float, anchor: Pixel, at: Point) {
    constructor(layout: Layout) : this(
        layout, Zoom.Fit, layout.fit, Pixel(layout.frameWidth / 2f, layout.frameHeight / 2f), layout.centre,
    )

    val scale = when (zoom) {
        Zoom.Fit -> layout.fit
        Zoom.Actual -> 1f
        Zoom.Manual -> factor.coerceIn(minOf(layout.fit, 1f), maxOf(layout.fill, layout.fit * 4, 4f))
    }
    val width = layout.frameWidth * scale
    val height = layout.frameHeight * scale
    val pannable get() = width > layout.width + 0.5f || height > layout.availableHeight + 0.5f
    val origin = Point(
        place(at.x - anchor.x * scale, layout.width - width),
        place(at.y - anchor.y * scale, layout.availableHeight - height),
    )

    private fun place(start: Float, space: Float): Float {
        val coordinate = if (space >= 0) space / 2 else start.coerceIn(space, 0f)
        return if (scale == 1f) round(coordinate) else coordinate
    }

    private fun inverse(point: Point) = Pixel((point.x - origin.x) / scale, (point.y - origin.y) / scale)
    fun pixel(point: Point) = layout.clamp(inverse(point))
    fun project(pixel: Pixel) = origin + Point(pixel.x, pixel.y) * scale

    fun contains(point: Point) = point.x >= maxOf(origin.x, 0f) && point.x < minOf(origin.x + width, layout.width.toFloat()) &&
        point.y >= maxOf(origin.y, 0f) && point.y < minOf(origin.y + height, layout.availableHeight.toFloat())

    fun resized(size: Layout): Viewport {
        val sameFrame = size.frameWidth == layout.frameWidth && size.frameHeight == layout.frameHeight
        val anchor = if (sameFrame) inverse(layout.centre) else Pixel(size.frameWidth / 2f, size.frameHeight / 2f)
        return Viewport(size, zoom, scale, anchor, size.centre)
    }

    fun withZoom(mode: Zoom) = Viewport(layout, mode, scale, inverse(layout.centre), layout.centre)
    fun pan(delta: Point) = Viewport(layout, zoom, scale, Pixel(0f, 0f), origin + delta)

    fun pinch(factor: Float, from: Point, to: Point): Viewport =
        if (factor.isFinite() && factor > 0) Viewport(layout, Zoom.Manual, scale * factor, inverse(from), to) else this

    /** Keep a moving trackpad pointer (or the insertion point above a new keyboard) on screen. */
    fun reveal(pixel: Pixel, margin: Float): Viewport {
        val p = project(pixel)
        fun offset(value: Float, size: Int): Float {
            val inset = minOf(size / 2f, margin)
            return value.coerceIn(inset, size - inset) - value
        }
        return pan(Point(offset(p.x, layout.width), offset(p.y, layout.availableHeight)))
    }
}
