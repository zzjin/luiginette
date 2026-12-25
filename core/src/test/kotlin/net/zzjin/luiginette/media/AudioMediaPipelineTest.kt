// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package net.zzjin.luiginette.media

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AudioMediaPipelineTest {
    private val loopback = InetAddress.getLoopbackAddress()
    private val offer = MediaNegotiation.parseOffer(MediaNegotiation.offer(1280, 800, 1))
    private val sender = SrtpSession(SrtpSession.Direction.OUTBOUND, offer.audioKeys.serverToViewer.bytes)
    private val received = LinkedBlockingQueue<AacEldPacket>()

    @Test fun bindsTheAudioPortAndDeliversOrderedAccessUnitsAcrossTimestampWrap() {
        DatagramSocket(0, loopback).use { socket ->
            val preferred = DatagramSocket(0).use { it.localPort }
            pipeline(preferred).use { audio ->
                assertEquals(0, audio.localPort)
                assertEquals(preferred, audio.start())
                assertEquals(preferred, audio.localPort)
                val first = protect(1, 0xffff_fe20L)
                val second = protect(2, 0)
                val third = protect(3, 480)
                socket.sendTo(preferred, first)
                socket.sendTo(preferred, third)
                socket.sendTo(preferred, second)
                assertPacket(1, 0xffff_fe20L)
                assertPacket(2, 0)
                assertPacket(3, 480)
            }
        }
    }

    @Test fun dropsBadTagsWrongPayloadTypesAndInvalidSizesWithoutStoppingReception() {
        DatagramSocket(0, loopback).use { socket ->
            pipeline(0).use { audio ->
                val port = audio.start()
                val forged = protect(2, 480)
                forged[forged.lastIndex] = (forged.last().toInt() xor 1).toByte()
                socket.sendTo(port, protect(1, 0))
                socket.sendTo(port, forged)
                socket.sendTo(port, protect(3, 960, type = 100))
                socket.sendTo(port, protect(4, 1440, payload = ByteArray(3)))
                socket.sendTo(port, protect(5, 1920, payload = ByteArray(AacEldPacket.MAX_PAYLOAD_BYTES + 1)))
                socket.sendTo(port, protect(6, 2400))
                assertPacket(1, 0)
                assertPacket(6, 2400)
            }
        }
    }

    @Test fun occupiedPortFailsAndRepeatedStopsReleaseTheSocket() {
        DatagramSocket(0).use { occupied ->
            val port = occupied.localPort
            pipeline(port).use { audio ->
                assertThrows(java.net.SocketException::class.java) { audio.start() }
                assertEquals(0, audio.localPort)
                occupied.close()
                assertEquals(port, audio.start())
                assertEquals(port, audio.localPort)
                assertEquals(port, audio.start())
                DatagramSocket().use { it.sendTo(port, protect(1, 0)) }
                assertPacket(1, 0)
                audio.stop()
                audio.stop()
                assertEquals(0, audio.localPort)
                DatagramSocket(port).close()
                DatagramSocket().use { it.sendTo(audio.start(), protect(2, 480)) }
                assertPacket(2, 480)
                audio.close()
                assertEquals(0, audio.localPort)
            }
        }
    }

    @Test fun soundReportsEchoNtpMiddleAndTrackIntervalLossAcrossWrap() {
        val reports = AudioReceiverReports(0x12345678)
        fun words(vararg values: Int) = ByteBuffer.allocate(values.size * 4).apply { values.forEach { putInt(it) } }.array()
        val description = words(0x81ca0002.toInt(), 0x12345678, 0x01000000)
        assertArrayEquals(words(0x80c90001.toInt(), 0x12345678) + description, reports.report(0))
        val packet = RtpPacket(101, false, 65535, 0, 7, false, false, null, byteArrayOf(0, 0x68, 0x34, 0))
        reports.received(packet)
        reports.received(packet.copy(sequence = 0, payloadType = 100))
        reports.received(packet.copy(sequence = 1))
        reports.senderReport(words(0x80c80006.toInt(), 7, 0x11223344, 0x55667788, 0, 0, 0), 1_000_000_000L)
        val first = reports.report(1_500_000_000L)
        assertArrayEquals(
            words(0x81c90007.toInt(), 0x12345678, 7, 0x55000001, 65537, 0, 0x33445566, 32768) + description,
            first,
        )
        val protected = SrtpSession(SrtpSession.Direction.OUTBOUND, offer.audioKeys.viewerToServer.bytes).protectRtcp(first)
        assertEquals(58, protected.size)
        val mac = SrtpSession(SrtpSession.Direction.INBOUND, offer.audioKeys.viewerToServer.bytes)
        assertArrayEquals(first, mac.unprotectRtcp(protected))
        reports.received(packet.copy(sequence = 2))
        assertEquals(1, ByteBuffer.wrap(reports.report(2_000_000_000L)).getInt(12))
    }

    @Test fun swiftSilenceAccessUnitReachesTheDecoderUnframed() {
        val silence = byteArrayOf(0, 0x68, 0x34, 0)
        pipeline(0).use { audio ->
            DatagramSocket().use { it.sendTo(audio.start(), protect(1, 0, payload = silence)) }
            assertArrayEquals(silence, received.poll(2, TimeUnit.SECONDS).accessUnit)
        }
    }

    private fun pipeline(port: Int) = AudioMediaPipeline(
        MediaReply.Ports(audio = port, video = 0, secondVideo = null, hdr = listOf(false)),
        offer.audioKeys,
    ) { received.add(it) }

    private fun protect(sequence: Int, timestamp: Long, type: Int = 101, payload: ByteArray = payload(sequence)): ByteArray {
        val rtp = ByteBuffer.allocate(12 + payload.size)
            .put(0x80.toByte())
            .put(type.toByte())
            .putShort(sequence.toShort())
            .putInt(timestamp.toInt())
            .putInt(7)
            .put(payload)
            .array()
        return sender.protect(rtp)
    }

    private fun DatagramSocket.sendTo(port: Int, bytes: ByteArray) {
        send(DatagramPacket(bytes, bytes.size, loopback, port))
    }

    private fun payload(sequence: Int) = byteArrayOf(sequence.toByte(), 2, 3, 4)

    private fun assertPacket(sequence: Int, timestamp: Long) {
        val packet = received.poll(2, TimeUnit.SECONDS) ?: error("Missing audio packet $sequence")
        assertEquals(timestamp, packet.timestamp)
        assertArrayEquals(payload(sequence), packet.accessUnit)
    }
}
