// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package net.zzjin.luiginette.media

/** One complete coded picture from either video leg codec, ready for the decoder. */
sealed interface MediaPicture {
    val codec: MediaVideoCodec
    val timestamp: Long
    val isKeyframe: Boolean
    val isRefresh: Boolean
    val wantsAcknowledgement: Boolean
}

/** An H.264 picture assembled by [H264Depacketizer]. */
data class H264Picture(val unit: H264Depacketizer.AccessUnit) : MediaPicture {
    override val codec: MediaVideoCodec = MediaVideoCodec.H264
    override val timestamp: Long = unit.timestamp
    override val isKeyframe: Boolean = unit.isKeyframe
    override val isRefresh: Boolean = unit.isRefresh
    override val wantsAcknowledgement: Boolean = unit.wantsAcknowledgement
}

/** An HEVC picture assembled by [HevcDepacketizer]. NAL units carry their two-byte headers. */
class HevcPicture(
    val nalUnits: List<ByteArray>,
    override val timestamp: Long,
    val ssrc: Long,
    override val isKeyframe: Boolean,
    override val isRefresh: Boolean,
    override val wantsAcknowledgement: Boolean,
) : MediaPicture {
    override val codec: MediaVideoCodec = MediaVideoCodec.HEVC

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
        if (other !is HevcPicture) return false
        return timestamp == other.timestamp && ssrc == other.ssrc && isKeyframe == other.isKeyframe &&
            isRefresh == other.isRefresh && wantsAcknowledgement == other.wantsAcknowledgement &&
            nalUnits.size == other.nalUnits.size &&
            nalUnits.zip(other.nalUnits).all { (a, b) -> a.contentEquals(b) }
    }

    override fun hashCode(): Int {
        var result = timestamp.hashCode()
        result = 31 * result + ssrc.hashCode()
        result = 31 * result + isKeyframe.hashCode()
        result = 31 * result + isRefresh.hashCode()
        result = 31 * result + wantsAcknowledgement.hashCode()
        result = 31 * result + nalUnits.fold(1) { h, unit -> 31 * h + unit.contentHashCode() }
        return result
    }
}
