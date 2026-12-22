// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Parsing of unencrypted OpenSSH-format private keys and PEM keys (PKCS#8 and PKCS#1).
// Encrypted OpenSSH keys (bcrypt_pbkdf) are reported as unsupported rather than silently
// misparsed; the caller surfaces that to the user.

package dev.luiginette.ssh

import java.math.BigInteger
import java.security.KeyFactory
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAPrivateKeySpec
import java.security.spec.RSAPublicKeySpec
import java.util.Base64

object SshKeys {
    class UnsupportedKey(message: String) : Exception(message)

    /** The key is passphrase-protected: parse again with the passphrase. */
    class EncryptedKey(val cipherName: String) : Exception("Passphrase required ($cipherName)")

    /** The passphrase did not decrypt the key. */
    class WrongPassphrase : Exception("Wrong passphrase")

    fun parse(text: String, passphrase: CharArray? = null): SshPrivateKey {
        val trimmed = text.trim()
        return if (trimmed.contains("BEGIN OPENSSH PRIVATE KEY")) {
            parseOpenSsh(trimmed, passphrase)
        } else if (trimmed.contains("BEGIN")) {
            parsePem(trimmed)
        } else {
            throw UnsupportedKey("Not a recognized private key")
        }
    }

    private fun parseOpenSsh(text: String, passphrase: CharArray?): SshPrivateKey {
        val der = decodePemBody(text)
        val cursor = Cursor(der)
        val magic = cursor.take(15).toString(Charsets.US_ASCII)
        require(magic == "openssh-key-v1\u0000") { "Bad OpenSSH key magic" }
        val cipherName = cursor.string().toString(Charsets.US_ASCII)
        val kdfName = cursor.string().toString(Charsets.US_ASCII)
        val kdfOptions = cursor.string()
        var privateSection = cursor.let { after ->
            val keyCount = after.u32()
            require(keyCount == 1) { "Only single-key files are supported" }
            after.string() // public key blob (rebuilt below from the private half)
            after.string()
        }
        if (cipherName != "none" || kdfName != "none") {
            if (passphrase == null) throw EncryptedKey(cipherName)
            require(kdfName == "bcrypt") { "Unsupported key derivation $kdfName" }
            val cipherLength = when (cipherName) {
                "aes256-ctr" -> 32
                "aes128-ctr" -> 16
                else -> throw UnsupportedKey("Unsupported key cipher $cipherName")
            }
            val options = Cursor(kdfOptions)
            val salt = options.string()
            val rounds = options.u32()
            val passBytes = String(passphrase).toByteArray(Charsets.UTF_8)
            val derived = try {
                BcryptPbkdf.derive(passBytes, salt, cipherLength + 16, rounds)
            } finally {
                passBytes.fill(0)
            }
            privateSection = try {
                val cipher = javax.crypto.Cipher.getInstance("AES/CTR/NoPadding")
                cipher.init(
                    javax.crypto.Cipher.DECRYPT_MODE,
                    javax.crypto.spec.SecretKeySpec(derived, 0, cipherLength, "AES"),
                    javax.crypto.spec.IvParameterSpec(derived, cipherLength, 16),
                )
                cipher.doFinal(privateSection)
            } finally {
                derived.fill(0)
            }
        }
        val inner = Cursor(privateSection)
        val check1 = inner.u32()
        val check2 = inner.u32()
        if (check1 != check2) {
            // A passphrase was given but the two check values differ: it was wrong.
            if (passphrase != null) throw WrongPassphrase()
            throw UnsupportedKey("Corrupt OpenSSH key checksums")
        }
        val algorithm = inner.string().toString(Charsets.US_ASCII)
        return when (algorithm) {
            "ssh-ed25519" -> {
                inner.string() // public key
                val private64 = inner.string()
                require(private64.size == 64) { "Bad Ed25519 private key length" }
                SshPrivateKey.ed25519(private64.copyOf(32))
            }
            "ssh-rsa" -> {
                val n = inner.mpint()
                val e = inner.mpint()
                val d = inner.mpint()
                val iqmp = inner.mpint()
                val p = inner.mpint()
                val q = inner.mpint()
                val privateSpec = RSAPrivateKeySpec(n, d)
                val privateKey = KeyFactory.getInstance("RSA").generatePrivate(privateSpec)
                val public = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(n, e)) as RSAPublicKey
                @Suppress("UNUSED_EXPRESSION")
                iqmp; p; q
                SshPrivateKey.rsa(privateKey, public)
            }
            "ecdsa-sha2-nistp256" -> {
                val curve = inner.string().toString(Charsets.US_ASCII)
                require(curve == "nistp256") { "Only nistp256 keys are supported" }
                val qBytes = inner.string()
                val d = inner.mpint()
                val privateKey = ecPrivateFrom(d, curve)
                val public = ecPublicFromPointBytes(qBytes)
                SshPrivateKey.ecdsa(privateKey, public, curve)
            }
            else -> throw UnsupportedKey("Unsupported key type $algorithm")
        }
    }

    private fun parsePem(text: String): SshPrivateKey {
        val der = decodePemBody(text)
        val rsaPrivateMarker = text.contains("BEGIN RSA PRIVATE KEY")
        if (rsaPrivateMarker) {
            // PKCS#1: SEQUENCE of integers (version, n, e, d, p, q, dp, dq, qinv).
            val cursor = DerReader(der)
            cursor.expectSequence()
            cursor.integer() // version
            val n = cursor.integer()
            val e = cursor.integer()
            val d = cursor.integer()
            cursor.integer(); cursor.integer(); cursor.integer(); cursor.integer(); cursor.integer()
            val privateKey = KeyFactory.getInstance("RSA").generatePrivate(RSAPrivateKeySpec(n, d))
            val public = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(n, e)) as RSAPublicKey
            return SshPrivateKey.rsa(privateKey, public)
        }
        // PKCS#8: let JCA parse it, then classify by trying RSA first, then EC.
        try {
            val rsa = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(der))
            val crt = rsa as java.security.interfaces.RSAPrivateCrtKey
            val public = KeyFactory.getInstance("RSA").generatePublic(
                RSAPublicKeySpec(crt.modulus, crt.publicExponent),
            ) as RSAPublicKey
            return SshPrivateKey.rsa(rsa, public)
        } catch (_: Exception) {
            // Not an RSA key; try EC below.
        }
        val ec = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(der))
            ?: throw UnsupportedKey("Unsupported PEM key")
        val privateEc = ec as java.security.interfaces.ECPrivateKey
        val algParams = java.security.AlgorithmParameters.getInstance("EC")
        algParams.init(java.security.spec.ECGenParameterSpec("secp256r1"))
        val spec = algParams.getParameterSpec(java.security.spec.ECParameterSpec::class.java)
        val point = ecMultiply(spec, privateEc.s)
        val public = KeyFactory.getInstance("EC").generatePublic(
            java.security.spec.ECPublicKeySpec(point, spec),
        ) as ECPublicKey
        return SshPrivateKey.ecdsa(ec, public, "nistp256")
    }

    /** Affine P-256 point multiplication by double-and-add (public-key derivation only). */
    private fun ecMultiply(
        spec: java.security.spec.ECParameterSpec,
        scalar: BigInteger,
    ): java.security.spec.ECPoint {
        val p = (spec.curve.field as java.security.spec.ECFieldFp).p
        val a = (spec.curve as java.security.spec.EllipticCurve).a
        fun add(p1: Pair<BigInteger, BigInteger>?, p2: Pair<BigInteger, BigInteger>): Pair<BigInteger, BigInteger> {
            if (p1 == null) return p2
            val (x1, y1) = p1
            val (x2, y2) = p2
            val slope = if (x1 == x2 && y1 == y2) {
                x1.multiply(x1).multiply(BigInteger.valueOf(3)).add(a)
                    .multiply(y1.shiftLeft(1).modInverse(p)).mod(p)
            } else {
                y2.subtract(y1).multiply(x2.subtract(x1).mod(p).modInverse(p)).mod(p)
            }
            val x3 = slope.multiply(slope).subtract(x1).subtract(x2).mod(p)
            val y3 = slope.multiply(x1.subtract(x3)).subtract(y1).mod(p)
            return x3 to y3
        }
        var result: Pair<BigInteger, BigInteger>? = null
        var addend: Pair<BigInteger, BigInteger>? = spec.generator.let { it.affineX to it.affineY }
        var bits = scalar
        while (bits.signum() > 0) {
            if (bits.testBit(0)) result = add(result, addend!!)
            addend = add(addend, addend!!)
            bits = bits.shiftRight(1)
        }
        val (x, y) = result ?: return java.security.spec.ECPoint.POINT_INFINITY
        return java.security.spec.ECPoint(x, y)
    }

    private fun ecPrivateFrom(d: BigInteger, curve: String): java.security.PrivateKey {
        val params = java.security.AlgorithmParameters.getInstance("EC")
        params.init(java.security.spec.ECGenParameterSpec(curve))
        val spec = params.getParameterSpec(java.security.spec.ECParameterSpec::class.java)
        return KeyFactory.getInstance("EC").generatePrivate(java.security.spec.ECPrivateKeySpec(d, spec))
    }

    private fun ecPublicFromPointBytes(q: ByteArray): ECPublicKey {
        val params = java.security.AlgorithmParameters.getInstance("EC")
        params.init(java.security.spec.ECGenParameterSpec("secp256r1"))
        val spec = params.getParameterSpec(java.security.spec.ECParameterSpec::class.java)
        require(q.size == 65 && q[0].toInt() == 4) { "Bad EC public point" }
        val x = BigInteger(1, q.copyOfRange(1, 33))
        val y = BigInteger(1, q.copyOfRange(33, 65))
        return KeyFactory.getInstance("EC").generatePublic(
            java.security.spec.ECPublicKeySpec(java.security.spec.ECPoint(x, y), spec),
        ) as ECPublicKey
    }

    private fun decodePemBody(text: String): ByteArray {
        val body = text.lineSequence()
            .map { it.trim() }
            .filterNot { it.startsWith("-----") }
            .joinToString("")
        return try {
            Base64.getMimeDecoder().decode(body)
        } catch (_: Exception) {
            throw UnsupportedKey("Key file is not valid PEM/base64")
        }
    }

    private class Cursor(private val bytes: ByteArray) {
        private var position = 0

        fun take(count: Int): ByteArray {
            val result = bytes.copyOfRange(position, position + count)
            position += count
            return result
        }

        fun u32(): Int {
            val value = ((bytes[position].toInt() and 0xff) shl 24) or
                ((bytes[position + 1].toInt() and 0xff) shl 16) or
                ((bytes[position + 2].toInt() and 0xff) shl 8) or
                (bytes[position + 3].toInt() and 0xff)
            position += 4
            return value
        }

        fun string(): ByteArray {
            val length = u32()
            require(length >= 0 && position + length <= bytes.size) { "Key string outside bounds" }
            return take(length)
        }

        fun mpint(): BigInteger {
            val bytes = string()
            return if (bytes.isEmpty()) BigInteger.ZERO else BigInteger(bytes)
        }
    }

    private class DerReader(private val bytes: ByteArray) {
        private var position = 0

        fun expectSequence() {
            require((bytes[position++].toInt() and 0xff) == 0x30) { "Expected DER SEQUENCE" }
            readLength()
        }

        fun integer(): BigInteger {
            require((bytes[position++].toInt() and 0xff) == 0x02) { "Expected DER INTEGER" }
            val length = readLength()
            val value = BigInteger(bytes.copyOfRange(position, position + length))
            position += length
            return value
        }

        private fun readLength(): Int {
            val first = bytes[position++].toInt() and 0xff
            if (first and 0x80 == 0) return first
            val count = first and 0x7f
            var value = 0
            repeat(count) { value = (value shl 8) or (bytes[position++].toInt() and 0xff) }
            return value
        }
    }
}
