// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package net.zzjin.luiginette.media

import java.io.IOException
import java.lang.ref.WeakReference
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer

/** One video leg. The receiver, report timer and decoder share stream state under [lifecycle]. */
class VideoMediaPipeline(
    private val remoteAddress: InetAddress,
    private val ports: MediaReply.Ports,
    private val video: MediaVideo,
    private val onPicture: (MediaPicture) -> Unit,
    private val onLoss: () -> Unit = {},
    private val onStatistics: (MediaStatistics) -> Unit = {},
    private val socketBinder: ((DatagramSocket) -> Unit)? = null,
) : AutoCloseable {
    private val lifecycle = Any()
    private val outbound = SrtpSession(SrtpSession.Direction.OUTBOUND, video.keys.viewerToServer.bytes)
    private var inbound: SrtpSession? = null
    private var receiver: UdpMediaReceiver? = null
    private var ticker: Thread? = null
    private var h264 = H264Depacketizer()
    private var hevc = HevcDepacketizer()
    private var activeCodec: MediaVideoCodec = video.codec
    private val retired = LinkedHashSet<Long>()
    private var source: Long? = null
    private var restartPoint = 0L
    private var lastRequest: Long? = null
    private var lastAuthenticMedia: Long? = null
    private var lastAuthenticPacketNanos: Long? = null
    private var streamStartedAtNanos: Long? = null
    private var waitingForRestartSinceNanos: Long? = null
    private var keyframes = 0
    private var rejectedSinceAuthentic = 0
    private var lastJumpRecovery: Long? = null
    private val pending = ArrayDeque<WeakReference<MediaPicture>>()
    private var highestAcknowledgedTimestamp: Long? = null

    private val rateEpoch = System.nanoTime()
    private var rate = RateFeedback(rateEpoch)
    private var tracker = SequenceTracker()
    private var expectedBefore = 0L
    private var receivedCount = 0L
    private var bytesSinceStats = 0L
    private var picturesSinceStats = 0
    private var spoiledPicturesCount = 0L
    private var lastOrderedSequence: Int? = null
    private var expectedAtLastReport = 0L
    private var receivedAtLastReport = 0L
    private var lastSenderReportMiddle = 0
    private var lastSenderReportNanos: Long? = null

    init {
        require(ports.video in 1..65535) { "Missing or invalid video port" }
    }

    val localPort: Int
        get() = synchronized(lifecycle) { receiver?.localPort ?: 0 }

    /** The Mac sends to the negotiated port. A bind failure must reach the caller. */
    fun start() = startReceiving(ports.video)

    /** Loopback tests use a distinct port for the peer on the same host. */
    internal fun startReceiving(bindPort: Int) {
        synchronized(lifecycle) {
            if (receiver != null) return
            val inboundSession = SrtpSession(SrtpSession.Direction.INBOUND, video.keys.serverToViewer.bytes)
            lateinit var leg: UdpMediaReceiver
            leg = UdpMediaReceiver(
                bindPort = bindPort,
                srtp = inboundSession,
                onRtp = { receiveRtp(leg, it) },
                onRtcp = { synchronized(lifecycle) { if (receiver === leg) receiveRtcp(it) } },
                onPacket = { packet, size, arrival ->
                    synchronized(lifecycle) { if (receiver === leg) noteAuthentic(packet, size, arrival) }
                },
                shouldRecoverJump = { ssrc, arrival ->
                    synchronized(lifecycle) {
                        if (receiver !== leg || ssrc != source) return@synchronized false
                        val quiet = lastAuthenticMedia?.let { arrival - it >= JUMP_SILENCE_NANOS } ?: false
                        val cooledDown = lastJumpRecovery?.let { arrival - it >= JUMP_RECOVERY_INTERVAL_NANOS } ?: true
                        val allow = (quiet || rejectedSinceAuthentic >= JUMP_REJECTIONS) && cooledDown
                        if (allow) lastJumpRecovery = arrival
                        allow
                    }
                },
                onRtpAuthFailure = { ssrc ->
                    synchronized(lifecycle) {
                        if (receiver === leg && ssrc == source) rejectedSinceAuthentic++
                    }
                },
                shouldDropSsrc = { ssrc -> synchronized(lifecycle) { ssrc in retired } },
                socketBinder = socketBinder,
                receiveBufferBytes = 8 shl 20,
            )
            leg.start()
            inbound = inboundSession
            receiver = leg
            ticker = Thread({ tickLoop(leg) }, "Luiginette-RateReports").also {
                it.isDaemon = true
                it.start()
            }
        }
    }

    fun stop() {
        val leg: UdpMediaReceiver
        val tick: Thread?
        synchronized(lifecycle) {
            leg = receiver ?: return
            receiver = null
            inbound = null
            tick = ticker
            ticker = null
            source = null
            retired.clear()
            pending.clear()
            highestAcknowledgedTimestamp = null
            lastAuthenticMedia = null
            lastAuthenticPacketNanos = null
            streamStartedAtNanos = null
            waitingForRestartSinceNanos = null
            keyframes = 0
            rejectedSinceAuthentic = 0
            lastJumpRecovery = null
            rate = RateFeedback(rateEpoch)
            tracker = SequenceTracker()
            expectedBefore = 0
            receivedCount = 0
            expectedAtLastReport = 0
            receivedAtLastReport = 0
            spoiledPicturesCount = 0
            lastOrderedSequence = null
            lastSenderReportMiddle = 0
            lastSenderReportNanos = null
            bytesSinceStats = 0
            picturesSinceStats = 0
        }
        leg.stop()
        if (tick != null && tick !== Thread.currentThread()) {
            try {
                tick.join(250)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    override fun close() = stop()

    /** Report successful decoder output using the very picture delivered by [onPicture]. */
    fun decoded(picture: MediaPicture) {
        synchronized(lifecycle) {
            // Identity matters: timestamps can repeat after a reset. Never move the reference
            // backwards if the decoder reports an older output after a newer one.
            val index = pending.indexOfFirst { it.get() === picture }
            if (index >= 0) {
                repeat(index + 1) { pending.removeFirst() }
            }
            val active = source
            val pictureSsrc = when (picture) {
                is HevcPicture -> picture.ssrc
                is H264Picture -> picture.unit.ssrc
            }
            if (active == null || pictureSsrc != active) return
            val highest = highestAcknowledgedTimestamp
            if (highest != null) {
                val ahead = (picture.timestamp - highest) and 0xffff_ffffL
                if (ahead == 0L || ahead >= 0x8000_0000L) return
            }
            if (send(acknowledgement(picture.timestamp))) {
                highestAcknowledgedTimestamp = picture.timestamp
                if (picture.codec == MediaVideoCodec.HEVC) hevc.acceptsRefresh = true
            }
        }
    }

    /** The decoder no longer holds even acknowledged pictures. Only an intra picture can help. */
    fun decoderLost() {
        synchronized(lifecycle) {
            pending.clear()
            h264.requireKeyframe()
            hevc.requireKeyframe()
            lastRequest = null
            val now = System.nanoTime()
            if (waitingForRestartSinceNanos == null) waitingForRestartSinceNanos = now
            requestIfWaiting(now)
        }
    }

    /**
     * The decoder dropped an encoded picture before decoding it, but its earlier reference
     * pictures are intact. HEVC can restart from a lightweight refresh picture when one was
     * already acknowledged; H.264 still needs a keyframe.
     */
    fun decoderSkipped() {
        synchronized(lifecycle) {
            h264.requireKeyframe()
            hevc.requireRefreshOrKeyframe()
            lastRequest = null
            val now = System.nanoTime()
            if (waitingForRestartSinceNanos == null) waitingForRestartSinceNanos = now
            requestIfWaiting(now)
        }
    }

    private fun codecForPayloadType(payloadType: Int): MediaVideoCodec? = when (payloadType) {
        MediaVideoCodec.HEVC.payloadType -> MediaVideoCodec.HEVC
        MediaVideoCodec.H264.payloadType -> MediaVideoCodec.H264
        else -> null
    }

    private fun noteAuthentic(packet: RtpPacket, size: Int, arrival: Long) {
        val codec = codecForPayloadType(packet.payloadType) ?: return
        if (packet.ssrc in retired) return
        if (source != packet.ssrc) {
            source?.let { old ->
                retired.add(old)
                while (retired.size > MAX_RETIRED_SSRCS) retired.remove(retired.first())
                inbound?.removeStream(old.toInt())
                expectedBefore += tracker.expected.toLong()
            }
            source = packet.ssrc
            activeCodec = codec
            h264 = H264Depacketizer()
            hevc = HevcDepacketizer()
            pending.clear()
            highestAcknowledgedTimestamp = null
            spoiledPicturesCount = 0
            restartPoint = arrival
            streamStartedAtNanos = arrival
            waitingForRestartSinceNanos = arrival
            keyframes = 0
            lastRequest = null
            lastOrderedSequence = null
            tracker = SequenceTracker()
            lastSenderReportMiddle = 0
            lastSenderReportNanos = null
            rejectedSinceAuthentic = 0
        } else if (codec != activeCodec) {
            // Match Swift: the RTP payload type, not the offer, says which codec the Mac chose.
            activeCodec = codec
            h264 = H264Depacketizer()
            hevc = HevcDepacketizer()
            pending.clear()
        }
        lastAuthenticMedia = arrival
        lastAuthenticPacketNanos = arrival
        rejectedSinceAuthentic = 0
        receivedCount++
        bytesSinceStats += packet.payload.size.toLong()
        tracker.note(packet.sequence)
        val starts = packet.payload.firstOrNull()?.let { ReceiveBandwidthEstimator.startsProbe(it.toInt(), codec) } ?: false
        rate.received(packet.ssrc, packet.timestamp, arrival, size, packet.marker, starts)
    }

    private fun receiveRtp(leg: UdpMediaReceiver, packet: RtpPacket) {
        val picture = synchronized(lifecycle) {
            val codec = codecForPayloadType(packet.payloadType) ?: return
            if (receiver !== leg || packet.ssrc != source) return
            if (codec != activeCodec) {
                activeCodec = codec
                h264 = H264Depacketizer()
                hevc = HevcDepacketizer()
                pending.clear()
            }
            lastOrderedSequence?.let {
                val distance = (packet.sequence - it) and 0xffff
                if (distance in 2 until 0x8000) rate.lost(distance - 1)
            }
            lastOrderedSequence = packet.sequence
            val assembled = when (codec) {
                MediaVideoCodec.HEVC -> when (val output = hevc.push(packet)) {
                    is HevcDepacketizer.Output.Picture -> output.picture
                    HevcDepacketizer.Output.Loss -> null
                    HevcDepacketizer.Output.None -> return
                }
                MediaVideoCodec.H264 -> when (val output = h264.push(packet)) {
                    is H264Depacketizer.Output.Picture -> H264Picture(output.accessUnit)
                    H264Depacketizer.Output.Loss -> null
                    H264Depacketizer.Output.None -> return
                }
            }
            if (assembled == null) {
                spoiledPicturesCount++
                if (waitingForRestartSinceNanos == null) waitingForRestartSinceNanos = System.nanoTime()
                requestIfWaiting(System.nanoTime())
            } else {
                picturesSinceStats++
                waitingForRestartSinceNanos = null
                lastRequest = null
                if (assembled.isKeyframe || assembled.isRefresh) {
                    restartPoint = System.nanoTime()
                    pending.clear()
                    if (assembled.isKeyframe) {
                        keyframes++
                    }
                }
                // Register before the callback: output may arrive synchronously. Don't retain
                // encoded video if the consumer discards it without reporting an output.
                if (pending.size >= 128) pending.removeFirst()
                pending.addLast(WeakReference(assembled))
            }
            assembled
        }
        if (picture == null) onLoss() else onPicture(picture)
    }

    private fun send(packet: ByteArray): Boolean {
        val leg = receiver ?: return false
        return try {
            leg.sendRtcp(outbound.protectRtcp(packet), remoteAddress, ports.video)
            true
        } catch (_: IOException) {
            false
        } catch (_: RuntimeException) {
            false
        }
    }

    private fun receiveRtcp(packet: ByteArray) {
        if (packet.size < 8) return
        val now = System.nanoTime()
        lastAuthenticPacketNanos = now
        if ((packet[1].toInt() and 0xff) != 200 || packet.size < 16) return
        val report = ByteBuffer.wrap(packet)
        if (report.getInt(4).toUInt().toLong() != source) return
        lastSenderReportMiddle = report.getInt(10)
        lastSenderReportNanos = now
    }

    private fun requestIfWaiting(now: Long) {
        val media = source ?: return
        val waiting = when (activeCodec) {
            MediaVideoCodec.HEVC -> hevc.waitingForRestart
            MediaVideoCodec.H264 -> h264.waitingForKeyframe
        }
        if (!waiting || now - restartPoint < SERVER_GAP_NANOS) return
        lastRequest?.let { if (now - it < REPEAT_NANOS) return }
        lastRequest = now
        val useRefresh = activeCodec == MediaVideoCodec.HEVC && hevc.acceptsRefresh
        send(if (useRefresh) refreshPacket(media) else pictureLossPacket(media))
    }

    private fun tickLoop(leg: UdpMediaReceiver) {
        synchronized(lifecycle) {
            if (receiver === leg) send(emptyReceiverReportWithDescription())
        }
        var tick = 0
        while (true) {
            try {
                Thread.sleep(50)
            } catch (_: InterruptedException) {
                return
            }
            val statistics = synchronized(lifecycle) {
                if (receiver !== leg) return
                val now = System.nanoTime()
                rate.report(video.ssrc, now)?.let { send(it) }
                requestIfWaiting(now)
                if (++tick % 20 == 0) reportInterval(now) else null
            }
            if (statistics != null) onStatistics(statistics)
        }
    }

    private fun reportInterval(now: Long): MediaStatistics {
        val expected = expectedBefore + tracker.expected.toLong()
        val interval = expected - expectedAtLastReport
        val receivedInterval = receivedCount - receivedAtLastReport
        val lost = (interval - receivedInterval).coerceAtLeast(0L)
        val loss = if (interval > 0L) lost.toDouble() / interval else 0.0
        expectedAtLastReport = expected
        receivedAtLastReport = receivedCount
        val media = source
        if (media == null) {
            send(emptyReceiverReportWithDescription())
        } else {
            val fraction = (loss * 256).toInt().coerceIn(0, 255)
            val cumulative = (expected - receivedCount).coerceIn(0L, 0x7fffffL)
            val delay = lastSenderReportNanos?.let {
                ((now - it).coerceAtLeast(0) * 65536.0 / 1e9).toLong().coerceAtMost(0xffff_ffffL)
            } ?: 0L
            send(ByteBuffer.allocate(44).apply {
                putInt(0x81c90007.toInt()) // receiver report, one block
                putInt(video.ssrc.toInt())
                putInt(media.toInt())
                putInt((fraction shl 24) or (cumulative.toInt() and 0xffffff))
                putInt(tracker.extendedHighest.toInt())
                putInt(0) // interarrival jitter
                putInt(lastSenderReportMiddle)
                putInt(delay.toInt())
                putInt(0x81ca0002.toInt()) // source description with an empty CNAME
                putInt(video.ssrc.toInt())
                putInt(0x01000000)
            }.array())
        }
        val statistics = MediaStatistics(
            framesPerSecond = picturesSinceStats.toDouble(),
            bitrateBitsPerSecond = bytesSinceStats * 8.0,
            packetLoss = loss.coerceIn(0.0, 1.0),
            videoCodec = if (activeCodec == MediaVideoCodec.HEVC) "hevc" else "h264",
            totalExpectedPackets = expected,
            totalReceivedPackets = receivedCount,
            keyframes = keyframes,
            streamStartedAtNanos = streamStartedAtNanos,
            lastAuthenticPacketNanos = lastAuthenticPacketNanos,
            waitingForRestartSinceNanos = waitingForRestartSinceNanos,
            spoiledPictures = spoiledPicturesCount,
        )
        bytesSinceStats = 0
        picturesSinceStats = 0
        return statistics
    }

    private fun emptyReceiverReportWithDescription(): ByteArray = ByteBuffer.allocate(20)
        .putInt(0x80c90001.toInt())
        .putInt(video.ssrc.toInt())
        .putInt(0x81ca0002.toInt())
        .putInt(video.ssrc.toInt())
        .putInt(0x01000000)
        .array()

    private fun acknowledgement(timestamp: Long): ByteArray = ByteBuffer.allocate(16)
        .putInt(0x80cc0003.toInt()).putInt(video.ssrc.toInt()).putInt(5).putInt(timestamp.toInt()).array()

    private fun pictureLossPacket(media: Long): ByteArray = ByteBuffer.allocate(12)
        .putInt(0x81ce0002.toInt()).putInt(video.ssrc.toInt()).putInt(media.toInt()).array()

    private fun refreshPacket(media: Long): ByteArray = ByteBuffer.allocate(16)
        .putInt(0x82ce0003.toInt()).putInt(video.ssrc.toInt()).putInt(media.toInt())
        .putShort(video.width.toShort()).putShort(video.height.toShort()).array()

    private companion object {
        const val SERVER_GAP_NANOS = 1_050_000_000L
        const val REPEAT_NANOS = 500_000_000L
        const val JUMP_SILENCE_NANOS = 500_000_000L
        const val JUMP_REJECTIONS = 4
        const val JUMP_RECOVERY_INTERVAL_NANOS = 50_000_000L
        const val MAX_RETIRED_SSRCS = 8
    }
}
