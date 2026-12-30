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
    startupHoldMs: Long = DEFAULT_STARTUP_HOLD_MS,
) {
    private val capacity = capacity.also { require(it > 0) { "capacity must be positive" } }
    private val holdNanos = holdMs.also { require(it >= 0) { "holdMs must not be negative" } }
        .let { it * NANOS_PER_MILLISECOND }
    private val startupHoldNanos = startupHoldMs.also { require(it >= 0) { "startupHoldMs must not be negative" } }
        .let { it * NANOS_PER_MILLISECOND }
    private val streams = LinkedHashMap<Long, StreamState>()
    private var pendingCount = 0

    /** Adds [packet] and returns packets that are ready for decoding. [nowNanos] uses monotonic time. */
    @Synchronized
    fun push(packet: RtpPacket, nowNanos: Long): List<RtpPacket> {
        val ready = ArrayList<RtpPacket>()
        ready += releaseLocked(nowNanos)

        // A new SSRC starts a new stream: what the old stream held goes out in order.
        if (streams.isNotEmpty() && !streams.containsKey(packet.ssrc)) {
            ready += flushStreamsLocked()
        }
        val stream = streams.getOrPut(packet.ssrc) { StreamState() }

        if (!stream.initialised) {
            if (startupHoldNanos > 0) {
                if (!stream.initialising) {
                    stream.initialising = true
                    stream.origin = packet.sequence
                    stream.startupDeadlineNanos = nowNanos + startupHoldNanos
                }
                stream.lastArrivalNanos = nowNanos
                if (!stream.pending.containsKey(packet.sequence)) {
                    stream.pending[packet.sequence] = Pending(packet, nowNanos)
                    pendingCount++
                }
                if (pendingCount >= capacity) stream.startupDeadlineNanos = nowNanos
                ready += releaseLocked(nowNanos)
                return ready
            }
            stream.initialised = true
            stream.expected = nextSequence(packet.sequence)
            stream.lastArrivalNanos = nowNanos
            ready += packet
            return ready
        }

        val lastArrival = stream.lastArrivalNanos
        stream.lastArrivalNanos = nowNanos
        if (lastArrival != null && nowNanos >= lastArrival && nowNanos - lastArrival >= DISCONTINUITY_SILENCE_NANOS) {
            // The stream was silent long enough that a backwards-looking packet is a restart.
            ready += drainAllPending(stream)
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
                if (!stream.pending.containsKey(packet.sequence)) {
                    makeRoom(ready)
                    stream.pending[packet.sequence] = Pending(packet, nowNanos)
                    pendingCount++
                }
            }
            in SEQUENCE_HALF until (0x10000 - MAXIMUM_LATENESS) -> {
                // Further behind than any straggler can be: the sender jumped backwards, so
                // release what was held and resynchronise rather than stalling forever.
                ready += drainAllPending(stream)
                stream.expected = nextSequence(packet.sequence)
                ready += packet
            }
            else -> Unit // The packet is late by at most MAXIMUM_LATENESS; drop it.
        }

        ready += releaseLocked(nowNanos)
        return ready
    }

    /** Releases gaps whose oldest held packet has waited at least [holdMs] milliseconds. */
    @Synchronized
    fun release(nowNanos: Long): List<RtpPacket> = releaseLocked(nowNanos)

    /** Releases every held packet in stream order and forgets all stream state. */
    @Synchronized
    fun flushAll(): List<RtpPacket> {
        val ready = flushStreamsLocked()
        streams.clear()
        pendingCount = 0
        return ready
    }

    private fun flushStreamsLocked(): List<RtpPacket> {
        val ready = ArrayList<RtpPacket>()
        streams.values.forEach { stream -> ready += drainAllPending(stream) }
        streams.clear()
        pendingCount = 0
        return ready
    }

    private fun releaseLocked(nowNanos: Long): List<RtpPacket> {
        val ready = ArrayList<RtpPacket>()
        streams.values.forEach { stream ->
            if (!stream.initialised && stream.initialising && nowNanos >= stream.startupDeadlineNanos) {
                val first = stream.pending.values
                    .minByOrNull { signedDistance(stream.origin, it.packet.sequence) }
                if (first != null) {
                    stream.initialising = false
                    stream.initialised = true
                    stream.expected = first.packet.sequence
                    drainContiguous(stream, ready)
                }
            }
            if (!stream.initialised) return@forEach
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
            if (candidate.initialising) {
                val first = candidate.pending.values
                    .minByOrNull { signedDistance(candidate.origin, it.packet.sequence) } ?: return
                candidate.initialising = false
                candidate.initialised = true
                candidate.expected = first.packet.sequence
                drainContiguous(candidate, ready)
                continue
            }
            val first = candidate.pending.values.minBy { forwardDistance(candidate.expected, it.packet.sequence) }
            candidate.expected = first.packet.sequence
            drainContiguous(candidate, ready)
        }
    }

    private fun drainAllPending(stream: StreamState): List<RtpPacket> {
        if (stream.pending.isEmpty()) return emptyList()
        val sorted = if (stream.initialising || !stream.initialised) {
            stream.pending.values.sortedBy { signedDistance(stream.origin, it.packet.sequence) }
        } else {
            stream.pending.values.sortedBy { forwardDistance(stream.expected, it.packet.sequence) }
        }
        stream.pending.clear()
        pendingCount -= sorted.size
        return sorted.map { it.packet }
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
        var initialising = false
        var origin = 0
        var startupDeadlineNanos = 0L
        var expected = 0
        var lastArrivalNanos: Long? = null
        val pending = HashMap<Int, Pending>()
    }

    private data class Pending(val packet: RtpPacket, val receivedAtNanos: Long)

    private companion object {
        const val DEFAULT_CAPACITY = 4_096
        const val DEFAULT_HOLD_MS = 15L
        const val DEFAULT_STARTUP_HOLD_MS = 0L
        const val NANOS_PER_MILLISECOND = 1_000_000L
        const val SEQUENCE_HALF = 0x8000
        const val MAXIMUM_LATENESS = 2_048
        const val DISCONTINUITY_SILENCE_NANOS = 1_000_000_000L

        fun nextSequence(sequence: Int): Int = (sequence + 1) and 0xffff

        fun forwardDistance(from: Int, to: Int): Int = (to - from) and 0xffff

        fun signedDistance(from: Int, to: Int): Int {
            val raw = forwardDistance(from, to)
            return if (raw >= SEQUENCE_HALF) raw - 0x1_0000 else raw
        }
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
    /** Returns true for an already retired SSRC that can be dropped before authentication. */
    private val shouldDropSsrc: (Long) -> Boolean = { false },
    /** Optional hook to bind the UDP socket to a specific network before binding the port. */
    private val socketBinder: ((DatagramSocket) -> Unit)? = null,
    /** Requested socket receive buffer, reduced in eighths when the system refuses it. */
    private val receiveBufferBytes: Int = MAX_DATAGRAM_SIZE,
    /** Initial jitter hold for a new stream's first packets; zero preserves synchronous tests. */
    private val startupHoldMs: Long = 8L,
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
                socketBinder?.invoke(receiver)
                receiver.bind(InetSocketAddress(bindPort))
                receiver.soTimeout = RECEIVE_TIMEOUT_MS
                applyReceiveBuffer(receiver)
            } catch (error: RuntimeException) {
                receiver.close()
                throw error
            } catch (error: SocketException) {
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

    private fun applyReceiveBuffer(receiver: DatagramSocket) {
        var wanted = receiveBufferBytes.coerceAtLeast(MAX_DATAGRAM_SIZE)
        while (true) {
            val satisfied = try {
                receiver.receiveBufferSize = wanted
                receiver.receiveBufferSize >= wanted || wanted <= MAX_DATAGRAM_SIZE
            } catch (_: Exception) {
                wanted <= MAX_DATAGRAM_SIZE
            }
            if (satisfied) return
            val reduced = wanted - wanted / 8
            wanted = if (reduced <= MAX_DATAGRAM_SIZE) MAX_DATAGRAM_SIZE else reduced
        }
    }

    private fun receiveLoop(receiver: DatagramSocket) {
        val reorder = RtpReorderBuffer(startupHoldMs = startupHoldMs)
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
        if (((datagram[0].toInt() and 0xff) ushr 6) != 2) return
        try {
            if ((datagram[1].toInt() and 0xff) in RTCP_PAYLOAD_TYPE_RANGE) {
                val clear = srtp.unprotectRtcp(datagram)
                if (running) invokeRtcp(clear)
            } else {
                if (datagram.size < RTP_HEADER_LENGTH) return
                val arrival = System.nanoTime()
                val claimedSsrc = java.nio.ByteBuffer.wrap(datagram, 8, 4).int.toUInt().toLong()
                if (shouldDropSsrc(claimedSsrc)) return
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
        const val MAX_DATAGRAM_SIZE = 65_536
        const val MAX_PORT = 65_535
        const val RECEIVE_TIMEOUT_MS = 15
        const val RTCP_DEMULTIPLEX_HEADER_LENGTH = 8
        const val RTP_HEADER_LENGTH = 12
        const val THREAD_NAME = "Luiginette-UdpMediaReceiver"
        val RTCP_PAYLOAD_TYPE_RANGE = 192..223
    }
}
