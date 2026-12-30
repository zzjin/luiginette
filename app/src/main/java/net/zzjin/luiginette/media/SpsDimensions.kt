// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.media

/**
 * Picture size: [width] × [height] after cropping, and the coded (macroblock/CTU) size the
 * decoder is configured with. The reference decoder derives both from the parameter sets.
 */
internal data class PictureDimensions(
    val width: Int,
    val height: Int,
    val codedWidth: Int = width,
    val codedHeight: Int = height,
    val bitDepthLuma: Int = 8,
    val bitDepthChroma: Int = 8,
) {
    val bitsPerComponent: Int get() = maxOf(bitDepthLuma, bitDepthChroma)
}

/**
 * H.264 SPS display dimensions, cropped as a VideoToolbox/MediaCodec picture would be.
 * Mirrors the reference decoder: the stream parameter sets, never the session's offered size,
 * decide how large a picture is.
 */
internal object H264Sps {
    private val HIGH_PROFILES = setOf(100, 110, 122, 244, 44, 83, 86, 118, 128, 138, 139, 134, 135)

    fun dimensions(nal: ByteArray): PictureDimensions? {
        if (nal.isEmpty() || (nal[0].toInt() and 0x1f) != 7) return null
        val rbsp = RbspReader.create(nal, startByte = 1) ?: return null
        val profileIdc = rbsp.u(8) ?: return null
        rbsp.u(8) ?: return null // constraint flags + reserved
        rbsp.u(8) ?: return null // level_idc
        rbsp.ue() ?: return null // seq_parameter_set_id

        var chromaFormatIdc = 1
        var bitDepthLuma = 8
        var bitDepthChroma = 8
        if (profileIdc in HIGH_PROFILES) {
            chromaFormatIdc = rbsp.ue() ?: return null
            if (chromaFormatIdc !in 0..3) return null
            if (chromaFormatIdc == 3) rbsp.u(1) ?: return null // separate_colour_plane_flag
            val bitDepthLumaMinus8 = rbsp.ue() ?: return null // bit_depth_luma_minus8
            val bitDepthChromaMinus8 = rbsp.ue() ?: return null // bit_depth_chroma_minus8
            if (bitDepthLumaMinus8 !in 0..8 || bitDepthChromaMinus8 !in 0..8) return null
            bitDepthLuma = 8 + bitDepthLumaMinus8
            bitDepthChroma = 8 + bitDepthChromaMinus8
            rbsp.u(1) ?: return null // qpprime_y_zero_transform_bypass_flag
            val scalingMatrixPresent = rbsp.u(1) ?: return null
            if (scalingMatrixPresent == 1) {
                val lists = if (chromaFormatIdc != 3) 8 else 12
                for (i in 0 until lists) {
                    val present = rbsp.u(1) ?: return null
                    if (present == 1 && !skipScalingList(rbsp, if (i < 6) 16 else 64)) return null
                }
            }
        }

        rbsp.ue() ?: return null // log2_max_frame_num_minus4
        when (rbsp.ue() ?: return null) { // pic_order_cnt_type
            0 -> rbsp.ue() ?: return null
            1 -> {
                rbsp.u(1) ?: return null // delta_pic_order_always_zero_flag
                rbsp.se() ?: return null // offset_for_non_ref_pic
                rbsp.se() ?: return null // offset_for_top_to_bottom_field
                val cycle = rbsp.ue() ?: return null
                if (cycle > 255) return null
                repeat(cycle) { rbsp.se() ?: return null }
            }
        }
        rbsp.ue() ?: return null // max_num_ref_frames
        rbsp.u(1) ?: return null // gaps_in_frame_num_value_allowed_flag
        val widthInMbs = (rbsp.ue() ?: return null) + 1
        val heightInMapUnits = (rbsp.ue() ?: return null) + 1
        val frameMbsOnly = rbsp.u(1) ?: return null
        if (frameMbsOnly == 0) rbsp.u(1) ?: return null // mb_adaptive_frame_field_flag
        rbsp.u(1) ?: return null // direct_8x8_inference_flag
        val cropping = rbsp.u(1) ?: return null
        var cropLeft = 0
        var cropRight = 0
        var cropTop = 0
        var cropBottom = 0
        if (cropping == 1) {
            cropLeft = rbsp.ue() ?: return null
            cropRight = rbsp.ue() ?: return null
            cropTop = rbsp.ue() ?: return null
            cropBottom = rbsp.ue() ?: return null
        }
        val subWidthC = if (chromaFormatIdc == 1 || chromaFormatIdc == 2) 2 else 1
        val subHeightC = if (chromaFormatIdc == 1) 2 else 1
        val cropUnitX = subWidthC
        val cropUnitY = subHeightC * (2 - frameMbsOnly)
        val codedWidth = widthInMbs * 16
        val codedHeight = (2 - frameMbsOnly) * heightInMapUnits * 16
        val width = codedWidth - (cropLeft + cropRight) * cropUnitX
        val height = codedHeight - (cropTop + cropBottom) * cropUnitY
        if (width <= 0 || height <= 0) return null
        return PictureDimensions(width, height, codedWidth, codedHeight, bitDepthLuma, bitDepthChroma)
    }

    /**
     * Rewrites an H.264 SPS NAL unit so its VUI declares `bitstream_restriction_flag = 1` and
     * `max_num_reorder_frames = 0`.
     *
     * Apple's High Performance H.264 encoder emits High Profile without B-frames, but leaves VUI
     * `bitstream_restriction` unset. Several Android C2 hardware decoders allocate a multi-frame
     * DPB reorder queue unless `max_num_reorder_frames = 0` is explicit in the SPS, which traps
     * single-frame desktop updates (such as typing on a static screen) inside the decoder for
     * 0.5–1.0 s until later frames push them out. Returns [nal] unchanged if the SPS is truncated
     * or uses syntax outside the standard H.264 VUI layout.
     */
    fun withZeroReorderLatency(nal: ByteArray): ByteArray {
        if (nal.isEmpty() || (nal[0].toInt() and 0x1f) != 7) return nal
        val rbsp = RbspReader.createPayload(nal, startByte = 1) ?: return nal
        val profileIdc = rbsp.u(8) ?: return nal
        rbsp.u(8) ?: return nal // constraint flags + reserved
        rbsp.u(8) ?: return nal // level_idc
        rbsp.ue() ?: return nal // seq_parameter_set_id

        if (profileIdc in HIGH_PROFILES) {
            val chromaFormatIdc = rbsp.ue() ?: return nal
            if (chromaFormatIdc !in 0..3) return nal
            if (chromaFormatIdc == 3) rbsp.u(1) ?: return nal
            rbsp.ue() ?: return nal
            rbsp.ue() ?: return nal
            rbsp.u(1) ?: return nal
            val scalingMatrixPresent = rbsp.u(1) ?: return nal
            if (scalingMatrixPresent == 1) {
                val lists = if (chromaFormatIdc != 3) 8 else 12
                for (i in 0 until lists) {
                    val present = rbsp.u(1) ?: return nal
                    if (present == 1 && !skipScalingList(rbsp, if (i < 6) 16 else 64)) return nal
                }
            }
        }

        rbsp.ue() ?: return nal // log2_max_frame_num_minus4
        when (rbsp.ue() ?: return nal) { // pic_order_cnt_type
            0 -> rbsp.ue() ?: return nal
            1 -> {
                rbsp.u(1) ?: return nal
                rbsp.se() ?: return nal
                rbsp.se() ?: return nal
                val cycle = rbsp.ue() ?: return nal
                if (cycle > 255) return nal
                repeat(cycle) { rbsp.se() ?: return nal }
            }
            2 -> Unit
            else -> return nal
        }
        val maxNumRefFrames = rbsp.ue() ?: return nal
        rbsp.u(1) ?: return nal // gaps_in_frame_num_value_allowed_flag
        rbsp.ue() ?: return nal // pic_width_in_mbs_minus1
        rbsp.ue() ?: return nal // pic_height_in_map_units_minus1
        val frameMbsOnly = rbsp.u(1) ?: return nal
        if (frameMbsOnly == 0) rbsp.u(1) ?: return nal
        rbsp.u(1) ?: return nal // direct_8x8_inference_flag
        val cropping = rbsp.u(1) ?: return nal
        if (cropping == 1) {
            repeat(4) { rbsp.ue() ?: return nal }
        }

        val beforeVuiBit = rbsp.bitPosition
        val vuiPresent = rbsp.u(1) ?: return nal
        val minDecBuffering = maxOf(1, maxNumRefFrames)
        val out = RbspWriter()

        if (vuiPresent == 0) {
            out.copyFrom(rbsp, 0, beforeVuiBit)
            out.u(1, 1) // vui_parameters_present_flag = 1
            out.u(0, 8) // aspect_ratio, overscan, video_signal, chroma_loc, timing, nal_hrd, vcl_hrd, pic_struct = 0
            out.u(1, 1) // bitstream_restriction_flag = 1
            out.writeBitstreamRestriction(
                motionVectorsOverPicBoundaries = 1,
                maxBytesPerPicDenom = 0,
                maxBitsPerMbDenom = 0,
                log2MaxMvLengthHorizontal = 16,
                log2MaxMvLengthVertical = 16,
                maxNumReorderFrames = 0,
                maxDecFrameBuffering = minDecBuffering,
            )
            return out.toNal(nal[0])
        }

        // Preserve existing VUI fields (aspect ratio, colour/range, timing, HRD, pic_struct).
        val aspectRatioPresent = rbsp.u(1) ?: return nal
        if (aspectRatioPresent == 1) {
            val aspectRatioIdc = rbsp.u(8) ?: return nal
            if (aspectRatioIdc == 255) {
                rbsp.u(16) ?: return nal
                rbsp.u(16) ?: return nal
            }
        }
        val overscanPresent = rbsp.u(1) ?: return nal
        if (overscanPresent == 1) rbsp.u(1) ?: return nal
        val videoSignalPresent = rbsp.u(1) ?: return nal
        if (videoSignalPresent == 1) {
            rbsp.u(3) ?: return nal // video_format
            rbsp.u(1) ?: return nal // video_full_range_flag
            val colourPresent = rbsp.u(1) ?: return nal
            if (colourPresent == 1) {
                rbsp.u(8) ?: return nal
                rbsp.u(8) ?: return nal
                rbsp.u(8) ?: return nal
            }
        }
        val chromaLocPresent = rbsp.u(1) ?: return nal
        if (chromaLocPresent == 1) {
            rbsp.ue() ?: return nal
            rbsp.ue() ?: return nal
        }
        val timingPresent = rbsp.u(1) ?: return nal
        if (timingPresent == 1) {
            rbsp.skipBits(65) || return nal // num_units_in_tick (32) + time_scale (32) + fixed_frame_rate (1)
        }
        val nalHrdPresent = rbsp.u(1) ?: return nal
        if (nalHrdPresent == 1 && !skipHrdParameters(rbsp)) return nal
        val vclHrdPresent = rbsp.u(1) ?: return nal
        if (vclHrdPresent == 1 && !skipHrdParameters(rbsp)) return nal
        if (nalHrdPresent == 1 || vclHrdPresent == 1) rbsp.u(1) ?: return nal // low_delay_hrd_flag
        rbsp.u(1) ?: return nal // pic_struct_present_flag

        val beforeRestrictionBit = rbsp.bitPosition
        val restrictionPresent = rbsp.u(1) ?: return nal
        out.copyFrom(rbsp, 0, beforeRestrictionBit)
        out.u(1, 1) // bitstream_restriction_flag = 1
        if (restrictionPresent == 0) {
            out.writeBitstreamRestriction(
                motionVectorsOverPicBoundaries = 1,
                maxBytesPerPicDenom = 0,
                maxBitsPerMbDenom = 0,
                log2MaxMvLengthHorizontal = 16,
                log2MaxMvLengthVertical = 16,
                maxNumReorderFrames = 0,
                maxDecFrameBuffering = minDecBuffering,
            )
        } else {
            val mvOverPic = rbsp.u(1) ?: return nal
            val maxBytesDenom = rbsp.ue() ?: return nal
            val maxBitsDenom = rbsp.ue() ?: return nal
            val log2MvH = rbsp.ue() ?: return nal
            val log2MvV = rbsp.ue() ?: return nal
            val existingReorder = rbsp.ue() ?: return nal
            val existingBuffering = rbsp.ue() ?: return nal
            if (existingReorder == 0 && existingBuffering >= minDecBuffering) return nal
            out.writeBitstreamRestriction(
                motionVectorsOverPicBoundaries = mvOverPic,
                maxBytesPerPicDenom = maxBytesDenom,
                maxBitsPerMbDenom = maxBitsDenom,
                log2MaxMvLengthHorizontal = log2MvH,
                log2MaxMvLengthVertical = log2MvV,
                maxNumReorderFrames = 0,
                maxDecFrameBuffering = maxOf(minDecBuffering, existingBuffering),
            )
        }
        return out.toNal(nal[0])
    }

    private fun skipHrdParameters(rbsp: RbspReader): Boolean {
        val cpbCntMinus1 = rbsp.ue() ?: return false
        if (cpbCntMinus1 > 31) return false
        if (!rbsp.skipBits(8)) return false // bit_rate_scale (4) + cpb_size_scale (4)
        repeat(cpbCntMinus1 + 1) {
            rbsp.ue() ?: return false // bit_rate_value_minus1
            rbsp.ue() ?: return false // cpb_size_value_minus1
            rbsp.u(1) ?: return false // cbr_flag
        }
        return rbsp.skipBits(20) // 4 × u(5) delay/offset lengths
    }

    private fun skipScalingList(rbsp: RbspReader, size: Int): Boolean {
        var lastScale = 8
        var nextScale = 8
        repeat(size) {
            if (nextScale != 0) {
                val delta = rbsp.se() ?: return false
                nextScale = (lastScale + delta + 256) % 256
            }
            if (nextScale != 0) lastScale = nextScale
        }
        return true
    }
}

/**
 * HEVC SPS display dimensions after the conformance window, plus the luma/chroma bit depths.
 * Only the early fields up to `bit_depth_chroma_minus8` are parsed; profile_tier_level is skipped
 * with its bounded sub-layer structure.
 */
internal object HevcSps {
    fun dimensions(nal: ByteArray): PictureDimensions? {
        if (nal.size < 2 || ((nal[0].toInt() ushr 1) and 0x3f) != 33) return null
        val rbsp = RbspReader.create(nal, startByte = 2) ?: return null
        rbsp.u(4) ?: return null // sps_video_parameter_set_id
        val maxSubLayersMinus1 = rbsp.u(3) ?: return null
        rbsp.u(1) ?: return null // sps_temporal_id_nesting_flag
        if (!skipProfileTierLevel(rbsp, maxSubLayersMinus1)) return null
        rbsp.ue() ?: return null // sps_seq_parameter_set_id
        val chromaFormatIdc = rbsp.ue() ?: return null
        if (chromaFormatIdc !in 0..3) return null
        if (chromaFormatIdc == 3) rbsp.u(1) ?: return null // separate_colour_plane_flag
        val widthInLuma = rbsp.ue() ?: return null
        val heightInLuma = rbsp.ue() ?: return null
        val conformanceWindow = rbsp.u(1) ?: return null
        var left = 0
        var right = 0
        var top = 0
        var bottom = 0
        if (conformanceWindow == 1) {
            left = rbsp.ue() ?: return null
            right = rbsp.ue() ?: return null
            top = rbsp.ue() ?: return null
            bottom = rbsp.ue() ?: return null
        }
        val bitDepthLumaMinus8 = rbsp.ue() ?: return null
        val bitDepthChromaMinus8 = rbsp.ue() ?: return null
        if (bitDepthLumaMinus8 !in 0..8 || bitDepthChromaMinus8 !in 0..8) return null
        val subWidthC = if (chromaFormatIdc == 1 || chromaFormatIdc == 2) 2 else 1
        val subHeightC = if (chromaFormatIdc == 1) 2 else 1
        val width = widthInLuma - (left + right) * subWidthC
        val height = heightInLuma - (top + bottom) * subHeightC
        if (width <= 0 || height <= 0) return null
        return PictureDimensions(
            width,
            height,
            widthInLuma,
            heightInLuma,
            bitDepthLuma = 8 + bitDepthLumaMinus8,
            bitDepthChroma = 8 + bitDepthChromaMinus8,
        )
    }

    private fun skipProfileTierLevel(rbsp: RbspReader, maxSubLayersMinus1: Int): Boolean {
        if (!rbsp.skipBits(96)) return false // general profile/tier/level: 2+1+5+32+4+44+8
        val profilePresent = BooleanArray(maxSubLayersMinus1)
        val levelPresent = BooleanArray(maxSubLayersMinus1)
        for (i in 0 until maxSubLayersMinus1) {
            profilePresent[i] = rbsp.u(1) == 1
            levelPresent[i] = rbsp.u(1) == 1
        }
        if (maxSubLayersMinus1 > 0) {
            for (i in maxSubLayersMinus1 until 8) if (rbsp.u(2) == null) return false
        }
        for (i in 0 until maxSubLayersMinus1) {
            if (profilePresent[i] && !rbsp.skipBits(88)) return false
            if (levelPresent[i] && rbsp.u(8) == null) return false
        }
        return true
    }
}

/** Parses a picture's SPS to report its true component bit depth (8 or 10). */
internal object PictureBitDepth {
    fun of(picture: MediaPicture): Int? = when (picture) {
        is H264Picture -> picture.unit.nalUnits
            .firstOrNull { it.isNotEmpty() && (it[0].toInt() and 0x1f) == 7 }
            ?.let { H264Sps.dimensions(it)?.bitsPerComponent }
        is HevcPicture -> picture.nalUnits
            .firstOrNull { it.size >= 2 && ((it[0].toInt() ushr 1) and 0x3f) == 33 }
            ?.let { HevcSps.dimensions(it)?.bitsPerComponent }
    }
}

/** Reads RBSP bits from one NAL unit, dropping emulation-prevention bytes and the NAL header. */
private class RbspReader private constructor(
    private val bytes: ByteArray,
    private val bitCount: Int = bytes.size * 8,
) {
    private var bit = 0

    val bitPosition: Int get() = bit

    fun bitAt(index: Int): Int = (bytes[index ushr 3].toInt() ushr (7 - (index and 7))) and 1

    fun u(count: Int): Int? {
        if (count !in 0..31) return null
        if (bit + count > bitCount) return null
        var value = 0
        repeat(count) {
            val index = bit ushr 3
            val shift = 7 - (bit and 7)
            value = (value shl 1) or ((bytes[index].toInt() ushr shift) and 1)
            bit++
        }
        return value
    }

    fun skipBits(count: Int): Boolean {
        if (count < 0 || count > bitCount - bit) return false
        bit += count
        return true
    }

    fun ue(): Int? {
        var leadingZeros = 0
        while (true) {
            val next = u(1) ?: return null
            if (next == 1) break
            if (++leadingZeros > 30) return null
        }
        if (leadingZeros == 0) return 0
        val suffix = u(leadingZeros) ?: return null
        return ((1 shl leadingZeros) - 1) + suffix
    }

    fun se(): Int? {
        val code = ue() ?: return null
        return if (code and 1 == 1) (code + 1) / 2 else -(code / 2)
    }

    companion object {
        private fun unescape(nal: ByteArray, startByte: Int): ByteArray? {
            if (startByte !in 0..nal.size) return null
            val payload = ByteArray(nal.size - startByte)
            var length = 0
            var zeros = 0
            for (index in startByte until nal.size) {
                val value = nal[index].toInt() and 0xff
                if (zeros >= 2 && value == 3) {
                    zeros = 0
                    continue
                }
                payload[length++] = value.toByte()
                zeros = if (value == 0) zeros + 1 else 0
            }
            return if (length == payload.size) payload else payload.copyOf(length)
        }

        fun create(nal: ByteArray, startByte: Int): RbspReader? {
            val rbsp = unescape(nal, startByte) ?: return null
            return RbspReader(rbsp)
        }

        /** Stops strictly before `rbsp_stop_one_bit` so trailing padding is never misread as syntax. */
        fun createPayload(nal: ByteArray, startByte: Int): RbspReader? {
            val rbsp = unescape(nal, startByte) ?: return null
            var lastNonZero = rbsp.size - 1
            while (lastNonZero >= 0 && rbsp[lastNonZero].toInt() == 0) lastNonZero--
            if (lastNonZero < 0) return null
            val trailingZeros = Integer.numberOfTrailingZeros(rbsp[lastNonZero].toInt() and 0xff)
            val payloadBits = lastNonZero * 8 + (7 - trailingZeros)
            return RbspReader(rbsp, payloadBits)
        }
    }
}

private class RbspWriter {
    private val bytes = ArrayList<Byte>(64)
    private var current = 0
    private var bits = 0

    fun u(value: Int, count: Int) {
        for (i in count - 1 downTo 0) {
            current = (current shl 1) or ((value ushr i) and 1)
            if (++bits == 8) {
                bytes += current.toByte()
                current = 0
                bits = 0
            }
        }
    }

    fun ue(value: Int) {
        require(value >= 0)
        val code = value + 1
        val length = 32 - Integer.numberOfLeadingZeros(code)
        repeat(length - 1) { u(0, 1) }
        u(code, length)
    }

    fun copyFrom(reader: RbspReader, startBit: Int, endBit: Int) {
        for (index in startBit until endBit) u(reader.bitAt(index), 1)
    }

    fun writeBitstreamRestriction(
        motionVectorsOverPicBoundaries: Int,
        maxBytesPerPicDenom: Int,
        maxBitsPerMbDenom: Int,
        log2MaxMvLengthHorizontal: Int,
        log2MaxMvLengthVertical: Int,
        maxNumReorderFrames: Int,
        maxDecFrameBuffering: Int,
    ) {
        u(motionVectorsOverPicBoundaries, 1)
        ue(maxBytesPerPicDenom)
        ue(maxBitsPerMbDenom)
        ue(log2MaxMvLengthHorizontal)
        ue(log2MaxMvLengthVertical)
        ue(maxNumReorderFrames)
        ue(maxDecFrameBuffering)
    }

    fun toNal(header: Byte): ByteArray {
        // rbsp_trailing_bits: stop bit '1' followed by zero alignment bits.
        u(1, 1)
        while (bits != 0) u(0, 1)
        val out = ArrayList<Byte>(bytes.size + 8)
        out += header
        var zeros = 0
        for (byte in bytes) {
            val value = byte.toInt() and 0xff
            if (zeros >= 2 && value <= 3) {
                out += 3
                zeros = 0
            }
            out += byte
            zeros = if (value == 0) zeros + 1 else 0
        }
        return out.toByteArray()
    }
}
