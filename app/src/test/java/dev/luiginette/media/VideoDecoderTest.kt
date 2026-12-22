// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette.media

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
        val drain = VideoOutputDrain(owner, { received.add(it) }, { resets++ }, { failed.countDown() })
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
}
