// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's SessionStatistics (RemoteDesktopCore).

package dev.luiginette.media

/** One-second media figures, mirroring Swift `SessionStatistics`. */
data class MediaStatistics(
    val framesPerSecond: Double = 0.0,
    val bitrateBitsPerSecond: Double = 0.0,
    /** Fraction of packets lost in the last second, 0..1. */
    val packetLoss: Double = 0.0,
    val videoCodec: String? = null,
)
