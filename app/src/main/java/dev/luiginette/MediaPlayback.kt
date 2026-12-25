// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.Surface
import dev.luiginette.media.DecodeStallDetector
import dev.luiginette.media.MediaPicture
import dev.luiginette.media.VideoDecoderResult
import dev.luiginette.media.VideoMediaDecoder
import dev.luiginette.session.StandardSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/** One bounded decoder queue per display. Surface and offer changes invalidate prior callbacks. */
internal class MediaPlayback(
    private val scope: CoroutineScope,
    private val session: StandardSession,
    private val leg: Int,
    private val failed: (hdrFailure: Boolean) -> Unit,
) {
    private var surface: Surface? = null
    private var worker: Job? = null
    private var enabled = false
    private var hdr = false
    @Volatile private var queue: Channel<MediaPicture>? = null

    fun begin(wantsHdr: Boolean) {
        stop()
        hdr = wantsHdr
        enabled = true
        start()
    }

    /**
     * Copies the last presented frame of this display for a library thumbnail, scaled so neither
     * side exceeds [maximumPixelDimension]. Calls [onResult] with null when no frame is available.
     */
    fun snapshot(
        width: Int,
        height: Int,
        maximumPixelDimension: Int = ThumbnailEncoder.MAX_PIXEL_DIMENSION,
        onResult: (Bitmap?) -> Unit,
    ) {
        val output = surface?.takeIf { it.isValid }
        if (output == null || width <= 0 || height <= 0) {
            onResult(null)
            return
        }
        val bitmap = try {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        } catch (_: Exception) {
            onResult(null)
            return
        }
        try {
            PixelCopy.request(output, bitmap, { status ->
                if (status != PixelCopy.SUCCESS) {
                    bitmap.recycle()
                    onResult(null)
                    return@request
                }
                val (scaledWidth, scaledHeight) = ThumbnailEncoder.fit(width, height, maximumPixelDimension)
                val scaled = try {
                    if (scaledWidth == width && scaledHeight == height) {
                        bitmap
                    } else {
                        Bitmap.createScaledBitmap(bitmap, scaledWidth, scaledHeight, true).also {
                            bitmap.recycle()
                        }
                    }
                } catch (_: Exception) {
                    bitmap.recycle()
                    onResult(null)
                    return@request
                }
                onResult(scaled)
            }, Handler(Looper.getMainLooper()))
        } catch (_: RuntimeException) {
            bitmap.recycle()
            onResult(null)
        }
    }

    fun attach(output: Surface) {
        if (surface === output) return
        reset()
        surface = output
        if (enabled) {
            start()
            session.decoderLost(leg)
        }
    }

    fun detach(output: Surface) {
        if (surface !== output) return
        surface = null
        reset()
    }

    fun stop() {
        enabled = false
        reset()
    }

    private fun reset() {
        val old = queue
        queue = null
        old?.cancel()
        worker?.cancel()
        worker = null
    }

    fun submit(picture: MediaPicture) {
        val current = queue
        if (current == null || current.trySend(picture).isFailure) session.decoderLost(leg)
    }

    private fun start() {
        val output = surface ?: return
        val channel = Channel<MediaPicture>(16)
        queue = channel
        val decodedAny = java.util.concurrent.atomic.AtomicBoolean(false)
        val stall = DecodeStallDetector()
        val legHdr = hdr
        fun failure() {
            val isHdrFailure = legHdr && session.offersHdr(leg) && !decodedAny.get()
            scope.launch(Dispatchers.Main) { if (queue === channel) failed(isHdrFailure) }
        }
        worker = scope.launch(Dispatchers.Default) {
            var decoder: VideoMediaDecoder? = null
            try {
                for (picture in channel) {
                    if (queue !== channel) break
                    if (decoder == null) {
                        decoder = VideoMediaDecoder(
                            output, picture.codec, legHdr && session.offersHdr(leg),
                            onDecoded = { frame, width, height ->
                                decodedAny.set(true)
                                scope.launch(Dispatchers.Main) {
                                    if (queue === channel) session.decoded(leg, frame, width, height)
                                }
                            },
                            onFailure = {
                                stall.noteDelivered()
                                failure()
                            },
                            onDelivered = stall::noteDelivered,
                        )
                    }
                    when (decoder.submit(picture, INPUT_WAIT_US)) {
                        is VideoDecoderResult.Submitted -> stall.noteSubmitted()
                        is VideoDecoderResult.Rejected, is VideoDecoderResult.Closed -> {
                            failure()
                            break
                        }
                        is VideoDecoderResult.InputUnavailable, is VideoDecoderResult.WaitingForKeyframe -> session.decoderLost(leg)
                        else -> Unit
                    }
                    if (stall.isStalled(System.nanoTime())) {
                        // Rebuild this leg's decoder and ask for a keyframe, like Swift's
                        // DecodeStallDetector recovery; the rest of the stream stays up.
                        decoder.close()
                        decoder = null
                        session.decoderLost(leg)
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failure()
            } finally {
                decoder?.close()
            }
        }
    }

    private companion object {
        /** Wait briefly on the dedicated decode worker before declaring the codec overrun. */
        const val INPUT_WAIT_US = 15_000L
    }
}
