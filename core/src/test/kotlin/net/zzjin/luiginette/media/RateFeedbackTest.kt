// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package net.zzjin.luiginette.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RateFeedbackTest {
    @Test fun probeStartsOnFragmentationAndVclUnits() {
        // HEVC NAL type 49 (FU) in the first byte: (49 << 1) = 0x62.
        assertTrue(ReceiveBandwidthEstimator.startsProbe(0x62))
        // TRAIL_R slice type 1: (1 << 1) = 0x02.
        assertTrue(ReceiveBandwidthEstimator.startsProbe(0x02))
        // VPS type 32: (32 << 1) = 0x40, not a probe start.
        assertEquals(false, ReceiveBandwidthEstimator.startsProbe(0x40))
    }

    @Test fun h264ProbeStartsOnFragmentationAndVclUnits() {
        // H.264 FU-A (type 28): 0x7c (nal_ref_idc=3, type=28) and 0x1c.
        assertTrue(ReceiveBandwidthEstimator.startsProbe(0x7c, MediaVideoCodec.H264))
        assertTrue(ReceiveBandwidthEstimator.startsProbe(0x1c, MediaVideoCodec.H264))
        // IDR slice (type 5): 0x65; non-IDR slice (type 1): 0x41.
        assertTrue(ReceiveBandwidthEstimator.startsProbe(0x65, MediaVideoCodec.H264))
        assertTrue(ReceiveBandwidthEstimator.startsProbe(0x41, MediaVideoCodec.H264))
        // SPS (type 7): 0x67 and PPS (type 8): 0x68 are not probe starts.
        assertEquals(false, ReceiveBandwidthEstimator.startsProbe(0x67, MediaVideoCodec.H264))
        assertEquals(false, ReceiveBandwidthEstimator.startsProbe(0x68, MediaVideoCodec.H264))
    }

    @Test fun estimatorTracksTrainBandwidthAndRctl() {
        val estimator = ReceiveBandwidthEstimator()
        // A train of one picture's packets arriving over 10 ms, 12 500 bytes total after the
        // anchoring packet: 8*12500/0.01 = 10 Mbit/s.
        estimator.notePacket(2.0, rtpTimestamp = 1000, sizeBytes = 100, marker = false, startsProbe = true)
        estimator.notePacket(2.005, rtpTimestamp = 1000, sizeBytes = 6_250, marker = false, startsProbe = false)
        estimator.notePacket(2.010, rtpTimestamp = 1000, sizeBytes = 6_250, marker = true, startsProbe = false)
        assertEquals(10_000_000.0, estimator.estimateBps, 1.0)
        // RCTL kbps: multiple of 8 (10000), not stable on the first sample.
        assertEquals(10_000, estimator.rctlKbps)
    }

    @Test fun sequenceTrackerCountsExpectedAndHandlesWrap() {
        val tracker = SequenceTracker()
        tracker.note(65534)
        tracker.note(65535)
        tracker.note(0)
        tracker.note(2)
        assertEquals(5, tracker.expected)
        assertEquals(2L, tracker.extendedHighest - 65536)
    }

    @Test fun rateFeedbackBuildsRctlWithDefaultBandwidth() {
        val feedback = RateFeedback(epochNanos = 0)
        feedback.received(
            ssrc = 7, timestamp = 24_000, arrivalNanos = 1_000_000_000L,
            sizeBytes = 1200, marker = true, startsProbe = true,
        )
        val report = feedback.report(viewerSsrc = 99, nowNanos = 1_050_000_000L)!!
        assertEquals(0x80.toByte(), report[0])
        assertEquals(204, report[1].toInt() and 0xff)
        assertEquals(32, report.size)
        // No estimate yet, so the report carries the Mac's 60 Mbit/s ceiling.
        val kbps = ((report[30].toInt() and 0xff) shl 8) or (report[31].toInt() and 0xff)
        assertEquals(60_000, kbps)
    }
}
