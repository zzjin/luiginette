// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette.desktop

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.Surface
import androidx.compose.foundation.AndroidExternalSurface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntSize
import androidx.core.graphics.createBitmap
import dev.luiginette.display.CursorState
import dev.luiginette.interaction.Viewport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext

/** A shape or visibility change repeats the Mac's last coordinates, not a new move. */
internal data class CursorUpdate(val state: CursorState = CursorState(), val moves: Long = 0, val bitmap: ImageBitmap? = null)

/** Latest complete ARGB frame. The mutable bitmap never escapes the monitor, even during a draw. */
class DesktopImage {
    private var frame: Bitmap? = null
    private val paint = Paint()
    internal val viewport = MutableStateFlow<Viewport?>(null)
    internal val size = MutableStateFlow(IntSize.Zero)
    internal val revision = MutableStateFlow(0L)
    internal val remoteCursor = MutableStateFlow(CursorUpdate())

    /** Called by the reader. Published cursor bitmaps are never mutated or recycled. */
    @Synchronized
    fun cursor(state: CursorState) {
        val previous = remoteCursor.value
        val moved = state.x != previous.state.x || state.y != previous.state.y
        val shape = state.image
        val bitmap = when {
            shape == null -> null
            shape === previous.state.image -> previous.bitmap
            else -> createBitmap(shape.width, shape.height).apply {
                setPixels(shape.pixels, 0, shape.width, 0, 0, shape.width, shape.height)
            }.asImageBitmap()
        }
        remoteCursor.value = CursorUpdate(state, if (moved) previous.moves + 1 else previous.moves, bitmap)
    }

    /** Copies a tightly packed frame before returning the array to its producer. */
    @Synchronized
    fun update(width: Int, height: Int, pixels: IntArray) {
        require(width > 0 && height > 0 && width.toLong() * height == pixels.size.toLong())
        val dimensions = IntSize(width, height)
        if (size.value != dimensions) {
            frame = createBitmap(width, height)
        }
        frame?.setPixels(pixels, 0, width, 0, 0, width, height)
        size.value = dimensions
        revision.value++
    }

    @Synchronized
    fun clear() {
        frame = null
        remoteCursor.value = CursorUpdate()
        viewport.value = null
        size.value = IntSize.Zero
        revision.value++
    }

    @Synchronized
    internal fun draw(canvas: Canvas, view: Viewport?) {
        canvas.drawColor(Color.BLACK)
        val bitmap = frame ?: return
        if (view == null || bitmap.width != view.layout.frameWidth || bitmap.height != view.layout.frameHeight) return
        val (x, y) = view.origin
        paint.isFilterBitmap = view.scale != 1f
        canvas.drawBitmap(bitmap, null, RectF(x, y, x + view.width, y + view.height), paint)
    }
}

private fun Surface.render(image: DesktopImage, view: Viewport?) {
    val canvas = try {
        lockCanvas(null)
    } catch (_: IllegalArgumentException) {
        return
    } catch (_: Surface.OutOfResourcesException) {
        return
    }
    try {
        image.draw(canvas, view)
    } finally {
        unlockCanvasAndPost(canvas)
    }
}

/** The surface owns its render job. A replacement surface also draws the last stationary frame. */
@Composable
internal fun DisplaySurface(image: DesktopImage, viewport: StateFlow<Viewport?>, modifier: Modifier) {
    AndroidExternalSurface(modifier = modifier, isSecure = true) {
        onSurface { surface, width, height ->
            val dimensions = MutableStateFlow(IntSize(width, height))
            surface.onChanged { w, h -> dimensions.value = IntSize(w, h) }
            withContext(Dispatchers.Default) {
                combine(image.revision, viewport, dimensions) { _, view, _ -> view }.collect { view ->
                    if (!surface.isValid) return@collect
                    val canvas = try {
                        surface.lockCanvas(null)
                    } catch (_: IllegalArgumentException) {
                        return@collect
                    } catch (_: Surface.OutOfResourcesException) {
                        return@collect
                    }
                    try {
                        image.draw(canvas, view)
                    } finally {
                        surface.unlockCanvasAndPost(canvas)
                    }
                }
            }
        }
    }
}
