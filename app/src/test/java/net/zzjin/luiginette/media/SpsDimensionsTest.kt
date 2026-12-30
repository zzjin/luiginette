// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpsDimensionsTest {
    @Test fun h264BaselineSpsReportsEightBitComponents() {
        val sps = h264Sps(profileIdc = 66, width = 1280, height = 720, bitDepth = 8)
        val dimensions = H264Sps.dimensions(sps)
        assertEquals(8, dimensions?.bitDepthLuma)
        assertEquals(8, dimensions?.bitDepthChroma)
        assertEquals(8, dimensions?.bitsPerComponent)
        val picture = H264Picture(
            H264Depacketizer.AccessUnit(
                nalUnits = listOf(sps),
                timestamp = 0,
                ssrc = 1,
                isKeyframe = true,
                isRefresh = false,
                wantsAcknowledgement = false,
            ),
        )
        assertEquals(8, PictureBitDepth.of(picture))
    }

    @Test fun h264HighTenSpsReportsTenBitComponents() {
        val sps = h264Sps(profileIdc = 110, width = 1920, height = 1080, bitDepth = 10)
        val dimensions = H264Sps.dimensions(sps)
        assertEquals(10, dimensions?.bitDepthLuma)
        assertEquals(10, dimensions?.bitDepthChroma)
        assertEquals(10, dimensions?.bitsPerComponent)
        val picture = H264Picture(
            H264Depacketizer.AccessUnit(
                nalUnits = listOf(sps),
                timestamp = 0,
                ssrc = 1,
                isKeyframe = true,
                isRefresh = false,
                wantsAcknowledgement = false,
            ),
        )
        assertEquals(10, PictureBitDepth.of(picture))
    }

    @Test fun hevcMain444EightBitSpsReportsEightBitComponents() {
        val sps = hevcSps(chromaFormatIdc = 3, width = 1920, height = 1080, bitDepth = 8)
        val dimensions = HevcSps.dimensions(sps)
        assertEquals(8, dimensions?.bitDepthLuma)
        assertEquals(8, dimensions?.bitDepthChroma)
        assertEquals(8, dimensions?.bitsPerComponent)
        assertEquals(8, PictureBitDepth.of(hevcPicture(sps)))
    }

    @Test fun hevcMain444TenBitSpsReportsTenBitComponents() {
        val sps = hevcSps(chromaFormatIdc = 3, width = 2520, height = 1680, bitDepth = 10)
        val dimensions = HevcSps.dimensions(sps)
        assertEquals(10, dimensions?.bitDepthLuma)
        assertEquals(10, dimensions?.bitDepthChroma)
        assertEquals(10, dimensions?.bitsPerComponent)
        assertEquals(10, PictureBitDepth.of(hevcPicture(sps)))
    }

    @Test fun pictureBitDepthReturnsNullWhenNoSpsIsPresent() {
        val h264 = H264Picture(
            H264Depacketizer.AccessUnit(
                nalUnits = listOf(byteArrayOf(0x65, 0x01)),
                timestamp = 0,
                ssrc = 1,
                isKeyframe = true,
                isRefresh = false,
                wantsAcknowledgement = false,
            ),
        )
        assertNull(PictureBitDepth.of(h264))
        assertNull(PictureBitDepth.of(HevcPicture(emptyList(), 0, 1, true, false, false)))
    }

    private fun hevcPicture(sps: ByteArray): HevcPicture =
        HevcPicture(listOf(sps), 0, 1, true, false, false)

    private fun h264Sps(profileIdc: Int, width: Int, height: Int, bitDepth: Int): ByteArray {
        val mbsWidth = (width + 15) / 16
        val mbsHeight = (height + 15) / 16
        val cropRight = (mbsWidth * 16 - width) / 2
        val cropBottom = (mbsHeight * 16 - height) / 2
        val w = BitWriter()
        w.u(profileIdc, 8)
        w.u(0, 8)
        w.u(40, 8)
        w.ue(0) // seq_parameter_set_id
        if (profileIdc == 100 || profileIdc == 110 || profileIdc == 122) {
            w.ue(1) // chroma_format_idc (4:2:0)
            w.ue(bitDepth - 8) // bit_depth_luma_minus8
            w.ue(bitDepth - 8) // bit_depth_chroma_minus8
            w.u(0, 1) // qpprime_y_zero_transform_bypass_flag
            w.u(0, 1) // seq_scaling_matrix_present_flag
        }
        w.ue(0) // log2_max_frame_num_minus4
        w.ue(0) // pic_order_cnt_type
        w.ue(0) // log2_max_pic_order_cnt_lsb_minus4
        w.ue(1) // max_num_ref_frames
        w.u(0, 1) // gaps_in_frame_num_value_allowed_flag
        w.ue(mbsWidth - 1)
        w.ue(mbsHeight - 1)
        w.u(1, 1) // frame_mbs_only_flag
        w.u(1, 1) // direct_8x8_inference_flag
        if (cropRight != 0 || cropBottom != 0) {
            w.u(1, 1)
            w.ue(0)
            w.ue(cropRight)
            w.ue(0)
            w.ue(cropBottom)
        } else {
            w.u(0, 1)
        }
        w.u(0, 1) // vui_parameters_present_flag
        return byteArrayOf(0x67) + escape(w.finishRbsp())
    }

    private fun hevcSps(chromaFormatIdc: Int, width: Int, height: Int, bitDepth: Int): ByteArray {
        val w = BitWriter()
        w.u(0, 4) // sps_video_parameter_set_id
        w.u(0, 3) // sps_max_sub_layers_minus1
        w.u(1, 1) // sps_temporal_id_nesting_flag
        repeat(12) { w.u(0, 8) } // general profile_tier_level
        w.ue(0) // sps_seq_parameter_set_id
        w.ue(chromaFormatIdc)
        if (chromaFormatIdc == 3) w.u(0, 1) // separate_colour_plane_flag
        w.ue(width)
        w.ue(height)
        w.u(0, 1) // conformance_window_flag
        w.ue(bitDepth - 8) // bit_depth_luma_minus8
        w.ue(bitDepth - 8) // bit_depth_chroma_minus8
        return byteArrayOf(0x42, 0x01) + escape(w.finishRbsp())
    }

    private class BitWriter {
        private val bytes = ArrayList<Byte>()
        private var current = 0
        private var bits = 0

        fun u(value: Int, count: Int) {
            for (i in count - 1 downTo 0) {
                current = (current shl 1) or ((value ushr i) and 1)
                bits++
                if (bits == 8) {
                    bytes += current.toByte()
                    current = 0
                    bits = 0
                }
            }
        }

        fun ue(value: Int) {
            val code = value + 1
            val length = 32 - Integer.numberOfLeadingZeros(code)
            repeat(length - 1) { u(0, 1) }
            u(code, length)
        }

        fun finishRbsp(): ByteArray {
            u(1, 1)
            while (bits != 0) u(0, 1)
            return bytes.toByteArray()
        }
    }

    private fun escape(rbsp: ByteArray): ByteArray {
        val out = ArrayList<Byte>(rbsp.size + 4)
        var zeros = 0
        for (byte in rbsp) {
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
