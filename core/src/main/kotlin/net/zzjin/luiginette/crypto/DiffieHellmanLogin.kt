// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's ARDCrypto DiffieHellmanLogin (security type 30).

package net.zzjin.luiginette.crypto

import java.io.DataInput
import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom

/** The server sent Diffie-Hellman parameters this client refuses to use. */
class InvalidDhParametersException(message: String) : IllegalStateException(message)

/**
 * Security type 30: a Diffie-Hellman exchange whose shared secret encrypts the account's name and
 * password. Used only when a Mac does not offer SRP (type 36); never as a fallback after SRP fails.
 */
object DiffieHellmanLogin {
    const val SECURITY_TYPE = 30
    private const val MIN_KEY_LENGTH = 64
    private const val MAX_KEY_LENGTH = 1024
    private const val PRIVATE_KEY_BYTES = 64

    class Challenge(val generator: Int, val primeBytes: ByteArray, val serverPublicBytes: ByteArray) {
        val keyLength: Int get() = primeBytes.size

        companion object {
            fun parse(input: DataInput): Challenge {
                val generator = input.readUnsignedShort()
                val length = input.readUnsignedShort()
                if (length !in MIN_KEY_LENGTH..MAX_KEY_LENGTH) {
                    throw InvalidDhParametersException("Diffie-Hellman key of $length bytes")
                }
                val prime = ByteArray(length).also(input::readFully)
                val serverPublic = ByteArray(length).also(input::readFully)
                return Challenge(generator, prime, serverPublic)
            }
        }
    }

    class Response(val message: ByteArray, val wrapKey: ByteArray) : AutoCloseable {
        override fun close() = wrapKey.fill(0)
    }

    fun respond(
        challenge: Challenge,
        account: String,
        password: CharArray,
        random: SecureRandom = SecureRandom(),
    ): Response {
        val prime = BigInteger(1, challenge.primeBytes)
        val generator = BigInteger.valueOf(challenge.generator.toLong())
        val serverPublic = BigInteger(1, challenge.serverPublicBytes)
        val primeMinusOne = prime.subtract(BigInteger.ONE)
        if (!(prime > BigInteger.valueOf(3) && prime.testBit(0))) {
            throw InvalidDhParametersException("Invalid DH prime")
        }
        if (!(generator > BigInteger.ONE && generator < primeMinusOne)) {
            throw InvalidDhParametersException("Invalid DH generator")
        }
        if (!(serverPublic > BigInteger.ONE && serverPublic < primeMinusOne)) {
            throw InvalidDhParametersException("Invalid DH server public key")
        }

        val privateBytes = ByteArray(PRIVATE_KEY_BYTES).also(random::nextBytes)
        privateBytes[privateBytes.lastIndex] = (privateBytes[privateBytes.lastIndex].toInt() or 1).toByte()
        val privateKey = BigInteger(1, privateBytes)
        try {
            val publicKey = generator.modPow(privateKey, prime)
            val shared = serverPublic.modPow(privateKey, prime)
            val sharedBytes = leftPad(shared, challenge.keyLength)
            val wrapKey = try {
                MessageDigest.getInstance("MD5").digest(sharedBytes)
            } finally {
                sharedBytes.fill(0)
            }
            val sealed = try {
                credentials(wrapKey, account, password)
            } catch (error: Exception) {
                wrapKey.fill(0)
                throw error
            }
            val publicBytes = leftPad(publicKey, challenge.keyLength)
            val message = ByteArray(sealed.size + publicBytes.size)
            sealed.copyInto(message, 0)
            publicBytes.copyInto(message, sealed.size)
            return Response(message, wrapKey)
        } finally {
            privateBytes.fill(0)
        }
    }

    internal fun leftPad(value: BigInteger, length: Int): ByteArray {
        val raw = value.toByteArray()
        val source = if (raw.size > 1 && raw[0].toInt() == 0) raw.copyOfRange(1, raw.size) else raw
        return when {
            source.size == length -> source
            source.size > length -> source.copyOfRange(source.size - length, source.size)
            else -> ByteArray(length).also { source.copyInto(it, length - source.size) }
        }
    }
}
