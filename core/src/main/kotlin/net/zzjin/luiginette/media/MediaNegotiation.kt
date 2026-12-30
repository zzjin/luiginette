// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin/JVM adaptation of Marionette's ARDProtocol MediaNegotiation and virtual-display
// descriptor encoders. The wire layouts are kept here so the session layer does not need to
// know about plist or protobuf details.

package net.zzjin.luiginette.media

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.util.UUID
import java.util.zip.Deflater
import java.util.zip.Inflater

/** One SRTP master key carried by an Apple media offer (32-byte key plus 14-byte salt). */
class MediaKey(bytes: ByteArray) {
    val bytes: ByteArray = bytes.copyOf()

    init {
        require(bytes.size == LENGTH) { "An SRTP master key is 46 bytes" }
    }

    override fun equals(other: Any?): Boolean = other is MediaKey && bytes.contentEquals(other.bytes)
    override fun hashCode(): Int = bytes.contentHashCode()

    companion object {
        const val LENGTH = 46
    }
}

/** The two SRTP keys for one media leg. */
data class MediaLegKeys(val viewerToServer: MediaKey, val serverToViewer: MediaKey)

enum class MediaVideoCodec(val payloadType: Int) {
    HEVC(100),
    H264(123),
}

/** One picture leg in a parsed or constructed media offer. Dimensions are backing pixels. */
data class MediaVideo(
    val ssrc: Long,
    val keys: MediaLegKeys,
    val width: Int,
    val height: Int,
    val codec: MediaVideoCodec,
    val tilesPerFrame: Int,
    val offersHdr: Boolean = false,
) {
    init {
        require(ssrc in 0..0xffff_ffffL)
        require(width in 1..0xffff && height in 1..0xffff)
        require(tilesPerFrame > 0)
    }
}

/** Apple's 0x1c media offer: one audio leg and one or two video legs. */
data class MediaOffer(
    val sessionId: UUID,
    val flags: Int,
    val audioSsrc: Long,
    val audioKeys: MediaLegKeys,
    val videos: List<MediaVideo>,
    val bandwidthProfile: Int = 7,
) {
    init {
        require(audioSsrc in 0..0xffff_ffffL)
        require(videos.size in 1..2) { "A media offer carries one or two video legs" }
        require(bandwidthProfile == 7 || bandwidthProfile == 5) { "Unsupported video negotiator mode" }
    }

    val video: MediaVideo get() = videos.first()
}

/**
 * Encoders and bounded parsers for the first High Performance negotiation step.
 *
 * [offer] and [setDisplayConfiguration] take a window size in points. The offer contains the
 * resulting backing-pixel size, while the display descriptor contains both sizes. Scale 2 is used
 * only when both point dimensions are at least 800 × 600; smaller requests are represented at 1x
 * with the same requested backing pixels. The caller picks the codec preference (device-probed)
 * and whether HDR is offered; HEVC offers still list the H.264 entry first, like the reference.
 */
object MediaNegotiation {
    private const val OFFER_TYPE = 0x1c
    private const val DISPLAY_CONFIGURATION_TYPE = 0x1d
    private const val OFFER_VERSION = 3
    private const val MAX_OFFER = 65_535
    private const val MAX_PLIST = 1 shl 20
    private const val MAX_PROTOBUF = 1 shl 20
    private const val MAX_OBJECTS = 256
    const val MAX_DISPLAY_COUNT = 2
    private const val AUDIO_MODE = 8
    private const val BANDWIDTH_PROFILE = 7
    private const val FLAGS = 0x5 // 60 fps and omit cursor; the second-stream bit is absent.
    const val MAX_PIXEL_WIDTH = 3840
    const val MAX_PIXEL_HEIGHT = 2160
    const val MIN_POINT_WIDTH_2X = 800
    const val MIN_POINT_HEIGHT_2X = 600
    const val MIN_POINT_SIDE_1X = 200
    private const val MILLIMETRES_PER_PIXEL = 25.4 / 264.0

    private val random = SecureRandom()

    /** A requested virtual-display mode in points. */
    data class DisplayRequest(
        val width: Int,
        val height: Int,
        val scale: Int = 1,
        val hdr: Boolean = false,
        val bandwidthProfile: Int = BANDWIDTH_PROFILE,
    )

    /** The fitted mode encoded in a virtual-display descriptor. */
    data class DisplayMode(
        val pixelWidth: Int,
        val pixelHeight: Int,
        val pointWidth: Int,
        val pointHeight: Int,
        val refreshRate: Double = 60.0,
        val hdr: Boolean = false,
    )

    /** Returns the points and effective scale to expect in the Mac's layout. */
    fun fitRequest(request: DisplayRequest, bandwidthProfile: Int): DisplayRequest {
        val mode = fit(request.copy(bandwidthProfile = bandwidthProfile))
        return DisplayRequest(
            mode.pointWidth, mode.pointHeight, mode.pixelWidth / mode.pointWidth, mode.hdr, bandwidthProfile,
        )
    }

    /**
     * Builds a media offer for [legs] identical virtual displays. The codec preference and HDR
     * offer are the caller's device-probed choice; the Mac answers in one of the offered payload
     * types and the pipeline accepts either at runtime.
     */
    fun offer(
        width: Int,
        height: Int,
        scale: Int,
        codec: MediaVideoCodec = MediaVideoCodec.H264,
        hdr: Boolean = false,
        legs: Int = 1,
        bandwidthProfile: Int = BANDWIDTH_PROFILE,
        sessionId: UUID = UUID.randomUUID(),
    ): ByteArray {
        require(legs in 1..MAX_DISPLAY_COUNT)
        val mode = fit(DisplayRequest(width, height, scale, hdr, bandwidthProfile))
        return offerPixels(
            List(legs) { mode.pixelWidth to mode.pixelHeight }, codec, hdr, bandwidthProfile, sessionId,
        )
    }

    /**
     * Builds a media offer from the pixel sizes the Mac actually made (its layout's screen
     * sizes), as the reference does: a Mac may substitute its own mode, and an offer that
     * disagrees with the applied display is refused.
     */
    fun offerPixels(
        pixelSizes: List<Pair<Int, Int>>,
        codec: MediaVideoCodec = MediaVideoCodec.H264,
        hdr: Boolean = false,
        bandwidthProfile: Int = BANDWIDTH_PROFILE,
        sessionId: UUID = UUID.randomUUID(),
    ): ByteArray = offerPixels(pixelSizes, codec, List(pixelSizes.size) { hdr }, bandwidthProfile, sessionId)

    /** Builds an offer with HDR chosen independently for each display leg. */
    fun offerPixels(
        pixelSizes: List<Pair<Int, Int>>,
        codec: MediaVideoCodec,
        hdrByLeg: List<Boolean>,
        bandwidthProfile: Int = BANDWIDTH_PROFILE,
        sessionId: UUID = UUID.randomUUID(),
    ): ByteArray {
        val legs = pixelSizes.size
        require(hdrByLeg.size == legs)
        require(legs in 1..MAX_DISPLAY_COUNT) { "A media offer carries one or two video legs" }
        val videos = pixelSizes.mapIndexed { index, (pixelWidth, pixelHeight) ->
            MediaVideo(
                ssrc = randomSsrc(),
                keys = MediaLegKeys(randomKey(), randomKey()),
                width = pixelWidth,
                height = pixelHeight,
                codec = codec,
                tilesPerFrame = 1,
                offersHdr = hdrByLeg[index] && codec == MediaVideoCodec.HEVC && bandwidthProfile == BANDWIDTH_PROFILE,
            )
        }
        val parsedShape = MediaOffer(
            sessionId = sessionId,
            flags = if (legs > 1) FLAGS or 0x2 else FLAGS,
            audioSsrc = randomSsrc(),
            audioKeys = MediaLegKeys(randomKey(), randomKey()),
            videos = videos,
            bandwidthProfile = bandwidthProfile,
        )
        return encode(parsedShape)
    }

    /** Builds one virtual display descriptor, following the same fitting rules as [offer]. */
    fun setDisplayConfiguration(
        width: Int,
        height: Int,
        scale: Int = 1,
        dynamic: Boolean = true,
    ): ByteArray = setDisplayConfiguration(listOf(DisplayRequest(width, height, scale)), dynamic)

    /** Builds a display configuration for one or two virtual displays. */
    fun setDisplayConfiguration(displays: List<DisplayRequest>, dynamic: Boolean = true): ByteArray {
        require(displays.size in 1..MAX_DISPLAY_COUNT) {
            "One or two virtual displays per configuration"
        }
        val descriptors = displays.mapIndexed { index, request ->
            descriptor(fit(request), index = index, dynamic = dynamic)
        }
        val body = Writer(8 + descriptors.sumOf { it.size })
            .u16(1)
            .u16(displays.size)
            .u32(0)
            .also { writer -> descriptors.forEach(writer::bytes) }
            .toByteArray()
        require(body.size <= 0xffff) { "Display configuration body exceeds its length field" }
        return Writer(4 + body.size)
            .u8(DISPLAY_CONFIGURATION_TYPE)
            .u8(0)
            .u16(body.size)
            .bytes(body)
            .toByteArray()
    }

    /** Parses a complete `0x1c` message produced by [offer]. */
    fun parseOffer(message: ByteArray): MediaOffer {
        require(message.size in 0x80..(MAX_OFFER + 4)) { "Media offer exceeds its bound" }
        val reader = Reader(message, "media offer")
        require(reader.u8() == OFFER_TYPE) { "Unsupported media message type" }
        require(reader.u8() == 0) { "Invalid media offer reserved byte" }
        val bodyLength = reader.u16()
        require(bodyLength == message.size - 4) { "Media offer length does not match its message" }
        require(reader.u16() == OFFER_VERSION) { "Unsupported media offer version" }
        val flags = reader.u32().also { require(it <= 0xffff_ffffL) }.toInt()
        val audioLength = reader.u16()
        val videoLengths = intArrayOf(reader.u16(), reader.u16())
        require(videoLengths[0] > 0) { "A media offer needs a first video leg" }
        require(reader.u32() == 0L) { "Invalid media offer reserved field" }
        val sessionId = reader.uuid()
        val audioKeys = MediaLegKeys(reader.key(), reader.key())
        val audioBlob = reader.take(audioLength)
        val videoLegs = mutableListOf<Pair<MediaLegKeys, ByteArray>>()
        for (length in videoLengths) {
            if (length != 0) {
                val keys = MediaLegKeys(reader.key(), reader.key())
                videoLegs += keys to reader.take(length)
            }
        }
        require(videoLegs.size in 1..2) {
            "A media offer carries one or two video legs, got ${videoLegs.size}"
        }
        require(reader.remaining == 0) { "Trailing bytes after media offer" }

        val audio = parseWrapped(audioBlob, "audio")
        require(audio.mode == AUDIO_MODE) { "Unsupported audio negotiator mode" }
        require(audio.callId == sessionId.toString().uppercase()) { "Unexpected media call ID" }
        var profile: Int? = null
        val audioSsrc = parseAudioBlob(audio.blob)
        val videos = videoLegs.map { (videoKeys, videoBlob) ->
            val video = parseWrapped(videoBlob, "video")
            require(profile == null || profile == video.mode) { "Different video negotiator modes" }
            profile = video.mode
            require(video.callId == audio.callId) { "Audio and video offers have different call IDs" }
            val parsedVideo = parseVideoBlob(video.blob, audio.callId)
            MediaVideo(
                ssrc = parsedVideo.ssrc,
                keys = videoKeys,
                width = parsedVideo.width,
                height = parsedVideo.height,
                codec = parsedVideo.codec,
                tilesPerFrame = parsedVideo.tilesPerFrame,
                offersHdr = parsedVideo.offersHdr,
            )
        }
        return MediaOffer(
            sessionId = sessionId,
            flags = flags,
            audioSsrc = audioSsrc,
            audioKeys = audioKeys,
            videos = videos,
            bandwidthProfile = checkNotNull(profile),
        )
    }

    private data class Wrapped(val mode: Int, val callId: String, val blob: ByteArray)

    private fun parseWrapped(bytes: ByteArray, what: String): Wrapped {
        require(bytes.size in 1..MAX_PLIST) { "$what plist exceeds the bounded size" }
        val values = BinaryPlist.parse(bytes)
        val mode = (values["avcMediaStreamNegotiatorMode"] as? PlistValue.Integer)?.value
            ?: throw IllegalArgumentException("$what plist has no negotiator mode")
        require(mode in 0..255) { "Unsupported $what negotiator mode $mode" }
        val callId = (values["avcMediaStreamOptionCallID"] as? PlistValue.String)?.value
            ?: throw IllegalArgumentException("$what plist has no call ID")
        val compressed = (values["avcMediaStreamNegotiatorMediaBlob"] as? PlistValue.Data)?.value
            ?: throw IllegalArgumentException("$what plist has no media blob")
        require(compressed.size <= MAX_PROTOBUF) { "$what protobuf exceeds the bounded size" }
        val blob = inflate(compressed, MAX_PROTOBUF)
        return Wrapped(mode.toInt(), callId, blob)
    }

    private data class ParsedVideo(
        val ssrc: Long,
        val width: Int,
        val height: Int,
        val codec: MediaVideoCodec,
        val tilesPerFrame: Int,
        val offersHdr: Boolean,
    )

    private fun parseAudioBlob(blob: ByteArray): Long {
        val top = Proto.parse(blob)
        val stream = top.firstBytes(3) ?: throw IllegalArgumentException("Audio blob has no stream")
        val fields = Proto.parse(stream)
        return fields.firstVarint(1) ?: throw IllegalArgumentException("Audio stream has no SSRC")
    }

    private fun parseVideoBlob(blob: ByteArray, callId: String): ParsedVideo {
        require(callId.isNotEmpty()) { "Empty media call ID" }
        val top = Proto.parse(blob)
        val stream = top.firstBytes(5) ?: throw IllegalArgumentException("Video blob has no stream")
        val fields = Proto.parse(stream)
        val ssrc = fields.firstVarint(1) ?: throw IllegalArgumentException("Video stream has no SSRC")
        val width = (fields.firstVarint(4) ?: throw IllegalArgumentException("Video stream has no width")).toInt()
        val height = (fields.firstVarint(5) ?: throw IllegalArgumentException("Video stream has no height")).toInt()
        val tiles = (fields.firstVarint(6) ?: throw IllegalArgumentException("Video stream has no tile count")).toInt()
        val hdrModes = fields.firstVarint(9) ?: throw IllegalArgumentException("Video stream has no HDR modes")
        val codecs = fields.allBytes(3).map { codec ->
            val codecFields = Proto.parse(codec)
            val id = codecFields.firstVarint(1) ?: throw IllegalArgumentException("Video codec has no payload type")
            id to codecFields
        }
        val hasHevc = codecs.any { it.first == MediaVideoCodec.HEVC.payloadType.toLong() }
        val hasH264 = codecs.any { it.first == MediaVideoCodec.H264.payloadType.toLong() }
        if (!hasHevc && !hasH264) {
            throw UnsupportedOperationException("Media offer contains no supported video codec")
        }
        // Both entries may be present (the reference always lists H.264, adding HEVC when it is
        // preferred); the pipeline accepts either payload type at runtime regardless.
        return ParsedVideo(
            ssrc = ssrc,
            width = width,
            height = height,
            codec = if (hasHevc) MediaVideoCodec.HEVC else MediaVideoCodec.H264,
            tilesPerFrame = tiles,
            offersHdr = hdrModes and 0x8L != 0L,
        )
    }

    private fun encode(offer: MediaOffer): ByteArray {
        val audio = wrapped(AUDIO_MODE, audioBlob(offer.audioSsrc), offer.sessionId)
        val videos = offer.videos.map { video ->
            video.keys to wrapped(offer.bandwidthProfile, videoBlob(video), offer.sessionId)
        }
        val legsBytes = videos.sumOf { MediaKey.LENGTH * 2 + it.second.size }
        val writer = Writer(0x80 + audio.size + legsBytes)
            .u8(OFFER_TYPE)
            .u8(0)
            .u16(0)
            .u16(OFFER_VERSION)
            .u32(offer.flags.toLong() and 0xffff_ffffL)
            .u16(audio.size)
            .u16(videos.getOrNull(0)?.second?.size ?: 0)
            .u16(videos.getOrNull(1)?.second?.size ?: 0)
            .u32(0)
            .uuid(offer.sessionId)
            .bytes(offer.audioKeys.viewerToServer.bytes)
            .bytes(offer.audioKeys.serverToViewer.bytes)
        require(writer.size == 0x80) { "Media offer fixed header changed size" }
        writer.bytes(audio)
        for ((keys, blob) in videos) {
            writer.bytes(keys.viewerToServer.bytes)
                .bytes(keys.serverToViewer.bytes)
                .bytes(blob)
        }
        val result = writer.toByteArray()
        require(result.size <= MAX_OFFER) { "Media offer exceeds its length field" }
        val bodyLength = result.size - 4
        result[2] = (bodyLength ushr 8).toByte()
        result[3] = bodyLength.toByte()
        return result
    }

    private fun wrapped(mode: Int, blob: ByteArray, callId: UUID): ByteArray {
        val endpoint = Writer()
            .u8(0x08).u8(0x00)
            .u8(0x10).u8(0x01)
            .u8(0x1a).u8(0x0d).bytes("VirtualMac2,1".toByteArray(Charsets.UTF_8))
            .u8(0x22).u8(0x08).bytes("2215.5.1".toByteArray(Charsets.UTF_8))
            .u8(0x2a).u8(0x05).bytes("25G83".toByteArray(Charsets.UTF_8))
            .toByteArray()
        return BinaryPlist.dictionary(
            listOf(
                "avcMediaStreamOptionRemoteEndpointInfo" to PlistValue.Data(endpoint),
                "avcMediaStreamNegotiatorMode" to PlistValue.Integer(mode.toLong()),
                "avcMediaStreamNegotiatorMediaBlob" to PlistValue.Data(deflate(blob)),
                "avcMediaStreamOptionCallID" to PlistValue.String(callId.toString().uppercase()),
            ),
        )
    }

    internal fun audioBlob(ssrc: Long): ByteArray {
        val writer = Proto.Writer()
            .uint(1, 1)
            .uint(2, 1)
            .message(3) {
                it.uint(1, ssrc)
                    .uint(2, 0)
                    .uint(3, 0)
                    .uint(4, 0x5e7f)
                    .uint(5, 0)
                    .uint(6, 0)
            }
        appendTail(writer, AUDIO_FIELD_ENTRIES, 17_169_649_764_059_066_368uL)
        return writer.toByteArray()
    }

    internal fun videoBlob(video: MediaVideo): ByteArray {
        val writer = Proto.Writer().uint(1, 1).uint(2, 1)
        writer.message(5) {
            it.uint(1, video.ssrc)
                .uint(2, 0)
            // The reference always lists H.264, adding HEVC when it is the preferred codec;
            // H.264-only is achieved purely by omitting the HEVC entry.
            it.message(3) {
                it.uint(1, MediaVideoCodec.H264.payloadType.toLong())
                listOf(1L, 2L, 1L, 2L).forEach { level ->
                    it.message(2) { entry ->
                        entry.uint(1, 1).uint(2, level).uint(3, 50_115).uint(4, 0)
                    }
                }
                it.string(3, "FLS;MS:-1;LF:-1;LTR;CABAC;POS:0;EOD:1;HTS:2;RR:3;AR:4/3,5/8;XR:4/3,5/8;")
                    .uint(4, 1)
            }
            if (video.codec == MediaVideoCodec.HEVC) {
                it.message(3) {
                    it.uint(1, MediaVideoCodec.HEVC.payloadType.toLong())
                    listOf(1L, 2L).forEach { level ->
                        it.message(2) { entry ->
                            entry.uint(1, 1).uint(2, level).uint(3, 50_115).uint(4, 0)
                        }
                    }
                    it.string(3, "FLS;LF:-1;POS:5;EOD:1;HTS:2;RR:3;POSE:4;AR:4/3,5/8;XR:4/3,5/8;")
                        .uint(4, 14)
                }
            }
            it.uint(4, video.width.toLong())
                .uint(5, video.height.toLong())
                .uint(6, video.tilesPerFrame.toLong())
                .uint(7, 1)
                .uint(8, 63)
                // HDR mode mask: bit 0 = SDR mode 0, bit 3 = HDR mode 3.
                .uint(9, if (video.offersHdr) 0b1001L else 1L)
                .uint(12, 1)
        }
        appendTail(writer, VIDEO_FIELD_ENTRIES, 17_169_649_764_516_085_760uL, moveFortyMegabitEntryFirst = true)
        return writer.toByteArray()
    }

    private fun appendTail(
        writer: Proto.Writer,
        entries: List<Triple<Long, Long, Long?>>,
        field13: ULong,
        moveFortyMegabitEntryFirst: Boolean = false,
    ) {
        writer.string(6, "Viceroy 1.7.0")
            .uint(8, 0)
        val ordered = if (moveFortyMegabitEntryFirst) {
            entries.toMutableList().apply { add(0, removeAt(4)) }
        } else entries
        ordered.forEach { (first, second, third) ->
            writer.message(9) {
                it.uint(1, first).uint(2, second)
                if (third != null) it.uint(3, third)
            }
        }
        writer.uint(13, field13).uint(14, 2).uint(16, 0)
    }

    private val AUDIO_FIELD_ENTRIES = listOf(
        Triple(1L, 299L, null),
        Triple(4074L, 0L, 16_384L),
        Triple(0L, 75_000_000L, 524_288L),
        Triple(0L, 20_000_000L, 98_304L),
        Triple(0L, 40_000_000L, 12_288L),
        Triple(0L, 60_000_000L, 262_144L),
        Triple(16L, 4100L, null),
        Triple(0L, 100_000_000L, 1_048_576L),
        Triple(4L, 6500L, null),
        Triple(0L, 6_000_000L, 131_072L),
    )

    private val VIDEO_FIELD_ENTRIES = AUDIO_FIELD_ENTRIES

    private fun randomKey(): MediaKey = ByteArray(MediaKey.LENGTH).also(random::nextBytes).let(::MediaKey)

    private fun randomSsrc(): Long {
        while (true) {
            val ssrc = random.nextInt().toLong() and 0xffff_ffffL
            if (ssrc != 0L) return ssrc
        }
    }

    private fun fit(request: DisplayRequest): DisplayMode {
        var scale = if (request.scale >= 2) 2 else 1
        require(request.bandwidthProfile == BANDWIDTH_PROFILE || request.bandwidthProfile == 5)
        val constrained = request.bandwidthProfile == 5
        // In mode 5 the Mac pads pictures to 16 points. Align before choosing 1x/2x
        // and again after fitting: the minimum and maximum can be off that grid.
        fun points(side: Int) = if (constrained) maxOf(16, side / 16 * 16).toLong() else maxOf(1, side).toLong()
        var wantedWidth = points(request.width)
        var wantedHeight = points(request.height)
        if (scale == 2 && (wantedWidth < MIN_POINT_WIDTH_2X || wantedHeight < MIN_POINT_HEIGHT_2X)) {
            scale = 1
            wantedWidth *= 2
            wantedHeight *= 2
        }
        fun axis(points: Long, minimum: Int, maximum: Int): Pair<Int, Int> {
            val clampedPoints = maxOf(points, minimum.toLong())
            val pixels = minOf(clampedPoints * scale, maximum.toLong()) and -2L
            require(pixels >= 2) { "Display dimensions cannot be represented" }
            val fitted = (pixels / scale).toInt()
            val aligned = if (constrained) fitted / 16 * 16 else fitted
            return aligned * scale to aligned
        }
        val width = axis(wantedWidth, if (scale == 2) MIN_POINT_WIDTH_2X else MIN_POINT_SIDE_1X, MAX_PIXEL_WIDTH)
        val height = axis(wantedHeight, if (scale == 2) MIN_POINT_HEIGHT_2X else MIN_POINT_SIDE_1X, MAX_PIXEL_HEIGHT)
        return DisplayMode(width.first, height.first, width.second, height.second, hdr = request.hdr && !constrained)
    }

    private fun descriptor(mode: DisplayMode, index: Int, dynamic: Boolean): ByteArray {
        val presets = listOf(
            DisplayMode(2880, 1800, 1440, 900, mode.refreshRate, mode.hdr),
            DisplayMode(3840, 2160, 1920, 1080, mode.refreshRate, mode.hdr),
            DisplayMode(2880, 1620, 1440, 810, mode.refreshRate, mode.hdr),
            DisplayMode(2624, 1696, 1312, 848, mode.refreshRate, mode.hdr),
        )
        val modes = listOf(mode) + presets
        val headLength = 0x9c
        val modeLength = 0x1c
        val total = headLength + modes.size * modeLength
        val maximumWidth = modes.maxOf { it.pixelWidth }
        val maximumHeight = modes.maxOf { it.pixelHeight }
        val name = if (index == 0) "Screen Sharing Virtual Display" else "Screen Sharing Virtual Display #${index + 1}"
        val writer = Writer(total)
            .u16(total)
            .bytes(name.toByteArray(Charsets.UTF_8).copyOf(minOf(name.length, 119)))
            .zeros(120 - minOf(name.length, 119))
            .u32(if (dynamic) 1 else 0)
            .u32(0)
            .f32((maximumWidth * MILLIMETRES_PER_PIXEL).toFloat())
            .f32((maximumHeight * MILLIMETRES_PER_PIXEL).toFloat())
            .u32(maximumWidth.toLong())
            .u32(maximumHeight.toLong())
            .u16(0)
            .u16(0)
            .u32(7)
            .u16(modes.size)
        require(writer.size == headLength) { "Display descriptor header changed size" }
        modes.forEach {
            writer.u32(it.pixelWidth.toLong())
                .u32(it.pixelHeight.toLong())
                .u32(it.pointWidth.toLong())
                .u32(it.pointHeight.toLong())
                .f64(it.refreshRate)
                .u32(if (it.hdr) 1 else 0)
        }
        require(writer.size == total) { "Display descriptor changed size" }
        return writer.toByteArray()
    }

    private fun deflate(input: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, false)
        try {
            deflater.setInput(input)
            deflater.finish()
            val out = ByteArrayOutputStream(minOf(MAX_PROTOBUF, input.size + 128))
            val buffer = ByteArray(4096)
            while (!deflater.finished()) {
                val count = deflater.deflate(buffer)
                require(count > 0) { "Deflater made no progress" }
                require(out.size() + count <= MAX_PROTOBUF) { "Compressed media blob is too large" }
                out.write(buffer, 0, count)
            }
            return out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    private fun inflate(input: ByteArray, limit: Int): ByteArray {
        val inflater = Inflater(false)
        try {
            inflater.setInput(input)
            val out = ByteArrayOutputStream(minOf(limit, maxOf(1024, input.size * 4)))
            val buffer = ByteArray(4096)
            while (!inflater.finished()) {
                val count = inflater.inflate(buffer)
                if (count > 0) {
                    require(out.size() + count <= limit) { "Inflated media blob exceeds its bound" }
                    out.write(buffer, 0, count)
                } else {
                    require(!inflater.needsDictionary() && !inflater.needsInput()) { "Truncated or invalid media blob" }
                }
            }
            return out.toByteArray()
        } catch (error: java.util.zip.DataFormatException) {
            throw IllegalArgumentException("Invalid compressed media blob", error)
        } finally {
            inflater.end()
        }
    }

    private sealed interface PlistValue {
        data class Data(val value: ByteArray) : PlistValue
        data class Integer(val value: Long) : PlistValue
        data class String(val value: kotlin.String) : PlistValue
    }

    /** A deliberately small binary-plist reader for the flat offer dictionary only. */
    private object BinaryPlist {
        fun dictionary(entries: List<Pair<String, PlistValue>>): ByteArray {
            require(entries.size < 15)
            val output = ByteArrayOutputStream(MAX_PLIST)
            output.write("bplist00".toByteArray(Charsets.US_ASCII))
            val offsets = mutableListOf<Int>()
            offsets += output.size()
            marker(output, 0xd0, entries.size)
            entries.indices.forEach { output.write(1 + it) }
            entries.indices.forEach { output.write(1 + entries.size + it) }
            entries.forEach { (key, _) ->
                offsets += output.size()
                marker(output, 0x50, key.toByteArray(Charsets.UTF_8).size)
                output.write(key.toByteArray(Charsets.UTF_8))
            }
            entries.forEach { (_, value) ->
                offsets += output.size()
                when (value) {
                    is PlistValue.Data -> {
                        marker(output, 0x40, value.value.size)
                        output.write(value.value)
                    }
                    is PlistValue.Integer -> {
                        output.write(0x10)
                        output.write(value.value.toInt() and 0xff)
                    }
                    is PlistValue.String -> {
                        val bytes = value.value.toByteArray(Charsets.UTF_8)
                        marker(output, 0x50, bytes.size)
                        output.write(bytes)
                    }
                    is PlistDictionary -> throw IllegalArgumentException("Nested plist dictionaries are unsupported")
                }
            }
            val table = output.size()
            require(table <= 0xffff) { "Binary plist exceeds two-byte offsets" }
            offsets.forEach { offset ->
                output.write(offset ushr 8)
                output.write(offset)
            }
            output.write(byteArrayOf(0, 0, 0, 0, 0, 0, 2, 1))
            writeLong(output, offsets.size.toLong())
            writeLong(output, 0)
            writeLong(output, table.toLong())
            return output.toByteArray()
        }

        fun parse(bytes: ByteArray): Map<String, PlistValue> {
            require(bytes.size in 40..MAX_PLIST) { "Invalid or oversized binary plist" }
            require(bytes.copyOfRange(0, 8).contentEquals("bplist00".toByteArray(Charsets.US_ASCII))) {
                "Unsupported plist format"
            }
            val trailer = bytes.size - 32
            val offsetSize = bytes[trailer + 6].toInt() and 0xff
            val refSize = bytes[trailer + 7].toInt() and 0xff
            require(offsetSize in 1..8 && refSize in 1..4) { "Unsupported plist integer sizes" }
            val objectCount = readUnsigned(bytes, trailer + 8, 8)
            val root = readUnsigned(bytes, trailer + 16, 8)
            val table = readUnsigned(bytes, trailer + 24, 8)
            require(objectCount in 1..MAX_OBJECTS && root < objectCount) { "Invalid plist object count" }
            require(table <= trailer.toLong() && table >= 8) { "Invalid plist offset table" }
            require(table + objectCount * offsetSize <= trailer.toLong()) { "Truncated plist offset table" }
            val offsets = LongArray(objectCount.toInt()) { index ->
                readUnsigned(bytes, table.toInt() + index * offsetSize, offsetSize).also {
                    require(it in 8 until table) { "Invalid plist object offset" }
                }
            }
            val objects = arrayOfNulls<PlistValue>(objectCount.toInt())
            fun objectAt(index: Long, depth: Int): PlistValue {
                require(depth <= 4) { "Nested plist is too deep" }
                require(index < objectCount) { "Invalid plist object reference" }
                objects[index.toInt()]?.let { return it }
                val value = parseObject(bytes, offsets[index.toInt()].toInt(), table.toInt(), refSize) { ref, level -> objectAt(ref, level) }
                objects[index.toInt()] = value
                return value
            }
            val rootValue = objectAt(root, 0)
            require(rootValue is PlistDictionary) { "Offer plist root is not a dictionary" }
            val result = linkedMapOf<String, PlistValue>()
            rootValue.entries.forEach { (key, value) ->
                require(result.put(key, value) == null) { "Duplicate plist key" }
            }
            return result
        }

        private data class PlistDictionary(val entries: List<Pair<String, PlistValue>>) : PlistValue

        private fun parseObject(
            bytes: ByteArray,
            offset: Int,
            limit: Int,
            refSize: Int,
            resolve: (Long, Int) -> PlistValue,
        ): PlistValue {
            require(offset < limit) { "Plist object is outside the object table" }
            val marker = bytes[offset].toInt() and 0xff
            val kind = marker and 0xf0
            val (count, cursor) = count(bytes, offset, limit, marker and 0x0f)
            require(count <= MAX_PLIST) { "Plist object is too large" }
            return when (kind) {
                0x10 -> {
                    val width = 1 shl (marker and 0x0f)
                    require(width <= 8 && cursor + width <= limit) { "Unsupported plist integer" }
                    PlistValue.Integer(readUnsigned(bytes, cursor, width))
                }
                0x40 -> {
                    require(cursor + count <= limit) { "Truncated plist data" }
                    PlistValue.Data(bytes.copyOfRange(cursor, cursor + count))
                }
                0x50 -> {
                    require(cursor + count <= limit) { "Truncated plist string" }
                    PlistValue.String(String(bytes, cursor, count, Charsets.UTF_8))
                }
                0xd0 -> {
                    require(count <= MAX_OBJECTS / 2 && cursor + count * refSize * 2 <= limit) { "Plist dictionary is too large" }
                    val keys = LongArray(count) { index -> readUnsigned(bytes, cursor + index * refSize, refSize) }
                    val valuesOffset = cursor + count * refSize
                    val values = LongArray(count) { index -> readUnsigned(bytes, valuesOffset + index * refSize, refSize) }
                    keys.indices.map { index ->
                        val key = resolve(keys[index], 1)
                        require(key is PlistValue.String) { "Offer plist key is not a string" }
                        key.value to resolve(values[index], 1)
                    }.let(::PlistDictionary)
                }
                else -> throw IllegalArgumentException("Unsupported binary plist object marker 0x${marker.toString(16)}")
            }
        }

        private fun count(bytes: ByteArray, offset: Int, limit: Int, nibble: Int): Pair<Int, Int> {
            if (nibble != 0xf) return nibble to offset + 1
            require(offset + 2 <= limit) { "Truncated plist count" }
            val marker = bytes[offset + 1].toInt() and 0xff
            require(marker and 0xf0 == 0x10) { "Unsupported extended plist count" }
            val width = 1 shl (marker and 0x0f)
            require(width <= 4 && offset + 2 + width <= limit) { "Unsupported plist count width" }
            return readUnsigned(bytes, offset + 2, width).toInt() to offset + 2 + width
        }

        private fun marker(output: ByteArrayOutputStream, kind: Int, count: Int) {
            require(count >= 0) { "Negative plist object length" }
            if (count < 15) {
                output.write(kind or count)
            } else if (count < 256) {
                output.write(kind or 0x0f)
                output.write(0x10)
                output.write(count)
            } else {
                require(count < 65_536) { "Offer plist object is too large" }
                output.write(kind or 0x0f)
                output.write(0x11)
                output.write(count ushr 8)
                output.write(count)
            }
        }

        private fun readUnsigned(bytes: ByteArray, offset: Int, size: Int): Long {
            require(size in 1..8 && offset >= 0 && offset + size <= bytes.size)
            var value = 0L
            repeat(size) { value = (value shl 8) or (bytes[offset + it].toLong() and 0xff) }
            return value
        }

        private fun writeLong(output: ByteArrayOutputStream, value: Long) {
            for (shift in 56 downTo 0 step 8) output.write((value ushr shift).toInt())
        }
    }

    private class Proto private constructor(private val fields: List<Field>) {
        data class Field(val number: Int, val varint: Long? = null, val bytes: ByteArray? = null)

        fun firstVarint(number: Int): Long? = fields.firstOrNull { it.number == number }?.varint
        fun firstBytes(number: Int): ByteArray? = fields.firstOrNull { it.number == number }?.bytes
        fun allBytes(number: Int): List<ByteArray> = fields.filter { it.number == number }.mapNotNull { it.bytes }

        class Writer {
            private val output = ByteArrayOutputStream()
            fun uint(number: Int, value: Long): Writer = uint(number, value.toULong())
            fun uint(number: Int, value: ULong): Writer {
                require(number > 0)
                varint(number.toLong() shl 3)
                varint(value)
                return this
            }
            fun bytes(number: Int, value: ByteArray): Writer {
                require(number > 0)
                varint((number.toLong() shl 3) or 2)
                varint(value.size.toLong())
                output.write(value)
                return this
            }
            fun string(number: Int, value: String): Writer = bytes(number, value.toByteArray(Charsets.UTF_8))
            fun message(number: Int, build: (Writer) -> Unit): Writer {
                val inner = Writer()
                build(inner)
                return bytes(number, inner.toByteArray())
            }
            fun toByteArray(): ByteArray = output.toByteArray()
            private fun varint(value: Long) = varint(value.toULong())
            private fun varint(value: ULong) {
                var current = value
                while (current >= 0x80uL) {
                    output.write((current.toInt() and 0x7f) or 0x80)
                    current = current shr 7
                }
                output.write(current.toInt())
            }
        }

        companion object {
            fun parse(bytes: ByteArray): Proto {
                require(bytes.size <= MAX_PROTOBUF) { "Protobuf message exceeds its bound" }
                val fields = ArrayList<Field>()
                var offset = 0
                while (offset < bytes.size) {
                    val (key, afterKey) = varint(bytes, offset)
                    offset = afterKey
                    val number = (key ushr 3).toInt()
                    val wire = (key and 7).toInt()
                    require(number > 0) { "Invalid protobuf field number" }
                    when (wire) {
                        0 -> {
                            val (value, afterValue) = varint(bytes, offset)
                            fields += Field(number, varint = value)
                            offset = afterValue
                        }
                        2 -> {
                            val (length, afterLength) = varint(bytes, offset)
                            require(length <= MAX_PROTOBUF && length <= bytes.size - afterLength) { "Truncated protobuf field" }
                            val end = afterLength + length.toInt()
                            fields += Field(number, bytes = bytes.copyOfRange(afterLength, end))
                            offset = end
                        }
                        else -> throw UnsupportedOperationException("Unsupported protobuf wire type $wire")
                    }
                }
                return Proto(fields)
            }

            private fun varint(bytes: ByteArray, start: Int): Pair<Long, Int> {
                var offset = start
                var value = 0L
                var shift = 0
                while (offset < bytes.size && shift < 64) {
                    val byte = bytes[offset++].toInt() and 0xff
                    if (shift == 63 && byte > 1) throw IllegalArgumentException("Protobuf varint overflows")
                    value = value or ((byte and 0x7f).toLong() shl shift)
                    if (byte and 0x80 == 0) return value to offset
                    shift += 7
                }
                throw IllegalArgumentException("Truncated or oversized protobuf varint")
            }
        }
    }

    private class Reader(private val bytes: ByteArray, private val what: String) {
        private var offset = 0
        val remaining get() = bytes.size - offset
        fun u8(): Int = take(1)[0].toInt() and 0xff
        fun u16(): Int = (u8() shl 8) or u8()
        fun u32(): Long = (u16().toLong() shl 16) or u16().toLong()
        fun take(count: Int): ByteArray {
            require(count in 0..remaining) { "Truncated $what" }
            return bytes.copyOfRange(offset, offset + count).also { offset += count }
        }
        fun key(): MediaKey = MediaKey(take(MediaKey.LENGTH))
        fun uuid(): UUID {
            val value = take(16)
            return ByteBuffer.wrap(value).order(ByteOrder.BIG_ENDIAN).let { UUID(it.long, it.long) }
        }
    }

    private class Writer(capacity: Int = 64) {
        private val output = ByteArrayOutputStream(capacity)
        val size get() = output.size()
        fun u8(value: Int): Writer { require(value in 0..255); output.write(value); return this }
        fun u16(value: Int): Writer { require(value in 0..0xffff); output.write(value ushr 8); output.write(value); return this }
        fun u32(value: Long): Writer {
            require(value in 0..0xffff_ffffL)
            output.write((value ushr 24).toInt()); output.write((value ushr 16).toInt())
            output.write((value ushr 8).toInt()); output.write(value.toInt()); return this
        }
        fun f32(value: Float): Writer = u32(value.toRawBits().toLong() and 0xffff_ffffL)
        fun f64(value: Double): Writer {
            val bits = value.toRawBits()
            for (shift in 56 downTo 0 step 8) output.write((bits ushr shift).toInt())
            return this
        }
        fun uuid(value: UUID): Writer {
            output.write(ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN)
                .putLong(value.mostSignificantBits).putLong(value.leastSignificantBits).array())
            return this
        }
        fun bytes(value: ByteArray): Writer { output.write(value); return this }
        fun zeros(count: Int): Writer { require(count >= 0); repeat(count) { output.write(0) }; return this }
        fun toByteArray(): ByteArray = output.toByteArray()
    }
}
