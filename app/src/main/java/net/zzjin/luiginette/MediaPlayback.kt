// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.Surface
import net.zzjin.luiginette.media.DecodeStallDetector
import net.zzjin.luiginette.media.MediaPicture
import net.zzjin.luiginette.media.PictureBitDepth
import net.zzjin.luiginette.media.VideoDecoderResult
import net.zzjin.luiginette.media.VideoMediaDecoder
import net.zzjin.luiginette.session.StandardSession
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select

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
        val (scaledWidth, scaledHeight) = ThumbnailEncoder.fit(width, height, maximumPixelDimension)
        val bitmap = try {
            Bitmap.createBitmap(scaledWidth, scaledHeight, Bitmap.Config.ARGB_8888)
        } catch (_: Exception) {
            onResult(null)
            return
        }
        try {
            // PixelCopy scales the source Surface into the destination bitmap and reads our own last
            // queued buffer, so secure surfaces and FLAG_SECURE windows still work; only DRM-protected
            // buffers are rejected.
            PixelCopy.request(output, bitmap, { status ->
                if (status == PixelCopy.SUCCESS) {
                    onResult(bitmap)
                } else {
                    bitmap.recycle()
                    onResult(null)
                }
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
        val decodedAny = AtomicBoolean(false)
        val streamBitDepth = AtomicReference<Int?>(null)
        val decoderGeneration = AtomicInteger(0)
        val failureSignal = Channel<Unit>(Channel.CONFLATED)
        val pendingDecoderFailure = AtomicBoolean(false)
        val stall = DecodeStallDetector()
        val legHdr = hdr
        fun failure() {
            val isHdrFailure = legHdr && session.offersHdr(leg) && when (val bits = streamBitDepth.get()) {
                null -> !decodedAny.get()
                else -> bits > 8
            }
            scope.launch(Dispatchers.Main) { if (queue === channel) failed(isHdrFailure) }
        }
        worker = scope.launch(Dispatchers.Default) {
            var decoder: VideoMediaDecoder? = null
            var lastLocalRebuildNanos = 0L
            suspend fun rebuildLocallyOrFail(): Boolean {
                if (decodedAny.get()) {
                    val now = System.nanoTime()
                    if (lastLocalRebuildNanos == 0L ||
                        now - lastLocalRebuildNanos > LOCAL_REBUILD_STABLE_NANOS
                    ) {
                        // The codec profile works on this device and only hiccupped: rebuild this
                        // leg's decoder after a short cooldown instead of tearing down the session.
                        lastLocalRebuildNanos = now
                        decoderGeneration.incrementAndGet()
                        decoder?.close()
                        decoder = null
                        pendingDecoderFailure.set(false)
                        delay(LOCAL_REBUILD_COOLDOWN_MS)
                        if (queue !== channel) return false
                        session.decoderLost(leg)
                        return true
                    }
                }
                failure()
                return false
            }
            try {
                while (true) {
                    if (queue !== channel) break
                    if (pendingDecoderFailure.getAndSet(false)) {
                        if (!rebuildLocallyOrFail()) break
                        continue
                    }
                    val picture = select<MediaPicture?> {
                        channel.onReceive { it }
                        failureSignal.onReceive { null }
                    }
                    if (picture == null) {
                        if (!pendingDecoderFailure.getAndSet(false)) continue
                        if (!rebuildLocallyOrFail()) break
                        continue
                    }
                    if (queue !== channel) break
                    PictureBitDepth.of(picture)?.let { streamBitDepth.set(it) }
                    if (decoder == null) {
                        val generation = decoderGeneration.incrementAndGet()
                        decoder = VideoMediaDecoder(
                            output, picture.codec, legHdr && session.offersHdr(leg),
                            onDecoded = { frame, width, height ->
                                decodedAny.set(true)
                                if (decoderGeneration.get() == generation) {
                                    scope.launch(Dispatchers.Main) {
                                        if (queue === channel) session.decoded(leg, frame, width, height)
                                    }
                                }
                            },
                            onFailure = {
                                stall.noteDelivered()
                                if (decoderGeneration.get() == generation) {
                                    pendingDecoderFailure.set(true)
                                    failureSignal.trySend(Unit)
                                }
                            },
                            onDelivered = stall::noteDelivered,
                        )
                    }
                    val active = decoder ?: continue
                    when (active.submit(picture, INPUT_WAIT_US)) {
                        is VideoDecoderResult.Submitted -> stall.noteSubmitted()
                        is VideoDecoderResult.Rejected -> {
                            pendingDecoderFailure.set(false)
                            if (!rebuildLocallyOrFail()) break
                            continue
                        }
                        is VideoDecoderResult.Closed -> {
                            failure()
                            break
                        }
                        is VideoDecoderResult.InputUnavailable, is VideoDecoderResult.WaitingForKeyframe -> session.decoderLost(leg)
                        else -> Unit
                    }
                    if (stall.isStalled(System.nanoTime())) {
                        // Rebuild this leg's decoder and ask for a keyframe, like Swift's
                        // DecodeStallDetector recovery; the rest of the stream stays up.
                        decoderGeneration.incrementAndGet()
                        decoder?.close()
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

        /** Minimum quiet time after a local rebuild before another transient failure may rebuild. */
        const val LOCAL_REBUILD_STABLE_NANOS = 5_000_000_000L

        /** Brief cooldown between tearing down a failed decoder and asking for a keyframe. */
        const val LOCAL_REBUILD_COOLDOWN_MS = 250L
    }
}
