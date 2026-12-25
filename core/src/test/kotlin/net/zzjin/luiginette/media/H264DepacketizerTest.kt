// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package net.zzjin.luiginette.media

import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test

class H264DepacketizerTest {
    private fun packet(seq: Int, ts: Long, marker: Boolean, payload: ByteArray): RtpPacket = RtpPacket(
        payloadType = MediaVideoCodec.H264.payloadType,
        marker = marker,
        sequence = seq,
        timestamp = ts,
        ssrc = 0x0a0b0c0d,
        wantsAcknowledgement = false,
        isRefresh = false,
        mediaControl = null,
        payload = payload,
    )

    private val sps = byteArrayOf(0x67, 0x64, 0x00, 0x28)
    private val pps = byteArrayOf(0x68, 0xeb.toByte(), 0xe3.toByte())
    private val idr = byteArrayOf(0x65, 1, 2, 3, 4, 5)

    private fun u16(value: Int): ByteArray = byteArrayOf((value ushr 8).toByte(), value.toByte())

    @Test fun stapBAndFuBProduceAKeyframe() {
        val stapB = byteArrayOf(25, 0, 7) + u16(sps.size) + sps + u16(pps.size) + pps
        val fuB = byteArrayOf((idr[0].toInt() and 0xe0 or 29).toByte(), 0xc5.toByte(), 0, 9) + idr.copyOfRange(1, idr.size)
        val depacketizer = H264Depacketizer()

        assertEquals(H264Depacketizer.Output.None, depacketizer.push(packet(1, 1, false, stapB)))
        val output = depacketizer.push(packet(2, 1, true, fuB))
        val picture = (output as H264Depacketizer.Output.Picture).accessUnit

        assertTrue(picture.isKeyframe)
        assertTrue(picture.nalUnits[0].contentEquals(sps))
        assertTrue(picture.nalUnits[1].contentEquals(pps))
        assertTrue("actual=${picture.nalUnits[2].contentToString()}", picture.nalUnits[2].contentEquals(idr))
    }

    @Test fun fuBContinuesWithFuA() {
        val body = idr.copyOfRange(1, idr.size)
        val start = byteArrayOf((idr[0].toInt() and 0xe0 or 29).toByte(), 0x85.toByte(), 0, 3) + body.copyOfRange(0, 2)
        val end = byteArrayOf((idr[0].toInt() and 0xe0 or 28).toByte(), 0x45) + body.copyOfRange(2, body.size)
        val depacketizer = H264Depacketizer()

        depacketizer.push(packet(1, 1, false, byteArrayOf(24) + u16(sps.size) + sps + u16(pps.size) + pps))
        depacketizer.push(packet(2, 1, false, start))
        val output = depacketizer.push(packet(3, 1, true, end))
        val picture = (output as H264Depacketizer.Output.Picture).accessUnit

        assertTrue("actual=${picture.nalUnits.last().contentToString()}", picture.nalUnits.last().contentEquals(idr))
    }

    @Test fun malformedStripsPacketsAreRejected() {
        val depacketizer = H264Depacketizer()
        val malformedStapB = byteArrayOf(25, 0, 1, 0, 4, 0x67)
        val malformedFuB = byteArrayOf(29, 0x05, 0, 1, 0x65)

        assertEquals(H264Depacketizer.Output.None, depacketizer.push(packet(1, 1, true, malformedStapB)))
        assertEquals(H264Depacketizer.Output.None, depacketizer.push(packet(2, 2, true, malformedFuB)))
    }
}
