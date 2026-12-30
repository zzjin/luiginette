// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.desktop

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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.core.graphics.createBitmap
import net.zzjin.luiginette.ThumbnailEncoder
import net.zzjin.luiginette.display.Bounds
import net.zzjin.luiginette.display.CursorState
import net.zzjin.luiginette.interaction.Viewport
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
            shape === previous.state.image ||
                (shape.id != 0L && shape.id == previous.state.image?.id) -> previous.bitmap
            else -> createBitmap(shape.width, shape.height).apply {
                setPixels(shape.pixels, 0, shape.width, 0, 0, shape.width, shape.height)
            }.asImageBitmap()
        }
        remoteCursor.value = CursorUpdate(state, if (moved) previous.moves + 1 else previous.moves, bitmap)
    }

    /** Copies a tightly packed frame (or only its [dirty] bounds) before returning the array to its producer. */
    @Synchronized
    fun update(width: Int, height: Int, pixels: IntArray, dirty: Bounds? = null) {
        require(width > 0 && height > 0 && width.toLong() * height == pixels.size.toLong())
        val dimensions = IntSize(width, height)
        val bitmap = frame
        if (size.value != dimensions || bitmap == null) {
            val created = createBitmap(width, height)
            created.setPixels(pixels, 0, width, 0, 0, width, height)
            frame = created
        } else if (dirty != null) {
            val left = dirty.left.coerceIn(0, width)
            val top = dirty.top.coerceIn(0, height)
            val right = dirty.right.coerceIn(left, width)
            val bottom = dirty.bottom.coerceIn(top, height)
            if (right > left && bottom > top) {
                bitmap.setPixels(pixels, top * width + left, width, left, top, right - left, bottom - top)
            }
        } else {
            bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
        }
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

    /** A copy of the latest complete frame, scaled down to fit [maximumPixelDimension]; null before one arrives. */
    @Synchronized
    fun snapshot(maximumPixelDimension: Int = ThumbnailEncoder.MAX_PIXEL_DIMENSION): Bitmap? {
        val source = frame ?: return null
        val (width, height) = ThumbnailEncoder.fit(source.width, source.height, maximumPixelDimension)
        return if (width == source.width && height == source.height) {
            source.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            Bitmap.createScaledBitmap(source, width, height, true)
        }
    }

    @Synchronized
    internal fun draw(canvas: Canvas, display: DisplayFrame?) {
        canvas.drawColor(Color.BLACK)
        val bitmap = frame ?: return
        val view = display?.viewport ?: return
        // While a new resolution's first frame is on the way, scale the previous frame into the
        // new viewport instead of leaving the display black until the replacement pixels arrive.
        val area = display.area
        val x = area.origin.x + view.origin.x
        val y = area.origin.y + view.origin.y
        canvas.save()
        canvas.clipRect(
            area.origin.x, area.origin.y,
            area.origin.x + area.layout.width, area.origin.y + area.layout.height,
        )
        val integralUpscale = view.scale >= 1f &&
            kotlin.math.abs(view.scale - kotlin.math.round(view.scale)) < 1e-4f
        paint.isFilterBitmap = !integralUpscale
        canvas.drawBitmap(bitmap, null, RectF(x, y, x + view.width, y + view.height), paint)
        canvas.restore()
    }
}

/**
 * Serialises [Surface.lockCanvas] and [Surface.unlockCanvasAndPost] against `surfaceDestroyed`.
 *
 * `SurfaceHolder.Callback.surfaceDestroyed` requires background rendering to stop touching the
 * [Surface] before the callback returns on the main thread, because `SurfaceView` immediately
 * releases the underlying native buffer queue once `surfaceDestroyed` completes.
 */
internal class SurfaceCanvas(private val surface: Surface) {
    private val lock = Any()
    private var destroyed = false

    fun destroy() {
        synchronized(lock) {
            destroyed = true
        }
    }

    fun render(image: DesktopImage, frame: DisplayFrame?) = render { canvas ->
        image.draw(canvas, frame)
    }

    internal fun render(draw: (Canvas) -> Unit) {
        synchronized(lock) {
            if (destroyed || !surface.isValid) return
            val canvas = try {
                try {
                    surface.lockHardwareCanvas()
                } catch (_: RuntimeException) {
                    surface.lockCanvas(null)
                }
            } catch (_: IllegalArgumentException) {
                return
            } catch (_: IllegalStateException) {
                return
            } catch (_: Surface.OutOfResourcesException) {
                return
            }
            try {
                draw(canvas)
            } finally {
                try {
                    surface.unlockCanvasAndPost(canvas)
                } catch (_: IllegalArgumentException) {
                    // The surface queue was abandoned while posting the frame.
                } catch (_: IllegalStateException) {
                    // The surface was released before unlockCanvasAndPost completed.
                }
            }
        }
    }
}

/** The surface owns its render job. A replacement surface also draws the last stationary frame. */
@Composable
internal fun DisplaySurface(image: DesktopImage, frames: StateFlow<DisplayFrame?>, modifier: Modifier) {
    val secure = !LocalContext.current.isDebuggableBuild()
    AndroidExternalSurface(modifier = modifier, isSecure = secure) {
        onSurface { surface, width, height ->
            val target = SurfaceCanvas(surface)
            val dimensions = MutableStateFlow(IntSize(width, height))
            surface.onChanged { w, h -> dimensions.value = IntSize(w, h) }
            surface.onDestroyed { target.destroy() }
            withContext(Dispatchers.Default) {
                combine(image.revision, frames, dimensions) { _, frame, _ -> frame }.collect { frame ->
                    target.render(image, frame)
                }
            }
        }
    }
}
