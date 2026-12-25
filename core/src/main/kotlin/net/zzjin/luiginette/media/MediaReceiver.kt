// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin implementation of the bounded High Performance UDP media receiver.

package net.zzjin.luiginette.media

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketException
import java.net.SocketTimeoutException
/**
 * Releases RTP packets in sequence while waiting briefly for packets missing from a gap.
 *
 * Sequence numbers are tracked independently for each SSRC. The first packet for a stream is
 * released immediately; a later packet that leaves a gap is held for [holdMs] milliseconds. A
 * packet that arrives after its sequence has been released is discarded. [capacity] bounds the
 * total number of held packets across all SSRCs.
 */
class RtpReorderBuffer(
    capacity: Int = DEFAULT_CAPACITY,
    holdMs: Long = DEFAULT_HOLD_MS,
) {
    private val capacity = capacity.also { require(it > 0) { "capacity must be positive" } }
    private val holdNanos = holdMs.also { require(it >= 0) { "holdMs must not be negative" } }
        .let { it * NANOS_PER_MILLISECOND }
    private val streams = LinkedHashMap<Long, StreamState>()
    private var pendingCount = 0

    /** Adds [packet] and returns packets that are ready for decoding. [nowNanos] uses monotonic time. */
    @Synchronized
    fun push(packet: RtpPacket, nowNanos: Long): List<RtpPacket> {
        val ready = ArrayList<RtpPacket>()
        ready += releaseLocked(nowNanos)

        val stream = streams.getOrPut(packet.ssrc) { StreamState() }
        if (!stream.initialised) {
            stream.initialised = true
            stream.expected = nextSequence(packet.sequence)
            ready += packet
            return ready
        }

        when (forwardDistance(stream.expected, packet.sequence)) {
            0 -> {
                ready += packet
                stream.expected = nextSequence(stream.expected)
                drainContiguous(stream, ready)
            }
            in 1 until SEQUENCE_HALF -> {
                if (stream.pending.containsKey(packet.sequence)) return ready
                makeRoom(ready)
                stream.pending[packet.sequence] = Pending(packet, nowNanos)
                pendingCount++
            }
            else -> Unit // The packet is late, or exactly half a sequence space away.
        }

        ready += releaseLocked(nowNanos)
        return ready
    }

    /** Releases gaps whose oldest held packet has waited at least [holdMs] milliseconds. */
    @Synchronized
    fun release(nowNanos: Long): List<RtpPacket> = releaseLocked(nowNanos)

    private fun releaseLocked(nowNanos: Long): List<RtpPacket> {
        val ready = ArrayList<RtpPacket>()
        streams.values.forEach { stream ->
            while (stream.pending.isNotEmpty()) {
                val first = stream.pending.values.minBy { forwardDistance(stream.expected, it.packet.sequence) }
                if (!isDue(first.receivedAtNanos, nowNanos)) break
                stream.expected = first.packet.sequence
                drainContiguous(stream, ready)
            }
        }
        return ready
    }

    private fun makeRoom(ready: MutableList<RtpPacket>) {
        while (pendingCount >= capacity) {
            val candidate = streams.values
                .filter { it.pending.isNotEmpty() }
                .minByOrNull { stream ->
                    stream.pending.values.minOf { it.receivedAtNanos }
                } ?: return
            val first = candidate.pending.values.minBy { forwardDistance(candidate.expected, it.packet.sequence) }
            candidate.expected = first.packet.sequence
            drainContiguous(candidate, ready)
        }
    }

    private fun drainContiguous(stream: StreamState, ready: MutableList<RtpPacket>) {
        while (true) {
            val pending = stream.pending.remove(stream.expected) ?: break
            pendingCount--
            ready += pending.packet
            stream.expected = nextSequence(stream.expected)
        }
    }

    private fun isDue(receivedAtNanos: Long, nowNanos: Long): Boolean =
        nowNanos >= receivedAtNanos && nowNanos - receivedAtNanos >= holdNanos

    private class StreamState {
        var initialised = false
        var expected = 0
        val pending = HashMap<Int, Pending>()
    }

    private data class Pending(val packet: RtpPacket, val receivedAtNanos: Long)

    private companion object {
        const val DEFAULT_CAPACITY = 2_048
        const val DEFAULT_HOLD_MS = 15L
        const val NANOS_PER_MILLISECOND = 1_000_000L
        const val SEQUENCE_HALF = 0x8000

        fun nextSequence(sequence: Int): Int = (sequence + 1) and 0xffff

        fun forwardDistance(from: Int, to: Int): Int = (to - from) and 0xffff
    }
}

/**
 * Receives one SRTP media leg from UDP and invokes callbacks only for authenticated packets.
 *
 * The socket and callbacks run on a daemon worker thread. At most one mebibyte is copied for one
 * datagram, and malformed, unauthenticated or replayed datagrams are dropped without reaching a
 * callback. Calling [stop] closes the socket to interrupt a blocked receive and waits for the
 * worker to finish when called from another thread.
 */
class UdpMediaReceiver(
    private val bindPort: Int,
    private val srtp: SrtpSession,
    private val onRtp: (RtpPacket) -> Unit,
    private val onRtcp: (ByteArray) -> Unit,
    /** Authentic packets in arrival order, before reordering: (packet, datagram size, arrival nanos). */
    private val onPacket: (RtpPacket, Int, Long) -> Unit = { _, _, _ -> },
    /** Returns true when an RTP packet from [ssrc] may come from a sender that jumped ahead. */
    private val shouldRecoverJump: (ssrc: Long, arrivalNanos: Long) -> Boolean = { _, _ -> false },
    /** Called when an inbound RTP packet fails authentication or replay. */
    private val onRtpAuthFailure: (ssrc: Long) -> Unit = {},
) : AutoCloseable {
    private val lifecycle = Any()
    private var socket: DatagramSocket? = null
    private var worker: Thread? = null
    @Volatile private var running = false
    private var boundLocalPort = 0

    init {
        require(bindPort in 0..MAX_PORT) { "bindPort must be between 0 and 65535" }
    }

    /** The bound UDP port, or zero before [start] has bound the socket. */
    val localPort: Int
        get() = synchronized(lifecycle) { boundLocalPort }

    /** Starts receiving. Repeated calls while running have no effect. */
    fun start() {
        synchronized(lifecycle) {
            if (running) return
            val receiver = DatagramSocket(null)
            try {
                receiver.reuseAddress = true
                receiver.bind(InetSocketAddress(bindPort))
                receiver.soTimeout = RECEIVE_TIMEOUT_MS
                receiver.receiveBufferSize = MAX_DATAGRAM_SIZE
            } catch (error: RuntimeException) {
                receiver.close()
                throw error
            }
            socket = receiver
            boundLocalPort = receiver.localPort
            running = true
            worker = Thread({ receiveLoop(receiver) }, THREAD_NAME).also {
                it.isDaemon = true
                it.start()
            }
        }
    }

    /** Stops receiving and waits for the worker unless called by the worker itself. */
    fun stop() {
        val thread: Thread?
        synchronized(lifecycle) {
            if (!running && worker == null) return
            running = false
            socket?.close()
            thread = worker
        }
        if (thread != null && thread !== Thread.currentThread()) {
            try {
                thread.join()
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    /** Sends one already-protected RTCP packet from the bound port. */
    fun sendRtcp(packet: ByteArray, remote: java.net.InetAddress, remotePort: Int) {
        require(remotePort in 1..MAX_PORT) { "remotePort must be between 1 and 65535" }
        val sender = synchronized(lifecycle) {
            check(running && socket != null) { "receiver is not running" }
            socket!!
        }
        sender.send(DatagramPacket(packet, packet.size, remote, remotePort))
    }

    override fun close() = stop()

    private fun receiveLoop(receiver: DatagramSocket) {
        val reorder = RtpReorderBuffer()
        val bytes = ByteArray(MAX_DATAGRAM_SIZE)
        try {
            while (running && !receiver.isClosed) {
                deliver(reorder.release(System.nanoTime()))
                val datagram = DatagramPacket(bytes, bytes.size)
                try {
                    receiver.receive(datagram)
                } catch (_: SocketTimeoutException) {
                    continue
                } catch (_: SocketException) {
                    if (!running) break
                    continue
                }
                if (!running) break
                val received = datagram.data.copyOf(datagram.length)
                process(received, reorder)
            }
        } finally {
            synchronized(lifecycle) {
                if (socket === receiver) socket = null
                if (worker === Thread.currentThread()) {
                    worker = null
                    running = false
                }
            }
        }
    }

    private fun process(datagram: ByteArray, reorder: RtpReorderBuffer) {
        if (datagram.size < RTCP_DEMULTIPLEX_HEADER_LENGTH) return
        try {
            if ((datagram[1].toInt() and 0xff) in RTCP_PAYLOAD_TYPE_RANGE) {
                val clear = srtp.unprotectRtcp(datagram)
                if (running) invokeRtcp(clear)
            } else {
                val arrival = System.nanoTime()
                val claimedSsrc = if (datagram.size >= 12) {
                    java.nio.ByteBuffer.wrap(datagram, 8, 4).int.toUInt().toLong()
                } else -1L
                val clear = try {
                    if (claimedSsrc >= 0 && shouldRecoverJump(claimedSsrc, arrival)) {
                        srtp.unprotectAfterJump(datagram)
                    } else {
                        srtp.unprotect(datagram)
                    }
                } catch (error: SrtpSession.SrtpException) {
                    if (claimedSsrc >= 0 && (error.failure == SrtpSession.Failure.AUTHENTICATION ||
                            error.failure == SrtpSession.Failure.REPLAY)
                    ) {
                        runCatching { onRtpAuthFailure(claimedSsrc) }
                    }
                    throw error
                }
                val packet = RtpPacket.parse(clear)
                if (running) {
                    try {
                        onPacket(packet, clear.size, arrival)
                    } catch (_: RuntimeException) {
                        // A consumer cannot be allowed to terminate the media worker.
                    }
                    deliver(reorder.push(packet, arrival))
                }
            }
        } catch (_: RuntimeException) {
            // Authentication, replay, malformed input and callback failures do not stop reception.
        }
    }

    private fun deliver(packets: List<RtpPacket>) {
        packets.forEach { packet ->
            if (!running) return
            try {
                onRtp(packet)
            } catch (_: RuntimeException) {
                // A consumer cannot be allowed to terminate the media worker.
            }
        }
    }

    private fun invokeRtcp(packet: ByteArray) {
        try {
            onRtcp(packet)
        } catch (_: RuntimeException) {
            // A consumer cannot be allowed to terminate the media worker.
        }
    }

    private companion object {
        const val MAX_DATAGRAM_SIZE = 1 shl 20
        const val MAX_PORT = 65_535
        const val RECEIVE_TIMEOUT_MS = 15
        const val RTCP_DEMULTIPLEX_HEADER_LENGTH = 2
        const val THREAD_NAME = "Luiginette-UdpMediaReceiver"
        val RTCP_PAYLOAD_TYPE_RANGE = 192..223
    }
}
