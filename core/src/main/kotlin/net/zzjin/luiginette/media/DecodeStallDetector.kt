// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Ported from Marionette's RemoteDesktopDecode/DecodeStallDetector.swift, itself adapted from
// rootshell-vnc's DecodeOutputStallDetector (MIT).

package net.zzjin.luiginette.media

/**
 * Notices a decoder that takes pictures in and gives nothing back.
 *
 * A hardware decoder can wedge with no error: pictures go in, no output or failure ever comes out,
 * and the picture freezes while every packet arrives fine. Only the counts tell. A still screen
 * sends no pictures, so silence alone is no stall.
 */
class DecodeStallDetector(
    private val thresholdNanos: Long = 1_000_000_000L,
    private val cooldownNanos: Long = 2_000_000_000L,
) {
    private var submittedCount = 0
    private var deliveredCount = 0
    private var lastSubmitted = 0
    private var lastDelivered = 0
    private var stalledSinceNanos: Long? = null
    private var lastRecoveryNanos: Long? = null

    @Synchronized
    fun noteSubmitted() {
        submittedCount++
    }

    /** The decoder returned a result for a picture: an image or an error, either way a sign of life. */
    @Synchronized
    fun noteDelivered() {
        deliveredCount++
    }

    /** Whether the decoder has stalled and should be rebuilt now. Says so once per stall. */
    @Synchronized
    fun isStalled(nowNanos: Long): Boolean {
        val newInput = submittedCount > lastSubmitted
        val newOutput = deliveredCount > lastDelivered
        lastSubmitted = submittedCount
        lastDelivered = deliveredCount
        if (newOutput) {
            stalledSinceNanos = null
            return false
        }
        if (!newInput) return false
        val since = stalledSinceNanos
        if (since == null) {
            stalledSinceNanos = nowNanos
            return false
        }
        val cooledDown = lastRecoveryNanos?.let { nowNanos - it >= cooldownNanos } ?: true
        if (nowNanos - since < thresholdNanos || !cooledDown) return false
        lastRecoveryNanos = nowNanos
        stalledSinceNanos = null
        return true
    }
}
