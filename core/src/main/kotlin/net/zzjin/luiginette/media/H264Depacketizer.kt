// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin/JVM adaptation of Marionette's ARDProtocol H.264 video depacketizer.

package net.zzjin.luiginette.media

import java.io.ByteArrayOutputStream

/** Reassembles RFC 6184 H.264 RTP packets into complete coded pictures. */
class H264Depacketizer {
    /** One coded picture, with each NAL unit still carrying its one-byte H.264 header. */
    data class AccessUnit(
        val nalUnits: List<ByteArray>,
        val timestamp: Long,
        val ssrc: Long,
        val isKeyframe: Boolean,
        val isRefresh: Boolean,
        val wantsAcknowledgement: Boolean,
    ) {
        /** Converts the NAL units to the four-byte length-prefixed form accepted by MediaCodec. */
        fun lengthPrefixed(): ByteArray {
            val size = nalUnits.fold(0L) { total, unit -> total + 4L + unit.size }
            require(size <= Int.MAX_VALUE) { "Access unit is too large" }
            val output = ByteArray(size.toInt())
            var offset = 0
            for (unit in nalUnits) {
                val length = unit.size
                output[offset] = (length ushr 24).toByte()
                output[offset + 1] = (length ushr 16).toByte()
                output[offset + 2] = (length ushr 8).toByte()
                output[offset + 3] = length.toByte()
                offset += 4
                unit.copyInto(output, offset)
                offset += length
            }
            return output
        }

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is AccessUnit) return false
            return timestamp == other.timestamp && ssrc == other.ssrc &&
                isKeyframe == other.isKeyframe && isRefresh == other.isRefresh &&
                wantsAcknowledgement == other.wantsAcknowledgement &&
                nalUnits.size == other.nalUnits.size &&
                nalUnits.zip(other.nalUnits).all { (left, right) -> left.contentEquals(right) }
        }

        override fun hashCode(): Int {
            var result = timestamp.hashCode()
            result = 31 * result + ssrc.hashCode()
            result = 31 * result + isKeyframe.hashCode()
            result = 31 * result + isRefresh.hashCode()
            result = 31 * result + wantsAcknowledgement.hashCode()
            result = 31 * result + nalUnits.fold(1) { hash, unit -> 31 * hash + unit.contentHashCode() }
            return result
        }
    }

    /** The result of taking one RTP packet. */
    sealed class Output {
        /** The packet was accepted, but no picture is complete yet. */
        data object None : Output()

        /** A complete picture is ready for decoding. */
        data class Picture(val accessUnit: AccessUnit) : Output() {
            /** Alias useful to callers that name the decoded value a unit. */
            val unit: AccessUnit get() = accessUnit
        }

        /** A packet gap or malformed picture means that decoding needs a new keyframe. */
        data object Loss : Output()
    }

    private companion object {
        const val MAXIMUM_PICTURE_SIZE = 32 shl 20
        const val MAXIMUM_NAL_UNITS = 1024
        const val MAXIMUM_LATENESS = 2048

        const val IDR = 5
        const val SPS = 7
        const val PPS = 8
        const val APPLE_SAMPLE_DESCRIPTION = 18
        const val STAP_A = 24
        const val STAP_B = 25
        const val MTAP16 = 26
        const val MTAP24 = 27
        const val FU_A = 28
        const val FU_B = 29
    }

    private var streamSsrc: Long? = null
    private var nextSequence: Int? = null
    private var timestamp: Long? = null
    private var units = mutableListOf<ByteArray>()
    private var decodingOrders = mutableListOf<Int?>()
    private var fragment: ByteArrayOutputStream? = null
    private var fragmentDecodingOrder: Int? = null
    private var gathered = 0
    private var pictureSpoiled = false
    private var pictureFollowsGap = false
    private var picturePackets = 0
    private var framePacketCount: Int? = null
    private var isRefresh = false
    private var wantsAcknowledgement = false
    private var parameterSets = emptyList<ByteArray>()
    internal var waitingForKeyframe = true
        private set

    internal fun requireKeyframe() {
        waitingForKeyframe = true
    }

    /** Takes one RTP packet and returns any picture or loss indication it completes. */
    fun push(packet: RtpPacket): Output {
        var output: Output = Output.None
        var followsGap = false

        if (packet.ssrc != streamSsrc) {
            if (streamSsrc != null) reset()
            streamSsrc = packet.ssrc
        } else if (nextSequence != null) {
            val expected = nextSequence!!
            val distance = signedSequenceDistance(packet.sequence, expected)
            // A packet just behind the next expected number is a retransmission or straggler. It
            // cannot be inserted into a picture because packets are deliberately consumed in order.
            if (distance == 0) {
                // This is the packet that was expected.
            } else {
                if (distance < 0 && distance >= -MAXIMUM_LATENESS) return Output.None
                followsGap = true
            }
            if (followsGap && !waitingForKeyframe) {
                waitingForKeyframe = true
                output = Output.Loss
            }
            // A jump by more than half the sequence number space is also a discontinuity.
        }
        nextSequence = (packet.sequence + 1) and 0xffff

        if (packet.timestamp != timestamp) {
            beginPicture(packet.timestamp)
            pictureFollowsGap = followsGap
        } else if (followsGap) {
            pictureSpoiled = true
            fragment = null
        }

        isRefresh = isRefresh || packet.isRefresh
        wantsAcknowledgement = wantsAcknowledgement || packet.wantsAcknowledgement
        picturePackets += 1
        packet.mediaControl?.framePacketCount?.let { framePacketCount = it }

        if (!pictureSpoiled && !take(packet.payload)) {
            pictureSpoiled = true
            fragment = null
        }

        if (!packet.marker) return output

        if (pictureFollowsGap && (framePacketCount == null || framePacketCount != picturePackets)) {
            pictureSpoiled = true
        }
        val completed = completePicture(packet, output)
        beginPicture(null)
        return completed
    }

    private fun completePicture(packet: RtpPacket, previousOutput: Output): Output {
        if (pictureSpoiled || fragment != null || units.isEmpty()) {
            if (!waitingForKeyframe) {
                waitingForKeyframe = true
                return Output.Loss
            }
            return previousOutput
        }

        var pictureUnits: List<ByteArray> = units.toList()
        var pictureOrders = decodingOrders.toList()
        val types = pictureUnits.map { nalType(it) }
        val inBandParameterSets = pictureUnits.filter { type ->
            val typeNumber = nalType(type)
            typeNumber == SPS || typeNumber == PPS
        }
        if (inBandParameterSets.isNotEmpty()) {
            parameterSets = inBandParameterSets.map { it.copyOf() }
        }

        // Parameter sets in a sample description are sent as their own RTP picture. It is not a
        // decodable picture, but the sets are prepended to the following IDR picture.
        if (types.all { it == SPS || it == PPS }) return previousOutput

        val hasIdr = types.contains(IDR)
        if (hasIdr && inBandParameterSets.isEmpty() && parameterSets.isNotEmpty()) {
            pictureUnits = parameterSets.map { it.copyOf() } + pictureUnits
            pictureOrders = List(parameterSets.size) { null } + pictureOrders
        }
        if (pictureOrders.any { it != null }) {
            val ordered = pictureUnits.zip(pictureOrders).sortedWith { left, right ->
                when {
                    left.second == null && right.second != null -> -1
                    left.second != null && right.second == null -> 1
                    left.second == null || right.second == null -> 0
                    else -> signedDecodingOrderDistance(left.second!!, right.second!!)
                }
            }
            pictureUnits = ordered.map { it.first }
        }
        val finalTypes = pictureUnits.map { nalType(it) }
        val isKeyframe = hasIdr && finalTypes.contains(SPS) && finalTypes.contains(PPS)

        if (waitingForKeyframe) {
            if (!isKeyframe) return previousOutput
            waitingForKeyframe = false
        }
        return Output.Picture(
            AccessUnit(
                nalUnits = pictureUnits.map { it.copyOf() },
                timestamp = packet.timestamp,
                ssrc = packet.ssrc,
                isKeyframe = isKeyframe,
                isRefresh = isRefresh,
                wantsAcknowledgement = wantsAcknowledgement,
            ),
        )
    }

    /** Adds one RTP payload, returning false when it is malformed or exceeds a bound. */
    private fun take(payload: ByteArray): Boolean {
        if (payload.size > MAXIMUM_PICTURE_SIZE - gathered) return false
        gathered += payload.size
        if (payload.isEmpty()) return false

        val taken = when (nalType(payload)) {
            APPLE_SAMPLE_DESCRIPTION -> {
                if (fragment != null) false else parameterSetsInSampleDescription(payload)?.let {
                    units.addAll(it)
                    repeat(it.size) { decodingOrders += null }
                    true
                } ?: false
            }
            STAP_A -> takeStapA(payload)
            STAP_B -> takeStapB(payload)
            MTAP16, MTAP24 -> takeMtap(payload, nalType(payload))
            FU_A -> takeFuA(payload)
            FU_B -> takeFuB(payload)
            in 1..23 -> {
                if (fragment != null) false
                else {
                    units += payload.copyOf()
                    decodingOrders += null
                    true
                }
            }
            else -> false
        }
        return taken && units.size <= MAXIMUM_NAL_UNITS
    }

    private fun takeStapA(payload: ByteArray): Boolean {
        if (fragment != null) return false
        var offset = 1
        while (offset < payload.size) {
            if (units.size >= MAXIMUM_NAL_UNITS || payload.size - offset < 2) return false
            val length = u16(payload, offset)
            offset += 2
            if (length < 1 || length > payload.size - offset) return false
            units += payload.copyOfRange(offset, offset + length)
            decodingOrders += null
            offset += length
        }
        return true
    }

    private fun takeStapB(payload: ByteArray): Boolean {
        if (fragment != null || payload.size < 3) return false
        return takeStap(payload, 3, u16(payload, 1))
    }

    private fun takeMtap(payload: ByteArray, type: Int): Boolean {
        if (fragment != null || payload.size < 3) return false
        val base = u16(payload, 1)
        val timestampOffsetSize = if (type == MTAP16) 2 else 3
        var offset = 3
        while (offset < payload.size) {
            if (payload.size - offset < 3 + timestampOffsetSize || units.size >= MAXIMUM_NAL_UNITS) return false
            val length = u16(payload, offset)
            val decodingOrderDelta = payload[offset + 2].toInt() and 0xff
            offset += 3 + timestampOffsetSize
            if (length < 1 || length > payload.size - offset) return false
            units += payload.copyOfRange(offset, offset + length)
            decodingOrders += (base + decodingOrderDelta) and 0xffff
            offset += length
        }
        return true
    }

    private fun takeStap(payload: ByteArray, start: Int, decodingOrder: Int?): Boolean {
        var offset = start
        var index = 0
        while (offset < payload.size) {
            if (units.size >= MAXIMUM_NAL_UNITS || payload.size - offset < 2) return false
            val length = u16(payload, offset)
            offset += 2
            if (length < 1 || length > payload.size - offset) return false
            units += payload.copyOfRange(offset, offset + length)
            decodingOrders += decodingOrder?.let { (it + index) and 0xffff }
            index++
            offset += length
        }
        return true
    }

    private fun takeFuB(payload: ByteArray): Boolean {
        if (payload.size < 4) return false
        val header = payload[1].toInt() and 0xff
        if (header and 0x80 == 0 || fragment != null) return false
        fragmentDecodingOrder = u16(payload, 2)
        val originalHeader = (payload[0].toInt() and 0xe0) or (header and 0x1f)
        fragment = ByteArrayOutputStream(payload.size)
        fragment!!.write(originalHeader)
        fragment!!.write(payload, 4, payload.size - 4)
        if (header and 0x40 != 0) {
            if (units.size >= MAXIMUM_NAL_UNITS) return false
            units += fragment!!.toByteArray()
            decodingOrders += fragmentDecodingOrder
            fragment = null
            fragmentDecodingOrder = null
        }
        return true
    }

    private fun takeFuA(payload: ByteArray): Boolean {
        if (payload.size < 3) return false
        val header = payload[1].toInt() and 0xff
        val isStart = header and 0x80 != 0
        val isEnd = header and 0x40 != 0
        if (isStart) {
            if (fragment != null) return false
            val originalHeader = (payload[0].toInt() and 0xe0) or (header and 0x1f)
            fragment = ByteArrayOutputStream(payload.size)
            fragment!!.write(originalHeader)
        }
        val current = fragment ?: return false
        current.write(payload, 2, payload.size - 2)
        if (isEnd) {
            if (units.size >= MAXIMUM_NAL_UNITS) return false
            units += current.toByteArray()
            decodingOrders += fragmentDecodingOrder
            fragment = null
            fragmentDecodingOrder = null
        }
        return true
    }

    private fun beginPicture(newTimestamp: Long?) {
        timestamp = newTimestamp
        units = mutableListOf()
        decodingOrders = mutableListOf()
        fragment = null
        fragmentDecodingOrder = null
        gathered = 0
        pictureSpoiled = false
        pictureFollowsGap = false
        picturePackets = 0
        framePacketCount = null
        isRefresh = false
        wantsAcknowledgement = false
    }

    private fun reset() {
        streamSsrc = null
        nextSequence = null
        timestamp = null
        units = mutableListOf()
        decodingOrders = mutableListOf()
        fragment = null
        fragmentDecodingOrder = null
        gathered = 0
        pictureSpoiled = false
        pictureFollowsGap = false
        picturePackets = 0
        framePacketCount = null
        isRefresh = false
        wantsAcknowledgement = false
        parameterSets = emptyList()
        waitingForKeyframe = true
    }

    private fun signedDecodingOrderDistance(left: Int, right: Int): Int {
        val raw = (left - right) and 0xffff
        return if (raw >= 0x8000) raw - 0x1_0000 else raw
    }

    private fun signedSequenceDistance(sequence: Int, expected: Int): Int {
        val raw = (sequence - expected) and 0xffff
        return if (raw >= 0x8000) raw - 0x1_0000 else raw
    }

    private fun nalType(unit: ByteArray): Int = unit[0].toInt() and 0x1f

    private fun u16(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xff) shl 8) or (bytes[offset + 1].toInt() and 0xff)

    /** Extracts SPS and PPS NAL units from an `avcC` box in an MP4 sample description. */
    private fun parameterSetsInSampleDescription(data: ByteArray): List<ByteArray>? {
        if (data.size < 8) return null
        var avcC = -1
        for (offset in 4..data.size - 4) {
            if (data[offset] == 'a'.code.toByte() && data[offset + 1] == 'v'.code.toByte() &&
                data[offset + 2] == 'c'.code.toByte() && data[offset + 3] == 'C'.code.toByte()
            ) {
                avcC = offset
                break
            }
        }
        if (avcC < 0) return null

        val boxStart = avcC - 4
        val boxSize = u32(data, boxStart)
        val end = minOf(data.size.toLong(), boxStart.toLong() + boxSize).toInt()
        var offset = avcC + 4
        if (offset > end - 5) return null
        offset += 5 // configurationVersion, profile, compatibility, level, lengthSizeMinusOne.
        if (offset >= end) return null

        val units = mutableListOf<ByteArray>()
        val spsCount = data[offset].toInt() and 0x1f
        offset += 1
        if (readParameterSets(data, units, spsCount, end, offset).also { offset = it } < 0) return null
        if (offset >= end) return null
        val ppsCount = data[offset].toInt() and 0xff
        offset += 1
        if (readParameterSets(data, units, ppsCount, end, offset).also { offset = it } < 0) return null
        if (units.none { nalType(it) == SPS } || units.none { nalType(it) == PPS }) return null
        return units
    }

    /** Returns the next offset, or -1 when a length-prefixed NAL list is malformed. */
    private fun readParameterSets(
        data: ByteArray,
        units: MutableList<ByteArray>,
        count: Int,
        end: Int,
        start: Int,
    ): Int {
        var offset = start
        repeat(count) {
            if (offset > end - 2) return -1
            val length = u16(data, offset)
            offset += 2
            if (length < 1 || length > end - offset || units.size >= MAXIMUM_NAL_UNITS) return -1
            units += data.copyOfRange(offset, offset + length)
            offset += length
        }
        return offset
    }

    private fun u32(bytes: ByteArray, offset: Int): Long =
        ((bytes[offset].toLong() and 0xff) shl 24) or
            ((bytes[offset + 1].toLong() and 0xff) shl 16) or
            ((bytes[offset + 2].toLong() and 0xff) shl 8) or
            (bytes[offset + 3].toLong() and 0xff)
}

/** Allows callers to name the result types without qualifying the depacketizer. */
typealias AccessUnit = H264Depacketizer.AccessUnit
typealias Output = H264Depacketizer.Output
