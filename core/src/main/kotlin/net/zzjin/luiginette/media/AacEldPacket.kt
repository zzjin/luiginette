// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin/JVM adaptation of Marionette's High Performance audio format.

package net.zzjin.luiginette.media

/** One raw AAC-ELD access unit, with the unsigned 48 kHz RTP timestamp of its first sample. */
class AacEldPacket(accessUnit: ByteArray, val timestamp: Long) {
    init {
        require(timestamp in 0..0xffff_ffffL) { "Audio timestamp is outside UInt32" }
        require(accessUnit.size in MIN_PAYLOAD_BYTES..MAX_PAYLOAD_BYTES) {
            "AAC-ELD access unit is outside its size bounds"
        }
    }

    /** A bounded snapshot; the transport can reuse its input as soon as the packet is constructed. */
    val accessUnit = accessUnit.copyOf()

    companion object {
        const val PAYLOAD_TYPE = 101
        const val SAMPLE_RATE = 48_000
        const val CHANNEL_COUNT = 2
        const val SAMPLES_PER_PACKET = 480
        const val SBR_ENABLED = false

        // A silent Mac sends four bytes. Allow up to 6,144 coded bits per channel, not a whole datagram.
        private const val MIN_PAYLOAD_BYTES = 4
        const val MAX_PAYLOAD_BYTES = 6_144 / 8 * CHANNEL_COUNT

        /** Checks the RTP envelope. The decoder validates the coded spectral data. */
        fun parse(packet: RtpPacket): AacEldPacket {
            require(packet.payloadType == PAYLOAD_TYPE) { "Unexpected RTP audio payload type" }
            return AacEldPacket(packet.payload, packet.timestamp)
        }

        /** MPEG-4 AudioSpecificConfig for the decoder, not a header to prepend to each access unit. */
        fun audioSpecificConfig(): ByteArray {
            // AOT escape 31 + 7 (ELD, 39), frequency index 3, channel configuration 2.
            // frameLengthFlag = 1 (480, not 512); resilience, ldSbrPresentFlag, extensions and epConfig = 0.
            return byteArrayOf(0xf8.toByte(), 0xe6.toByte(), 0x50, 0x00)
        }
    }
}
