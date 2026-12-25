// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package net.zzjin.luiginette.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class AacEldPacketTest {
    @Test fun audioSpecificConfigDescribesPlainEldAt48KilohertzStereo() {
        assertArrayEquals(
            byteArrayOf(0xf8.toByte(), 0xe6.toByte(), 0x50, 0x00),
            AacEldPacket.audioSpecificConfig(),
        )
    }

    @Test fun packetCopiesAndRetainsTheBoundedPayload() {
        val source = ByteArray(4) { it.toByte() }
        val packet = AacEldPacket(source, 0xffff_ffffL)
        source[0] = 99

        assertEquals(0xffff_ffffL, packet.timestamp)
        assertArrayEquals(byteArrayOf(0, 1, 2, 3), packet.accessUnit)
    }

    @Test(expected = IllegalArgumentException::class)
    fun emptyPayloadIsRejected() {
        AacEldPacket(ByteArray(0), 0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun payloadAboveBoundIsRejected() {
        AacEldPacket(ByteArray(AacEldPacket.MAX_PAYLOAD_BYTES + 1), 0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun timestampOutsideUnsignedRtpRangeIsRejected() {
        AacEldPacket(ByteArray(4), 0x1_0000_0000L)
    }

    @Test(expected = IllegalArgumentException::class)
    fun nonAudioPayloadTypeIsRejected() {
        AacEldPacket.parse(rtp(payloadType = 100))
    }

    private fun rtp(payloadType: Int): RtpPacket = RtpPacket(
        payloadType = payloadType,
        marker = false,
        sequence = 0,
        timestamp = 0,
        ssrc = 1,
        wantsAcknowledgement = false,
        isRefresh = false,
        mediaControl = null,
        payload = ByteArray(4),
    )
}
