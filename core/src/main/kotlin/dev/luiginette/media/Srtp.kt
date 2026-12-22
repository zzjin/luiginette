// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin implementation of RFC 3711 and RFC 6188 AES_CM_256_HMAC_SHA1_80.

package dev.luiginette.media

import java.nio.ByteBuffer
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

typealias Direction = SrtpSession.Direction

/** One direction of AES_CM_256_HMAC_SHA1_80 SRTP and SRTCP. */
class SrtpSession(
    direction: Direction,
    masterKey: ByteArray,
    replayWindow: Int = 2048,
) {
    enum class Direction { INBOUND, OUTBOUND }

    /** The reason an authenticated packet cannot be accepted. */
    enum class Failure {
        AUTHENTICATION,
        REPLAY,
        INVALID_PACKET,
        WRONG_DIRECTION,
        KEY_EXPIRED,
    }

    /** A protocol failure, with no packet or key material in its message. */
    class SrtpException(val failure: Failure) : IllegalArgumentException(failure.name)

    private val direction = direction
    private val encryptionKey: ByteArray
    private val authenticationKey: ByteArray
    private val encryptionSalt: ByteArray
    private val rtcpEncryptionKey: ByteArray
    private val rtcpAuthenticationKey: ByteArray
    private val rtcpEncryptionSalt: ByteArray
    private val replayWindow: Int = replayWindow
    private val rtpStreams = HashMap<Int, RtpState>()
    private val rtcpStreams = HashMap<Int, RtcpState>()

    init {
        require(masterKey.size == MASTER_KEY_LENGTH) { "master key must be 46 bytes" }
        require(replayWindow in MIN_REPLAY_WINDOW..MAX_REPLAY_WINDOW) {
            "replay window must be between $MIN_REPLAY_WINDOW and $MAX_REPLAY_WINDOW"
        }
        val key = masterKey.copyOfRange(0, MASTER_KEY_LENGTH_BYTES)
        val salt = masterKey.copyOfRange(MASTER_KEY_LENGTH_BYTES, MASTER_KEY_LENGTH)
        encryptionKey = derive(key, salt, 0x00, AES_KEY_LENGTH)
        authenticationKey = derive(key, salt, 0x01, HMAC_KEY_LENGTH)
        encryptionSalt = derive(key, salt, 0x02, SALT_LENGTH)
        rtcpEncryptionKey = derive(key, salt, 0x03, AES_KEY_LENGTH)
        rtcpAuthenticationKey = derive(key, salt, 0x04, HMAC_KEY_LENGTH)
        rtcpEncryptionSalt = derive(key, salt, 0x05, SALT_LENGTH)
        key.fill(0)
        salt.fill(0)
    }

    /** Encrypts and authenticates one RTP packet. */
    @Synchronized
    fun protect(rtp: ByteArray): ByteArray {
        checkDirection(Direction.OUTBOUND)
        val headerLength = rtpHeaderLength(rtp)
        requirePacket(rtp.size in headerLength..MAX_PROTECTED_RTP_INPUT_LENGTH)
        validateRtpPadding(rtp, headerLength)
        val ssrc = u32(rtp, 8)
        val state = rtpStreams.getOrPut(ssrc) { RtpState(replayWindow) }
        val sequence = u16(rtp, 2)
        val index = state.outboundIndex(sequence)
        val protected = rtp.copyOf()
        val payloadLength = protected.size - headerLength
        if (payloadLength > 0) {
            crypt(protected, headerLength, payloadLength, encryptionKey, encryptionSalt, ssrc, index)
        }
        val tagInput = protected + intBytes((index ushr 16).toInt())
        val tag = hmac(authenticationKey, tagInput)
        return protected + tag.copyOf(TAG_LENGTH)
    }

    /** Verifies and decrypts one SRTP packet. */
    @Synchronized
    fun unprotect(packet: ByteArray): ByteArray {
        checkDirection(Direction.INBOUND)
        requirePacket(packet.size in RTP_MINIMUM_PROTECTED_LENGTH..MAX_PACKET_LENGTH)
        val headerLength = rtpHeaderLength(packet)
        requirePacket(packet.size >= headerLength + TAG_LENGTH)
        val ssrc = u32(packet, 8)
        val sequence = u16(packet, 2)
        val state = rtpStreams[ssrc]
        val candidate = state ?: RtpState(replayWindow)
        val index = candidate.inboundIndex(sequence)
        val bodyLength = packet.size - TAG_LENGTH
        val expected = hmac(authenticationKey, packet.copyOfRange(0, bodyLength) + intBytes((index ushr 16).toInt()))
        if (!MessageDigest.isEqual(expected.copyOf(TAG_LENGTH), packet.copyOfRange(bodyLength, packet.size))) {
            throw SrtpException(Failure.AUTHENTICATION)
        }
        val clear = packet.copyOfRange(0, bodyLength)
        val payloadLength = clear.size - headerLength
        if (payloadLength > 0) {
            crypt(clear, headerLength, payloadLength, encryptionKey, encryptionSalt, ssrc, index)
        }
        validateRtpPadding(clear, headerLength)
        candidate.accept(index)
        if (state == null) rtpStreams[ssrc] = candidate
        return clear
    }

    /** Encrypts and authenticates one RTCP packet as SRTCP. */
    @Synchronized
    fun protectRtcp(packet: ByteArray): ByteArray {
        checkDirection(Direction.OUTBOUND)
        requirePacket(packet.size in RTCP_MINIMUM_LENGTH..MAX_PROTECTED_RTCP_INPUT_LENGTH)
        validateRtcp(packet)
        val ssrc = u32(packet, 4)
        val state = rtcpStreams.getOrPut(ssrc) { RtcpState(replayWindow) }
        val index = state.nextOutboundIndex()
        val clear = packet.copyOf()
        val encrypted = clear.copyOf()
        val trailer = E_BIT or index.toInt()
        val trailerBytes = intBytes(trailer)
        if (encrypted.size > RTCP_HEADER_LENGTH) {
            crypt(encrypted, RTCP_HEADER_LENGTH, encrypted.size - RTCP_HEADER_LENGTH,
                rtcpEncryptionKey, rtcpEncryptionSalt, ssrc, index.toLong())
        }
        val authenticated = encrypted + trailerBytes
        return authenticated + hmac(rtcpAuthenticationKey, authenticated).copyOf(TAG_LENGTH)
    }

    /** Verifies and decrypts one SRTCP packet. */
    @Synchronized
    fun unprotectRtcp(packet: ByteArray): ByteArray {
        checkDirection(Direction.INBOUND)
        requirePacket(packet.size in RTCP_MINIMUM_PROTECTED_LENGTH..MAX_PACKET_LENGTH)
        val trailerOffset = packet.size - TAG_LENGTH - SRTCP_INDEX_LENGTH
        requirePacket(trailerOffset >= RTCP_HEADER_LENGTH)
        val trailer = u32(packet, trailerOffset)
        val encrypted = trailer and E_BIT != 0
        val index = trailer and SRTCP_INDEX_MASK
        val ssrc = u32(packet, 4)
        val state = rtcpStreams[ssrc]
        val candidate = state ?: RtcpState(replayWindow)
        val authenticatedLength = packet.size - TAG_LENGTH
        val expected = hmac(rtcpAuthenticationKey, packet.copyOfRange(0, authenticatedLength))
        if (!MessageDigest.isEqual(expected.copyOf(TAG_LENGTH), packet.copyOfRange(authenticatedLength, packet.size))) {
            throw SrtpException(Failure.AUTHENTICATION)
        }
        requirePacket(encrypted)
        if (candidate.seen(index)) throw SrtpException(Failure.REPLAY)
        val clear = packet.copyOfRange(0, trailerOffset)
        if (clear.size > RTCP_HEADER_LENGTH) {
            crypt(clear, RTCP_HEADER_LENGTH, clear.size - RTCP_HEADER_LENGTH,
                rtcpEncryptionKey, rtcpEncryptionSalt, ssrc, index.toLong())
        }
        validateRtcp(clear)
        candidate.accept(index)
        if (state == null) rtcpStreams[ssrc] = candidate
        return clear
    }

    /** Discards all RTP and SRTCP state associated with an SSRC. */
    @Synchronized
    fun removeStream(ssrc: Int) {
        rtpStreams.remove(ssrc)
        rtcpStreams.remove(ssrc)
    }

    private fun checkDirection(expected: Direction) {
        if (direction != expected) throw SrtpException(Failure.WRONG_DIRECTION)
    }

    private fun rtpHeaderLength(packet: ByteArray): Int {
        requirePacket(packet.size >= RTP_HEADER_LENGTH)
        requirePacket((packet[0].toInt() and 0xff) ushr 6 == RTP_VERSION)
        val csrcCount = packet[0].toInt() and 0x0f
        val hasExtension = packet[0].toInt() and 0x10 != 0
        val length = RTP_HEADER_LENGTH + csrcCount * 4
        requirePacket(length <= packet.size)
        if (!hasExtension) return length
        requirePacket(packet.size >= length + 4)
        val extensionWords = u16(packet, length + 2)
        val extendedLength = length + 4 + extensionWords * 4
        requirePacket(extendedLength <= packet.size)
        return extendedLength
    }

    private fun validateRtpPadding(packet: ByteArray, headerLength: Int) {
        if (packet.isEmpty() || packet[0].toInt() and 0x20 == 0) return
        val padding = packet.last().toInt() and 0xff
        requirePacket(padding in 1..packet.size - headerLength)
    }

    private fun validateRtcp(packet: ByteArray) {
        requirePacket(packet.size >= RTCP_MINIMUM_LENGTH)
        var offset = 0
        while (offset < packet.size) {
            requirePacket(packet.size - offset >= RTCP_HEADER_LENGTH)
            requirePacket(((packet[offset].toInt() and 0xff) ushr 6) == RTP_VERSION)
            val lengthWords = u16(packet, offset + 2)
            val blockLength = (lengthWords + 1) * 4
            requirePacket(blockLength >= RTCP_HEADER_LENGTH && blockLength <= packet.size - offset)
            offset += blockLength
        }
        requirePacket(offset == packet.size)
    }

    private class RtpState(private val windowSize: Int) {
        var outboundInitialised = false
        var outboundSequence = 0
        var outboundRoc = 0L
        var highestIndex = -1L
        val received = LongArray((windowSize + 63) / 64)

        fun outboundIndex(sequence: Int): Long {
            if (!outboundInitialised) {
                outboundInitialised = true
                outboundSequence = sequence
                return sequence.toLong()
            }
            val previous = outboundSequence
            if (sequence < previous && previous - sequence > SEQUENCE_HALF) outboundRoc++
            else if (sequence > previous && sequence - previous > SEQUENCE_HALF && outboundRoc > 0) outboundRoc--
            outboundSequence = sequence
            if (outboundRoc > MAX_ROC) throw SrtpException(Failure.KEY_EXPIRED)
            return (outboundRoc shl 16) or sequence.toLong()
        }

        fun inboundIndex(sequence: Int): Long {
            if (highestIndex < 0) return sequence.toLong()
            val localRoc = highestIndex ushr 16
            val localSequence = highestIndex and 0xffffL
            val guessedRoc = when {
                localSequence < SEQUENCE_HALF && sequence - localSequence > SEQUENCE_HALF -> localRoc - 1
                localSequence >= SEQUENCE_HALF && localSequence - sequence > SEQUENCE_HALF -> localRoc + 1
                else -> localRoc
            }
            if (guessedRoc < 0 || guessedRoc > MAX_ROC) throw SrtpException(Failure.REPLAY)
            return (guessedRoc shl 16) or sequence.toLong()
        }

        fun accept(index: Long) {
            if (highestIndex < 0) {
                highestIndex = index
                setBit(0)
                return
            }
            val delta = index - highestIndex
            if (delta > 0) {
                shift(delta)
                highestIndex = index
                setBit(0)
            } else {
                val distance = -delta
                if (distance >= windowSize || getBit(distance.toInt())) throw SrtpException(Failure.REPLAY)
                setBit(distance.toInt())
            }
        }

        private fun shift(delta: Long) {
            if (delta >= windowSize) {
                received.fill(0)
                return
            }
            val bits = delta.toInt()
            val words = bits / 64
            val remainder = bits % 64
            for (i in received.indices.reversed()) {
                var value = if (i >= words) received[i - words] else 0L
                if (remainder != 0) {
                    val lower = if (i > words) received[i - words - 1] else 0L
                    value = (value shl remainder) or (lower ushr (64 - remainder))
                }
                received[i] = value
            }
            val extraBits = received.size * 64 - windowSize
            if (extraBits > 0) received[received.lastIndex] = received.last() and (-1L ushr extraBits)
        }

        private fun getBit(distance: Int): Boolean = (received[distance / 64] ushr (distance % 64) and 1L) != 0L
        private fun setBit(distance: Int) { received[distance / 64] = received[distance / 64] or (1L shl (distance % 64)) }
    }

    private class RtcpState(private val windowSize: Int) {
        var outboundIndex = -1
        var highestIndex = -1L
        val received = LongArray((windowSize + 63) / 64)

        fun nextOutboundIndex(): Long {
            if (outboundIndex == SRTCP_INDEX_MASK) throw SrtpException(Failure.KEY_EXPIRED)
            outboundIndex++
            return outboundIndex.toLong()
        }

        fun seen(index: Int): Boolean {
            if (highestIndex < 0) return false
            val distance = highestIndex - index.toLong()
            return distance >= 0 && distance < windowSize && getBit(distance.toInt())
        }

        fun accept(index: Int) {
            if (highestIndex < 0) {
                highestIndex = index.toLong()
                setBit(0)
                return
            }
            val delta = index.toLong() - highestIndex
            if (delta > 0) {
                shift(delta)
                highestIndex = index.toLong()
                setBit(0)
            } else {
                val distance = -delta
                if (distance >= windowSize || getBit(distance.toInt())) throw SrtpException(Failure.REPLAY)
                setBit(distance.toInt())
            }
        }

        private fun shift(delta: Long) {
            if (delta >= windowSize) {
                received.fill(0)
                return
            }
            val bits = delta.toInt()
            val words = bits / 64
            val remainder = bits % 64
            for (i in received.indices.reversed()) {
                var value = if (i >= words) received[i - words] else 0L
                if (remainder != 0) {
                    val lower = if (i > words) received[i - words - 1] else 0L
                    value = (value shl remainder) or (lower ushr (64 - remainder))
                }
                received[i] = value
            }
            val extraBits = received.size * 64 - windowSize
            if (extraBits > 0) received[received.lastIndex] = received.last() and (-1L ushr extraBits)
        }

        private fun getBit(distance: Int): Boolean =
            (received[distance / 64] ushr (distance % 64) and 1L) != 0L

        private fun setBit(distance: Int) {
            received[distance / 64] = received[distance / 64] or (1L shl (distance % 64))
        }
    }

    private companion object {
        const val MASTER_KEY_LENGTH = 46
        const val MASTER_KEY_LENGTH_BYTES = 32
        const val AES_KEY_LENGTH = 32
        const val HMAC_KEY_LENGTH = 20
        const val SALT_LENGTH = 14
        const val TAG_LENGTH = 10
        const val RTP_VERSION = 2
        const val RTP_HEADER_LENGTH = 12
        const val RTP_MINIMUM_PROTECTED_LENGTH = RTP_HEADER_LENGTH + TAG_LENGTH
        const val RTCP_HEADER_LENGTH = 8
        const val RTCP_MINIMUM_LENGTH = RTCP_HEADER_LENGTH
        const val RTCP_MINIMUM_PROTECTED_LENGTH = RTCP_MINIMUM_LENGTH + 4 + TAG_LENGTH
        const val SRTCP_INDEX_LENGTH = 4
        const val E_BIT = 0x80000000.toInt()
        const val SRTCP_INDEX_MASK = 0x7fffffff
        const val MAX_PACKET_LENGTH = 65_535
        const val MAX_PROTECTED_RTP_INPUT_LENGTH = MAX_PACKET_LENGTH - TAG_LENGTH
        const val MAX_PROTECTED_RTCP_INPUT_LENGTH = MAX_PACKET_LENGTH - SRTCP_INDEX_LENGTH - TAG_LENGTH
        const val MIN_REPLAY_WINDOW = 64
        const val MAX_REPLAY_WINDOW = 0x7fff
        const val SEQUENCE_HALF = 0x8000
        const val MAX_ROC = 0xffff_ffffL

        fun derive(masterKey: ByteArray, masterSalt: ByteArray, label: Int, length: Int): ByteArray {
            val counter = masterSalt.copyOf()
            counter[7] = (counter[7].toInt() xor label).toByte()
            return aesCtr(masterKey, counter + byteArrayOf(0, 0), length)
        }

        fun crypt(packet: ByteArray, offset: Int, length: Int, key: ByteArray, salt: ByteArray, ssrc: Int, index: Long) {
            val iv = salt.copyOf() + byteArrayOf(0, 0)
            val ssrcBytes = intBytes(ssrc)
            for (i in 0 until 4) iv[4 + i] = (iv[4 + i].toInt() xor ssrcBytes[i].toInt()).toByte()
            val indexBytes = longBytes(index)
            for (i in 0 until 6) iv[13 - i] = (iv[13 - i].toInt() xor indexBytes[7 - i].toInt()).toByte()
            val stream = aesCtr(key, iv, length)
            for (i in 0 until length) packet[offset + i] = (packet[offset + i].toInt() xor stream[i].toInt()).toByte()
        }

        fun aesCtr(key: ByteArray, iv: ByteArray, length: Int): ByteArray {
            val cipher = Cipher.getInstance("AES/CTR/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            return cipher.doFinal(ByteArray(length))
        }

        fun hmac(key: ByteArray, input: ByteArray): ByteArray {
            val mac = Mac.getInstance("HmacSHA1")
            mac.init(SecretKeySpec(key, "HmacSHA1"))
            return mac.doFinal(input)
        }

        fun intBytes(value: Int): ByteArray = ByteBuffer.allocate(4).putInt(value).array()
        fun longBytes(value: Long): ByteArray = ByteBuffer.allocate(8).putLong(value).array()
        fun u16(bytes: ByteArray, offset: Int): Int = ((bytes[offset].toInt() and 0xff) shl 8) or (bytes[offset + 1].toInt() and 0xff)
        fun u32(bytes: ByteArray, offset: Int): Int = ByteBuffer.wrap(bytes, offset, 4).int
        fun requirePacket(condition: Boolean) { if (!condition) throw SrtpException(Failure.INVALID_PACKET) }
    }
}
