// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette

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
        val channel = Channel<MediaPicture>(6)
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
                    val state = session.state.value
                    val width = if (leg == 0) state.mediaWidth else state.secondMediaWidth
                    val height = if (leg == 0) state.mediaHeight else state.secondMediaHeight
                    if (decoder == null) {
                        decoder = VideoMediaDecoder(
                            width, height, output, picture.codec, legHdr && session.offersHdr(leg),
                            onDecoded = { frame ->
                                decodedAny.set(true)
                                scope.launch(Dispatchers.Main) {
                                    if (queue === channel) session.decoded(leg, frame)
                                }
                            },
                            onFailure = {
                                stall.noteDelivered()
                                failure()
                            },
                            onDelivered = stall::noteDelivered,
                        )
                    }
                    when (decoder.submit(picture)) {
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
}
