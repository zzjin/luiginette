// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.media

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
    private val pendingLock = Any()
    @Volatile private var worker: Thread? = null
    private val pending = LinkedHashMap<Long, MediaPicture>()

    fun start(codec: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        val runner = thread(start = false, name = "Video output", isDaemon = true) {
            while (worker === Thread.currentThread()) {
                var failed = false
                var sawOutput = false
                var picture: MediaPicture? = null
                var outputWidth = 0
                var outputHeight = 0
                try {
                    // Wait directly in MediaCodec without holding [owner] so submit() is never
                    // blocked and decoded frames wake this thread immediately with zero polling lag.
                    val index = codec.dequeueOutputBuffer(info, OUTPUT_WAIT_US)
                    if (worker !== Thread.currentThread()) return@thread
                    when {
                        index == MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                        // INFO_OUTPUT_FORMAT_CHANGED / INFO_OUTPUT_BUFFERS_CHANGED are not frames:
                        // counting them would reset the stall watchdog while no picture ever arrives.
                        index < 0 -> Unit
                        else -> {
                            val render = isFrame(info.size, info.flags)
                            codec.releaseOutputBuffer(index, render)
                            if (render) {
                                sawOutput = true
                                picture = synchronized(pendingLock) { pending.remove(info.presentationTimeUs) }
                                if (picture != null) {
                                    val size = synchronized(owner) { dimensions() }
                                    outputWidth = size.first
                                    outputHeight = size.second
                                }
                            }
                        }
                    }
                } catch (_: RuntimeException) {
                    if (worker !== Thread.currentThread()) return@thread
                    synchronized(owner) {
                        if (worker === Thread.currentThread()) {
                            worker = null
                            synchronized(pendingLock) { pending.clear() }
                            recover()
                            failed = true
                        }
                    }
                }
                if (failed) {
                    onFailure()
                    return@thread
                }
                if (sawOutput) onDelivered()
                if (picture != null) onDecoded(picture, outputWidth, outputHeight)
            }
        }
        worker = runner
        runner.start()
    }

    /** Null means no buffer ready; an output without a timestamp is not a picture. */
    internal data class Output(val timestampUs: Long?)

    fun start(poll: () -> Output?) {
        val runner = thread(start = false, name = "Video output", isDaemon = true) {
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
                        // Only an output with a timestamp is a decoded frame; metadata slots are not.
                        sawOutput = output?.timestampUs != null
                        val hasPending = synchronized(pendingLock) { pending.isNotEmpty() }
                        if (output == null) delay = if (!hasPending) 50_000_000L else 2_000_000L
                        output?.timestampUs?.let { ts ->
                            synchronized(pendingLock) { pending.remove(ts) }
                        }?.also {
                            val size = dimensions()
                            outputWidth = size.first
                            outputHeight = size.second
                        }
                    } catch (_: RuntimeException) {
                        worker = null
                        synchronized(pendingLock) { pending.clear() }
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
        worker = runner
        runner.start()
    }

    /** MediaCodec needs distinct timestamps even if the sender repeats an RTP timestamp. */
    fun uniqueTime(timeUs: Long): Long = synchronized(pendingLock) {
        var value = timeUs
        while (value in pending) value++
        value
    }

    fun submitted(timeUs: Long, picture: MediaPicture?) {
        if (picture != null) {
            synchronized(pendingLock) {
                // A decoder can silently drop pictures. Never retain a whole stream of access units.
                if (pending.size >= 32) pending.remove(pending.keys.first())
                pending[timeUs] = picture
            }
        }
        LockSupport.unpark(worker)
    }

    fun stop() {
        val old = worker
        worker = null
        synchronized(pendingLock) { pending.clear() }
        LockSupport.unpark(old)
        if (old != null && old !== Thread.currentThread()) {
            try {
                old.join(50)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    companion object {
        private const val OUTPUT_WAIT_US = 10_000L

        fun isFrame(size: Int, flags: Int): Boolean = size > 0 &&
            flags and (MediaCodec.BUFFER_FLAG_CODEC_CONFIG or MediaCodec.BUFFER_FLAG_DECODE_ONLY) == 0
    }
}
