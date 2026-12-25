// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package net.zzjin.luiginette.media

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DecodeStallDetectorTest {
    @Test fun picturesInWithNothingOutForASecondIsAStall() {
        val start = 1_000_000_000L
        val detector = DecodeStallDetector(thresholdNanos = 1_000_000_000L, cooldownNanos = 2_000_000_000L)
        detector.noteSubmitted()
        assertFalse(detector.isStalled(start))
        detector.noteSubmitted()
        assertFalse(detector.isStalled(start + 500_000_000L))
        detector.noteSubmitted()
        assertTrue(detector.isStalled(start + 1_000_000_000L))
        // Once, and not again within the cooldown.
        detector.noteSubmitted()
        assertFalse(detector.isStalled(start + 1_100_000_000L))
        detector.noteSubmitted()
        assertFalse(detector.isStalled(start + 2_500_000_000L))
        detector.noteSubmitted()
        assertTrue(detector.isStalled(start + 3_200_000_000L))
    }

    @Test fun anyOutputOrNoInputIsNoStall() {
        val start = 1_000_000_000L
        val detector = DecodeStallDetector()
        for (step in 0 until 30) {
            detector.noteSubmitted()
            if (step % 5 == 0) detector.noteDelivered()
            assertFalse(detector.isStalled(start + 100_000_000L * step))
        }
        // A still screen: nothing goes in, nothing comes out.
        val still = DecodeStallDetector()
        still.noteSubmitted()
        still.noteDelivered()
        assertFalse(still.isStalled(start))
        assertFalse(still.isStalled(start + 10_000_000_000L))
    }
}
