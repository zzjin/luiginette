// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin/JVM adaptation of Marionette's ARDProtocol RTP parser.

package net.zzjin.luiginette.media

/** Apple's media-control header extension, when an RTP extension is the Apple format. */
data class MediaControlInfo(
    val profile: Int,
    val longTermReferenceTimestamp: Long? = null,
    val framePacketCount: Int? = null,
    val frameSequence: Int? = null,
) {
    val version: Int get() = profile ushr 14
    val cameraStatus: Int get() = (profile ushr 8) and 0x3f
    val longTermReference: Int get() = (profile ushr 4) and 0x0f
    val isFamiliar: Boolean get() = profile ushr 8 == 0x93

    companion object {
        private const val RFC8285_ONE_BYTE = 0xbede
        private const val RFC8285_TWO_BYTE = 0x1000

        internal fun parse(profile: Int, words: ByteArray): MediaControlInfo? {
            val version = profile ushr 14
            if (version !in 1..3 || profile == RFC8285_ONE_BYTE || profile == RFC8285_TWO_BYTE) return null
            var offset = 0
            var timestamp: Long? = null
            var packetCount: Int? = null
            var sequence: Int? = null
            if (profile and 0x02 != 0) {
                require(words.size - offset >= 4) { "Short Apple RTP timestamp extension" }
                timestamp = (words[offset].toLong() and 0xff) or
                    ((words[offset + 1].toLong() and 0xff) shl 8) or
                    ((words[offset + 2].toLong() and 0xff) shl 16) or
                    ((words[offset + 3].toLong() and 0xff) shl 24)
                offset += 4
            }
            if (profile and 0x01 != 0 && version == 2) {
                require(words.size - offset >= 4) { "Short Apple RTP frame extension" }
                packetCount = ((words[offset].toInt() and 0xff) shl 8) or (words[offset + 1].toInt() and 0xff)
                sequence = ((words[offset + 2].toInt() and 0xff) shl 8) or (words[offset + 3].toInt() and 0xff)
            }
            return MediaControlInfo(profile, timestamp, packetCount, sequence)
        }
    }
}

/** The bounded header and payload of one decrypted RTP datagram. */
data class RtpPacket(
    val payloadType: Int,
    val marker: Boolean,
    val sequence: Int,
    val timestamp: Long,
    val ssrc: Long,
    val wantsAcknowledgement: Boolean,
    val isRefresh: Boolean,
    val mediaControl: MediaControlInfo?,
    val payload: ByteArray,
) {
    init {
        require(payloadType in 0..127)
        require(sequence in 0..0xffff)
        require(timestamp in 0..0xffff_ffffL)
        require(ssrc in 0..0xffff_ffffL)
    }

    override fun equals(other: Any?): Boolean = other is RtpPacket &&
        payloadType == other.payloadType && marker == other.marker && sequence == other.sequence &&
        timestamp == other.timestamp && ssrc == other.ssrc && wantsAcknowledgement == other.wantsAcknowledgement &&
        isRefresh == other.isRefresh && mediaControl == other.mediaControl && payload.contentEquals(other.payload)

    override fun hashCode(): Int {
        var result = payloadType
        result = 31 * result + marker.hashCode()
        result = 31 * result + sequence
        result = 31 * result + timestamp.hashCode()
        result = 31 * result + ssrc.hashCode()
        result = 31 * result + wantsAcknowledgement.hashCode()
        result = 31 * result + isRefresh.hashCode()
        result = 31 * result + (mediaControl?.hashCode() ?: 0)
        result = 31 * result + payload.contentHashCode()
        return result
    }

    companion object {
        const val MAX_PACKET_SIZE = 4 shl 20

        /** Parses RTP v2, including Apple's bounded media-control extension and padding. */
        fun parse(packet: ByteArray): RtpPacket {
            require(packet.size in 12..MAX_PACKET_SIZE) { "RTP packet is outside its bounds" }
            val first = packet[0].toInt() and 0xff
            require((first and 0xff) ushr 6 == 2) { "Not RTP version 2" }
            val second = packet[1].toInt() and 0xff
            var offset = 12
            val csrcCount = first and 0x0f
            require(csrcCount <= 15 && packet.size - offset >= csrcCount * 4) { "Truncated RTP CSRC list" }
            offset += csrcCount * 4

            var mediaControl: MediaControlInfo? = null
            if (first and 0x10 != 0) {
                require(packet.size - offset >= 4) { "Truncated RTP extension header" }
                val profile = u16(packet, offset)
                val wordCount = u16(packet, offset + 2)
                offset += 4
                val extensionBytes = wordCount * 4
                require(extensionBytes <= packet.size - offset) { "RTP extension exceeds packet" }
                val words = packet.copyOfRange(offset, offset + extensionBytes)
                mediaControl = try {
                    MediaControlInfo.parse(profile, words)
                } catch (error: IllegalArgumentException) {
                    // An extension that advertises the Apple shape but is too short is malformed;
                    // a different extension profile is simply skipped.
                    if (profile == 0xbede || profile == 0x1000) null else throw error
                }
                offset += extensionBytes
            }

            var end = packet.size
            if (first and 0x20 != 0) {
                val padding = packet.last().toInt() and 0xff
                require(padding > 0 && padding <= end - offset) { "RTP padding exceeds the packet" }
                end -= padding
            }
            require(offset <= end) { "RTP header exceeds packet payload" }
            val reference = mediaControl?.longTermReference ?: 0
            return RtpPacket(
                payloadType = second and 0x7f,
                marker = second and 0x80 != 0,
                sequence = u16(packet, 2),
                timestamp = u32(packet, 4),
                ssrc = u32(packet, 8),
                wantsAcknowledgement = reference and 1 != 0,
                isRefresh = reference and 2 != 0,
                mediaControl = mediaControl,
                payload = packet.copyOfRange(offset, end),
            )
        }

        private fun u16(bytes: ByteArray, offset: Int): Int =
            ((bytes[offset].toInt() and 0xff) shl 8) or (bytes[offset + 1].toInt() and 0xff)

        private fun u32(bytes: ByteArray, offset: Int): Long =
            (u16(bytes, offset).toLong() shl 16) or u16(bytes, offset + 2).toLong()
    }
}
