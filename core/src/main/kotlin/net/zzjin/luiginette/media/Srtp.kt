// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin implementation of RFC 3711 and RFC 6188 AES_CM_256_HMAC_SHA1_80.

package net.zzjin.luiginette.media

import java.nio.ByteBuffer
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
    private val rtpCipherKey: SecretKeySpec
    private val rtpMacKey: SecretKeySpec
    private val rtcpCipherKey: SecretKeySpec
    private val rtcpMacKey: SecretKeySpec
    private val aesCipher: Cipher = Cipher.getInstance("AES/CTR/NoPadding")
    private val sha1Mac: Mac = Mac.getInstance("HmacSHA1")
    private val ivScratch = ByteArray(16)
    private val rocScratch = ByteArray(4)
    private var keystreamScratch = ByteArray(0)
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
        rtpCipherKey = SecretKeySpec(encryptionKey, "AES")
        rtpMacKey = SecretKeySpec(authenticationKey, "HmacSHA1")
        rtcpCipherKey = SecretKeySpec(rtcpEncryptionKey, "AES")
        rtcpMacKey = SecretKeySpec(rtcpAuthenticationKey, "HmacSHA1")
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
        val index = state.nextOutboundIndex(sequence)
        val result = ByteArray(rtp.size + TAG_LENGTH)
        rtp.copyInto(result)
        val payloadLength = rtp.size - headerLength
        if (payloadLength > 0) {
            cryptInPlace(result, headerLength, payloadLength, rtpCipherKey, encryptionSalt, ssrc, index)
        }
        val tag = hmacWithRoc(rtpMacKey, result, rtp.size, (index ushr 16).toInt())
        tag.copyInto(result, destinationOffset = rtp.size, startIndex = 0, endIndex = TAG_LENGTH)
        return result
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
        val existing = rtpStreams[ssrc]
        return finishUnprotect(packet, headerLength, ssrc, sequence, existing)
    }

    /**
     * Verifies and decrypts an SRTP packet from a sender that may have jumped ahead by more than
     * half the sequence space (e.g. while the viewer was backgrounded). Tries rollover counters
     * from the stream's current ROC up to [maximumRollovers] ahead without mutating stream state
     * unless a candidate authenticates.
     */
    @Synchronized
    fun unprotectAfterJump(packet: ByteArray, maximumRollovers: Int = 16): ByteArray {
        val firstError = try {
            return unprotect(packet)
        } catch (error: SrtpException) {
            if (error.failure != Failure.REPLAY && error.failure != Failure.AUTHENTICATION) throw error
            error
        }
        requirePacket(packet.size in RTP_MINIMUM_PROTECTED_LENGTH..MAX_PACKET_LENGTH)
        val headerLength = rtpHeaderLength(packet)
        requirePacket(packet.size >= headerLength + TAG_LENGTH)
        val ssrc = u32(packet, 8)
        val state = rtpStreams[ssrc] ?: throw firstError
        if (state.highestIndex < 0) throw firstError
        val sequence = u16(packet, 2)
        val currentRoc = state.highestIndex ushr 16
        val bodyLength = packet.size - TAG_LENGTH
        for (step in 0..maxOf(0, maximumRollovers)) {
            val candidateRoc = currentRoc + step
            if (candidateRoc > MAX_ROC) break
            val index = (candidateRoc shl 16) or sequence.toLong()
            if (index <= state.highestIndex) continue
            val expected = hmacWithRoc(rtpMacKey, packet, bodyLength, candidateRoc.toInt())
            if (!tagEquals(expected, packet, bodyLength)) continue
            val clear = packet.copyOfRange(0, bodyLength)
            val payloadLength = clear.size - headerLength
            if (payloadLength > 0) {
                cryptInPlace(clear, headerLength, payloadLength, rtpCipherKey, encryptionSalt, ssrc, index)
            }
            validateRtpPadding(clear, headerLength)
            state.accept(index)
            return clear
        }
        throw firstError
    }

    private fun finishUnprotect(
        packet: ByteArray,
        headerLength: Int,
        ssrc: Int,
        sequence: Int,
        existing: RtpState?,
    ): ByteArray {
        val index = if (existing != null) {
            val candidate = existing.inboundIndex(sequence)
            if (candidate < 0L || existing.seen(candidate)) throw SrtpException(Failure.REPLAY)
            candidate
        } else {
            sequence.toLong()
        }
        val bodyLength = packet.size - TAG_LENGTH
        val expected = hmacWithRoc(rtpMacKey, packet, bodyLength, (index ushr 16).toInt())
        if (!tagEquals(expected, packet, bodyLength)) {
            throw SrtpException(Failure.AUTHENTICATION)
        }
        val clear = packet.copyOfRange(0, bodyLength)
        val payloadLength = clear.size - headerLength
        if (payloadLength > 0) {
            cryptInPlace(clear, headerLength, payloadLength, rtpCipherKey, encryptionSalt, ssrc, index)
        }
        validateRtpPadding(clear, headerLength)
        val state = existing ?: RtpState(replayWindow).also { rtpStreams[ssrc] = it }
        state.accept(index)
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
        val result = ByteArray(packet.size + SRTCP_INDEX_LENGTH + TAG_LENGTH)
        packet.copyInto(result)
        val trailer = E_BIT or index.toInt()
        if (packet.size > RTCP_HEADER_LENGTH) {
            cryptInPlace(result, RTCP_HEADER_LENGTH, packet.size - RTCP_HEADER_LENGTH,
                rtcpCipherKey, rtcpEncryptionSalt, ssrc, index)
        }
        putIntBe(result, packet.size, trailer)
        val authenticatedLength = packet.size + SRTCP_INDEX_LENGTH
        val tag = hmacSlice(rtcpMacKey, result, authenticatedLength)
        tag.copyInto(result, destinationOffset = authenticatedLength, startIndex = 0, endIndex = TAG_LENGTH)
        return result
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
        requirePacket(encrypted)
        val index = trailer and SRTCP_INDEX_MASK
        val ssrc = u32(packet, 4)
        val existing = rtcpStreams[ssrc]
        if (existing != null && existing.seen(index)) throw SrtpException(Failure.REPLAY)
        val authenticatedLength = packet.size - TAG_LENGTH
        val expected = hmacSlice(rtcpMacKey, packet, authenticatedLength)
        if (!tagEquals(expected, packet, authenticatedLength)) {
            throw SrtpException(Failure.AUTHENTICATION)
        }
        val clear = packet.copyOfRange(0, trailerOffset)
        if (clear.size > RTCP_HEADER_LENGTH) {
            cryptInPlace(clear, RTCP_HEADER_LENGTH, clear.size - RTCP_HEADER_LENGTH,
                rtcpCipherKey, rtcpEncryptionSalt, ssrc, index.toLong())
        }
        validateRtcp(clear)
        rtcpStreams.getOrPut(ssrc) { RtcpState(replayWindow) }.accept(index)
        return clear
    }

    private fun cryptInPlace(
        buffer: ByteArray,
        offset: Int,
        length: Int,
        keySpec: SecretKeySpec,
        salt: ByteArray,
        ssrc: Int,
        index: Long,
    ) {
        salt.copyInto(ivScratch, destinationOffset = 0, startIndex = 0, endIndex = SALT_LENGTH)
        ivScratch[14] = 0
        ivScratch[15] = 0
        ivScratch[4] = (ivScratch[4].toInt() xor (ssrc ushr 24)).toByte()
        ivScratch[5] = (ivScratch[5].toInt() xor (ssrc ushr 16)).toByte()
        ivScratch[6] = (ivScratch[6].toInt() xor (ssrc ushr 8)).toByte()
        ivScratch[7] = (ivScratch[7].toInt() xor ssrc).toByte()
        var value = index
        for (i in 13 downTo 8) {
            ivScratch[i] = (ivScratch[i].toInt() xor value.toInt()).toByte()
            value = value ushr 8
        }
        if (keystreamScratch.size < length) keystreamScratch = ByteArray(maxOf(length, 2048))
        aesCipher.init(Cipher.ENCRYPT_MODE, keySpec, IvParameterSpec(ivScratch))
        val produced = aesCipher.doFinal(buffer, offset, length, keystreamScratch, 0)
        keystreamScratch.copyInto(buffer, destinationOffset = offset, startIndex = 0, endIndex = produced)
    }

    private fun hmacWithRoc(keySpec: SecretKeySpec, input: ByteArray, length: Int, roc: Int): ByteArray {
        putIntBe(rocScratch, 0, roc)
        sha1Mac.init(keySpec)
        sha1Mac.update(input, 0, length)
        sha1Mac.update(rocScratch, 0, 4)
        return sha1Mac.doFinal()
    }

    private fun hmacSlice(keySpec: SecretKeySpec, input: ByteArray, length: Int): ByteArray {
        sha1Mac.init(keySpec)
        sha1Mac.update(input, 0, length)
        return sha1Mac.doFinal()
    }

    private fun tagEquals(expected: ByteArray, packet: ByteArray, offset: Int): Boolean {
        var diff = 0
        for (i in 0 until TAG_LENGTH) {
            diff = diff or (expected[i].toInt() xor packet[offset + i].toInt())
        }
        return diff == 0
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

    private class ReplayWindow(private val size: Int) {
        private var highest: Long = -1L
        private var bitmap: LongArray? = null

        val highestIndex: Long get() = highest

        fun seen(index: Long): Boolean {
            if (highest < 0L || index < 0L) return false
            val bits = bitmap ?: return false
            val distance = highest - index
            if (distance < 0L) return false
            if (distance >= size) return true
            return (bits[(distance / 64).toInt()] ushr ((distance % 64).toInt()) and 1L) != 0L
        }

        fun accept(index: Long) {
            if (index < 0L) throw SrtpException(Failure.REPLAY)
            val bits = bitmap ?: LongArray((size + 63) / 64).also { bitmap = it }
            if (highest < 0L) {
                highest = index
                bits[0] = 1L
                return
            }
            val delta = index - highest
            if (delta > 0L) {
                shift(bits, delta)
                highest = index
                bits[0] = bits[0] or 1L
            } else {
                val distance = -delta
                if (distance >= size) throw SrtpException(Failure.REPLAY)
                val word = (distance / 64).toInt()
                val bit = (distance % 64).toInt()
                if ((bits[word] ushr bit and 1L) != 0L) throw SrtpException(Failure.REPLAY)
                bits[word] = bits[word] or (1L shl bit)
            }
        }

        private fun shift(bits: LongArray, delta: Long) {
            if (delta >= size) {
                bits.fill(0)
                return
            }
            val shiftBits = delta.toInt()
            val words = shiftBits / 64
            val remainder = shiftBits % 64
            for (i in bits.indices.reversed()) {
                var value = if (i >= words) bits[i - words] else 0L
                if (remainder != 0) {
                    val lower = if (i > words) bits[i - words - 1] else 0L
                    value = (value shl remainder) or (lower ushr (64 - remainder))
                }
                bits[i] = value
            }
            val extraBits = bits.size * 64 - size
            if (extraBits > 0) bits[bits.lastIndex] = bits.last() and (-1L ushr extraBits)
        }
    }

    private class RtpState(private val windowSize: Int) {
        private val inboundWindow = ReplayWindow(windowSize)
        private val outboundWindow = ReplayWindow(maxOf(windowSize, 128))
        private var outboundInitialised = false
        private var outboundSequence = 0
        private var outboundRoc = 0L

        val highestIndex: Long get() = inboundWindow.highestIndex

        fun nextOutboundIndex(sequence: Int): Long {
            val nextRoc: Long
            if (!outboundInitialised) {
                nextRoc = 0L
            } else {
                val localSequence = outboundSequence
                val guessedRoc = when {
                    localSequence < SEQUENCE_HALF && sequence - localSequence > SEQUENCE_HALF ->
                        if (outboundRoc > 0L) outboundRoc - 1 else 0L
                    localSequence >= SEQUENCE_HALF && localSequence - sequence > SEQUENCE_HALF -> outboundRoc + 1
                    else -> outboundRoc
                }
                nextRoc = if (guessedRoc > outboundRoc) guessedRoc else outboundRoc
            }
            if (nextRoc > MAX_ROC) throw SrtpException(Failure.KEY_EXPIRED)
            val index = (nextRoc shl 16) or sequence.toLong()
            if (index < 0L || outboundWindow.seen(index)) throw SrtpException(Failure.REPLAY)
            outboundInitialised = true
            outboundSequence = sequence
            outboundRoc = nextRoc
            outboundWindow.accept(index)
            return index
        }

        fun inboundIndex(sequence: Int): Long {
            val highest = inboundWindow.highestIndex
            if (highest < 0L) return sequence.toLong()
            val localRoc = highest ushr 16
            val localSequence = highest and 0xffffL
            val guessedRoc = when {
                localSequence < SEQUENCE_HALF && sequence - localSequence > SEQUENCE_HALF ->
                    if (localRoc > 0L) localRoc - 1 else 0L
                localSequence >= SEQUENCE_HALF && localSequence - sequence > SEQUENCE_HALF -> localRoc + 1
                else -> localRoc
            }
            if (guessedRoc < 0L || guessedRoc > MAX_ROC) throw SrtpException(Failure.REPLAY)
            return (guessedRoc shl 16) or sequence.toLong()
        }

        fun seen(index: Long): Boolean = inboundWindow.seen(index)

        fun accept(index: Long) = inboundWindow.accept(index)
    }

    private class RtcpState(private val windowSize: Int) {
        private val window = ReplayWindow(windowSize)
        var outboundIndex = -1

        fun nextOutboundIndex(): Long {
            if (outboundIndex == SRTCP_INDEX_MASK) throw SrtpException(Failure.KEY_EXPIRED)
            outboundIndex++
            return outboundIndex.toLong()
        }

        fun seen(index: Int): Boolean = window.seen(index.toLong())

        fun accept(index: Int) = window.accept(index.toLong())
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

        fun aesCtr(key: ByteArray, iv: ByteArray, length: Int): ByteArray {
            val cipher = Cipher.getInstance("AES/CTR/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            return cipher.doFinal(ByteArray(length))
        }

        fun putIntBe(bytes: ByteArray, offset: Int, value: Int) {
            bytes[offset] = (value ushr 24).toByte()
            bytes[offset + 1] = (value ushr 16).toByte()
            bytes[offset + 2] = (value ushr 8).toByte()
            bytes[offset + 3] = value.toByte()
        }

        fun u16(bytes: ByteArray, offset: Int): Int = ((bytes[offset].toInt() and 0xff) shl 8) or (bytes[offset + 1].toInt() and 0xff)
        fun u32(bytes: ByteArray, offset: Int): Int = ByteBuffer.wrap(bytes, offset, 4).int
        fun requirePacket(condition: Boolean) { if (!condition) throw SrtpException(Failure.INVALID_PACKET) }
    }
}
