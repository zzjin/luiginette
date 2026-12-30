// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's SessionStatistics (RemoteDesktopCore).

package net.zzjin.luiginette.media

/** One-second media figures, mirroring Swift `SessionStatistics`. */
data class MediaStatistics(
    val framesPerSecond: Double = 0.0,
    val bitrateBitsPerSecond: Double = 0.0,
    /** Fraction of packets lost in the last second, 0..1. */
    val packetLoss: Double = 0.0,
    val videoCodec: String? = null,
    /** Packets the Mac sent on this stream so far, going by their numbering. */
    val totalExpectedPackets: Long = 0,
    val totalReceivedPackets: Long = 0,
    /** Whole keyframes assembled on this stream so far. */
    val keyframes: Int = 0,
    /** Monotonic clock values for Swift's media-start, media-silence and media-repair checks. */
    val streamStartedAtNanos: Long? = null,
    val lastAuthenticPacketNanos: Long? = null,
    val waitingForRestartSinceNanos: Long? = null,
    /** Broken or withheld pictures on the current stream, for the startup watchdog. */
    val spoiledPictures: Long = 0L,
)
