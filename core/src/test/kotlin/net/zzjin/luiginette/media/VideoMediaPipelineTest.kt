// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Tests for the single-leg H.264 media pipeline.

package net.zzjin.luiginette.media

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoMediaPipelineTest {
    @Test fun pipelineBindsMacVideoPortAndDeliversAuthenticatedH264Pictures() {
        val master = ByteArray(46) { it.toByte() }
        val video = video(master)
        val reserved = DatagramSocket(0)
        val videoPort = reserved.localPort
        reserved.close()
        val senderSocket = DatagramSocket()
        val pictures = CopyOnWriteArrayList<H264Picture>()
        val losses = CopyOnWriteArrayList<Unit>()
        val delivered = CountDownLatch(1)
        val pipeline = VideoMediaPipeline(
            InetAddress.getLoopbackAddress(),
            MediaReply.Ports(audio = 0, video = videoPort, secondVideo = null, hdr = listOf(false)),
            video,
            onPicture = { pictures += it as H264Picture; delivered.countDown() },
            onLoss = { losses += Unit },
        )
        val sender = SrtpSession(SrtpSession.Direction.OUTBOUND, master)
        try {
            pipeline.start()
            assertEquals(videoPort, pipeline.localPort)
            val sps = byteArrayOf(0x67, 0x42, 0x00, 0x1f)
            val pps = byteArrayOf(0x68, 0xce.toByte(), 0x06, 0xe2.toByte())
            send(senderSocket, pipeline.localPort, sender.protect(rtp(1, timestamp = 100, marker = false, payload = sps)))
            send(senderSocket, pipeline.localPort, sender.protect(rtp(2, timestamp = 100, marker = false, payload = pps)))
            send(senderSocket, pipeline.localPort, sender.protect(rtp(3, timestamp = 100, marker = true, payload = byteArrayOf(0x65, 1, 2))))

            assertTrue(delivered.await(2, TimeUnit.SECONDS))
            assertEquals(1, pictures.size)
            assertEquals(0, losses.size)
            assertEquals(100L, pictures.single().unit.timestamp)
            assertTrue(pictures.single().unit.isKeyframe)
            val units = pictures.single().unit.nalUnits
            assertEquals(3, units.size)
            assertTrue(units[0].contentEquals(sps))
            assertTrue(units[1].contentEquals(pps))
            assertTrue(units[2].contentEquals(byteArrayOf(0x65, 1, 2)))
        } finally {
            pipeline.close()
            senderSocket.close()
        }
    }

    @Test fun pipelineSendsProtectedReceiverReportAndAcknowledgement() {
        val master = ByteArray(46) { (it * 3).toByte() }
        val video = video(master)
        val remote = DatagramSocket(0)
        remote.soTimeout = 2_000
        lateinit var pipeline: VideoMediaPipeline
        pipeline = VideoMediaPipeline(
            InetAddress.getLoopbackAddress(),
            MediaReply.Ports(0, remote.localPort, null, listOf(false)),
            video,
            onPicture = { pipeline.decoded(it); pipeline.decoded(it) },
            onLoss = {},
        )
        val sender = SrtpSession(SrtpSession.Direction.OUTBOUND, master)
        val feedback = SrtpSession(SrtpSession.Direction.INBOUND, master)
        try {
            pipeline.startReceiving(0)
            send(remote, pipeline.localPort, sender.protect(rtp(1, timestamp = 44, marker = false, payload = byteArrayOf(0x67, 0x42, 0x00, 0x1f))))
            send(remote, pipeline.localPort, sender.protect(rtp(2, timestamp = 44, marker = false, payload = byteArrayOf(0x68, 0xce.toByte(), 0x06, 0xe2.toByte()))))
            send(remote, pipeline.localPort, sender.protect(rtp(3, timestamp = 44, marker = true, payload = byteArrayOf(0x65, 1), wantsAcknowledgement = true)))

            // Feedback now also includes periodic RCTL reports and the once-a-second RR;
            // collect until both the receiver report and the picture acknowledgement arrive.
            val clear = mutableListOf<ByteArray>()
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(2_500)
            while (System.nanoTime() < deadline) {
                val packet = feedback.unprotectRtcp(receive(remote))
                clear += packet
                val hasAck = clear.any {
                    it.size >= 16 && it[1].toInt() and 0xff == 204 && ByteBuffer.wrap(it, 8, 4).int == 5
                }
                val hasRr = clear.any { it[1].toInt() and 0xff == 201 }
                if (hasAck && hasRr) break
            }
            assertTrue(clear.any { it[1].toInt() and 0xff == 201 })
            val acknowledgement = clear.single {
                it.size >= 16 && it[1].toInt() and 0xff == 204 && ByteBuffer.wrap(it, 8, 4).int == 5
            }
            assertEquals(44, ByteBuffer.wrap(acknowledgement, 12, 4).int)
        } finally {
            pipeline.close()
            remote.close()
        }
    }

    @Test fun pipelineReportsLossAndRequestsAKeyframe() {
        val master = ByteArray(46) { (it * 5).toByte() }
        val video = video(master)
        val remote = DatagramSocket(0)
        remote.soTimeout = 2_000
        val losses = CountDownLatch(1)
        val pipeline = VideoMediaPipeline(
            InetAddress.getLoopbackAddress(),
            MediaReply.Ports(0, remote.localPort, null, listOf(false)),
            video,
            onPicture = {},
            onLoss = { losses.countDown() },
        )
        val sender = SrtpSession(SrtpSession.Direction.OUTBOUND, master)
        val feedback = SrtpSession(SrtpSession.Direction.INBOUND, master)
        try {
            pipeline.startReceiving(0)
            send(remote, pipeline.localPort, sender.protect(rtp(1, timestamp = 1, marker = false, payload = byteArrayOf(0x67, 0x42, 0x00, 0x1f))))
            send(remote, pipeline.localPort, sender.protect(rtp(2, timestamp = 1, marker = false, payload = byteArrayOf(0x68, 0xce.toByte(), 0x06, 0xe2.toByte()))))
            send(remote, pipeline.localPort, sender.protect(rtp(3, timestamp = 1, marker = true, payload = byteArrayOf(0x65, 1))))
            send(remote, pipeline.localPort, sender.protect(rtp(5, timestamp = 2, marker = true, payload = byteArrayOf(0x41, 2))))

            assertTrue(losses.await(2, TimeUnit.SECONDS))
            val packets = mutableListOf<ByteArray>()
            var pli: ByteArray? = null
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(2_500)
            while (System.nanoTime() < deadline && pli == null) {
                val packet = feedback.unprotectRtcp(receive(remote))
                packets += packet
                pli = packets.firstOrNull { it[1].toInt() and 0xff == 206 }
            }
            pli = requireNotNull(pli) { "no PLI received in $packets" }
            assertEquals(video.ssrc.toInt(), ByteBuffer.wrap(pli, 4, 4).int)
            assertEquals(12, pli.size)
        } finally {
            pipeline.close()
            remote.close()
        }
    }

    @Test fun pipelineDropsForgedRtp() {
        val master = ByteArray(46) { (it * 9).toByte() }
        val video = video(master)
        val remote = DatagramSocket(0)
        val pictures = CopyOnWriteArrayList<MediaPicture>()
        val pipeline = VideoMediaPipeline(
            InetAddress.getLoopbackAddress(),
            MediaReply.Ports(0, remote.localPort, null, listOf(false)),
            video,
            onPicture = { pictures += it },
            onLoss = {},
        )
        val sender = SrtpSession(SrtpSession.Direction.OUTBOUND, master)
        try {
            pipeline.startReceiving(0)
            val forged = sender.protect(rtp(1, timestamp = 1, marker = true, payload = byteArrayOf(0x65, 1)))
                .also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 1).toByte() }
            send(remote, pipeline.localPort, forged)
            waitUntil(500) { pictures.isNotEmpty() }
            assertTrue(pictures.isEmpty())
        } finally {
            pipeline.close()
            remote.close()
        }
    }

    @Test fun occupiedPortFailsRatherThanListeningElsewhere() {
        DatagramSocket(0).use { socket ->
            VideoMediaPipeline(
                InetAddress.getLoopbackAddress(), MediaReply.Ports(0, socket.localPort, null, listOf(false)),
                video(ByteArray(46)), {},
            ).use { pipeline ->
                org.junit.Assert.assertThrows(java.net.SocketException::class.java) { pipeline.start() }
                assertEquals(0, pipeline.localPort)
            }
        }
    }

    @Test fun onlyDecodedCurrentPicturesEnableHevcRefreshAndDecoderLossForcesPli() {
        val master = ByteArray(46) { it.toByte() }
        val sender = SrtpSession(SrtpSession.Direction.OUTBOUND, master)
        val feedback = SrtpSession(SrtpSession.Direction.INBOUND, master)
        val pictures = java.util.concurrent.LinkedBlockingQueue<MediaPicture>()
        DatagramSocket(0).use { remote ->
            remote.soTimeout = 2000
            VideoMediaPipeline(
                InetAddress.getLoopbackAddress(), MediaReply.Ports(0, remote.localPort, null, listOf(false)),
                video(master).copy(codec = MediaVideoCodec.HEVC), { pictures.add(it) },
            ).use { pipeline ->
                pipeline.startReceiving(0)
                fun sendPicture(seq: Int, source: Int, key: Boolean) {
                    val payload = if (key) byteArrayOf(96, 1, 0, 2, 66, 1, 0, 2, 68, 1, 0, 2, 38, 1)
                        else byteArrayOf(2, 1, 1)
                    val packet = rtp(seq, seq, true, payload, source, true)
                    packet[1] = (128 or MediaVideoCodec.HEVC.payloadType).toByte()
                    send(remote, pipeline.localPort, sender.protect(packet))
                }
                fun nextFeedback(): ByteArray {
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
                    while (System.nanoTime() < deadline) {
                        val packet = feedback.unprotectRtcp(receive(remote))
                        if (packet[1].toInt() and 255 == 206 || packet.size == 16) return packet
                    }
                    error("No feedback")
                }
                sendPicture(1, 7, true)
                val old = requireNotNull(pictures.poll(2, TimeUnit.SECONDS))
                sendPicture(2, 8, true)
                val current = requireNotNull(pictures.poll(2, TimeUnit.SECONDS))
                sendPicture(3, 7, true)
                pipeline.decoded(old)
                pipeline.decoded(current)
                val ack = nextFeedback()
                assertEquals(0x80cc0003.toInt(), ByteBuffer.wrap(ack).int)
                assertEquals(2, ByteBuffer.wrap(ack).getInt(12))
                // No restart even after the server gap on a healthy, idle stream.
                val until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1300)
                while (System.nanoTime() < until) {
                    val packet = feedback.unprotectRtcp(receive(remote))
                    assertTrue(packet.size == 32 || packet.size == 44)
                }
                assertTrue(pictures.isEmpty())
                sendPicture(4, 8, false)
                val refresh = nextFeedback()
                org.junit.Assert.assertArrayEquals(ByteBuffer.allocate(16).putInt(0x82ce0003.toInt())
                    .putInt(0x01020304).putInt(8).putShort(1280).putShort(800).array(), refresh)
                pipeline.decoderLost()
                pipeline.decoded(current)
                val pli = nextFeedback()
                assertEquals(12, pli.size)
                assertEquals(0x81ce0002.toInt(), ByteBuffer.wrap(pli).int)
            }
        }
    }

    @Test fun keyframeDoesNotClearRefreshAckAndDecoderSkippedPrefersRefreshOverPli() {
        val master = ByteArray(46) { it.toByte() }
        val sender = SrtpSession(SrtpSession.Direction.OUTBOUND, master)
        val feedback = SrtpSession(SrtpSession.Direction.INBOUND, master)
        val pictures = java.util.concurrent.LinkedBlockingQueue<MediaPicture>()
        DatagramSocket(0).use { remote ->
            remote.soTimeout = 3_000
            VideoMediaPipeline(
                InetAddress.getLoopbackAddress(), MediaReply.Ports(0, remote.localPort, null, listOf(false)),
                video(master).copy(codec = MediaVideoCodec.HEVC), { pictures.add(it) },
            ).use { pipeline ->
                pipeline.startReceiving(0)
                fun sendKeyframe(seq: Int, timestamp: Int) {
                    val payload = byteArrayOf(96, 1, 0, 2, 66, 1, 0, 2, 68, 1, 0, 2, 38, 1)
                    val packet = rtp(seq, timestamp, true, payload, 0x0a0b_0c0d, true)
                    packet[1] = (128 or MediaVideoCodec.HEVC.payloadType).toByte()
                    send(remote, pipeline.localPort, sender.protect(packet))
                }
                fun nextRestartRequest(): ByteArray {
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
                    while (System.nanoTime() < deadline) {
                        val packet = feedback.unprotectRtcp(receive(remote))
                        if (packet[1].toInt() and 0xff == 206) return packet
                    }
                    error("No restart request")
                }
                sendKeyframe(1, 1)
                val first = requireNotNull(pictures.poll(2, TimeUnit.SECONDS))
                pipeline.decoded(first)
                val ackDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
                while (true) {
                    val packet = feedback.unprotectRtcp(receive(remote))
                    if (packet.size == 16 && (packet[1].toInt() and 0xff) == 204) break
                    if (System.nanoTime() >= ackDeadline) error("No acknowledgement")
                }
                // A later keyframe must not clear the refresh capability enabled by the ACK.
                sendKeyframe(2, 2)
                requireNotNull(pictures.poll(2, TimeUnit.SECONDS))
                Thread.sleep(1_150)
                pipeline.decoderSkipped()
                val refresh = nextRestartRequest()
                assertEquals(16, refresh.size)
                assertEquals(0x82ce0003.toInt(), ByteBuffer.wrap(refresh).int)
                pipeline.decoderLost()
                val pli = nextRestartRequest()
                assertEquals(12, pli.size)
                assertEquals(0x81ce0002.toInt(), ByteBuffer.wrap(pli).int)
            }
        }
    }

    @Test fun hevcOfferSwitchesDynamicallyToIncomingH264Packets() {
        val master = ByteArray(46) { (it * 7).toByte() }
        val sender = SrtpSession(SrtpSession.Direction.OUTBOUND, master)
        val pictures = java.util.concurrent.LinkedBlockingQueue<MediaPicture>()
        val stats = CopyOnWriteArrayList<MediaStatistics>()
        DatagramSocket(0).use { remote ->
            VideoMediaPipeline(
                InetAddress.getLoopbackAddress(),
                MediaReply.Ports(0, remote.localPort, null, listOf(false)),
                video(master).copy(codec = MediaVideoCodec.HEVC),
                onPicture = { pictures.add(it) },
                onStatistics = { stats += it },
            ).use { pipeline ->
                pipeline.startReceiving(0)
                // Send H.264 (PT 123) SPS/PPS/IDR into a pipeline opened with HEVC preference.
                val sps = byteArrayOf(0x67, 0x42, 0x00, 0x1f)
                val pps = byteArrayOf(0x68, 0xce.toByte(), 0x06, 0xe2.toByte())
                send(remote, pipeline.localPort, sender.protect(rtp(1, timestamp = 200, marker = false, payload = sps)))
                send(remote, pipeline.localPort, sender.protect(rtp(2, timestamp = 200, marker = false, payload = pps)))
                send(remote, pipeline.localPort, sender.protect(rtp(3, timestamp = 200, marker = true, payload = byteArrayOf(0x65, 1, 2))))
                val picture = requireNotNull(pictures.poll(2, TimeUnit.SECONDS))
                assertTrue(picture is H264Picture)
                val h264 = picture as H264Picture
                assertEquals(200L, h264.unit.timestamp)
                assertTrue(h264.unit.isKeyframe)
                waitUntil(1_500) { stats.any { it.videoCodec == "h264" } }
                assertTrue(stats.any { it.videoCodec == "h264" })
            }
        }
    }

    private fun video(master: ByteArray): MediaVideo = MediaVideo(
        ssrc = 0x0102_0304,
        keys = MediaLegKeys(MediaKey(master), MediaKey(master)),
        width = 1280,
        height = 800,
        codec = MediaVideoCodec.H264,
        tilesPerFrame = 1,
    )

    private fun rtp(
        sequence: Int,
        timestamp: Int,
        marker: Boolean,
        payload: ByteArray,
        ssrc: Int = 0x0a0b_0c0d,
        wantsAcknowledgement: Boolean = false,
    ): ByteArray {
        if (!wantsAcknowledgement) {
            return ByteBuffer.allocate(12 + payload.size)
                .put(0x80.toByte())
                .put((if (marker) 0x80 else 0).or(MediaVideoCodec.H264.payloadType).toByte())
                .putShort(sequence.toShort())
                .putInt(timestamp)
                .putInt(ssrc)
                .put(payload)
                .array()
        }
        return ByteBuffer.allocate(20 + payload.size)
            .put(0x90.toByte())
            .put((if (marker) 0x80 else 0).or(MediaVideoCodec.H264.payloadType).toByte())
            .putShort(sequence.toShort())
            .putInt(timestamp)
            .putInt(ssrc)
            .putShort(0x9311.toShort())
            .putShort(1)
            .putShort(1)
            .putShort(sequence.toShort())
            .put(payload)
            .array()
    }

    private fun send(socket: DatagramSocket, port: Int, bytes: ByteArray) {
        socket.send(DatagramPacket(bytes, bytes.size, InetAddress.getLoopbackAddress(), port))
    }

    private fun receive(socket: DatagramSocket): ByteArray {
        val bytes = ByteArray(1 shl 16)
        val packet = DatagramPacket(bytes, bytes.size)
        socket.receive(packet)
        return packet.data.copyOf(packet.length)
    }

    private fun waitUntil(timeoutMs: Long, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (!condition()) {
            if (System.nanoTime() >= deadline) return
            Thread.yield()
        }
    }
}
