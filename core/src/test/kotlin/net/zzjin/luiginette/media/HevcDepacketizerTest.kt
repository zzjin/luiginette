// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package net.zzjin.luiginette.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HevcDepacketizerTest {
    private fun packet(seq: Int, ts: Long, marker: Boolean, payload: ByteArray): RtpPacket =
        RtpPacket(
            payloadType = MediaVideoCodec.HEVC.payloadType,
            marker = marker,
            sequence = seq,
            timestamp = ts,
            ssrc = 0x0a0b0c0d,
            wantsAcknowledgement = false,
            isRefresh = false,
            mediaControl = null,
            payload = payload,
        )

    /** HEVC NAL header for a type: forbidden_zero(0) | type<<1 | nuh_layer_id high bits (0). */
    private fun nal(type: Int, body: ByteArray): ByteArray {
        val header = byteArrayOf(((type shl 1) and 0x7e).toByte(), 0x01)
        return header + body
    }

    private fun idrPicture(depacketizer: HevcDepacketizer, ts: Long, startSeq: Int): HevcDepacketizer.Output {
        val vps = nal(32, byteArrayOf(1, 2, 3))
        val sps = nal(33, byteArrayOf(4, 5, 6))
        val pps = nal(34, byteArrayOf(7, 8, 9))
        val idr = nal(19, byteArrayOf(10, 11, 12, 13))
        depacketizer.push(packet(startSeq, ts, false, vps))
        depacketizer.push(packet(startSeq + 1, ts, false, sps))
        depacketizer.push(packet(startSeq + 2, ts, false, pps))
        return depacketizer.push(packet(startSeq + 3, ts, true, idr))
    }

    @Test fun keyframeWithParameterSetsIsDelivered() {
        val depacketizer = HevcDepacketizer()
        val output = idrPicture(depacketizer, ts = 9000, startSeq = 1)
        val picture = (output as HevcDepacketizer.Output.Picture).picture
        assertTrue(picture.isKeyframe)
        assertEquals(4, picture.nalUnits.size)
        assertEquals(9000L, picture.timestamp)
    }

    @Test fun nonIdrFirstPictureIsWithheld() {
        val depacketizer = HevcDepacketizer()
        val slice = nal(1, byteArrayOf(1, 2, 3))
        val output = depacketizer.push(packet(1, 100, true, slice))
        assertEquals(HevcDepacketizer.Output.None, output)
    }

    @Test fun fragmentationUnitsReassemble() {
        val depacketizer = HevcDepacketizer()
        // Prime parameter sets + a keyframe so the decoder is live.
        idrPicture(depacketizer, ts = 100, startSeq = 1)
        val idr = nal(19, byteArrayOf(20, 21, 22, 23, 24, 25))
        // FU packets start with a type-49 indicator: byte0 = (49 << 1), byte1 = layer id/temp,
        // byte2 = FU header (S/E bits | fragment type); the body follows.
        val fuIndicator = byteArrayOf(((49 shl 1) and 0x7e).toByte(), 0x01)
        val start = fuIndicator + byteArrayOf(((19 or 0x80)).toByte()) + idr.copyOfRange(2, 4)
        val end = fuIndicator + byteArrayOf(((19 or 0x40)).toByte()) + idr.copyOfRange(4, idr.size)
        depacketizer.push(packet(5, 200, false, start))
        val output = depacketizer.push(packet(6, 200, true, end))
        val picture = (output as HevcDepacketizer.Output.Picture).picture
        // Cached parameter sets ride along; the reassembled IDR is the final unit.
        assertTrue(picture.nalUnits.last().contentEquals(idr))
    }

    @Test fun aggregationPacketCarriesMultipleUnits() {
        val depacketizer = HevcDepacketizer()
        val sps = nal(33, byteArrayOf(1))
        val pps = nal(34, byteArrayOf(2))
        val idr = nal(20, byteArrayOf(3, 4))
        fun u16bytes(unit: ByteArray): ByteArray =
            byteArrayOf((unit.size ushr 8).toByte(), unit.size.toByte()) + unit
        val ap = byteArrayOf(((48 shl 1) and 0x7e).toByte(), 0x01) + u16bytes(sps) + u16bytes(pps) + u16bytes(idr)
        val output = depacketizer.push(packet(1, 500, true, ap))
        val picture = (output as HevcDepacketizer.Output.Picture).picture
        assertTrue(picture.isKeyframe)
        assertEquals(3, picture.nalUnits.size)
    }
}
