// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin/JVM adaptation of Marionette's VirtualDisplaySizer and DisplayConfigurationLimits.

package net.zzjin.luiginette.interaction

import net.zzjin.luiginette.media.MediaNegotiation
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Bounds within which a session can create virtual displays.
 *
 * Apple's wire protocol reports [maximumVirtualDisplays] in `ServerInit.flags >> 5`; the point
 * and pixel bounds default to the empirically verified macOS `SetDisplayConfiguration` limits
 * and can be overridden in tests.
 */
data class DisplayLimits(
    val maximumVirtualDisplays: Int = MediaNegotiation.MAX_DISPLAY_COUNT,
    val minimumPointWidth: Int = MediaNegotiation.MIN_POINT_SIDE_1X,
    val minimumPointHeight: Int = MediaNegotiation.MIN_POINT_SIDE_1X,
    val minimumHiDpiPointWidth: Int = MediaNegotiation.MIN_POINT_WIDTH_2X,
    val minimumHiDpiPointHeight: Int = MediaNegotiation.MIN_POINT_HEIGHT_2X,
    val maximumPixelWidth: Int = MediaNegotiation.MAX_PIXEL_WIDTH,
    val maximumPixelHeight: Int = MediaNegotiation.MAX_PIXEL_HEIGHT,
) {
    val hasMaximumPixelSize: Boolean get() = maximumPixelWidth > 0 && maximumPixelHeight > 0

    companion object {
        val MAC = DisplayLimits()
    }
}

/**
 * How much a display made for a pane shows on it, as in iPadOS's setting of the same name: the
 * shape stays, and everything is drawn larger or smaller.
 */
enum class DisplayZoom(val contentScale: Double) {
    LARGER_TEXT(0.75),
    STANDARD(1.0),
    MORE_SPACE(4.0 / 3.0),
}

/**
 * Decides what virtual display to ask the remote Mac for, given the pane (in dp/points) and
 * [deviceScale] (pixels per dp) it will be shown in, mirroring Marionette's `VirtualDisplaySizer`.
 */
class VirtualDisplaySizer(
    var limits: DisplayLimits = DisplayLimits.MAC,
    var prefersRetina: Boolean = true,
    val debounceIntervalSeconds: Double = 0.35,
    var zoom: DisplayZoom = DisplayZoom.STANDARD,
) {
    data class Proposal(
        val request: MediaNegotiation.DisplayRequest,
        /**
         * Pane points per remote point once the display is fitted into the pane (1.0 for a 2x
         * display on a 2x screen, 2/3 on a 3x screen, 0.5 for a doubled 1x phone display).
         */
        val residualZoom: Double,
    )

    private data class Pending(
        val paneWidth: Double,
        val paneHeight: Double,
        val deviceScale: Double,
        val timeSeconds: Double,
        val zoom: DisplayZoom,
    )

    private var pending: Pending? = null
    var lastProposal: Proposal? = null
        private set

    val nextDeadline: Double?
        get() = pending?.let { it.timeSeconds + debounceIntervalSeconds }

    /** Records the pane's current size; restarts the debounce window only when it changes. */
    fun paneChanged(
        paneWidth: Double,
        paneHeight: Double,
        deviceScale: Double,
        atSeconds: Double,
        zoom: DisplayZoom = this.zoom,
    ) {
        val current = pending
        if (current != null &&
            current.paneWidth == paneWidth &&
            current.paneHeight == paneHeight &&
            current.deviceScale == deviceScale &&
            current.zoom == zoom
        ) return
        pending = Pending(paneWidth, paneHeight, deviceScale, atSeconds, zoom)
    }

    /** Emits a proposal once the pane has stayed stable for [debounceIntervalSeconds]. */
    fun poll(atSeconds: Double): Proposal? {
        val waiting = pending ?: return null
        if (atSeconds < waiting.timeSeconds + debounceIntervalSeconds) return null
        pending = null
        val proposed = proposal(
            paneWidth = waiting.paneWidth,
            paneHeight = waiting.paneHeight,
            deviceScale = waiting.deviceScale,
            limits = limits,
            prefersRetina = prefersRetina,
            zoom = waiting.zoom,
        ) ?: return null
        if (proposed.request == lastProposal?.request) return null
        lastProposal = proposed
        return proposed
    }

    fun markApplied(proposal: Proposal?) {
        lastProposal = proposal
    }

    fun reset() {
        pending = null
        lastProposal = null
    }

    companion object {
        private const val DENSE_THRESHOLD = 1.25
        private const val DIMENSION_BOUND = 1e9
        private const val CLOSE_ENOUGH_PERCENT = 8L

        /**
         * Returns the virtual display to request for a pane of [paneWidth] × [paneHeight] points
         * on a screen with [deviceScale] pixels per point, or `null` when the pane is empty or
         * [limits] allows no virtual displays.
         */
        fun proposal(
            paneWidth: Double,
            paneHeight: Double,
            deviceScale: Double,
            limits: DisplayLimits = DisplayLimits.MAC,
            prefersRetina: Boolean = true,
            zoom: DisplayZoom = DisplayZoom.STANDARD,
        ): Proposal? {
            if (limits.maximumVirtualDisplays <= 0) return null
            if (!paneWidth.isFinite() || !paneHeight.isFinite() || paneWidth < 1.0 || paneHeight < 1.0) return null
            val density = if (deviceScale.isFinite() && deviceScale > 0.0) deviceScale else 1.0
            val isDense = density > DENSE_THRESHOLD
            if (isDense && prefersRetina) {
                val multiple = density / 2.0 * zoom.contentScale
                val retina = fitted(paneWidth, paneHeight, scale = 2, multiple = multiple, limits = limits)
                // A Retina display that the pixel cap keeps well short of the requested width gives
                // way to a scale-1 display, which has the space and is less sharp (e.g. "More Space"
                // on an iPad where the 2x request hits the 3840px cap).
                val isShort = zoom == DisplayZoom.MORE_SPACE &&
                    retina.proposal.request.width < paneWidth * multiple * 0.9
                if (!retina.isCut) {
                    return if (isShort) {
                        fitted(paneWidth, paneHeight, scale = 1, multiple = multiple, limits = limits).proposal
                    } else {
                        retina.proposal
                    }
                }
            }
            return fitted(
                paneWidth = paneWidth,
                paneHeight = paneHeight,
                scale = 1,
                multiple = (if (isDense) 2.0 else 1.0) * zoom.contentScale,
                limits = limits,
            ).proposal
        }

        /**
         * Whether [wanted] is within 8% on each axis of [currentPixelWidth] × [currentPixelHeight]
         * at the same [currentScale] and [currentHdr], mirroring Marionette's `isCloseEnough(_:)`.
         */
        fun isCloseEnough(
            wanted: MediaNegotiation.DisplayRequest,
            currentPixelWidth: Int,
            currentPixelHeight: Int,
            currentScale: Int = wanted.scale,
            currentHdr: Boolean = wanted.hdr,
        ): Boolean {
            if (wanted.scale != currentScale || wanted.hdr != currentHdr) return false
            return isPixelSizeCloseEnough(
                wantedPixelWidth = wanted.width * wanted.scale,
                wantedPixelHeight = wanted.height * wanted.scale,
                currentPixelWidth = currentPixelWidth,
                currentPixelHeight = currentPixelHeight,
            )
        }

        /**
         * Whether [wantedPixelWidth] × [wantedPixelHeight] is within 8% on each axis of
         * [currentPixelWidth] × [currentPixelHeight] when both sides are positive.
         */
        fun isPixelSizeCloseEnough(
            wantedPixelWidth: Int,
            wantedPixelHeight: Int,
            currentPixelWidth: Int,
            currentPixelHeight: Int,
        ): Boolean {
            if (wantedPixelWidth <= 0 || wantedPixelHeight <= 0 ||
                currentPixelWidth <= 0 || currentPixelHeight <= 0
            ) return false
            fun close(a: Int, b: Int): Boolean =
                abs(a - b).toLong() * 100L <= maxOf(a, b).toLong() * CLOSE_ENOUGH_PERCENT
            return close(wantedPixelWidth, currentPixelWidth) &&
                close(wantedPixelHeight, currentPixelHeight)
        }

        private data class FitOutcome(val proposal: Proposal, val isCut: Boolean)

        private fun fitted(
            paneWidth: Double,
            paneHeight: Double,
            scale: Int,
            multiple: Double,
            limits: DisplayLimits,
        ): FitOutcome {
            var pointWidth = if (multiple == 1.0) {
                even(paneWidth)
            } else {
                even(roundHalfAwayFromZero(paneWidth) * multiple)
            }
            var pointHeight = if (multiple == 1.0) {
                even(paneHeight)
            } else {
                even(roundHalfAwayFromZero(paneHeight) * multiple)
            }

            val minW = maxOf(if (scale == 2) limits.minimumHiDpiPointWidth else limits.minimumPointWidth, 2).toDouble()
            val minH = maxOf(if (scale == 2) limits.minimumHiDpiPointHeight else limits.minimumPointHeight, 2).toDouble()
            var width = pointWidth.toDouble()
            var height = pointHeight.toDouble()
            var adjusted = false
            var isCut = false

            if (width < minW || height < minH) {
                adjusted = true
                val growth = maxOf(minW / (paneWidth * multiple), minH / (paneHeight * multiple))
                width = paneWidth * multiple * growth
                height = paneHeight * multiple * growth
            }

            val hasMax = limits.hasMaximumPixelSize
            val widthLimit = limits.maximumPixelWidth.toDouble() / scale.toDouble()
            val heightLimit = limits.maximumPixelHeight.toDouble() / scale.toDouble()
            if (hasMax && (width > widthLimit || height > heightLimit)) {
                adjusted = true
                val fitting = minOf(widthLimit / width, heightLimit / height)
                val floorRatio = minOf(1.0, maxOf(minW / width, minH / height))
                isCut = floorRatio > fitting
                val shrink = maxOf(fitting, floorRatio)
                width = minOf(width * shrink, widthLimit)
                height = minOf(height * shrink, heightLimit)
            }

            if (!adjusted) {
                return FitOutcome(
                    proposal = Proposal(
                        request = MediaNegotiation.DisplayRequest(width = pointWidth, height = pointHeight, scale = scale),
                        residualZoom = 1.0 / multiple,
                    ),
                    isCut = false,
                )
            }
            pointWidth = even(width, minimum = minW, maximum = if (hasMax) widthLimit else null)
            pointHeight = even(height, minimum = minH, maximum = if (hasMax) heightLimit else null)
            return FitOutcome(
                proposal = Proposal(
                    request = MediaNegotiation.DisplayRequest(width = pointWidth, height = pointHeight, scale = scale),
                    residualZoom = minOf(paneWidth / pointWidth.toDouble(), paneHeight / pointHeight.toDouble()),
                ),
                isCut = isCut,
            )
        }

        private fun even(value: Double, minimum: Double? = null, maximum: Double? = null): Int {
            var result = roundHalfAwayFromZero(minOf(value, DIMENSION_BOUND) / 2.0).toInt() * 2
            if (maximum != null && result.toDouble() > maximum) {
                result = (minOf(maxOf(maximum, 0.0), DIMENSION_BOUND) / 2.0).toInt() * 2
            }
            if (minimum != null) {
                result = maxOf(result, ceil(minOf(minimum, DIMENSION_BOUND) / 2.0).toInt() * 2)
            }
            return maxOf(result, 2)
        }

        private fun roundHalfAwayFromZero(value: Double): Double =
            if (value >= 0.0) floor(value + 0.5) else -floor(-value + 0.5)
    }
}
