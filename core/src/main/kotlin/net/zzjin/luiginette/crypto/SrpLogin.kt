// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's ARDCrypto SRPLogin for Apple's SASL framing.

package net.zzjin.luiginette.crypto

import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.security.SecureRandom

/** A malformed SRP SASL frame or field, distinct from a server proof mismatch. */
class SrpFramingException(message: String) : IllegalArgumentException(message)

/**
 * One type-36 login. Call [start], [respond] and [verify] in order. Close an abandoned login to
 * clear its password copy or pending proof. The caller owns and clears the original password.
 */
class SrpLogin internal constructor(
    account: String,
    password: CharArray,
    private val random: SecureRandom,
) : AutoCloseable {
    constructor(account: String, password: CharArray) : this(account, password, SecureRandom())

    private enum class Step { START, CHALLENGE, PROOF, DONE }
    private var step = Step.START
    private val name: ByteArray
    private val secret: CharArray
    private var pending: SrpProof? = null

    init {
        require(account.isNotEmpty())
        val encoded = ByteBuffer.allocate(255).putUtf8(CharBuffer.wrap(account))
        name = encoded.array().copyOf(encoded.position())
        val check = ByteBuffer.allocate(1024)
        try {
            check.putUtf8(CharBuffer.wrap(password))
        } finally {
            check.array().fill(0)
        }
        secret = password.copyOf()
    }

    /** Send this in one write: the selection byte 36, both lengths, and message 1. */
    @Synchronized
    fun start(): ByteArray {
        require(step == Step.START)
        step = Step.CHALLENGE
        val fields = ByteBuffer.allocate(7 + 2 * name.size)
        repeat(2) { fields.putShort(name.size.toShort()).put(name) }
        fields.putShort(0).put(0) // Empty session id and client nonce.
        return byteArrayOf(36) + frame(fields.array())
    }

    /** Framed message 2 to framed message 3. Run the password stretching off the UI thread. */
    @Synchronized
    fun respond(message2: ByteArray): ByteArray {
        require(step == Step.CHALLENGE)
        step = Step.DONE
        try {
            val challenge = parseChallenge(message2)
            val proof = srpProof(challenge, secret, random)
            val options = OPTIONS.toByteArray()
            val fields = ByteBuffer.allocate(2 + proof.publicKey.size + 1 + proof.client.size + 2 + options.size + 1)
            fields.putShort(proof.publicKey.size.toShort()).put(proof.publicKey)
            fields.put(proof.client.size.toByte()).put(proof.client)
            fields.putShort(options.size.toShort()).put(options).put(0)
            pending = proof
            step = Step.PROOF
            return frame(fields.array())
        } finally {
            secret.fill('\u0000')
        }
    }

    /**
     * Checks framed message 4 and returns the 16-byte wrap key only on success. The caller must
     * separately check the following result word before starting a session.
     */
    @Synchronized
    fun verify(message4: ByteArray): ByteArray {
        require(step == Step.PROOF)
        val expected = requireNotNull(pending)
        try {
            val fields = unframe(message4)
            val proof = fields.bytes(fields.u8())
            fields.bytes(fields.u8()) // Server IV, unused: the session starts with an AES rekey.
            fields.bytes(fields.u16()) // No session resumption.
            if (fields.remaining() != 4) throw SrpFramingException("Malformed SRP verdict") // TTL
            return expected.verify(proof)
        } finally {
            close()
        }
    }

    @Synchronized
    override fun close() {
        step = Step.DONE
        secret.fill('\u0000')
        pending?.clear()
        pending = null
    }
}

private const val OPTIONS = "mda=SHA-512,replay_detection,kdf=SALTED-SHA512-PBKDF2"

private fun parseChallenge(message: ByteArray): SrpChallenge {
    val fields = unframe(message)
    if (fields.u8() != 0) throw SrpFramingException("SRP challenge offers to reuse a session")
    val modulus = fields.mpi()
    val generator = fields.mpi()
    if (modulus != srpModulus || generator != srpGenerator) {
        throw SrpFramingException("Server offered an unsupported SRP group")
    }
    val salt = fields.bytes(fields.u8())
    if (salt.isEmpty()) throw SrpFramingException("Empty SRP salt")
    val server = fields.mpi()
    if (server.signum() <= 0 || server >= srpModulus) {
        throw SrpFramingException("Degenerate SRP server key")
    }
    if (fields.remaining() < 8) throw SrpFramingException("Truncated SRP iteration count")
    val rounds = fields.long
    if (rounds !in 1_000L..20_000_000L) {
        throw SrpFramingException("SRP iteration count $rounds out of range")
    }
    val length = fields.u16()
    if (length != fields.remaining() || length > 1024) {
        throw SrpFramingException("Malformed SRP options")
    }
    val offered = fields.bytes(length).toString(Charsets.US_ASCII).lowercase().split(',')
    if (!offered.containsAll(OPTIONS.lowercase().split(','))) {
        throw SrpFramingException("Unsupported SRP options")
    }
    return SrpChallenge(salt, server, rounds.toInt())
}

// Each SASL buffer has its own length inside the Mac's length-prefixed envelope.
private fun frame(fields: ByteArray): ByteArray = ByteBuffer.allocate(fields.size + 8)
    .putInt(fields.size + 4).putInt(fields.size).put(fields).array()

private fun unframe(message: ByteArray): ByteBuffer {
    if (message.size !in 8..(65_536 + 4)) {
        throw SrpFramingException("SRP frame of ${message.size} bytes")
    }
    val fields = ByteBuffer.wrap(message)
    val outerLength = fields.int
    val innerLength = fields.int
    if (outerLength != message.size - 4 || innerLength != message.size - 8) {
        throw SrpFramingException("Malformed SRP frame lengths")
    }
    return fields
}

private fun ByteBuffer.u8(): Int {
    if (!hasRemaining()) throw SrpFramingException("Truncated SRP field")
    return get().toInt() and 0xff
}

private fun ByteBuffer.u16(): Int {
    if (remaining() < 2) throw SrpFramingException("Truncated SRP field")
    return short.toInt() and 0xffff
}

private fun ByteBuffer.bytes(count: Int): ByteArray {
    if (count < 0 || count > remaining()) throw SrpFramingException("Truncated SRP field")
    return ByteArray(count).also { get(it) }
}

private fun ByteBuffer.mpi(): BigInteger {
    val count = u16()
    if (count !in 1..512) throw SrpFramingException("SRP number of $count bytes")
    return BigInteger(1, bytes(count))
}
