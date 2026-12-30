// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's ARDProtocol DisplayLayout and ARDEngine.

package net.zzjin.luiginette.display

import java.io.DataInputStream
import kotlin.math.roundToInt

/** Bounds in Mac points or framebuffer pixels, with exclusive right and bottom edges. */
data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
    internal val empty get() = width <= 0 || height <= 0
}

/** Screen identifiers retain all 32 bits of the Mac's display id. */
data class DesktopScreen(
    val id: Int,
    val points: Bounds,
    val pixels: Bounds,
    val density: Double,
    val serverScale: Double,
    val flags: Int,
    val wirePixels: Bounds = pixels,
) {
    val main get() = flags and 1 != 0
}

/** The screens actually sent, main first. A null selection means the combined desktop. */
data class DesktopLayout(
    val width: Int,
    val height: Int,
    val screens: List<DesktopScreen>,
    val selection: Int?,
    val flags: Int,
) {
    companion object {
        internal fun single(width: Int, height: Int): DesktopLayout {
            val bounds = Bounds(0, 0, width, height)
            val screen = DesktopScreen(0, bounds, bounds, 1.0, 1.0, 1)
            return DesktopLayout(width, height, listOf(screen), null, 0)
        }

        /** A login can briefly leave no usable screens. The next layout replaces this one. */
        internal fun parse(payload: ByteArray): DesktopLayout? {
            if (payload.size < 20) return null
            val input = DataInputStream(payload.inputStream())
            input.skipBytes(6) // Version and desktop dimensions in points.
            val width = input.readUnsignedShort()
            val height = input.readUnsignedShort()
            val selection = input.readInt().takeUnless { it == -1 }
            val rawFlags = input.readInt()
            // Some releases write this word alone in host order. Defined bits fit in a byte.
            val flags = if (rawFlags and 0x00ffffff == 0) rawFlags ushr 24 else rawFlags
            val count = input.readUnsignedShort()
            if (width <= 0 || height <= 0 || width.toLong() * height.toLong() > MAX_FRAMEBUFFER_PIXELS) return null
            if (count !in 1..25 || input.available() < count * 56) return null

            val screens = mutableListOf<DesktopScreen>()
            val mirrors = mutableSetOf<Pair<Int, Int>>()
            repeat(count) {
                val stated = input.readDouble()
                val scale = input.readDouble().takeIf { it > 0 && it <= 1 } ?: 1.0
                val id = input.readInt()
                val points = input.bounds()
                val pixels = input.bounds()
                val screenFlags = input.readInt()
                input.skipBytes(16)
                if (points.empty || pixels.empty) return@repeat
                val density = if (stated in 1.0..4.0) stated else {
                    // The density is zero when the Mac cannot look the mode up.
                    (pixels.width.toDouble() / points.width / scale).roundToInt().toDouble()
                }
                if (density !in 1.0..4.0) return@repeat
                if (screenFlags and 2 != 0 && !mirrors.add(points.left to points.top)) return@repeat
                val frame = if (selection != null) Bounds(0, 0, width, height) else Bounds(
                    maxOf(0, pixels.left), maxOf(0, pixels.top), minOf(width, pixels.right), minOf(height, pixels.bottom),
                )
                if (!frame.empty) screens += DesktopScreen(id, points, frame, density, scale, screenFlags, wirePixels = pixels)
            }
            if (screens.isEmpty()) return null
            // High Performance virtual displays carry the Mac's leg order; re-sorting by `main`
            // would swap legs. Only Standard physical displays put the main screen first.
            val virtual = (flags and 1) != 0 || screens.any { (it.flags and 0x200) != 0 }
            val shown = if (selection == null) {
                if (virtual) screens else screens.sortedByDescending { it.main }
            } else {
                listOf(screens.firstOrNull { it.id == selection } ?: screens.first())
            }
            return DesktopLayout(width, height, shown, selection, flags)
        }

        private const val MAX_FRAMEBUFFER_PIXELS = 1L shl 26

        private fun DataInputStream.bounds(): Bounds {
            // Edges are signed; a screen may be above or to the left of the main display.
            val top = readShort().toInt()
            val left = readShort().toInt()
            val bottom = readShort().toInt()
            return Bounds(left, top, readShort().toInt(), bottom)
        }
    }
}
