// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package net.zzjin.luiginette.media

import java.io.IOException
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue

/** Receives one AAC-ELD leg using [MediaOffer.audioKeys]. [onPacket] runs on a serial audio worker. */
class AudioMediaPipeline(
    private val ports: MediaReply.Ports,
    audioKeys: MediaLegKeys,
    private val onPacket: (AacEldPacket) -> Unit,
    private val remoteAddress: InetAddress? = null,
    private val viewerSsrc: Long = 0,
    private val socketBinder: ((DatagramSocket) -> Unit)? = null,
) : AutoCloseable {
    constructor(ports: MediaReply.Ports, audioKeys: MediaLegKeys, onPacket: (AacEldPacket) -> Unit) :
        this(ports, audioKeys, onPacket, null, 0)

    // Preserve the replay window and outbound SRTCP index across restarts with the same offer.
    private val outbound = SrtpSession(SrtpSession.Direction.OUTBOUND, audioKeys.viewerToServer.bytes)
    private val inbound = SrtpSession(SrtpSession.Direction.INBOUND, audioKeys.serverToViewer.bytes)
    private var active: Leg? = null

    /** The bound UDP port, or zero while stopped. */
    val localPort: Int
        @Synchronized get() = active?.receiver?.localPort ?: 0

    /** The Mac sends to the negotiated port; a different local port would silently lose audio. */
    @Synchronized
    fun start(): Int {
        active?.let { return it.receiver.localPort }
        val leg = Leg()
        leg.receiver.start()
        active = leg
        leg.worker.start()
        leg.reporter?.start()
        return leg.receiver.localPort
    }

    /** Discards queued packets and stops all workers. Safe to call from [onPacket]. */
    fun stop() {
        val worker = synchronized(this) {
            val leg = active ?: return
            active = null
            leg.stopped = true
            leg.reporter?.interrupt()
            leg.receiver.stop()
            try {
                leg.reporter?.join()
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            leg.worker
        }
        if (worker !== Thread.currentThread()) {
            worker.interrupt()
            try {
                worker.join()
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    override fun close() = stop()

    private inner class Leg {
        // Twelve 10 ms frames bound the backlog while tolerating brief scheduler jitter.
        // UdpMediaReceiver already orders packets through RtpReorderBuffer before onRtp runs.
        private val packets = ArrayBlockingQueue<AacEldPacket>(12)
        @Volatile var stopped = false
        val worker = Thread(::deliver, "Luiginette-AudioMediaPipeline").apply { isDaemon = true }
        private val reports = AudioReceiverReports(viewerSsrc)
        private val retired = LinkedHashSet<Long>()
        private var mediaSsrc: Long? = null
        private var lastAuthenticAudioNanos: Long? = null
        private var rejectedSinceAuthentic = 0
        private var lastJumpRecovery: Long? = null
        val receiver = UdpMediaReceiver(
            bindPort = ports.audio,
            srtp = inbound,
            onRtp = ::enqueue,
            onRtcp = { reports.senderReport(it, System.nanoTime()) },
            onPacket = { packet, _, arrival ->
                if (packet.payloadType == AacEldPacket.PAYLOAD_TYPE) {
                    noteAuthentic(packet, arrival)
                    reports.received(packet)
                }
            },
            shouldRecoverJump = { ssrc, arrival ->
                if (ssrc != mediaSsrc) {
                    false
                } else {
                    val quiet = lastAuthenticAudioNanos?.let { arrival - it >= JUMP_SILENCE_NANOS } ?: false
                    val cooledDown = lastJumpRecovery?.let {
                        arrival - it >= JUMP_RECOVERY_INTERVAL_NANOS
                    } ?: true
                    val allow = (quiet || rejectedSinceAuthentic >= JUMP_REJECTIONS) && cooledDown
                    if (allow) lastJumpRecovery = arrival
                    allow
                }
            },
            onRtpAuthFailure = { ssrc ->
                if (ssrc == mediaSsrc) rejectedSinceAuthentic++
            },
            shouldDropSsrc = { ssrc -> ssrc in retired },
            socketBinder = socketBinder,
        )
        val reporter = remoteAddress?.takeIf { ports.audio != 0 }?.let { address ->
            Thread({ reportLoop(address) }, "Luiginette-AudioReports").apply { isDaemon = true }
        }

        private fun noteAuthentic(packet: RtpPacket, arrival: Long) {
            if (packet.ssrc in retired) return
            if (mediaSsrc != packet.ssrc) {
                mediaSsrc?.let { old ->
                    retired.add(old)
                    while (retired.size > MAX_RETIRED_SSRCS) retired.remove(retired.first())
                    inbound.removeStream(old.toInt())
                }
                mediaSsrc = packet.ssrc
            }
            lastAuthenticAudioNanos = arrival
            rejectedSinceAuthentic = 0
        }

        private fun reportLoop(address: InetAddress) {
            while (!stopped) {
                try {
                    val report = outbound.protectRtcp(reports.report(System.nanoTime()))
                    receiver.sendRtcp(report, address, ports.audio)
                } catch (_: IOException) {
                    // A lost report is replaced at the next interval.
                } catch (_: IllegalStateException) {
                    // The bound socket closed during shutdown.
                    return
                }
                try {
                    Thread.sleep(1_000)
                } catch (_: InterruptedException) {
                    return
                }
            }
        }

        private fun enqueue(packet: RtpPacket) {
            if (packet.ssrc != mediaSsrc) return
            val audio = try {
                AacEldPacket.parse(packet)
            } catch (_: IllegalArgumentException) {
                return
            }
            if (!packets.offer(audio)) {
                packets.poll()
                packets.offer(audio)
            }
        }

        private fun deliver() {
            while (!stopped) {
                try {
                    val packet = packets.take()
                    if (!stopped) onPacket(packet)
                } catch (_: InterruptedException) {
                    return
                } catch (_: RuntimeException) {
                    // A failed submission must not end the audio leg.
                }
            }
        }
    }

    private companion object {
        const val JUMP_SILENCE_NANOS = 500_000_000L
        const val JUMP_REJECTIONS = 4
        const val JUMP_RECOVERY_INTERVAL_NANOS = 50_000_000L
        const val MAX_RETIRED_SSRCS = 8
    }
}

/** The sound leg pairs each RR with one SDES chunk containing an empty CNAME. */
internal class AudioReceiverReports(private val viewerSsrc: Long) {
    private var mediaSsrc: Long? = null
    private var sequence = SequenceTracker()
    private var expectedBefore = 0L
    private var received = 0L
    private var reportedExpected = 0L
    private var reportedReceived = 0L
    private var senderTime = 0
    private var senderArrival: Long? = null

    @Synchronized
    fun received(packet: RtpPacket) {
        if (packet.payloadType != AacEldPacket.PAYLOAD_TYPE) return
        if (mediaSsrc != packet.ssrc) {
            expectedBefore += sequence.expected
            sequence = SequenceTracker()
            mediaSsrc = packet.ssrc
        }
        sequence.note(packet.sequence)
        received++
    }

    @Synchronized
    fun senderReport(packet: ByteArray, now: Long) {
        if (packet.size < 16 || (packet[1].toInt() and 0xff) != 200) return
        val ssrc = ByteBuffer.wrap(packet).getInt(4).toUInt().toLong()
        val active = mediaSsrc
        if (active != null && ssrc != active) return
        senderTime = ByteBuffer.wrap(packet).getInt(10) // Middle 32 bits of the NTP timestamp.
        senderArrival = now
    }

    @Synchronized
    fun report(now: Long): ByteArray {
        val media = mediaSsrc
        val bytes = ByteBuffer.allocate(if (media == null) 20 else 44)
        bytes.putInt(if (media == null) 0x80c90001.toInt() else 0x81c90007.toInt()).putInt(viewerSsrc.toInt())
        if (media != null) {
            val expected = expectedBefore + sequence.expected
            val interval = expected - reportedExpected
            val missing = (interval - (received - reportedReceived)).coerceAtLeast(0)
            val fraction = if (interval > 0) (missing * 256 / interval).coerceAtMost(255).toInt() else 0
            reportedExpected = expected
            reportedReceived = received
            val lost = (expected - received).coerceAtLeast(0).toInt() and 0x00ff_ffff
            val delay = senderArrival?.let {
                ((now - it) * (65_536.0 / 1_000_000_000)).toLong().coerceIn(0, 0xffff_ffffL)
            } ?: 0L
            bytes.putInt(media.toInt()).putInt((fraction shl 24) or lost)
                .putInt(sequence.extendedHighest.toInt()).putInt(0)
                .putInt(senderTime).putInt(delay.toInt())
        }
        return bytes.putInt(0x81ca0002.toInt()).putInt(viewerSsrc.toInt()).putInt(0x01000000).array()
    }
}
