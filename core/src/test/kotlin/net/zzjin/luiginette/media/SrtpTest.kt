// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Independent RFC 3711 / RFC 6188 vectors for SrtpSession.

package net.zzjin.luiginette.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class SrtpTest {
    private val master = ByteArray(46) { it.toByte() }

    @Test fun rtpOutputMatchesAnIndependentImplementation() {
        val clear = rtp(sequence = 1, payload = ByteArray(20) { (it * 3).toByte() })
        val expected = referenceRtp(clear, 0)
        val actual = SrtpSession(SrtpSession.Direction.OUTBOUND, master).protect(clear)
        assertArrayEquals(expected, actual)
    }

    @Test fun independentRtpVectorDecryptsAndAuthenticates() {
        val clear = rtp(sequence = 77, payload = ByteArray(31) { (it xor 0x55).toByte() })
        val protected = referenceRtp(clear, 0)
        assertArrayEquals(clear, SrtpSession(SrtpSession.Direction.INBOUND, master).unprotect(protected))
    }

    @Test fun rtpRoundTripUsesIndependentStatePerSsrcAndAcrossRollover() {
        val sender = SrtpSession(SrtpSession.Direction.OUTBOUND, master)
        val receiver = SrtpSession(SrtpSession.Direction.INBOUND, master)
        var sequence = 65_530
        repeat(12) {
            val clear = rtp(sequence = sequence, ssrc = if (it % 2 == 0) 1 else 2, payload = byteArrayOf(it.toByte()))
            assertArrayEquals(clear, receiver.unprotect(sender.protect(clear)))
            sequence = (sequence + 1) and 0xffff
        }
        val wrapped = rtp(sequence = 6, ssrc = 1, payload = byteArrayOf(42))
        assertArrayEquals(referenceRtp(wrapped, 1), sender.protect(wrapped))
    }

    @Test fun forgedRtpDoesNotAdvanceReplayState() {
        val sender = SrtpSession(SrtpSession.Direction.OUTBOUND, master)
        val receiver = SrtpSession(SrtpSession.Direction.INBOUND, master)
        val first = sender.protect(rtp(10))
        assertArrayEquals(rtp(10), receiver.unprotect(first))
        assertThrows(SrtpSession.SrtpException::class.java) { receiver.unprotect(first) }
        val second = sender.protect(rtp(11))
        val forged = second.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 1).toByte() }
        val error = assertThrows(SrtpSession.SrtpException::class.java) { receiver.unprotect(forged) }
        assertEquals(SrtpSession.Failure.AUTHENTICATION, error.failure)
        assertArrayEquals(rtp(11), receiver.unprotect(second))
    }

    @Test fun rtpReplayWindowAcceptsLatePacketsOnlyInsideWindow() {
        val sender = SrtpSession(SrtpSession.Direction.OUTBOUND, master)
        val receiver = SrtpSession(SrtpSession.Direction.INBOUND, master, replayWindow = 64)
        val packets = (0..100).map { sender.protect(rtp(it)) }
        receiver.unprotect(packets[0])
        receiver.unprotect(packets[100])
        assertArrayEquals(rtp(50), receiver.unprotect(packets[50]))
        val error = assertThrows(SrtpSession.SrtpException::class.java) { receiver.unprotect(packets[0]) }
        assertEquals(SrtpSession.Failure.REPLAY, error.failure)
    }

    @Test fun rtcpOutputMatchesAnIndependentImplementation() {
        val clear = rtcp(ssrc = 0x01020304, body = ByteArray(20) { it.toByte() })
        val expected = referenceRtcp(clear, 0)
        val actual = SrtpSession(SrtpSession.Direction.OUTBOUND, master).protectRtcp(clear)
        assertArrayEquals(expected, actual)
    }

    @Test fun independentRtcpVectorDecryptsAndReplayIsRejected() {
        val clear = rtcp(ssrc = 0x01020304, body = ByteArray(20) { it.toByte() })
        val protected = referenceRtcp(clear, 7)
        val receiver = SrtpSession(SrtpSession.Direction.INBOUND, master)
        assertArrayEquals(clear, receiver.unprotectRtcp(protected))
        val error = assertThrows(SrtpSession.SrtpException::class.java) { receiver.unprotectRtcp(protected) }
        assertEquals(SrtpSession.Failure.REPLAY, error.failure)
    }

    @Test fun invalidInputsAndDirectionsFailWithoutLeakingMaterial() {
        assertThrows(IllegalArgumentException::class.java) {
            SrtpSession(SrtpSession.Direction.INBOUND, ByteArray(45))
        }
        val inbound = SrtpSession(SrtpSession.Direction.INBOUND, master)
        val outbound = SrtpSession(SrtpSession.Direction.OUTBOUND, master)
        assertThrows(SrtpSession.SrtpException::class.java) { inbound.protect(rtp(1)) }
        assertThrows(SrtpSession.SrtpException::class.java) { outbound.unprotect(ByteArray(22)) }
        assertThrows(SrtpSession.SrtpException::class.java) { inbound.unprotect(ByteArray(22)) }
        assertThrows(SrtpSession.SrtpException::class.java) { inbound.unprotectRtcp(ByteArray(21)) }
    }

    @Test fun removingAStreamForgetsRtpAndRtcpReplayState() {
        val sender = SrtpSession(SrtpSession.Direction.OUTBOUND, master)
        val receiver = SrtpSession(SrtpSession.Direction.INBOUND, master)
        val rtp = sender.protect(rtp(5, ssrc = 9))
        val rtcp = sender.protectRtcp(rtcp(9, ByteArray(0)))
        receiver.unprotect(rtp)
        receiver.unprotectRtcp(rtcp)
        assertThrows(SrtpSession.SrtpException::class.java) { receiver.unprotect(rtp) }
        assertThrows(SrtpSession.SrtpException::class.java) { receiver.unprotectRtcp(rtcp) }
        receiver.removeStream(9)
        assertArrayEquals(devRtp(5, 9), receiver.unprotect(rtp))
        assertArrayEquals(rtcp(9, ByteArray(0)), receiver.unprotectRtcp(rtcp))
    }

    @Test fun unprotectAfterJumpRecoversRolloverWithoutCorruptingStateOnFailure() {
        val sender = SrtpSession(SrtpSession.Direction.OUTBOUND, master)
        val receiver = SrtpSession(SrtpSession.Direction.INBOUND, master)
        val first = sender.protect(rtp(10, ssrc = 7))
        receiver.unprotect(first)
        // Produce a packet two rollovers ahead (ROC = 2, seq = 5).
        val jumpedClear = rtp(sequence = 5, ssrc = 7, payload = byteArrayOf(0x11, 0x22, 0x33))
        val jumped = referenceRtp(jumpedClear, 2)
        assertThrows(SrtpSession.SrtpException::class.java) { receiver.unprotect(jumped) }
        val tampered = jumped.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0xff).toByte() }
        assertThrows(SrtpSession.SrtpException::class.java) { receiver.unprotectAfterJump(tampered, 4) }
        // Stream state was not mutated by the failed jump recovery.
        val nextClear = rtp(sequence = 11, ssrc = 7, payload = byteArrayOf(0x44))
        assertArrayEquals(nextClear, receiver.unprotect(sender.protect(nextClear)))
        // Valid jumped packet authenticates and advances stream state to ROC = 2.
        assertArrayEquals(jumpedClear, receiver.unprotectAfterJump(jumped, 4))
        val afterJumpClear = rtp(sequence = 6, ssrc = 7, payload = byteArrayOf(0x55))
        assertArrayEquals(afterJumpClear, receiver.unprotect(referenceRtp(afterJumpClear, 2)))
    }

    @Test fun inboundEarlyHighSequenceJumpStaysInRocZero() {
        val receiver = SrtpSession(SrtpSession.Direction.INBOUND, master)
        val first = rtp(sequence = 100, payload = byteArrayOf(0x01, 0x02))
        val jumped = rtp(sequence = 40_000, payload = byteArrayOf(0x03, 0x04))
        assertArrayEquals(first, receiver.unprotect(referenceRtp(first, 0)))
        assertArrayEquals(jumped, receiver.unprotect(referenceRtp(jumped, 0)))
    }

    @Test fun outboundProtectRejectsRepeatedSequence() {
        val sender = SrtpSession(SrtpSession.Direction.OUTBOUND, master)
        val packet = rtp(sequence = 12, payload = byteArrayOf(0x55))
        sender.protect(packet)
        val error = assertThrows(SrtpSession.SrtpException::class.java) { sender.protect(packet) }
        assertEquals(SrtpSession.Failure.REPLAY, error.failure)
        val next = rtp(sequence = 13, payload = byteArrayOf(0x66))
        assertArrayEquals(referenceRtp(next, 0), sender.protect(next))
    }

    @Test fun replayedRtpAndUnencryptedRtcpFailFastWithoutPollutingState() {
        val sender = SrtpSession(SrtpSession.Direction.OUTBOUND, master)
        val receiver = SrtpSession(SrtpSession.Direction.INBOUND, master)
        val ssrc = 0x11111111
        val first = sender.protect(rtp(sequence = 20, ssrc = ssrc, payload = byteArrayOf(0x11)))
        assertArrayEquals(rtp(20, ssrc, byteArrayOf(0x11)), receiver.unprotect(first))
        val replay = assertThrows(SrtpSession.SrtpException::class.java) { receiver.unprotect(first) }
        assertEquals(SrtpSession.Failure.REPLAY, replay.failure)
        val forgedReplay = first.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 1).toByte() }
        val tampered = assertThrows(SrtpSession.SrtpException::class.java) { receiver.unprotect(forgedReplay) }
        assertEquals(SrtpSession.Failure.REPLAY, tampered.failure)
        val second = sender.protect(rtp(sequence = 21, ssrc = ssrc, payload = byteArrayOf(0x22)))
        assertArrayEquals(rtp(21, ssrc, byteArrayOf(0x22)), receiver.unprotect(second))

        val rtcpSsrc = 0x22222222
        val rtcpClear = rtcp(ssrc = rtcpSsrc, body = ByteArray(4) { 1.toByte() })
        val validRtcp = referenceRtcp(rtcpClear, 0)
        val unencrypted = validRtcp.copyOf().also {
            val trailerOffset = it.size - 10 - 4
            it[trailerOffset] = (it[trailerOffset].toInt() and 0x7f).toByte()
        }
        val ebit = assertThrows(SrtpSession.SrtpException::class.java) { receiver.unprotectRtcp(unencrypted) }
        assertEquals(SrtpSession.Failure.INVALID_PACKET, ebit.failure)
        assertArrayEquals(rtcpClear, receiver.unprotectRtcp(validRtcp))
    }

    private fun referenceRtp(packet: ByteArray, roc: Long): ByteArray {
        val key = derive(0, 32)
        val auth = derive(1, 20)
        val salt = derive(2, 14)
        val sequence = u16(packet, 2)
        val ssrc = u32(packet, 8)
        val index = (roc shl 16) or sequence.toLong()
        val headerLength = 12 + (packet[0].toInt() and 0x0f) * 4
        val clear = packet.copyOf()
        crypt(clear, headerLength, clear.size - headerLength, key, salt, ssrc, index)
        return clear + hmac(auth, clear + intBytes(roc.toInt())).copyOf(10)
    }

    private fun referenceRtcp(packet: ByteArray, index: Int): ByteArray {
        val key = derive(3, 32)
        val auth = derive(4, 20)
        val salt = derive(5, 14)
        val ssrc = u32(packet, 4)
        val clear = packet.copyOf()
        crypt(clear, 8, clear.size - 8, key, salt, ssrc, index.toLong())
        val authenticated = clear + intBytes(0x80000000.toInt() or index)
        return authenticated + hmac(auth, authenticated).copyOf(10)
    }

    private fun derive(label: Int, length: Int): ByteArray {
        val key = master.copyOfRange(0, 32)
        val salt = master.copyOfRange(32, 46)
        salt[7] = (salt[7].toInt() xor label).toByte()
        return aesCtr(key, salt + byteArrayOf(0, 0), length)
    }

    private fun crypt(packet: ByteArray, offset: Int, length: Int, key: ByteArray, salt: ByteArray, ssrc: Int, index: Long) {
        val iv = salt.copyOf() + byteArrayOf(0, 0)
        val ssrcBytes = intBytes(ssrc)
        for (i in 0 until 4) iv[4 + i] = (iv[4 + i].toInt() xor ssrcBytes[i].toInt()).toByte()
        val indexBytes = ByteBuffer.allocate(8).putLong(index).array()
        for (i in 0 until 6) iv[13 - i] = (iv[13 - i].toInt() xor indexBytes[7 - i].toInt()).toByte()
        val stream = aesCtr(key, iv, length)
        for (i in 0 until length) packet[offset + i] = (packet[offset + i].toInt() xor stream[i].toInt()).toByte()
    }

    private fun aesCtr(key: ByteArray, iv: ByteArray, length: Int): ByteArray {
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(ByteArray(length))
    }

    private fun hmac(key: ByteArray, input: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(key, "HmacSHA1"))
        return mac.doFinal(input)
    }

    private fun rtp(sequence: Int, ssrc: Int = 0xcafebabe.toInt(), payload: ByteArray = ByteArray(8)): ByteArray {
        val packet = ByteBuffer.allocate(12 + payload.size)
            .put(0x80.toByte()).put(100.toByte()).putShort(sequence.toShort()).putInt(1000).putInt(ssrc).put(payload)
        return packet.array()
    }

    private fun devRtp(sequence: Int, ssrc: Int): ByteArray = rtp(sequence, ssrc)

    private fun rtcp(ssrc: Int, body: ByteArray): ByteArray {
        require(body.size % 4 == 0)
        return ByteBuffer.allocate(8 + body.size).put(0x80.toByte()).put(201.toByte())
            .putShort(((8 + body.size) / 4 - 1).toShort()).putInt(ssrc).put(body).array()
    }

    private fun u16(bytes: ByteArray, offset: Int): Int = ((bytes[offset].toInt() and 0xff) shl 8) or (bytes[offset + 1].toInt() and 0xff)
    private fun u32(bytes: ByteArray, offset: Int): Int = ByteBuffer.wrap(bytes, offset, 4).int
    private fun intBytes(value: Int): ByteArray = ByteBuffer.allocate(4).putInt(value).array()
}
