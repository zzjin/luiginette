// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's ARDProtocol VideoDepacketizer HEVC path (RFC 7798).

package net.zzjin.luiginette.media

import java.io.ByteArrayOutputStream

/**
 * Reassembles RFC 7798 HEVC RTP packets into complete coded pictures. Mirrors the Swift
 * depacketizer: AP (48) aggregation, FU (49) fragmentation, keyframes are SPS+PPS plus an
 * IDR/CRA picture, and refresh pictures may pass while waiting only after an acknowledgement
 * has been sent ([acceptsRefresh]).
 */
class HevcDepacketizer {
    sealed class Output {
        data object None : Output()
        data class Picture(val picture: HevcPicture) : Output()
        data object Loss : Output()
    }

    /** Set by the pipeline after it acknowledges a picture, like Swift. */
    var acceptsRefresh: Boolean = false

    private var streamSsrc: Long? = null
    private var nextSequence: Int? = null
    private var timestamp: Long? = null
    private var units = mutableListOf<ByteArray>()
    private var fragment: ByteArrayOutputStream? = null
    private var gathered = 0
    private var pictureSpoiled = false
    private var pictureFollowsGap = false
    private var picturePackets = 0
    private var framePacketCount: Int? = null
    private var pictureRefresh = false
    private var ackWanted = false
    private var parameterSets = emptyList<ByteArray>()
    internal var waitingForRestart = true
        private set

    internal fun requireKeyframe() {
        waitingForRestart = true
        acceptsRefresh = false
    }

    /** Waits for a refresh picture when one is accepted, otherwise for a keyframe. */
    internal fun requireRefreshOrKeyframe() {
        waitingForRestart = true
    }

    fun push(packet: RtpPacket): Output {
        var output: Output = Output.None
        var followsGap = false
        if (packet.ssrc != streamSsrc) {
            if (streamSsrc != null) reset()
            streamSsrc = packet.ssrc
        } else if (nextSequence != null) {
            val distance = signedSequenceDistance(packet.sequence, nextSequence!!)
            if (distance != 0) {
                if (distance < 0 && distance >= -MAXIMUM_LATENESS) return Output.None
                followsGap = true
            }
            if (followsGap && !waitingForRestart) {
                waitingForRestart = true
                output = Output.Loss
            }
        }
        nextSequence = (packet.sequence + 1) and 0xffff

        if (packet.timestamp != timestamp) {
            beginPicture(packet.timestamp)
            pictureFollowsGap = followsGap
        } else if (followsGap) {
            pictureSpoiled = true
            fragment = null
        }

        pictureRefresh = pictureRefresh || packet.isRefresh
        ackWanted = ackWanted || packet.wantsAcknowledgement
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

    private fun completePicture(packet: RtpPacket, previous: Output): Output {
        if (pictureSpoiled || fragment != null || units.isEmpty()) {
            if (!waitingForRestart) {
                waitingForRestart = true
                return Output.Loss
            }
            return previous
        }
        var pictureUnits: List<ByteArray> = units.toList()
        val typeOf = { unit: ByteArray -> nalType(unit) }
        val inBand = pictureUnits.filter { typeOf(it) in PARAMETER_SET_TYPES }
        if (inBand.isNotEmpty()) parameterSets = inBand.map { it.copyOf() }
        // A parameter-sets-only picture is not decodable; the sets ride with the next IDR.
        if (pictureUnits.all { typeOf(it) in PARAMETER_SET_TYPES }) return previous
        val types = pictureUnits.map(typeOf)
        val isIntra = types.any { it in INTRA_TYPES }
        if (isIntra && inBand.isEmpty() && parameterSets.isNotEmpty()) {
            pictureUnits = parameterSets.map { it.copyOf() } + pictureUnits
        }
        val finalTypes = pictureUnits.map(typeOf)
        val isKeyframe = isIntra && finalTypes.contains(SPS) && finalTypes.contains(PPS)
        if (waitingForRestart) {
            if (!isKeyframe && !(pictureRefresh && acceptsRefresh)) return previous
            waitingForRestart = false
        }
        return Output.Picture(
            HevcPicture(
                nalUnits = pictureUnits.map { it.copyOf() },
                timestamp = packet.timestamp,
                ssrc = packet.ssrc,
                isKeyframe = isKeyframe,
                isRefresh = pictureRefresh,
                wantsAcknowledgement = ackWanted,
            ),
        )
    }

    private fun take(payload: ByteArray): Boolean {
        if (payload.size < 2) return false
        if (payload.size > MAXIMUM_PICTURE_SIZE - gathered) return false
        gathered += payload.size
        val type = nalType(payload)
        val taken = when (type) {
            AP -> takeAp(payload)
            FU -> takeFu(payload)
            in 0..47 -> {
                if (fragment != null) false else {
                    units += payload.copyOf()
                    true
                }
            }
            else -> false // PACI (50) and unspecified/reserved types spoil the picture.
        }
        return taken && units.size <= MAXIMUM_NAL_UNITS
    }

    private fun takeAp(payload: ByteArray): Boolean {
        if (fragment != null) return false
        var offset = 2
        while (offset < payload.size) {
            if (units.size >= MAXIMUM_NAL_UNITS || payload.size - offset < 2) return false
            val length = u16(payload, offset)
            offset += 2
            if (length < 2 || length > payload.size - offset) return false
            units += payload.copyOfRange(offset, offset + length)
            offset += length
        }
        return true
    }

    private fun takeFu(payload: ByteArray): Boolean {
        if (payload.size < 4) return false
        val header = payload[2].toInt() and 0xff
        val isStart = header and 0x80 != 0
        val isEnd = header and 0x40 != 0
        if (isStart) {
            if (fragment != null) return false
            val reconstructed = ((payload[0].toInt() and 0x81) or ((header and 0x3f) shl 1)).toByte()
            fragment = ByteArrayOutputStream(payload.size).apply {
                write(reconstructed.toInt())
                write(payload[1].toInt())
            }
        }
        val current = fragment ?: return false
        current.write(payload, 3, payload.size - 3)
        if (isEnd) {
            if (units.size >= MAXIMUM_NAL_UNITS) return false
            units += current.toByteArray()
            fragment = null
        }
        return true
    }

    private fun beginPicture(newTimestamp: Long?) {
        timestamp = newTimestamp
        units = mutableListOf()
        fragment = null
        gathered = 0
        pictureSpoiled = false
        pictureFollowsGap = false
        picturePackets = 0
        framePacketCount = null
        pictureRefresh = false
        ackWanted = false
    }

    private fun reset() {
        streamSsrc = null
        nextSequence = null
        parameterSets = emptyList()
        waitingForRestart = true
        acceptsRefresh = false
        beginPicture(null)
    }

    private fun signedSequenceDistance(sequence: Int, expected: Int): Int {
        val raw = (sequence - expected) and 0xffff
        return if (raw >= 0x8000) raw - 0x1_0000 else raw
    }

    private fun nalType(unit: ByteArray): Int = (unit[0].toInt() shr 1) and 0x3f

    private fun u16(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xff) shl 8) or (bytes[offset + 1].toInt() and 0xff)

    private companion object {
        const val MAXIMUM_PICTURE_SIZE = 32 shl 20
        const val MAXIMUM_NAL_UNITS = 1024
        const val MAXIMUM_LATENESS = 2048
        const val IDR_W_RADL = 19
        const val IDR_N_LP = 20
        const val CRA = 21
        const val VPS = 32
        const val SPS = 33
        const val PPS = 34
        const val AP = 48
        const val FU = 49
        val PARAMETER_SET_TYPES = setOf(VPS, SPS, PPS)
        val INTRA_TYPES = setOf(IDR_W_RADL, IDR_N_LP, CRA)
    }
}
