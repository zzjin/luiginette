// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette.media

import android.media.MediaCodec
import java.util.concurrent.locks.LockSupport
import kotlin.concurrent.thread

/** One worker per codec lifetime. Only the worker waits, never while holding the decoder lock. */
internal class VideoOutputDrain(
    private val owner: Any,
    private val onDecoded: (MediaPicture, Int, Int) -> Unit,
    private val recover: () -> Unit,
    private val onFailure: () -> Unit,
    private val onDelivered: () -> Unit = {},
    private val dimensions: () -> Pair<Int, Int> = { 0 to 0 },
) {
    private var worker: Thread? = null
    private val pending = LinkedHashMap<Long, MediaPicture>()

    fun start(codec: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        start {
            val index = codec.dequeueOutputBuffer(info, 0)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> null
                index < 0 -> Output(null)
                else -> {
                    val render = isFrame(info.size, info.flags)
                    codec.releaseOutputBuffer(index, render)
                    Output(if (render) info.presentationTimeUs else null)
                }
            }
        }
    }

    /** Null means no buffer ready; an output without a timestamp is not a picture. */
    internal data class Output(val timestampUs: Long?)

    fun start(poll: () -> Output?) {
        worker = thread(start = false, name = "Video output", isDaemon = true) {
            while (true) {
                var delay = 0L
                var failed = false
                var sawOutput = false
                var outputWidth = 0
                var outputHeight = 0
                val picture = synchronized(owner) {
                    if (worker !== Thread.currentThread()) return@thread
                    try {
                        val output = poll()
                        sawOutput = output != null
                        if (output == null) delay = if (pending.isEmpty()) 50_000_000L else 2_000_000L
                        output?.timestampUs?.let(pending::remove)?.also {
                            val size = dimensions()
                            outputWidth = size.first
                            outputHeight = size.second
                        }
                    } catch (_: RuntimeException) {
                        stop()
                        recover()
                        failed = true
                        null
                    }
                }
                // Session callbacks can close the decoder. Never take session locks under owner.
                if (failed) {
                    onFailure()
                    return@thread
                }
                if (sawOutput) onDelivered()
                if (picture != null) onDecoded(picture, outputWidth, outputHeight)
                if (delay != 0L) LockSupport.parkNanos(delay)
            }
        }
        worker!!.start()
    }

    /** MediaCodec needs distinct timestamps even if the sender repeats an RTP timestamp. */
    fun uniqueTime(timeUs: Long): Long {
        var value = timeUs
        while (value in pending) value++
        return value
    }

    fun submitted(timeUs: Long, picture: MediaPicture?) {
        if (picture != null) {
            // A decoder can silently drop pictures. Never retain a whole stream of access units.
            if (pending.size >= 32) pending.remove(pending.keys.first())
            pending[timeUs] = picture
        }
        LockSupport.unpark(worker)
    }

    fun stop() {
        val old = worker
        worker = null
        pending.clear()
        LockSupport.unpark(old)
    }

    companion object {
        fun isFrame(size: Int, flags: Int): Boolean = size > 0 &&
            flags and (MediaCodec.BUFFER_FLAG_CODEC_CONFIG or MediaCodec.BUFFER_FLAG_DECODE_ONLY) == 0
    }
}
