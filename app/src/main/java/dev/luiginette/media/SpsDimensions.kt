// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette.media

/**
 * Picture size: [width] × [height] after cropping, and the coded (macroblock/CTU) size the
 * decoder is configured with. The reference decoder derives both from the parameter sets.
 */
internal data class PictureDimensions(
    val width: Int,
    val height: Int,
    val codedWidth: Int = width,
    val codedHeight: Int = height,
)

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
        if (profileIdc in HIGH_PROFILES) {
            chromaFormatIdc = rbsp.ue() ?: return null
            if (chromaFormatIdc !in 0..3) return null
            if (chromaFormatIdc == 3) rbsp.u(1) ?: return null // separate_colour_plane_flag
            rbsp.ue() ?: return null // bit_depth_luma_minus8
            rbsp.ue() ?: return null // bit_depth_chroma_minus8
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
        return PictureDimensions(width, height, codedWidth, codedHeight)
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
 * HEVC SPS display dimensions after the conformance window. Only the early fields up to the
 * window are parsed; profile_tier_level is skipped with its bounded sub-layer structure.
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
        val subWidthC = if (chromaFormatIdc == 1 || chromaFormatIdc == 2) 2 else 1
        val subHeightC = if (chromaFormatIdc == 1) 2 else 1
        val width = widthInLuma - (left + right) * subWidthC
        val height = heightInLuma - (top + bottom) * subHeightC
        if (width <= 0 || height <= 0) return null
        return PictureDimensions(width, height, widthInLuma, heightInLuma)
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

/** Reads RBSP bits from one NAL unit, dropping emulation-prevention bytes and the NAL header. */
private class RbspReader private constructor(private val bytes: ByteArray) {
    private var bit = 0
    private val bitCount: Int = bytes.size * 8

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
        fun create(nal: ByteArray, startByte: Int): RbspReader? {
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
            return RbspReader(if (length == payload.size) payload else payload.copyOf(length))
        }
    }
}
