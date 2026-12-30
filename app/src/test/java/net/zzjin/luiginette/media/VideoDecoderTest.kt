// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test
import android.media.MediaCodec
import android.media.MediaCodecInfo.CodecProfileLevel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class VideoDecoderTest {
    @Test fun parameterSetsUseFourByteAnnexBStartCodes() {
        assertArrayEquals(
            byteArrayOf(0, 0, 0, 1, 0x67, 0x42, 0x00, 0x1f),
            H264Bitstream.annexBParameterSet(byteArrayOf(0x67, 0x42, 0x00, 0x1f)),
        )
    }

    @Test fun sampleUsesAnnexBForEveryNal() {
        val sample = H264Bitstream.annexBSample(
            listOf(byteArrayOf(0x65, 0x01), byteArrayOf(0x41, 0x02, 0x03)),
        )
        assertArrayEquals(
            byteArrayOf(0, 0, 0, 1, 0x65, 0x01, 0, 0, 0, 1, 0x41, 0x02, 0x03),
            sample,
        )
    }

    @Test fun idleOutputMatchesOnceByTimestampAndFailureStopsWorker() {
        val owner = Any()
        val received = mutableListOf<MediaPicture>()
        val failed = CountDownLatch(1)
        var resets = 0
        val drain = VideoOutputDrain(owner, { picture, _, _ -> received.add(picture) }, { resets++ }, { failed.countDown() })
        val first = HevcPicture(emptyList(), 1, 0, true, false, true)
        val second = HevcPicture(emptyList(), 2, 0, false, false, false)
        var step = 0
        synchronized(owner) {
            drain.start {
                when (step++) {
                    0 -> null
                    1 -> VideoOutputDrain.Output(null)
                    2 -> VideoOutputDrain.Output(999)
                    3, 4 -> VideoOutputDrain.Output(11)
                    5 -> VideoOutputDrain.Output(10)
                    else -> error("codec failure")
                }
            }
            drain.submitted(10, first)
            drain.submitted(drain.uniqueTime(10), second)
        }
        assertTrue(failed.await(2, TimeUnit.SECONDS))
        assertEquals(listOf(second, first), received)
        assertEquals(1, resets)
    }

    @Test fun onlyPictureBuffersCountAsOutput() {
        assertFalse(VideoOutputDrain.isFrame(0, MediaCodec.BUFFER_FLAG_END_OF_STREAM))
        assertFalse(VideoOutputDrain.isFrame(5, MediaCodec.BUFFER_FLAG_CODEC_CONFIG))
        assertFalse(VideoOutputDrain.isFrame(5, MediaCodec.BUFFER_FLAG_DECODE_ONLY))
        assertTrue(VideoOutputDrain.isFrame(5, MediaCodec.BUFFER_FLAG_KEY_FRAME))
    }

    @Test fun hdrRequiresBothProfilesOnOneComponent() {
        val main444 = CodecProfileLevel.HEVCProfileMain444
        val main10 = CodecProfileLevel.HEVCProfileMain10
        assertFalse(HevcCapability.Decoder("a", setOf(main444)).supports(true))
        assertFalse(HevcCapability.Decoder("b", setOf(main10)).supports(true))
        assertTrue(HevcCapability.Decoder("c", setOf(main444, main10)).supports(true))
    }

    @Test fun timestampClockUnwrapsAtUInt32Boundary() {
        val clock = RtpTimestampClock()
        val first = clock.presentationTimeUs(0xffff_ff00L)
        val next = clock.presentationTimeUs(0x0000_0200L)
        assertEquals(32_000L, next - first)
    }

    @Test fun h264SpsDimensionsUseCroppingForNonMacroblockWidth() {
        val sps = h264Sps(width = 2520, height = 1680)
        assertEquals(PictureDimensions(2520, 1680, codedWidth = 2528, codedHeight = 1680), H264Sps.dimensions(sps))
        assertEquals(
            PictureDimensions(1280, 720),
            H264Sps.dimensions(h264Sps(1280, 720, highProfile = false)),
        )
    }

    @Test fun hevcSpsDimensionsUseTheConformanceWindow() {
        val sps = hevcSps(codedWidth = 2528, codedHeight = 1680, cropRight = 4)
        assertEquals(PictureDimensions(2520, 1680, codedWidth = 2528, codedHeight = 1680), HevcSps.dimensions(sps))
    }

    @Test fun malformedOrTruncatedSpsIsRejected() {
        assertEquals(null, H264Sps.dimensions(byteArrayOf(0x67.toByte(), 0x64, 0x00)))
        assertEquals(null, HevcSps.dimensions(byteArrayOf(0x42, 0x01, 0x00)))
        assertEquals(null, H264Sps.dimensions(byteArrayOf(0x68, 0x42, 0x00, 0x1f)))
    }

    @Test fun realHevc444TenBitSpsDecodesItsDisplaySize() {
        // Main 4:4:4 10 Intra SPS for a 2520×1680 virtual display.
        val sps = hex("4201010408000003009c280000030000969000276400d226cb7524995e02d010000003001000000300108000")
        assertEquals(
            PictureDimensions(2520, 1680, bitDepthLuma = 10, bitDepthChroma = 10),
            HevcSps.dimensions(sps),
        )
        assertEquals(10, HevcSps.dimensions(sps)?.bitsPerComponent)
    }

    @Test fun outputWithoutATimestampDoesNotResetTheStallWatchdog() {
        val owner = Any()
        var delivered = 0
        val failed = CountDownLatch(1)
        val drain = VideoOutputDrain(
            owner,
            { _, _, _ -> },
            {},
            { failed.countDown() },
            { delivered++ },
        )
        var step = 0
        synchronized(owner) {
            drain.start {
                when (step++) {
                    0, 1 -> VideoOutputDrain.Output(null)
                    else -> error("done")
                }
            }
        }
        assertTrue(failed.await(2, TimeUnit.SECONDS))
        assertEquals(0, delivered)
    }

    @Test fun h264SpsRewriterInjectsZeroReorderWhenVuiIsAbsent() {
        val original = h264SpsWithVui(width = 2520, height = 1680, maxRefFrames = 3, includeVui = false)
        val rewritten = H264Sps.withZeroReorderLatency(original)
        assertFalse(original.contentEquals(rewritten))
        assertEquals(
            PictureDimensions(2520, 1680, codedWidth = 2528, codedHeight = 1680),
            H264Sps.dimensions(rewritten),
        )
        assertEquals(0 to 3, parseVuiReorderAndBuffering(rewritten))
        // Idempotent when already zero-reorder.
        assertArrayEquals(rewritten, H264Sps.withZeroReorderLatency(rewritten))
    }

    @Test fun h264SpsRewriterPreservesExistingVuiAndOverridesNonZeroReorderFrames() {
        val original = h264SpsWithVui(
            width = 1920,
            height = 1080,
            maxRefFrames = 2,
            includeVui = true,
            reorderFrames = 2,
            decBuffering = 4,
        )
        assertEquals(2 to 4, parseVuiReorderAndBuffering(original))
        val rewritten = H264Sps.withZeroReorderLatency(original)
        assertEquals(
            PictureDimensions(1920, 1080, codedWidth = 1920, codedHeight = 1088),
            H264Sps.dimensions(rewritten),
        )
        assertEquals(0 to 4, parseVuiReorderAndBuffering(rewritten))
    }

    private fun hex(value: String): ByteArray =
        value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun h264SpsWithVui(
        width: Int,
        height: Int,
        maxRefFrames: Int,
        includeVui: Boolean,
        reorderFrames: Int? = null,
        decBuffering: Int = maxRefFrames,
    ): ByteArray {
        val mbsWidth = (width + 15) / 16
        val mbsHeight = (height + 15) / 16
        val cropRight = (mbsWidth * 16 - width) / 2
        val cropBottom = (mbsHeight * 16 - height) / 2
        val w = BitWriter()
        w.u(100, 8) // High profile
        w.u(0, 8)
        w.u(40, 8)
        w.ue(0)
        w.ue(1) // chroma 4:2:0
        w.ue(0)
        w.ue(0)
        w.u(0, 1)
        w.u(0, 1)
        w.ue(0) // log2_max_frame_num_minus4
        w.ue(0) // pic_order_cnt_type
        w.ue(4) // log2_max_pic_order_cnt_lsb_minus4
        w.ue(maxRefFrames)
        w.u(0, 1)
        w.ue(mbsWidth - 1)
        w.ue(mbsHeight - 1)
        w.u(1, 1)
        w.u(1, 1)
        if (cropRight != 0 || cropBottom != 0) {
            w.u(1, 1); w.ue(0); w.ue(cropRight); w.ue(0); w.ue(cropBottom)
        } else {
            w.u(0, 1)
        }
        if (!includeVui) {
            w.u(0, 1) // vui_parameters_present_flag = 0
        } else {
            w.u(1, 1) // vui_parameters_present_flag = 1
            w.u(1, 1); w.u(1, 8) // aspect_ratio_idc = 1
            w.u(0, 1) // overscan = 0
            w.u(1, 1); w.u(5, 3); w.u(1, 1); w.u(1, 1); w.u(1, 8); w.u(1, 8); w.u(1, 8) // colour info
            w.u(0, 1) // chroma_loc = 0
            w.u(1, 1); w.u(1, 32); w.u(120, 32); w.u(0, 1) // timing_info
            w.u(0, 1) // nal_hrd = 0
            w.u(0, 1) // vcl_hrd = 0
            w.u(0, 1) // pic_struct = 0
            if (reorderFrames == null) {
                w.u(0, 1)
            } else {
                w.u(1, 1) // bitstream_restriction_flag = 1
                w.u(1, 1)
                w.ue(0)
                w.ue(0)
                w.ue(11)
                w.ue(11)
                w.ue(reorderFrames)
                w.ue(decBuffering)
            }
        }
        return byteArrayOf(0x67) + escape(w.finishRbsp())
    }

    private fun parseVuiReorderAndBuffering(nal: ByteArray): Pair<Int, Int> {
        val unescaped = ArrayList<Int>(nal.size)
        var zeros = 0
        for (i in 1 until nal.size) {
            val b = nal[i].toInt() and 0xff
            if (zeros >= 2 && b == 3) {
                zeros = 0
                continue
            }
            unescaped += b
            zeros = if (b == 0) zeros + 1 else 0
        }
        var bit = 0
        fun u(n: Int): Int {
            var v = 0
            repeat(n) {
                v = (v shl 1) or ((unescaped[bit ushr 3] ushr (7 - (bit and 7))) and 1)
                bit++
            }
            return v
        }
        fun ue(): Int {
            var z = 0
            while (u(1) == 0) z++
            return if (z == 0) 0 else ((1 shl z) - 1) + u(z)
        }
        val profile = u(8); u(8); u(8); ue()
        if (profile == 100) {
            val chroma = ue()
            if (chroma == 3) u(1)
            ue(); ue(); u(1)
            assertEquals(0, u(1))
        }
        ue()
        assertEquals(0, ue())
        ue()
        ue() // max_num_ref_frames
        u(1); ue(); ue()
        val frameMbsOnly = u(1)
        if (frameMbsOnly == 0) u(1)
        u(1)
        if (u(1) == 1) repeat(4) { ue() }
        assertEquals(1, u(1)) // vui_parameters_present_flag
        if (u(1) == 1) {
            if (u(8) == 255) u(32)
        }
        if (u(1) == 1) u(1)
        if (u(1) == 1) {
            u(4)
            if (u(1) == 1) u(24)
        }
        if (u(1) == 1) { ue(); ue() }
        if (u(1) == 1) { u(32); u(32); u(1) }
        assertEquals(0, u(1))
        assertEquals(0, u(1))
        u(1) // pic_struct
        assertEquals(1, u(1)) // bitstream_restriction_flag
        u(1); ue(); ue(); ue(); ue()
        return ue() to ue()
    }

    private fun h264Sps(width: Int, height: Int, highProfile: Boolean = true): ByteArray {
        val mbsWidth = (width + 15) / 16
        val mbsHeight = (height + 15) / 16
        val cropRight = (mbsWidth * 16 - width) / 2
        val cropBottom = (mbsHeight * 16 - height) / 2
        val w = BitWriter()
        w.u(if (highProfile) 100 else 66, 8)
        w.u(0, 8)
        w.u(40, 8)
        w.ue(0) // seq_parameter_set_id
        if (highProfile) {
            w.ue(1) // chroma_format_idc (4:2:0)
            w.ue(0) // bit_depth_luma_minus8
            w.ue(0) // bit_depth_chroma_minus8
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
        return byteArrayOf(0x67) + escape(w.finishRbsp())
    }

    private fun hevcSps(codedWidth: Int, codedHeight: Int, cropRight: Int): ByteArray {
        val w = BitWriter()
        w.u(0, 4) // sps_video_parameter_set_id
        w.u(0, 3) // sps_max_sub_layers_minus1
        w.u(1, 1) // sps_temporal_id_nesting_flag
        repeat(12) { w.u(0, 8) } // general profile_tier_level
        w.ue(0) // sps_seq_parameter_set_id
        w.ue(1) // chroma_format_idc (4:2:0)
        w.ue(codedWidth)
        w.ue(codedHeight)
        if (cropRight != 0) {
            w.u(1, 1)
            w.ue(0)
            w.ue(cropRight)
            w.ue(0)
            w.ue(0)
        } else {
            w.u(0, 1)
        }
        w.ue(0) // bit_depth_luma_minus8
        w.ue(0) // bit_depth_chroma_minus8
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
