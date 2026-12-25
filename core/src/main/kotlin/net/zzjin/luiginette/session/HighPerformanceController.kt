// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package net.zzjin.luiginette.session

import net.zzjin.luiginette.media.AudioMediaPipeline
import net.zzjin.luiginette.media.MediaNegotiation
import net.zzjin.luiginette.media.MediaPicture
import net.zzjin.luiginette.media.MediaReply
import net.zzjin.luiginette.media.MediaStatistics
import net.zzjin.luiginette.media.MediaVideoCodec
import net.zzjin.luiginette.media.VideoMediaPipeline
import java.net.InetAddress
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

/**
 * Control-channel portion of Apple's High Performance negotiation, in the reference's order:
 * the Mac names its media ports, its layout then shows the virtual display, and only then is
 * the offer sent - with the pixel sizes the Mac actually made.
 */
class HighPerformanceController(
    private val send: (ByteArray) -> Unit,
    private val codec: MediaVideoCodec = MediaVideoCodec.H264,
    private val hdr: Boolean = false,
    private val legs: Int = 1,
    private val audio: Boolean = true,
    private val remoteAddress: InetAddress? = null,
    private val onPicture: (MediaPicture) -> Unit = {},
    private val onSecondPicture: (MediaPicture) -> Unit = {},
    private val onLoss: () -> Unit = {},
    private val onDimensions: (Int, Int) -> Unit = { _, _ -> },
    private val onSecondDimensions: (Int, Int) -> Unit = { _, _ -> },
    private val onAudio: (net.zzjin.luiginette.media.AacEldPacket) -> Unit = {},
    private val onStatistics: (MediaStatistics) -> Unit = {},
    private val bandwidthProfile: Int = 7,
    private val onLegStatistics: (leg: Int, MediaStatistics) -> Unit = { _, _ -> },
) : AutoCloseable {
    init {
        require(legs in 1..2)
        require(bandwidthProfile == 5 || bandwidthProfile == 7)
    }

    enum class State { IDLE, WAITING_PORTS, OFFER_SENT, STARTED, FAILED, CLOSED }

    enum class BindError { PORT_IN_USE, LOCAL_NETWORK_DENIED }

    /** What one server media reply asked of the session. */
    sealed class Outcome {
        /** Ports are known; the offer waits for the Mac's layout to show the display. */
        data object WaitingForLayout : Outcome()
        data object OfferSent : Outcome()
        data object Started : Outcome()
        data class Failed(
            val reason: String,
            val failure: net.zzjin.luiginette.media.MediaFailure? = null,
            val bindError: BindError? = null,
        ) : Outcome()
        data object Ignored : Outcome()
    }

    @Volatile var state: State = State.IDLE
        private set
    @Volatile var ports: MediaReply.Ports? = null
        private set
    @Volatile var offer: ByteArray? = null
        private set
    @Volatile var pipeline: VideoMediaPipeline? = null
        private set
    @Volatile var secondPipeline: VideoMediaPipeline? = null
        private set
    @Volatile var audioPipeline: AudioMediaPipeline? = null
        private set

    /** Ask for displays first, then advertise the media-stream encoding. */
    @Synchronized fun start(displayConfiguration: ByteArray) {
        check(state == State.IDLE)
        state = State.WAITING_PORTS
        try {
            send(displayConfiguration)
            send(setEncodings())
        } catch (error: Exception) {
            fail(error.message ?: "Could not request virtual displays")
            throw error
        }
    }

    /** Handles the body of a server 0x3f2 rectangle, after its length field. */
    @Synchronized fun mediaReply(body: ByteArray): Outcome {
        if (state == State.CLOSED || state == State.FAILED) return Outcome.Ignored
        return try {
            when (val reply = MediaReply.parse(body)) {
                is MediaReply.Ports -> {
                    if (state != State.WAITING_PORTS) return Outcome.Ignored
                    reply.validate(legs)
                    ports = reply
                    Outcome.WaitingForLayout
                }
                is MediaReply.Answer -> {
                    if (state != State.OFFER_SENT) return Outcome.Ignored
                    require(reply.videoLegs == legs) { "The Mac answered with ${reply.videoLegs} video legs for $legs displays" }
                    state = State.STARTED
                    send(setEncodings())
                    Outcome.Started
                }
                is MediaReply.Failure -> fail(
                    "The Mac rejected High Performance media: ${reply.failure}",
                    failure = reply.failure,
                )
                is MediaReply.Unknown -> Outcome.Ignored
            }
        } catch (error: Exception) {
            fail(error.message ?: "Malformed media reply")
        }
    }

    /**
     * Sends the media offer for displays of [pixelSizes] (as the Mac's layout reports them)
     * and starts the media pipelines. Returns false when ports are not known yet.
     */
    @Synchronized fun sendOffer(pixelSizes: List<Pair<Int, Int>>): Boolean {
        val reply = ports ?: return false
        if (state != State.WAITING_PORTS || pixelSizes.size != legs) return false
        val hdrByLeg = List(legs) { hdr && reply.hdr[it] }
        val message = MediaNegotiation.offerPixels(pixelSizes, codec, hdrByLeg, bandwidthProfile)
        try {
            // The first picture can precede the answer. Bind every active receiver before
            // transmitting the keys, and never offer a leg on a fallback ephemeral port.
            if (remoteAddress != null) {
                val parsed = MediaNegotiation.parseOffer(message)
                onDimensions(parsed.video.width, parsed.video.height)
                pipeline = VideoMediaPipeline(remoteAddress, reply, parsed.video, onPicture, onLoss) { stats ->
                    onLegStatistics(0, stats)
                    onStatistics(stats)
                }
                if (legs == 2) {
                    val second = parsed.videos[1]
                    onSecondDimensions(second.width, second.height)
                    val secondPorts = reply.copy(
                        video = checkNotNull(reply.secondVideo), secondVideo = null, hdr = listOf(reply.hdr[1]),
                    )
                    secondPipeline = VideoMediaPipeline(
                        remoteAddress, secondPorts, second, onSecondPicture, onLoss,
                    ) { stats ->
                        onLegStatistics(1, stats)
                    }
                }
                if (audio) audioPipeline = AudioMediaPipeline(
                    reply, parsed.audioKeys, onAudio, remoteAddress = remoteAddress, viewerSsrc = parsed.audioSsrc,
                )
                bindWithRetry {
                    pipeline?.start()
                    check(pipeline?.localPort == reply.video) { "Could not bind video port" }
                    secondPipeline?.let {
                        it.start()
                        check(it.localPort == reply.secondVideo) { "Could not bind second video port" }
                    }
                    audioPipeline?.let { check(it.start() == reply.audio) { "Could not bind audio port" } }
                }
            }
            offer = message
            state = State.OFFER_SENT
            send(message)
            return true
        } catch (error: Exception) {
            val bindError = when (error) {
                is java.net.BindException -> BindError.PORT_IN_USE
                is SecurityException -> BindError.LOCAL_NETWORK_DENIED
                else -> null
            }
            fail(error.message ?: "Could not offer media", bindError = bindError)
            throw error
        }
    }

    /** A port released moments ago may still be closing; retry briefly like Swift ARDEngine. */
    private fun bindWithRetry(block: () -> Unit) {
        var attempt = 0
        while (true) {
            try {
                block()
                return
            } catch (error: java.net.BindException) {
                if (++attempt >= 5) throw error
                pipeline?.close()
                secondPipeline?.close()
                audioPipeline?.close()
                Thread.sleep(20)
            }
        }
    }

    private fun fail(
        reason: String,
        failure: net.zzjin.luiginette.media.MediaFailure? = null,
        bindError: BindError? = null,
    ): Outcome {
        state = State.FAILED
        releaseMedia()
        return Outcome.Failed(reason, failure = failure, bindError = bindError)
    }

    @Synchronized override fun close() {
        state = State.CLOSED
        releaseMedia()
    }

    private fun releaseMedia() {
        pipeline?.close()
        secondPipeline?.close()
        audioPipeline?.close()
        pipeline = null
        secondPipeline = null
        audioPipeline = null
        offer = null
        ports = null
    }

    private fun setEncodings(): ByteArray {
        // The media stream first, then every Apple metadata encoding, then ZRLE: exactly
        // the reference's Encoding.highPerformance list.
        val encodings = intArrayOf(
            0x3f2, 0, 0x44c, 0x44d, 0x44f, 0x450, 0x451, 0x453, 0x455, -223, -224, 16,
        )
        val out = ByteArrayOutputStream(4 + encodings.size * 4)
        DataOutputStream(out).apply {
            writeByte(2); writeByte(0); writeShort(encodings.size)
            encodings.forEach(::writeInt)
        }
        return out.toByteArray()
    }
}
