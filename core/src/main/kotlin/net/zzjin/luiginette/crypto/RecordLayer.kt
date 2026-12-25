// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's ARDCrypto record layer.

package net.zzjin.luiginette.crypto

import java.nio.ByteBuffer
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec

/**
 * One connection's two independent AES-128-CBC chains. Seal and write in order, with a single
 * writer. Discard the connection on any error, including a partial write.
 */
class RecordLayer(key: ByteArray, iv: ByteArray) {
    private val secret = aes128(key)
    private val outgoing = Chain(iv)
    private val incoming = Chain(iv)
    private var failed = false

    /** One record, including its two-byte ciphertext length. Split larger messages before sealing. */
    @Synchronized
    fun seal(body: ByteArray): ByteArray {
        require(!failed && body.size <= MAX_BODY)
        val length = (2 + body.size + TRAILER + 15) / 16 * 16
        val clear = ByteArray(length)
        try {
            ByteBuffer.wrap(clear).putShort(body.size.toShort()).put(body)
            outgoing.digest(clear).copyInto(clear, length - TRAILER)
            val record = ByteBuffer.allocate(2 + length).putShort(length.toShort()).array()
            outgoing.cipher(Cipher.ENCRYPT_MODE).doFinal(clear, 0, length, record, 2)
            outgoing.advance(record)
            return record
        } finally {
            clear.fill(0)
        }
    }

    /** Opens exactly one length-prefixed record. A framing or integrity failure ends both chains. */
    @Synchronized
    fun open(record: ByteArray): ByteArray {
        require(!failed)
        failed = true
        val length = record.size - 2
        require(length in 32..65_520 && length % 16 == 0 && record.u16() == length)
        val clear = incoming.cipher(Cipher.DECRYPT_MODE).doFinal(record, 2, length)
        try {
            val covered = length - TRAILER
            val expected = incoming.digest(clear)
            val trailer = clear.copyOfRange(covered, length)
            require(MessageDigest.isEqual(expected, trailer))
            val size = clear.u16()
            require(size <= covered - 2)
            val body = clear.copyOfRange(2, 2 + size)
            incoming.advance(record)
            failed = false
            return body
        } finally {
            clear.fill(0)
        }
    }

    private inner class Chain(iv: ByteArray) {
        init { require(iv.size == 16) }

        private val nextIv = iv.copyOf()
        private val aes = Cipher.getInstance("AES/CBC/NoPadding")
        private val sha1 = MessageDigest.getInstance("SHA-1")
        private var sequence = 0

        // JCE resets a cipher after doFinal; the protocol carries the last ciphertext block over.
        fun cipher(mode: Int): Cipher = aes.apply { init(mode, secret, IvParameterSpec(nextIv)) }

        fun advance(record: ByteArray) {
            record.copyInto(nextIv, startIndex = record.size - 16)
            sequence++
        }

        // The trailer covers the big-endian sequence number, inner length, body and filler.
        fun digest(clear: ByteArray): ByteArray {
            sha1.update(ByteBuffer.allocate(4).putInt(sequence).array())
            sha1.update(clear, 0, clear.size - TRAILER)
            return sha1.digest()
        }
    }

    private fun ByteArray.u16() = ByteBuffer.wrap(this).short.toInt() and 0xffff

    private companion object {
        const val TRAILER = 20
        const val MAX_BODY = 65_520 - 2 - TRAILER
    }
}
