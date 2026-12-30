// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Tests for the bounded High Performance UDP media receiver.

package net.zzjin.luiginette.media

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaReceiverTest {
    @Test fun reorderBufferEmitsContiguousPacketsAndClosesAGapAfterTheHold() {
        val buffer = RtpReorderBuffer(capacity = 8, holdMs = 15)
        val first = packet(10)
        val afterGap = packet(12)

        assertEquals(listOf(first), buffer.push(first, nowNanos = 0))
        assertTrue(buffer.push(afterGap, nowNanos = 1_000_000).isEmpty())
        assertTrue(buffer.release(nowNanos = 15_999_999).isEmpty())
        assertEquals(listOf(afterGap), buffer.release(nowNanos = 16_000_000))
    }

    @Test fun reorderBufferDrainsPacketsThatArriveOutOfOrder() {
        val buffer = RtpReorderBuffer(capacity = 8, holdMs = 15)
        val first = packet(10)
        val third = packet(12)
        val second = packet(11)

        assertEquals(listOf(first), buffer.push(first, nowNanos = 0))
        assertTrue(buffer.push(third, nowNanos = 1).isEmpty())
        assertEquals(listOf(second, third), buffer.push(second, nowNanos = 2))
    }

    @Test fun reorderBufferDropsPacketsThatArriveAfterTheirSequenceWasReleased() {
        val buffer = RtpReorderBuffer(capacity = 8, holdMs = 15)
        val first = packet(10)
        val third = packet(12)
        val lateSecond = packet(11)

        assertEquals(listOf(first), buffer.push(first, nowNanos = 0))
        assertTrue(buffer.push(third, nowNanos = 1).isEmpty())
        assertEquals(listOf(third), buffer.release(nowNanos = 15_000_001))
        assertTrue(buffer.push(lateSecond, nowNanos = 16_000_000).isEmpty())
    }

    @Test fun reorderBufferHandlesSequenceNumberWraparound() {
        val buffer = RtpReorderBuffer(capacity = 8, holdMs = 15)
        val last = packet(0xffff)
        val wrapped = packet(0)
        val afterWrapped = packet(1)

        assertEquals(listOf(last), buffer.push(last, nowNanos = 0))
        assertTrue(buffer.push(afterWrapped, nowNanos = 1).isEmpty())
        assertEquals(listOf(wrapped, afterWrapped), buffer.push(wrapped, nowNanos = 2))
    }

    @Test fun reorderBufferHoldsOutOfOrderStartupPacketsUntilStartupHold() {
        val buffer = RtpReorderBuffer(capacity = 8, holdMs = 15, startupHoldMs = 8)
        val first = packet(11)
        val lower = packet(10)

        assertTrue(buffer.push(first, nowNanos = 0).isEmpty())
        assertTrue(buffer.push(lower, nowNanos = 1_000_000).isEmpty())
        assertTrue(buffer.release(nowNanos = 7_999_999).isEmpty())
        assertEquals(listOf(lower, first), buffer.release(nowNanos = 8_000_000))
    }

    @Test fun reorderBufferResynchronisesAfterLargeReverseJumpOrSilence() {
        val buffer = RtpReorderBuffer(capacity = 8, holdMs = 15)
        val start = packet(5_000)
        val jumped = packet(100)
        assertEquals(listOf(start), buffer.push(start, nowNanos = 0))
        assertEquals(listOf(jumped), buffer.push(jumped, nowNanos = 1_000_000))
        assertEquals(listOf(packet(101)), buffer.push(packet(101), nowNanos = 1_000_001))

        val silent = RtpReorderBuffer(capacity = 8, holdMs = 15)
        val first = packet(10)
        val lateAfterSilence = packet(9)
        assertEquals(listOf(first), silent.push(first, nowNanos = 0))
        assertEquals(listOf(lateAfterSilence), silent.push(lateAfterSilence, nowNanos = 1_000_000_000))
        assertEquals(listOf(packet(10)), silent.push(packet(10), nowNanos = 1_000_000_001))
    }

    @Test fun reorderBufferFlushesAllHeldPacketsInOrder() {
        val buffer = RtpReorderBuffer(capacity = 8, holdMs = 15)
        assertEquals(listOf(packet(10)), buffer.push(packet(10), nowNanos = 0))
        assertTrue(buffer.push(packet(13), nowNanos = 1).isEmpty())
        assertTrue(buffer.push(packet(12), nowNanos = 2).isEmpty())
        assertEquals(listOf(packet(12), packet(13)), buffer.flushAll())
        assertEquals(listOf(packet(20)), buffer.push(packet(20), nowNanos = 3))
    }

    @Test fun udpReceiverAuthenticatesAndDeliversRtpAndRtcpOnItsLoopbackPort() {
        val master = ByteArray(46) { it.toByte() }
        val sender = SrtpSession(SrtpSession.Direction.OUTBOUND, master)
        val receiverSession = SrtpSession(SrtpSession.Direction.INBOUND, master)
        val rtpPackets = CopyOnWriteArrayList<RtpPacket>()
        val rtcpPackets = CopyOnWriteArrayList<ByteArray>()
        val delivered = CountDownLatch(2)
        val receiver = UdpMediaReceiver(
            bindPort = 0,
            srtp = receiverSession,
            onRtp = { rtpPackets += it; delivered.countDown() },
            onRtcp = { rtcpPackets += it; delivered.countDown() },
        )
        val senderSocket = DatagramSocket()
        try {
            receiver.start()
            assertTrue(receiver.localPort > 0)
            send(senderSocket, receiver.localPort, sender.protect(rtpBytes(4, byteArrayOf(1, 2, 3))))
            send(senderSocket, receiver.localPort, sender.protectRtcp(rtcpBytes(0xcafebabe.toInt())))

            assertTrue(delivered.await(2, TimeUnit.SECONDS))
            assertEquals(listOf(4), rtpPackets.map { it.sequence })
            assertEquals(1, rtcpPackets.size)
            assertArrayEquals(rtcpBytes(0xcafebabe.toInt()), rtcpPackets.single())
        } finally {
            receiver.close()
            senderSocket.close()
        }
    }

    @Test fun udpReceiverDropsForgedMalformedAndReplayedDatagrams() {
        val master = ByteArray(46) { (it * 7).toByte() }
        val sender = SrtpSession(SrtpSession.Direction.OUTBOUND, master)
        val receiverSession = SrtpSession(SrtpSession.Direction.INBOUND, master)
        val received = CopyOnWriteArrayList<RtpPacket>()
        val receiver = UdpMediaReceiver(0, receiverSession, { received += it }, {})
        val senderSocket = DatagramSocket()
        try {
            receiver.start()
            val protected = sender.protect(rtpBytes(1, byteArrayOf(9)))
            send(senderSocket, receiver.localPort, protected)
            send(senderSocket, receiver.localPort, protected)
            send(senderSocket, receiver.localPort, protected.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 1).toByte() })
            send(senderSocket, receiver.localPort, byteArrayOf(0x80.toByte(), 100))

            waitUntil(timeoutMs = 2_000) { received.size == 1 }
            assertEquals(listOf(1), received.map { it.sequence })
        } finally {
            receiver.close()
            senderSocket.close()
        }
    }

    private fun packet(sequence: Int): RtpPacket = RtpPacket(
        payloadType = 100,
        marker = false,
        sequence = sequence,
        timestamp = sequence.toLong(),
        ssrc = 7,
        wantsAcknowledgement = false,
        isRefresh = false,
        mediaControl = null,
        payload = byteArrayOf(sequence.toByte()),
    )

    private fun rtpBytes(sequence: Int, payload: ByteArray): ByteArray = ByteBuffer.allocate(12 + payload.size)
        .put(0x80.toByte())
        .put(100.toByte())
        .putShort(sequence.toShort())
        .putInt(1_000)
        .putInt(7)
        .put(payload)
        .array()

    private fun rtcpBytes(ssrc: Int): ByteArray = ByteBuffer.allocate(8)
        .put(0x80.toByte())
        .put(201.toByte())
        .putShort(1)
        .putInt(ssrc)
        .array()

    private fun send(socket: DatagramSocket, port: Int, bytes: ByteArray) {
        socket.send(DatagramPacket(bytes, bytes.size, InetAddress.getLoopbackAddress(), port))
    }

    private fun waitUntil(timeoutMs: Long, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (!condition()) {
            if (System.nanoTime() >= deadline) error("condition was not met before timeout")
            Thread.yield()
        }
    }
}
