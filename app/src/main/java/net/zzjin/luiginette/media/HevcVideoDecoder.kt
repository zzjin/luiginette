// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.media

import android.annotation.SuppressLint
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.view.Surface
import java.nio.ByteBuffer

/** HEVC Range Extensions decoder. The active codec and output worker share one lifetime. */
class HevcVideoDecoder(
    private val surface: Surface,
    private val hdr: Boolean = false,
    onDecoded: (MediaPicture, Int, Int) -> Unit = { _, _, _ -> },
    onFailure: () -> Unit = {},
    onDelivered: () -> Unit = {},
) : AutoCloseable {
    private val output = VideoOutputDrain(this, onDecoded, ::reset, onFailure, onDelivered) {
        configuredWidth to configuredHeight
    }
    private var codec: MediaCodec? = null
    private var configuredCsd: ByteArray? = null
    private var configuredWidth = 0
    private var configuredHeight = 0
    private var awaitingKeyframe = true
    private var closed = false
    private var generationValue = 0L
    private val timestampClock = RtpTimestampClock()

    val generation: Long
        @Synchronized get() = generationValue

    @Synchronized
    fun submit(picture: HevcPicture, inputTimeoutUs: Long = 0L): VideoDecoderResult {
        if (closed) return VideoDecoderResult.Closed(generationValue)
        if (!surface.isValid) return recover(VideoDecoderError.SurfaceUnavailable)
        if (!picture.isKeyframe && awaitingKeyframe) return VideoDecoderResult.WaitingForKeyframe(generationValue)
        val units = picture.nalUnits
        if (picture.timestamp !in 0..0xffff_ffffL || units.size > 4096 || units.any { it.size < 2 } ||
            units.sumOf { it.size + 4L } > MAX_ACCESS_UNIT_BYTES
        ) {
            return VideoDecoderResult.Rejected(generationValue, VideoDecoderError.InvalidAccessUnit("Invalid HEVC picture"))
        }
        if (units.none { nalType(it) < 32 }) return VideoDecoderResult.NoSample(generationValue)
        if (picture.isKeyframe) {
            val parameters = units.filter { nalType(it) in 32..34 }.sortedBy(::nalType)
            if ((32..34).any { type -> parameters.none { nalType(it) == type } }) {
                return VideoDecoderResult.Rejected(generationValue, VideoDecoderError.MissingParameterSets)
            }
            val csd = H264Bitstream.annexBSample(parameters)
            if (!configuredCsd.contentEquals(csd)) {
                val sps = parameters.first { nalType(it) == 33 }
                val dimensions = HevcSps.dimensions(sps)
                    ?: return if (codec != null) {
                        recover(VideoDecoderError.InvalidAccessUnit("Unreadable HEVC SPS"))
                    } else {
                        VideoDecoderResult.Rejected(
                            generationValue,
                            VideoDecoderError.InvalidAccessUnit("Unreadable HEVC SPS"),
                        )
                    }
                if (dimensions.codedWidth !in 1..MAX_DIMENSION || dimensions.codedHeight !in 1..MAX_DIMENSION ||
                    dimensions.codedWidth.toLong() * dimensions.codedHeight > MAX_PIXELS
                ) {
                    val error = VideoDecoderError.PictureTooLarge(dimensions.width, dimensions.height)
                    return if (codec != null) {
                        recover(error)
                    } else {
                        VideoDecoderResult.Rejected(generationValue, error)
                    }
                }
                if (!configure(csd, dimensions)) {
                    return recover(VideoDecoderError.CodecFailure("configure/start"))
                }
            }
        }
        val active = codec ?: return VideoDecoderResult.WaitingForKeyframe(generationValue)
        val sample = H264Bitstream.annexBSample(units)
        val timestampUs = output.uniqueTime(timestampClock.presentationTimeUs(picture.timestamp))
        try {
            val index = active.dequeueInputBuffer(inputTimeoutUs.coerceAtLeast(0L))
            if (index < 0) return VideoDecoderResult.InputUnavailable(generationValue)
            val input = active.getInputBuffer(index) ?: return recover(VideoDecoderError.CodecFailure("getInputBuffer"))
            if (sample.size > input.capacity()) {
                return recover(VideoDecoderError.CodecFailure("input buffer is smaller than the bounded sample"))
            }
            input.clear()
            input.put(sample)
            active.queueInputBuffer(index, 0, sample.size, timestampUs, 0)
            output.submitted(timestampUs, picture)
        } catch (_: RuntimeException) {
            return recover(VideoDecoderError.CodecFailure("queueInputBuffer"))
        }
        awaitingKeyframe = false
        return VideoDecoderResult.Submitted(generationValue, timestampUs)
    }

    @Synchronized
    fun reset() {
        if (closed) return
        releaseCodec()
        timestampClock.reset()
        generationValue += 1
    }

    @Synchronized
    override fun close() {
        reset()
        closed = true
    }

    @SuppressLint("InlinedApi")
    private fun configure(csd: ByteArray, dimensions: PictureDimensions): Boolean {
        releaseCodec()
        generationValue += 1
        for (name in HevcCapability.names(hdr)) {
            for (includeVendorHints in booleanArrayOf(true, false)) {
                var created: MediaCodec? = null
                try {
                    // Configure the cropped display size Android codecs expect; the SPS conformance
                    // window may describe a padded coded size larger than the picture shown.
                    val format = MediaFormat.createVideoFormat(
                        MediaFormat.MIMETYPE_VIDEO_HEVC, dimensions.width, dimensions.height,
                    )
                    format.setByteBuffer("csd-0", ByteBuffer.wrap(csd))
                    format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, MAX_ACCESS_UNIT_BYTES)
                    format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                    format.setInteger(MediaFormat.KEY_PRIORITY, 0)
                    if (includeVendorHints) {
                        format.setInteger(MediaFormat.KEY_OPERATING_RATE, Short.MAX_VALUE.toInt())
                        applyVendorLowLatencyHints(format)
                    }
                    if (hdr) {
                        // Main10HDR10 describes 4:2:0. Let the SPS select Main 4:4:4 10, not SDR.
                        format.setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT2020)
                        format.setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_ST2084)
                        format.setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_FULL)
                    } else {
                        format.setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.HEVCProfileMain444)
                    }
                    created = MediaCodec.createByCodecName(name)
                    created.configure(format, surface, null, 0)
                    created.start()
                    output.start(created)
                    codec = created
                    configuredWidth = dimensions.width
                    configuredHeight = dimensions.height
                    configuredCsd = csd
                    return true
                } catch (_: Exception) {
                    output.stop()
                    created?.let(::releaseQuietly)
                }
            }
        }
        configuredWidth = 0
        configuredHeight = 0
        return false
    }

    private fun recover(error: VideoDecoderError): VideoDecoderResult.Rejected {
        reset()
        return VideoDecoderResult.Rejected(generationValue, error)
    }

    private fun releaseCodec() {
        output.stop()
        codec?.let(::releaseQuietly)
        codec = null
        configuredCsd = null
        configuredWidth = 0
        configuredHeight = 0
        awaitingKeyframe = true
    }

    private fun releaseQuietly(it: MediaCodec) {
        try { it.stop() } catch (_: Exception) { /* best effort */ }
        try { it.release() } catch (_: Exception) { /* best effort */ }
    }

    private fun nalType(unit: ByteArray): Int = (unit[0].toInt() shr 1) and 0x3f

    private companion object {
        const val MAX_ACCESS_UNIT_BYTES = 8 shl 20
        const val MAX_DIMENSION = 8192
        const val MAX_PIXELS = 64_000_000L
    }
}
