// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Kotlin adaptation of Marionette's H.264 sample and timestamp handling.

package net.zzjin.luiginette.media

import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface
import java.nio.ByteBuffer

/** One H.264 picture after RTP depacketisation, with NAL units without start codes. */
data class H264AccessUnit(
    /** The unsigned 32-bit RTP timestamp, in the stream's 24,000 Hz clock. */
    val timestamp: Long,
    /** NAL units in decoding order. The caller must keep them unchanged until [submit] returns. */
    val nalUnits: List<ByteArray>,
    /** True only for a picture that contains an IDR and can start decoding. */
    val isKeyframe: Boolean,
)

/** Why a [VideoDecoder] submission did not produce a decoded picture. */
sealed class VideoDecoderError {
    data class InvalidAccessUnit(val reason: String) : VideoDecoderError()
    data object MissingParameterSets : VideoDecoderError()
    data class PictureTooLarge(val width: Int, val height: Int) : VideoDecoderError()
    data class CodecFailure(val operation: String) : VideoDecoderError()
    data object SurfaceUnavailable : VideoDecoderError()
}

/** The bounded result of offering one access unit to [VideoDecoder]. */
sealed class VideoDecoderResult {
    abstract val generation: Long

    data class Submitted(
        override val generation: Long,
        val presentationTimeUs: Long,
    ) : VideoDecoderResult()

    /** The decoder has no reference picture yet; the caller should wait for an IDR. */
    data class WaitingForKeyframe(override val generation: Long) : VideoDecoderResult()

    /** The codec had no input slot immediately available. The caller must not wait on the network thread. */
    data class InputUnavailable(override val generation: Long) : VideoDecoderResult()

    /** The input was malformed or the decoder recovered from a codec failure. */
    data class Rejected(
        override val generation: Long,
        val error: VideoDecoderError,
    ) : VideoDecoderResult()

    /** The access unit carried no slice NAL after parameter sets and delimiters were removed. */
    data class NoSample(override val generation: Long) : VideoDecoderResult()

    /** The decoder was closed and will not accept more pictures. */
    data class Closed(override val generation: Long) : VideoDecoderResult()
}

/**
 * Decodes one H.264 leg directly into an Android [Surface].
 *
 * The caller owns the serialisation: call [submit] from one decoder/transport owner at a time.
 * [submit] never waits for an input or output buffer. It uses a zero timeout for both queues, so a
 * busy codec returns [VideoDecoderResult.InputUnavailable] instead of stalling the RTP reader.
 * After [reset], a new IDR with SPS and PPS is required; predicted pictures are withheld until that
 * IDR has been accepted. A codec failure resets the decoder and advances [generation].
 *
 * This class deliberately does not own UDP, SRTP, RTP reordering or session state. A parent session
 * can pass its depacketiser's `AccessUnit` values after adapting them to [H264AccessUnit].
 */
class VideoDecoder(
    private val surface: Surface,
    onDecoded: (MediaPicture, Int, Int) -> Unit = { _, _, _ -> },
    onFailure: () -> Unit = {},
    onDelivered: () -> Unit = {},
) : AutoCloseable {
    private val output = VideoOutputDrain(this, onDecoded, ::reset, onFailure, onDelivered) {
        configuredWidth to configuredHeight
    }
    private var codec: MediaCodec? = null
    private var configuredSps: ByteArray? = null
    private var configuredPps: ByteArray? = null
    private var configuredWidth = 0
    private var configuredHeight = 0
    private var awaitingKeyframe = true
    private var closed = false
    private var generationValue = 0L
    private val timestampClock = RtpTimestampClock()

    /** Identifies the current codec lifetime. It changes on every reset or codec replacement. */
    val generation: Long
        @Synchronized get() = generationValue

    /** Offers one complete access unit to the codec without waiting for codec buffers by default. */
    fun submit(accessUnit: H264AccessUnit): VideoDecoderResult = submit(accessUnit, null, NO_WAIT_US)

    @Synchronized
    internal fun submit(
        accessUnit: H264AccessUnit,
        picture: H264Picture?,
        inputTimeoutUs: Long = NO_WAIT_US,
    ): VideoDecoderResult {
        if (closed) return VideoDecoderResult.Closed(generationValue)

        val analysis = analyse(accessUnit) ?: return VideoDecoderResult.Rejected(
            generationValue,
            VideoDecoderError.InvalidAccessUnit("H.264 access unit exceeds its bound or contains an empty NAL"),
        )
        if (!surface.isValid) return recover(VideoDecoderError.SurfaceUnavailable)

        if (!accessUnit.isKeyframe && awaitingKeyframe) {
            return VideoDecoderResult.WaitingForKeyframe(generationValue)
        }
        if (accessUnit.isKeyframe && !analysis.hasIdr) {
            return VideoDecoderResult.Rejected(
                generationValue,
                VideoDecoderError.InvalidAccessUnit("A keyframe has no IDR NAL"),
            )
        }

        if (accessUnit.isKeyframe) {
            val sps = analysis.sps
            val pps = analysis.pps
            if (codec == null) {
                if (sps == null || pps == null) {
                    return VideoDecoderResult.Rejected(
                        generationValue,
                        VideoDecoderError.MissingParameterSets,
                    )
                }
                val error = configure(sps, pps)
                if (error != null) return recover(error)
            } else if (sps != null && pps != null &&
                (!configuredSps.contentEquals(sps) || !configuredPps.contentEquals(pps))
            ) {
                val error = configure(sps, pps)
                if (error != null) return recover(error)
            }
        } else if (codec == null) {
            return VideoDecoderResult.WaitingForKeyframe(generationValue)
        }

        if (analysis.sample.none { (it[0].toInt() and H264_NAL_TYPE_MASK) in 1..5 }) {
            return VideoDecoderResult.NoSample(generationValue)
        }
        val sample = H264Bitstream.annexBSample(analysis.sample)
        val timestampUs = output.uniqueTime(timestampClock.presentationTimeUs(accessUnit.timestamp))
        val activeCodec = codec ?: return VideoDecoderResult.WaitingForKeyframe(generationValue)

        val inputIndex = try {
            activeCodec.dequeueInputBuffer(inputTimeoutUs.coerceAtLeast(0L))
        } catch (_: RuntimeException) {
            return recover(VideoDecoderError.CodecFailure("dequeueInputBuffer"))
        }
        if (inputIndex < 0) return VideoDecoderResult.InputUnavailable(generationValue)

        val input = try {
            activeCodec.getInputBuffer(inputIndex)
        } catch (_: RuntimeException) {
            return recover(VideoDecoderError.CodecFailure("getInputBuffer"))
        } ?: return recover(VideoDecoderError.CodecFailure("getInputBuffer"))
        if (sample.size > input.capacity()) {
            return recover(VideoDecoderError.CodecFailure("input buffer is smaller than the bounded sample"))
        }

        try {
            input.clear()
            input.put(sample)
            activeCodec.queueInputBuffer(inputIndex, 0, sample.size, timestampUs, 0)
            output.submitted(timestampUs, picture)
        } catch (_: RuntimeException) {
            return recover(VideoDecoderError.CodecFailure("queueInputBuffer"))
        }

        awaitingKeyframe = false
        return VideoDecoderResult.Submitted(generationValue, timestampUs)
    }

    /** Drops the codec and its timestamp history; the next accepted picture must be a keyframe. */
    @Synchronized
    fun reset() {
        if (closed) return
        releaseCodec()
        configuredSps = null
        configuredPps = null
        configuredWidth = 0
        configuredHeight = 0
        awaitingKeyframe = true
        timestampClock.reset()
        generationValue += 1
    }

    /** Releases the codec. Calling this more than once is safe. */
    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        releaseCodec()
        configuredSps = null
        configuredPps = null
        configuredWidth = 0
        configuredHeight = 0
        awaitingKeyframe = true
        timestampClock.reset()
        generationValue += 1
    }

    private fun configure(sps: ByteArray, pps: ByteArray): VideoDecoderError? {
        releaseCodec()
        configuredSps = null
        configuredPps = null
        configuredWidth = 0
        configuredHeight = 0
        awaitingKeyframe = true
        generationValue += 1

        val dimensions = H264Sps.dimensions(sps)
            ?: return VideoDecoderError.InvalidAccessUnit("Unreadable H.264 SPS")
        if (dimensions.codedWidth !in 1..MAX_DIMENSION || dimensions.codedHeight !in 1..MAX_DIMENSION) {
            return VideoDecoderError.PictureTooLarge(dimensions.width, dimensions.height)
        }
        if (dimensions.codedWidth.toLong() * dimensions.codedHeight > MAX_PIXELS) {
            return VideoDecoderError.PictureTooLarge(dimensions.width, dimensions.height)
        }

        // Configure with the coded size the SPS describes. Qualcomm's c2 AVC decoder accepts
        // input but renders no frames when a non-macroblock width (2520 for a 2528 coded
        // picture) is configured; the decoded picture is still the cropped display size.
        fun buildFormat(includeVendorHints: Boolean): MediaFormat = MediaFormat.createVideoFormat(
            MediaFormat.MIMETYPE_VIDEO_AVC, dimensions.codedWidth, dimensions.codedHeight,
        ).apply {
            setByteBuffer("csd-0", ByteBuffer.wrap(H264Bitstream.annexBParameterSet(sps)))
            setByteBuffer("csd-1", ByteBuffer.wrap(H264Bitstream.annexBParameterSet(pps)))
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, MAX_ACCESS_UNIT_BYTES)
            setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            setInteger(MediaFormat.KEY_PRIORITY, 0) // 0 = realtime priority
            if (includeVendorHints) {
                setInteger(MediaFormat.KEY_OPERATING_RATE, Short.MAX_VALUE.toInt())
                applyVendorLowLatencyHints(this)
            }
        }

        for (includeVendorHints in booleanArrayOf(true, false)) {
            var created: MediaCodec? = null
            try {
                created = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                created.configure(buildFormat(includeVendorHints), surface, null, 0)
                created.start()
                codec = created
                configuredWidth = dimensions.width
                configuredHeight = dimensions.height
                output.start(created)
                configuredSps = sps.copyOf()
                configuredPps = pps.copyOf()
                return null
            } catch (_: Exception) {
                configuredWidth = 0
                configuredHeight = 0
                created?.let(::release)
                codec = null
            }
        }
        return VideoDecoderError.CodecFailure("configure/start")
    }

    private fun recover(error: VideoDecoderError): VideoDecoderResult.Rejected {
        releaseCodec()
        configuredSps = null
        configuredPps = null
        configuredWidth = 0
        configuredHeight = 0
        awaitingKeyframe = true
        timestampClock.reset()
        generationValue += 1
        return VideoDecoderResult.Rejected(generationValue, error)
    }

    private fun releaseCodec() {
        output.stop()
        val old = codec ?: return
        codec = null
        release(old)
    }

    private fun release(codec: MediaCodec) {
        try {
            codec.stop()
        } catch (_: RuntimeException) {
            // A failed codec may already have left the Executing state.
        }
        try {
            codec.release()
        } catch (_: RuntimeException) {
            // Releasing is best effort after a codec failure or a destroyed Surface.
        }
    }

    private fun analyse(accessUnit: H264AccessUnit): H264Analysis? {
        if (accessUnit.timestamp !in 0..UINT32_MAX || accessUnit.nalUnits.size > MAX_NAL_UNITS) return null
        var total = 0L
        var sps: ByteArray? = null
        var pps: ByteArray? = null
        var hasIdr = false
        val sample = ArrayList<ByteArray>(accessUnit.nalUnits.size)
        for (unit in accessUnit.nalUnits) {
            if (unit.isEmpty()) return null
            total += unit.size.toLong() + LENGTH_PREFIX_BYTES
            if (total > MAX_ACCESS_UNIT_BYTES) return null
            val type = unit[0].toInt() and H264_NAL_TYPE_MASK
            when (type) {
                H264_SPS -> {
                    if (unit.size > MAX_PARAMETER_SET_SIZE) return null
                    if (sps == null) sps = H264Sps.withZeroReorderLatency(unit)
                }
                H264_PPS -> {
                    if (unit.size > MAX_PARAMETER_SET_SIZE) return null
                    if (pps == null) pps = unit
                }
                H264_IDR -> {
                    hasIdr = true
                    sample += unit
                }
                H264_ACCESS_UNIT_DELIMITER -> Unit
                else -> sample += unit
            }
        }
        return H264Analysis(sps, pps, hasIdr, sample)
    }

    private data class H264Analysis(
        val sps: ByteArray?,
        val pps: ByteArray?,
        val hasIdr: Boolean,
        val sample: List<ByteArray>,
    )

    companion object {
        private const val NO_WAIT_US = 0L
        private const val MAX_DIMENSION = 16_384
        private const val MAX_PIXELS = 8_912_896L
        private const val MAX_ACCESS_UNIT_BYTES = 32 shl 20
        private const val MAX_PARAMETER_SET_SIZE = 1 shl 10
        private const val MAX_NAL_UNITS = 1024
        private const val LENGTH_PREFIX_BYTES = 4
        private const val H264_NAL_TYPE_MASK = 0x1f
        private const val H264_IDR = 5
        private const val H264_SPS = 7
        private const val H264_PPS = 8
        private const val H264_ACCESS_UNIT_DELIMITER = 9
        private const val UINT32_MAX = 0xffff_ffffL
    }
}

/** Pure H.264 byte-layout helpers shared by [VideoDecoder] and JVM tests. */
internal fun applyVendorLowLatencyHints(format: MediaFormat) {
    // Best-effort SoC C2 low-latency extensions (Qualcomm, MediaTek/RTC, HiSilicon, Exynos/Amlogic).
    // Unknown keys are ignored by MediaCodec; callers still fall back cleanly if configure() objects.
    format.setInteger("vendor.qti-ext-dec-low-latency.enable", 1)
    format.setInteger("vendor.qti-ext-dec-picture-order.enable", 1)
    format.setInteger("vendor.rtc-ext-dec-low-latency.enable", 1)
    format.setInteger("vendor.hisi-ext-low-latency-video-dec.video-scene-for-low-latency-req", 1)
    format.setInteger("vendor.hisi-ext-low-latency-video-dec.video-scene-for-low-latency-rdy", -1)
    format.setInteger("vdec-lowlatency", 1)
}

internal object H264Bitstream {
    private const val START_CODE_SIZE = 4

    fun annexBParameterSet(parameterSet: ByteArray): ByteArray {
        return ByteArray(START_CODE_SIZE + parameterSet.size).also {
            it[3] = 1
            parameterSet.copyInto(it, START_CODE_SIZE)
        }
    }

    fun annexBSample(nalUnits: List<ByteArray>): ByteArray {
        val size = nalUnits.sumOf { it.size + START_CODE_SIZE }
        return ByteArray(size).also { output ->
            var offset = 0
            for (unit in nalUnits) {
                val length = unit.size
                output[offset + 3] = 1
                unit.copyInto(output, offset + START_CODE_SIZE)
                offset += START_CODE_SIZE + length
            }
        }
    }
}

/** Unwraps unsigned RTP timestamps and converts the 24,000 Hz clock to microseconds. */
internal class RtpTimestampClock {
    private var previousRaw: Long? = null
    private var previousExtended = 0L

    fun presentationTimeUs(timestamp: Long): Long {
        require(timestamp in 0..UINT32_MAX) { "RTP timestamp is outside UInt32" }
        val raw = timestamp and UINT32_MAX
        val extended = if (previousRaw == null) {
            raw
        } else {
            var delta = raw - previousRaw!!
            if (delta > HALF_RANGE) delta -= UINT32_MODULUS
            if (delta < -HALF_RANGE) delta += UINT32_MODULUS
            previousExtended + delta
        }
        previousRaw = raw
        previousExtended = extended
        val wholeSeconds = extended / RTP_CLOCK
        val remainder = extended % RTP_CLOCK
        return wholeSeconds * MICROS_PER_SECOND + remainder * MICROS_PER_SECOND / RTP_CLOCK
    }

    fun reset() {
        previousRaw = null
        previousExtended = 0L
    }

    private companion object {
        const val RTP_CLOCK = 24_000L
        const val MICROS_PER_SECOND = 1_000_000L
        const val UINT32_MAX = 0xffff_ffffL
        const val UINT32_MODULUS = 0x1_0000_0000L
        const val HALF_RANGE = 0x8000_0000L
    }
}
