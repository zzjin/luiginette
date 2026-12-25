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
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.LockSupport

/**
 * Plays one ordered High Performance sound leg. The caller owns audio focus and starts playback
 * only after obtaining it. Codec and track calls, including teardown, run on a single audio thread.
 */
class AudioOutput internal constructor(private val open: () -> AudioDevice) : AutoCloseable {
    constructor() : this(::AndroidAudioDevice)

    /** Invoked on the audio thread when a playback or route error stops audio output. */
    @Volatile var onFailure: () -> Unit = {}

    private sealed interface Work {
        class Frame(val packet: AacEldPacket, val generation: Long) : Work
        data object Reset : Work
        data object Close : Work
    }

    // Six 10 ms packets bound the network backlog independently of the device buffer.
    private val queue = ArrayBlockingQueue<Work>(6)
    private var worker: Thread? = null
    private var started = false
    private var closed = false
    @Volatile private var generation = 0L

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
        return queue.offer(Work.Frame(packet, generation))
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
        if (owner != Thread.currentThread()) owner?.join()
    }

    private fun run() {
        var device: AudioDevice? = null
        try {
            while (true) {
                when (val work = queue.take()) {
                    Work.Close -> return
                    Work.Reset -> {
                        device?.close()
                        device = null
                    }
                    is Work.Frame -> {
                        if (work.generation != generation) continue
                        try {
                            val active = device ?: open().also { device = it }
                            active.play(work.packet) { work.generation == generation }
                        } catch (_: Exception) {
                            // A missing decoder or failed route must not restart the device at 100 Hz.
                            val failed = synchronized(this) {
                                if (work.generation == generation) {
                                    stop()
                                    true
                                } else false
                            }
                            if (failed) onFailure()
                        }
                    }
                }
            }
        } finally {
            device?.close()
        }
    }
}

/** One lifetime of a decoder and its PCM sink, both confined to the playback owner. */
internal interface AudioDevice : AutoCloseable {
    fun play(packet: AacEldPacket, current: () -> Boolean)
}

/** Converts ordered RTP sample positions to microseconds relative to the first packet, across wrap. */
internal class AudioClock {
    private var previous: Long? = null
    private var samples = 0L

    /** Returns true when a jump of 1 second or more (forward or backward) warrants a decoder reset. */
    fun jumped(timestamp: Long): Boolean {
        val prev = previous ?: return false
        val expected = (prev + AacEldPacket.SAMPLES_PER_PACKET) and 0xffff_ffffL
        val diff = ((timestamp - expected) and 0xffff_ffffL).toInt()
        return diff >= AacEldPacket.SAMPLE_RATE || diff <= -AacEldPacket.SAMPLE_RATE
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

private class AndroidAudioDevice : AudioDevice {
    private val clock = AudioClock()
    private val info = MediaCodec.BufferInfo()
    private var codec: MediaCodec? = null
    private var track: AudioTrack? = null

    override fun play(packet: AacEldPacket, current: () -> Boolean) {
        if (clock.jumped(packet.timestamp)) {
            close()
            clock.reset()
        }
        val decoder = codec ?: startDecoder()
        if (!current()) return
        drain(decoder, 0L, current)
        val index = decoder.dequeueInputBuffer(INPUT_WAIT_US)
        if (index < 0) return
        val input = checkNotNull(decoder.getInputBuffer(index))
        input.clear()
        input.put(packet.accessUnit)
        decoder.queueInputBuffer(index, 0, packet.accessUnit.size, clock.presentationTimeUs(packet.timestamp), 0)
        drain(decoder, PACKET_US, current)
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
            when (val index = decoder.dequeueOutputBuffer(info, timeout)) {
                MediaCodec.INFO_TRY_AGAIN_LATER -> return
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> checkFormat(decoder.outputFormat)
                else -> if (index >= 0) {
                    try {
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            val output = checkNotNull(decoder.getOutputBuffer(index))
                            output.limit(info.offset + info.size)
                            output.position(info.offset)
                            write(output, current)
                        }
                    } finally {
                        decoder.releaseOutputBuffer(index, false)
                    }
                    timeout = 0L
                }
            }
        }
    }

    private fun checkFormat(format: MediaFormat) {
        check(format.getInteger(MediaFormat.KEY_SAMPLE_RATE) == AacEldPacket.SAMPLE_RATE)
        check(format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) == AacEldPacket.CHANNEL_COUNT)
        check(format.getInteger(MediaFormat.KEY_PCM_ENCODING, PCM) == PCM)
    }

    private fun write(pcm: ByteBuffer, current: () -> Boolean) {
        if (!current()) return
        val sink = track ?: startTrack()
        val deadline = System.nanoTime() + TimeUnit.MICROSECONDS.toNanos(2 * PACKET_US)
        while (pcm.hasRemaining() && current()) {
            val written = sink.write(pcm, pcm.remaining(), AudioTrack.WRITE_NON_BLOCKING)
            check(written >= 0)
            if (written == 0) {
                if (System.nanoTime() - deadline >= 0) return
                LockSupport.parkNanos(1_000_000L)
            }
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
        track = sink
        check(sink.state == AudioTrack.STATE_INITIALIZED)
        sink.play()
        return sink
    }

    override fun close() {
        // A failed codec or track may already have left its active state.
        track?.let {
            runCatching { it.pause() }
            runCatching { it.flush() }
            runCatching { it.release() }
        }
        track = null
        codec?.let {
            runCatching { it.stop() }
            runCatching { it.release() }
        }
        codec = null
    }

    private companion object {
        const val INPUT_WAIT_US = 2_000L
        const val PACKET_US = AacEldPacket.SAMPLES_PER_PACKET * 1_000_000L / AacEldPacket.SAMPLE_RATE
        const val PCM_PACKET_BYTES = AacEldPacket.SAMPLES_PER_PACKET * AacEldPacket.CHANNEL_COUNT * Short.SIZE_BYTES
        const val PCM = AudioFormat.ENCODING_PCM_16BIT
        const val STEREO = AudioFormat.CHANNEL_OUT_STEREO
    }
}
