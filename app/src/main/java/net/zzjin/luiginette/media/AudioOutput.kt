// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.media

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue

/**
 * Plays one ordered High Performance sound leg. The caller owns audio focus and starts playback
 * only after obtaining it. Codec and track calls, including teardown, run on a single audio thread.
 */
class AudioOutput internal constructor(private val open: () -> AudioDevice) : AutoCloseable {
    constructor() : this(::AndroidAudioDevice)

    /** Invoked on the audio thread when a playback or route error stops audio output. */
    @Volatile var onFailure: () -> Unit = {}

    @Volatile private var mutedValue = false

    /**
     * Mute state applied without tearing down the decoder or AudioTrack so unmuting is instant.
     * The pipeline and timestamps keep running while muted.
     */
    val muted: Boolean
        get() = mutedValue

    private sealed interface Work {
        class Frame(val packet: AacEldPacket, val generation: Long) : Work
        data object Flush : Work
        data object Reset : Work
        data object Close : Work
    }

    // Twenty-four 10 ms packets absorb a 240 ms network burst independently of the device buffer.
    private val queue = ArrayBlockingQueue<Work>(QUEUE_CAPACITY)
    private var worker: Thread? = null
    private var started = false
    private var closed = false
    @Volatile private var generation = 0L
    @Volatile private var activeDevice: AudioDevice? = null

    /** Enables submissions. The first frame opens the codec and track. */
    @Synchronized
    fun start() {
        if (closed || started) return
        if (worker == null) {
            worker = Thread(::run, "Luiginette audio").apply {
                isDaemon = true
                start()
            }
        }
        started = true
    }

    /** Copies one raw access unit and its unsigned 48 kHz RTP timestamp. Never waits for playback. */
    @Synchronized
    fun submit(accessUnit: ByteArray, timestamp: Long): Boolean {
        if (!started) return false
        val packet = try {
            AacEldPacket(accessUnit, timestamp)
        } catch (_: IllegalArgumentException) {
            return false
        }
        val work = Work.Frame(packet, generation)
        if (queue.offer(work)) return true
        // Keep the freshest audio: drop the oldest queued frame when the bounded queue is full.
        val iterator = queue.iterator()
        while (iterator.hasNext()) {
            if (iterator.next() is Work.Frame) {
                iterator.remove()
                break
            }
        }
        return queue.offer(work)
    }

    /** Mutes or unmutes playback while keeping the decoder, clock and AudioTrack alive. */
    fun setMuted(muted: Boolean) {
        mutedValue = muted
        activeDevice?.let { runCatching { it.setMuted(muted) } }
    }

    /**
     * Discards queued audio, decoder state and timestamps for a renegotiated stream, reusing the
     * open AudioTrack when possible and leaving playback enabled.
     */
    @Synchronized
    fun flushForNewStream() {
        if (!started) return
        generation++
        queue.clear()
        queue.add(Work.Flush)
    }

    /** Discards queued audio and decoder history without changing whether playback is enabled. */
    @Synchronized
    fun reset() {
        if (!started) return
        generation++
        queue.clear()
        queue.add(Work.Reset)
    }

    /** Rejects further packets until [start] and releases the device on the audio thread. */
    @Synchronized
    fun stop() {
        if (!started) return
        reset()
        started = false
    }

    /** Permanently stops playback and waits for the audio owner to release its resources. */
    override fun close() {
        val owner = synchronized(this) {
            if (!closed) {
                closed = true
                started = false
                generation++
                queue.clear()
                queue.add(Work.Close)
            }
            worker
        }
        if (owner !== Thread.currentThread()) owner?.join()
    }

    private fun run() {
        var device: AudioDevice? = null
        var consecutiveFailures = 0
        fun release() {
            val old = device ?: return
            device = null
            if (activeDevice === old) activeDevice = null
            runCatching { old.close() }
        }
        try {
            while (true) {
                when (val work = queue.take()) {
                    Work.Close -> return
                    Work.Reset -> {
                        release()
                        consecutiveFailures = 0
                    }
                    Work.Flush -> {
                        try {
                            device?.flushStream()
                        } catch (_: Exception) {
                            release()
                        }
                        consecutiveFailures = 0
                    }
                    is Work.Frame -> {
                        if (work.generation != generation) continue
                        val active: AudioDevice = device ?: try {
                            open().also { opened ->
                                device = opened
                                activeDevice = opened
                                opened.setMuted(muted)
                            }
                        } catch (_: Exception) {
                            // Opening the decoder or route failed: stop immediately.
                            val failed = synchronized(this) {
                                if (work.generation == generation) {
                                    stop()
                                    true
                                } else false
                            }
                            if (failed) onFailure()
                            continue
                        }
                        try {
                            active.play(work.packet) { work.generation == generation }
                            consecutiveFailures = 0
                        } catch (_: Exception) {
                            // One corrupt packet or transient failure must not kill the whole stream,
                            // but repeated device failures still stop playback.
                            release()
                            consecutiveFailures++
                            if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                                val failed = synchronized(this) {
                                    if (work.generation == generation) {
                                        stop()
                                        true
                                    } else false
                                }
                                if (failed) {
                                    consecutiveFailures = 0
                                    onFailure()
                                }
                            }
                        }
                    }
                }
            }
        } finally {
            release()
        }
    }

    private companion object {
        const val QUEUE_CAPACITY = 24
        const val MAX_CONSECUTIVE_FAILURES = 8
    }
}

/** One lifetime of a decoder and its PCM sink, both confined to the playback owner. */
internal interface AudioDevice : AutoCloseable {
    fun play(packet: AacEldPacket, current: () -> Boolean)

    fun setMuted(muted: Boolean) {}

    /** Flushes stream state and queued PCM while keeping the output route (AudioTrack) alive. */
    fun flushStream() {}
}

/** Converts ordered RTP sample positions to microseconds relative to the first packet, across wrap. */
internal class AudioClock {
    private var previous: Long? = null
    private var samples = 0L

    /** Returns true when a jump of 1 second or more (forward or backward) warrants a decoder reset. */
    fun jumped(timestamp: Long): Boolean {
        val prev = previous ?: return false
        val expected = (prev + AacEldPacket.SAMPLES_PER_PACKET) and 0xffff_ffffL
        val raw = (timestamp - expected) and 0xffff_ffffL
        val signed = if (raw >= 0x8000_0000L) raw - 0x1_0000_0000L else raw
        return kotlin.math.abs(signed) >= AacEldPacket.SAMPLE_RATE.toLong()
    }

    fun reset() {
        previous = null
        samples = 0L
    }

    fun presentationTimeUs(timestamp: Long): Long {
        val delta = (timestamp - (previous ?: timestamp)) and 0xffff_ffffL
        samples += delta
        previous = timestamp
        return samples * 1_000_000L / AacEldPacket.SAMPLE_RATE
    }
}

/**
 * Bounded, whole-packet-aligned PCM buffer between the AAC decoder and AudioTrack.
 *
 * Buffers are multiples of one 10 ms stereo PCM packet (1920 bytes, 4-byte sample frames). A
 * first start or stream gap prepends silence lead-in and raises the adaptive cushion; underruns
 * do the same. A backlog beyond the cushion is trimmed by dropping whole oldest packets, never
 * half a stereo frame.
 */
internal class PlayoutCushion(
    private val packetBytes: Int = PCM_PACKET_BYTES,
    private val floorPackets: Int = INITIAL_TARGET_PACKETS,
    private val maxPackets: Int = MAX_TARGET_PACKETS,
    private val growthPackets: Int = GROWTH_PACKETS,
    private val excessPackets: Int = EXCESS_PACKETS,
    private val calmPackets: Int = CALM_PACKETS,
    private val shrinkPackets: Int = SHRINK_PACKETS,
) {
    init {
        require(packetBytes > 0 && packetBytes % SAMPLE_FRAME_BYTES == 0)
        require(floorPackets > 0 && maxPackets >= floorPackets)
        require(excessPackets >= 0 && calmPackets > 0 && growthPackets > 0 && shrinkPackets > 0)
    }

    // One extra packet gives prepend/append trimming headroom while keeping the queue bounded.
    private val capacityBytes = (maxPackets + excessPackets) * packetBytes + packetBytes
    private val ring = ByteArray(capacityBytes)
    private var readIndex = 0
    private var writeIndex = 0
    private var length = 0
    private var isPlaying = false
    private var hasStarted = false
    private var lastInputNanos: Long? = null
    private var stablePackets = 0

    var targetPackets: Int = floorPackets
        private set
    var underruns: Int = 0
        private set
    var droppedPackets: Int = 0
        private set

    val queuedBytes: Int get() = length
    val queuedPackets: Int get() = length / packetBytes

    /**
     * Admits one decoded packet arrival. First start or a gap longer than the current cushion
     * prepends `targetPackets` of silence and adapts the cushion upward.
     */
    fun admit(nowNanos: Long): Int {
        val previous = lastInputNanos
        val gap = previous != null && nowNanos - previous > targetPackets * PACKET_NANOS
        val first = !isPlaying
        if (!first && !gap) {
            lastInputNanos = nowNanos
            return 0
        }
        if (!first && gap) underruns++
        lastInputNanos = nowNanos
        isPlaying = true
        stablePackets = 0
        val leadIn = targetPackets
        // A first start or real gap raises the cushion; a flush restart keeps the learned size.
        if (!hasStarted || gap) {
            targetPackets = (targetPackets + growthPackets).coerceAtMost(maxPackets)
        }
        hasStarted = true
        prependSilence(leadIn)
        return leadIn
    }

    /** AudioTrack reported a new underrun: pad silence ahead and grow the cushion. */
    fun onUnderrun(): Int {
        underruns++
        isPlaying = true
        hasStarted = true
        stablePackets = 0
        lastInputNanos = null
        val leadIn = targetPackets
        targetPackets = (targetPackets + growthPackets).coerceAtMost(maxPackets)
        prependSilence(leadIn)
        return leadIn
    }

    /** Counts stable playback packets and slowly shrinks the cushion after calm windows. */
    fun noteStableFrames(count: Int = 1) {
        if (!isPlaying || count <= 0) return
        stablePackets += count
        if (stablePackets >= calmPackets) {
            stablePackets -= calmPackets
            if (targetPackets > floorPackets) {
                targetPackets = (targetPackets - shrinkPackets).coerceAtLeast(floorPackets)
            }
        }
    }

    /** Appends PCM bytes, trimming to whole 4-byte stereo frames. Returns bytes stored. */
    fun append(source: ByteArray, offset: Int = 0, size: Int = source.size - offset): Int {
        val alignedSize = size - (size % SAMPLE_FRAME_BYTES)
        if (alignedSize <= 0) return 0
        var start = offset
        var remaining = alignedSize
        if (remaining > capacityBytes) {
            val skip = ((remaining - capacityBytes + packetBytes - 1) / packetBytes) * packetBytes
            start += skip
            remaining -= skip
        }
        while (length + remaining > capacityBytes && length >= packetBytes) dropOldestPacket()
        while (length + remaining > capacityBytes && length > 0) {
            val excess = length + remaining - capacityBytes
            val drop = ((excess + SAMPLE_FRAME_BYTES - 1) / SAMPLE_FRAME_BYTES) * SAMPLE_FRAME_BYTES
            consume(drop)
        }
        if (remaining <= 0) return 0
        val first = minOf(remaining, capacityBytes - writeIndex)
        System.arraycopy(source, start, ring, writeIndex, first)
        if (remaining > first) System.arraycopy(source, start + first, ring, 0, remaining - first)
        writeIndex = (writeIndex + remaining) % capacityBytes
        length += remaining
        return remaining
    }

    /** Drops oldest whole packets when the backlog exceeds `targetPackets + excessPackets`. */
    fun enforceBacklog(): Int {
        val limit = (targetPackets + excessPackets) * packetBytes
        if (length <= limit) return 0
        val goal = targetPackets * packetBytes
        var dropped = 0
        while (length > goal && length >= packetBytes) {
            dropOldestPacket()
            dropped++
        }
        droppedPackets += dropped
        return dropped
    }

    fun copyOut(destination: ByteArray, maxBytes: Int): Int {
        val count = minOf(maxBytes, length)
        if (count <= 0) return 0
        val first = minOf(count, capacityBytes - readIndex)
        System.arraycopy(ring, readIndex, destination, 0, first)
        if (count > first) System.arraycopy(ring, 0, destination, first, count - first)
        return count
    }

    fun consume(bytes: Int) {
        val aligned = bytes - (bytes % SAMPLE_FRAME_BYTES)
        val count = aligned.coerceIn(0, length)
        if (count <= 0) return
        readIndex = (readIndex + count) % capacityBytes
        length -= count
    }

    /** Clears queued PCM for a flush/jump while keeping the learned cushion target. */
    fun restart() {
        readIndex = 0
        writeIndex = 0
        length = 0
        isPlaying = false
        lastInputNanos = null
        stablePackets = 0
    }

    private fun dropOldestPacket() {
        if (length < packetBytes) return
        readIndex = (readIndex + packetBytes) % capacityBytes
        length -= packetBytes
    }

    private fun prependSilence(packets: Int) {
        if (packets <= 0) return
        val requested = packets * packetBytes
        val bytes = minOf(requested, capacityBytes)
        while (length + bytes > capacityBytes && length >= packetBytes) dropOldestPacket()
        if (length + bytes > capacityBytes) {
            // Only a partial tail can remain; keep sample-frame alignment when trimming.
            val excess = length + bytes - capacityBytes
            val drop = ((excess + SAMPLE_FRAME_BYTES - 1) / SAMPLE_FRAME_BYTES) * SAMPLE_FRAME_BYTES
            consume(drop)
        }
        val leadIn = minOf(bytes, capacityBytes - length)
        if (leadIn <= 0) return
        readIndex = (readIndex - leadIn + capacityBytes) % capacityBytes
        val first = minOf(leadIn, capacityBytes - readIndex)
        java.util.Arrays.fill(ring, readIndex, readIndex + first, 0.toByte())
        if (leadIn > first) java.util.Arrays.fill(ring, 0, leadIn - first, 0.toByte())
        length += leadIn
    }

    companion object {
        const val SAMPLE_FRAME_BYTES = 4
        const val PCM_PACKET_BYTES =
            AacEldPacket.SAMPLES_PER_PACKET * AacEldPacket.CHANNEL_COUNT * Short.SIZE_BYTES
        const val INITIAL_TARGET_PACKETS = 6
        const val MAX_TARGET_PACKETS = 24
        const val GROWTH_PACKETS = 2
        const val EXCESS_PACKETS = 6
        const val CALM_PACKETS = 500
        const val SHRINK_PACKETS = 1
        const val PACKET_NANOS = AacEldPacket.SAMPLES_PER_PACKET * 1_000_000_000L / AacEldPacket.SAMPLE_RATE
    }
}

private class AndroidAudioDevice : AudioDevice {
    private val clock = AudioClock()
    private val info = MediaCodec.BufferInfo()
    private val cushion = PlayoutCushion()
    private val scratch = ByteArray(PCM_PACKET_BYTES * 4)
    private var codec: MediaCodec? = null
    @Volatile private var track: AudioTrack? = null
    private var lastUnderrunCount = 0
    @Volatile private var muted = false

    override fun setMuted(muted: Boolean) {
        this.muted = muted
        track?.let { sink ->
            runCatching { sink.setVolume(if (muted) 0f else 1f) }
        }
    }

    override fun play(packet: AacEldPacket, current: () -> Boolean) {
        if (clock.jumped(packet.timestamp)) resetForJump()
        val decoder = codec ?: startDecoder()
        if (!current()) return
        val sink = track
        if (sink != null) {
            val underrunCount = runCatching { sink.underrunCount }.getOrDefault(lastUnderrunCount)
            if (underrunCount > lastUnderrunCount) {
                lastUnderrunCount = underrunCount
                cushion.onUnderrun()
            }
        }
        cushion.admit(System.nanoTime())
        drain(decoder, 0L, current)
        if (!current()) return
        val index = try {
            decoder.dequeueInputBuffer(INPUT_WAIT_US)
        } catch (_: RuntimeException) {
            recoverFromBadPacket(decoder)
            drainCushion(current)
            return
        }
        if (index < 0) {
            drainCushion(current)
            return
        }
        val input = try {
            decoder.getInputBuffer(index)
        } catch (_: RuntimeException) {
            null
        }
        if (input == null) {
            recoverFromBadPacket(decoder)
            drainCushion(current)
            return
        }
        try {
            input.clear()
            input.put(packet.accessUnit)
            decoder.queueInputBuffer(
                index,
                0,
                packet.accessUnit.size,
                clock.presentationTimeUs(packet.timestamp),
                0,
            )
        } catch (_: RuntimeException) {
            recoverFromBadPacket(decoder)
            drainCushion(current)
            return
        }
        drain(decoder, PACKET_US, current)
        drainCushion(current)
        if (current()) cushion.noteStableFrames()
    }

    private inline fun ignoreError(action: () -> Unit) {
        try {
            action()
        } catch (_: RuntimeException) {
            // Codec or track already transitioned out of the active state.
        }
    }

    private fun flushTrack() {
        clock.reset()
        cushion.restart()
        track?.let { sink ->
            ignoreError { sink.pause() }
            ignoreError { sink.flush() }
            ignoreError { sink.play() }
            lastUnderrunCount = runCatching { sink.underrunCount }.getOrDefault(0)
        }
    }

    /** Flushes stream state on a timestamp jump, preferring to reuse the open AudioTrack. */
    private fun resetForJump() {
        val decoder = codec
        if (decoder != null) {
            val flushed = try {
                decoder.flush()
                true
            } catch (_: RuntimeException) {
                false
            }
            if (!flushed) {
                close()
                clock.reset()
                cushion.restart()
                return
            }
        }
        flushTrack()
    }

    override fun flushStream() {
        val decoder = codec
        if (decoder != null) {
            try {
                decoder.flush()
            } catch (_: RuntimeException) {
                codec = null
                ignoreError { decoder.stop() }
                ignoreError { decoder.release() }
            }
        }
        flushTrack()
    }

    private fun startDecoder(): MediaCodec {
        // MediaCodec registers the AAC decoder under audio/mp4a-latm; csd-0 selects ELD.
        val decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        codec = decoder
        decoder.configure(inputFormat(), null, null, 0)
        decoder.start()
        return decoder
    }

    private fun inputFormat(): MediaFormat = MediaFormat.createAudioFormat(
        MediaFormat.MIMETYPE_AUDIO_AAC, AacEldPacket.SAMPLE_RATE, AacEldPacket.CHANNEL_COUNT,
    ).apply {
        setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectELD)
        setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, AacEldPacket.MAX_PAYLOAD_BYTES)
        setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
        setByteBuffer("csd-0", ByteBuffer.wrap(AacEldPacket.audioSpecificConfig()))
    }

    private fun drain(decoder: MediaCodec, waitUs: Long, current: () -> Boolean) {
        var timeout = waitUs
        while (current()) {
            val index = try {
                decoder.dequeueOutputBuffer(info, timeout)
            } catch (_: RuntimeException) {
                recoverFromBadPacket(decoder)
                return
            }
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> checkFormat(decoder.outputFormat)
                index >= 0 -> {
                    var output: ByteBuffer? = null
                    var decodeError = false
                    try {
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            val buffer = checkNotNull(decoder.getOutputBuffer(index))
                            buffer.limit(info.offset + info.size)
                            buffer.position(info.offset)
                            output = buffer
                        }
                    } catch (_: RuntimeException) {
                        decodeError = true
                    }
                    if (decodeError) {
                        ignoreError { decoder.releaseOutputBuffer(index, false) }
                        recoverFromBadPacket(decoder)
                        return
                    }
                    try {
                        output?.let { write(it, current) }
                    } finally {
                        ignoreError { decoder.releaseOutputBuffer(index, false) }
                    }
                    timeout = 0L
                }
                else -> return
            }
        }
    }

    /** A single damaged access unit is dropped and the decoder flushed, not the whole stream. */
    private fun recoverFromBadPacket(decoder: MediaCodec) {
        try {
            decoder.flush()
        } catch (_: RuntimeException) {
            if (codec === decoder) codec = null
            ignoreError { decoder.stop() }
            ignoreError { decoder.release() }
        }
    }

    private fun checkFormat(format: MediaFormat) {
        check(format.getInteger(MediaFormat.KEY_SAMPLE_RATE) == AacEldPacket.SAMPLE_RATE)
        check(format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) == AacEldPacket.CHANNEL_COUNT)
        check(format.getInteger(MediaFormat.KEY_PCM_ENCODING, PCM) == PCM)
    }

    private fun write(pcm: ByteBuffer, current: () -> Boolean) {
        if (!current()) return
        val size = pcm.remaining() and -SAMPLE_FRAME_BYTES
        if (size > 0) {
            val bytes = ByteArray(size)
            pcm.get(bytes, 0, size)
            cushion.append(bytes)
            cushion.enforceBacklog()
        }
        drainCushion(current)
    }

    private fun drainCushion(current: () -> Boolean) {
        if (!current() || cushion.queuedBytes <= 0) return
        val sink = track ?: startTrack()
        while (current() && cushion.queuedBytes > 0) {
            val wanted = minOf(cushion.queuedBytes, scratch.size) and -SAMPLE_FRAME_BYTES
            if (wanted <= 0) break
            val copied = cushion.copyOut(scratch, wanted)
            if (copied <= 0) break
            val buffer = ByteBuffer.wrap(scratch, 0, copied)
            val written = sink.write(buffer, copied, AudioTrack.WRITE_NON_BLOCKING)
            check(written >= 0)
            if (written == 0) break
            val consumed = written and -SAMPLE_FRAME_BYTES
            if (consumed <= 0) break
            cushion.consume(consumed)
            if (written < copied) break
        }
    }

    private fun startTrack(): AudioTrack {
        val minimum = AudioTrack.getMinBufferSize(AacEldPacket.SAMPLE_RATE, STEREO, PCM)
        check(minimum > 0)
        val format = AudioFormat.Builder()
            .setEncoding(PCM)
            .setChannelMask(STEREO)
            .setSampleRate(AacEldPacket.SAMPLE_RATE)
            .build()
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
            .build()
        val sink = AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(format)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .setBufferSizeInBytes(maxOf(minimum, 3 * PCM_PACKET_BYTES))
            .build()
        if (sink.state != AudioTrack.STATE_INITIALIZED) {
            ignoreError { sink.release() }
            error("AudioTrack is not initialized")
        }
        track = sink
        lastUnderrunCount = runCatching { sink.underrunCount }.getOrDefault(0)
        ignoreError { sink.setVolume(if (muted) 0f else 1f) }
        sink.play()
        return sink
    }

    override fun close() {
        // A failed codec or track may already have left its active state.
        track?.let {
            ignoreError { it.pause() }
            ignoreError { it.flush() }
            ignoreError { it.release() }
        }
        track = null
        codec?.let {
            ignoreError { it.stop() }
            ignoreError { it.release() }
        }
        codec = null
    }

    private companion object {
        const val INPUT_WAIT_US = 2_000L
        const val PACKET_US = AacEldPacket.SAMPLES_PER_PACKET * 1_000_000L / AacEldPacket.SAMPLE_RATE
        const val PCM_PACKET_BYTES = PlayoutCushion.PCM_PACKET_BYTES
        const val SAMPLE_FRAME_BYTES = PlayoutCushion.SAMPLE_FRAME_BYTES
        const val PCM = AudioFormat.ENCODING_PCM_16BIT
        const val STEREO = AudioFormat.CHANNEL_OUT_STEREO
    }
}
