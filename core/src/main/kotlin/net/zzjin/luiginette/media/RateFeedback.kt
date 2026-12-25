// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's ReceiveBandwidthEstimator, RateFeedback and SequenceTracker
// (ARDProtocol). The Mac's encoder is steered only by these reports, so they are ported faithfully
// rather than approximated.

package net.zzjin.luiginette.media

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The bandwidth estimate Apple's viewer reports in the RCTL rate report. */
class ReceiveBandwidthEstimator {
    enum class State(val raw: Int) {
        INITIALIZED(0), STABLE(1), TRENDING_UP(2), TRENDING_DOWN(3), JUMPED_UP(4), JUMPED_DOWN(5), NO_SAMPLE(6)
    }

    var estimateBps: Double = 0.0
        private set
    var state: State = State.INITIALIZED
        private set

    private var isInitialized = false
    private var trainTimestamp = 0
    private var trainFirstArrival = 0.0
    private var trainLastArrival = 0.0
    private var trainBytes = 0
    private var trainPackets = 0
    private var divergeCount = 0
    private var divergeSum = 0.0
    private var divergeStart = 0.0
    private var lastProbeEnd = 0.0
    private var isProbing = false
    private var probeTimestamp = 0

    /** RCTL bytes 18-19: kbps rounded down to a multiple of 8, plus one when stable. */
    val rctlKbps: Int
        get() {
            val bps = minOf(estimateBps, 4294967295.0).toLong()
            if (bps == 0L) return 0
            val kbps = (bps / 1000 and 0x7fff8L) + if (state == State.STABLE) 1 else 0
            return minOf(kbps, 0xffffL).toInt()
        }

    fun notePacket(arrivalSeconds: Double, rtpTimestamp: Int, sizeBytes: Int, marker: Boolean, startsProbe: Boolean) {
        if (arrivalSeconds - lastProbeEnd < PROBING_INTERVAL_SECONDS) return
        val inTrain: Boolean
        if (startsProbe) {
            probeTimestamp = rtpTimestamp
            isProbing = true
            inTrain = true
        } else if (rtpTimestamp == probeTimestamp) {
            isProbing = true
            inTrain = true
        } else if (isProbing) {
            isProbing = false
            probeTimestamp = 0
            inTrain = false
        } else {
            return
        }
        calculate(arrivalSeconds, rtpTimestamp, sizeBytes, inTrain, marker)
        if (marker || !isProbing) lastProbeEnd = arrivalSeconds
    }

    fun calculate(time: Double, rtpTimestamp: Int, sizeBytes: Int, inTrain: Boolean, endOfFrame: Boolean) {
        if (!isInitialized) {
            isInitialized = true
            trainTimestamp = if (inTrain) rtpTimestamp - 1 else rtpTimestamp
            divergeStart = time
            divergeCount = 0
        }
        data class Sample(val bps: Double, val bytes: Int, val packets: Int)
        fun completedTrain(): Sample? {
            if (trainBytes <= MINIMUM_TRAIN_BYTES) return null
            val duration = trainLastArrival - trainFirstArrival
            return Sample(8.0 * trainBytes / duration, trainBytes, trainPackets)
        }
        var sample: Sample? = null
        if (inTrain && rtpTimestamp == trainTimestamp) {
            trainLastArrival = maxOf(trainLastArrival, time)
            trainBytes += sizeBytes
            trainPackets += 1
            if (endOfFrame) sample = completedTrain()
        } else {
            sample = completedTrain()
            trainBytes = 0
            trainPackets = 0
            trainTimestamp = rtpTimestamp
            trainFirstArrival = time
            trainLastArrival = 0.0
        }
        val s = sample ?: return
        if (!(s.bps > 0)) return
        val accepted = when {
            estimateBps == 0.0 -> s.bps
            s.packets < 1 || s.bytes < MINIMUM_TRAIN_BYTES -> 0.0
            else -> s.bps
        }
        update(accepted, time)
    }

    private fun update(sampleBps: Double, time: Double) {
        if (!(sampleBps > 0)) {
            state = State.NO_SAMPLE
            return
        }
        val sample = minOf(sampleBps, MAXIMUM_DETECTABLE_BPS)
        val lower = sample <= BAND_FRACTION * estimateBps || estimateBps - sample > BAND_MARGIN_BPS
        val higher = sample >= (1 + BAND_FRACTION) * estimateBps || sample - estimateBps > BAND_MARGIN_BPS
        if (estimateBps == 0.0) {
            estimateBps = maxOf(sample, INITIAL_MINIMUM_BPS)
            state = State.INITIALIZED
            return
        }
        if (!lower && !higher) {
            estimateBps = 0.9 * estimateBps + 0.1 * sample
            divergeCount = 0
            divergeSum = 0.0
            state = State.STABLE
            return
        }
        val sustained = time - divergeStart >= DIVERGENCE_DURATION_SECONDS
        if (lower) {
            if (divergeCount >= 0) {
                divergeSum = 0.0
                divergeStart = time
                divergeCount = -1
            } else {
                divergeCount -= 1
            }
            state = State.TRENDING_DOWN
        } else {
            if (divergeCount > 0) {
                divergeCount += 1
            } else {
                divergeSum = 0.0
                divergeStart = time
                divergeCount = 1
            }
            state = State.TRENDING_UP
        }
        divergeSum += sample
        val count = kotlin.math.abs(divergeCount)
        if ((count >= MINIMUM_DIVERGENT_SAMPLES && sustained) || count >= FAST_DIVERGENT_SAMPLES) {
            estimateBps = divergeSum / count
            state = if (divergeCount < 0) State.JUMPED_DOWN else State.JUMPED_UP
            divergeCount = 0
            divergeSum = 0.0
        }
    }

    companion object {
        const val MAXIMUM_DETECTABLE_BPS = 60_000_000.0
        private const val MINIMUM_TRAIN_BYTES = 250
        private const val INITIAL_MINIMUM_BPS = 100_000.0
        private const val BAND_MARGIN_BPS = 200_000.0
        private const val BAND_FRACTION = 0.5
        private const val MINIMUM_DIVERGENT_SAMPLES = 4
        private const val FAST_DIVERGENT_SAMPLES = 10
        private const val DIVERGENCE_DURATION_SECONDS = 4.0
        private const val PROBING_INTERVAL_SECONDS = 2.0

        /** HEVC fragmentation units (type 49) and single VCL NAL units open a probe train. */
        fun startsProbe(payloadFirstByte: Int): Boolean = startsProbe(payloadFirstByte, MediaVideoCodec.HEVC)

        /** Codec-aware probe start check for both HEVC (RFC 7798) and H.264 (RFC 6184). */
        fun startsProbe(payloadFirstByte: Int, codec: MediaVideoCodec): Boolean = when (codec) {
            MediaVideoCodec.HEVC -> {
                val nalType = (payloadFirstByte shr 1) and 0x3f
                nalType == 49 || nalType < 32
            }
            MediaVideoCodec.H264 -> {
                val nalType = payloadFirstByte and 0x1f
                nalType == 28 || nalType in 1..5
            }
        }
    }
}

/** Counts packets a sender has sent from sequence numbers (RFC 3550 A.3), with jump handling. */
class SequenceTracker {
    private var first: Long? = null
    private var highest: Long = 0
    private var expectedBeforeJump = 0

    fun note(sequence: Int) {
        val seq = sequence and 0xffff
        if (first == null) {
            first = seq.toLong()
            highest = seq.toLong()
            return
        }
        val delta = seq - (highest and 0xffff).toInt()
        val ahead = ((delta + 0x8000) and 0xffff) - 0x8000
        if (ahead > 0) {
            highest += ahead
        } else if (ahead < -MAXIMUM_LATENESS) {
            expectedBeforeJump += (highest - first!!).toInt() + 1
            val jumped = (highest and 0xffff_0000L) or seq.toLong()
            highest = if (jumped > highest) jumped else jumped + 0x1_0000L
            first = highest
        }
    }

    val extendedHighest: Long get() = highest
    val expected: Int get() = first?.let { expectedBeforeJump + (highest - it).toInt() + 1 } ?: 0

    companion object { const val MAXIMUM_LATENESS = 2048 }
}

/**
 * The rate report a Mac's encoder is steered by: one-way delay, burst loss and the bandwidth
 * estimate. Epoch is receiver creation, in monotonic nanoseconds.
 */
class RateFeedback(private val epochNanos: Long) {
    private var mediaSsrc: Long? = null
    private var newestTimestamp = 0
    private var newestArrivalNanos = 0L
    private var newestCount = 0
    private var hasNewest = false
    private var received = 0
    private var burst = 0
    private var bandwidth = ReceiveBandwidthEstimator()
    private var firstArrivalNanos: Long? = null
    private var previousTimestamp = 0
    private var ticks = 0L
    private var shortAverage = 0.0
    private var longAverage = 0.0

    var delaySeconds: Double = 0.0
        private set
    val bandwidthEstimateKbps: Int get() = bandwidth.rctlKbps

    @Synchronized
    fun received(ssrc: Long, timestamp: Long, arrivalNanos: Long, sizeBytes: Int, marker: Boolean, startsProbe: Boolean) {
        if (ssrc != mediaSsrc) {
            // New stream: reset everything but the epoch (mirror Swift self-reassignment).
            mediaSsrc = ssrc
            newestTimestamp = 0; newestArrivalNanos = 0; newestCount = 0; hasNewest = false
            received = 0; burst = 0
            firstArrivalNanos = null; previousTimestamp = 0; ticks = 0
            shortAverage = 0.0; longAverage = 0.0; delaySeconds = 0.0
            bandwidth = ReceiveBandwidthEstimator()
        }
        received += 1
        if (sizeBytes > 0) {
            bandwidth.notePacket(seconds(arrivalNanos - epochNanos), timestamp.toInt(), sizeBytes, marker, startsProbe)
        }
        if (hasNewest) {
            val ahead = (timestamp - newestTimestamp) and 0xffff_ffffL
            if (ahead == 0L || ahead >= 0x7fff_ffffL) return
        }
        newestTimestamp = timestamp.toInt()
        newestArrivalNanos = arrivalNanos
        newestCount = received
        hasNewest = true
        val first = firstArrivalNanos
        if (first == null) {
            restart(timestamp.toInt(), arrivalNanos)
            return
        }
        val step = (timestamp - previousTimestamp) and 0xffff_ffffL
        previousTimestamp = timestamp.toInt()
        ticks += step
        val lag = seconds(arrivalNanos - first) - ticks.toDouble() / VIDEO_CLOCK
        if (lag - shortAverage > SPURIOUS_LAG || longAverage - lag > SPURIOUS_LAG) {
            restart(timestamp.toInt(), arrivalNanos)
            return
        }
        longAverage = 0.9999 * longAverage + 0.0001 * lag
        shortAverage = 0.9 * shortAverage + 0.1 * lag
        var delay = shortAverage - longAverage
        if (delay < 0) {
            longAverage = shortAverage
            delay = 0.0
        }
        delaySeconds = delay
    }

    @Synchronized
    fun lost(run: Int) {
        burst = maxOf(burst, minOf(run, MAXIMUM_BURST))
    }

    /** The RCTL report to send now, or null before any picture packet. A burst is reported once. */
    @Synchronized
    fun report(viewerSsrc: Long, nowNanos: Long): ByteArray? {
        if (!hasNewest) return null
        val estimate = bandwidth.rctlKbps
        val heldMs = seconds(nowNanos - newestArrivalNanos) * 1000
        val viewerClock = seconds(nowNanos - epochNanos) * 1024
        return ByteBuffer.allocate(32).order(ByteOrder.BIG_ENDIAN).apply {
            put(0x80.toByte())
            put(204.toByte())
            putShort(7)
            putInt(viewerSsrc.toInt())
            put("RCTL".toByteArray(Charsets.US_ASCII))
            put(0x85.toByte())
            put(0)
            putShort(4)
            putShort((newestTimestamp ushr 8).toShort())
            putInt(0)
            putShort(clampU16(heldMs.toInt()))
            putShort((viewerClock.toInt() and 0xffff).toShort())
            putShort(clampU16((delaySeconds * 8192).toInt()))
            putShort(((burst shl 12) or (newestCount and 0xfff)).toShort())
            putShort((if (estimate == 0) REPORTED_BANDWIDTH else estimate).toShort())
        }.array().also { burst = 0 }
    }

    private fun restart(timestamp: Int, arrivalNanos: Long) {
        firstArrivalNanos = arrivalNanos
        previousTimestamp = timestamp
        ticks = 0
        shortAverage = 0.0
        longAverage = 0.0
        delaySeconds = 0.0
    }

    companion object {
        const val VIDEO_CLOCK = 24_000.0
        const val REPORTED_BANDWIDTH = 60_000
        private const val SPURIOUS_LAG = 30.0
        private const val MAXIMUM_BURST = 15

        fun seconds(nanos: Long): Double = maxOf(0L, nanos).toDouble() / 1_000_000_000.0
        fun clampU16(value: Int): Short = value.coerceIn(0, 0xffff).toShort()
    }
}
