// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Small pure-Kotlin cryptographic building blocks for the SSH client: X25519 (RFC 7748),
// Ed25519 (RFC 8032) and SSH mpint/string coding. Everything else uses JCA.

package dev.luiginette.ssh

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.MessageDigest

/** SSH wire helpers: strings are u32-length-prefixed, mpints are two's-complement big-endian. */
object SshWire {
    fun string(bytes: ByteArray): ByteArray =
        ByteArray(4 + bytes.size).also { out ->
            out[0] = (bytes.size ushr 24).toByte()
            out[1] = (bytes.size ushr 16).toByte()
            out[2] = (bytes.size ushr 8).toByte()
            out[3] = bytes.size.toByte()
            bytes.copyInto(out, 4)
        }

    fun mpint(value: BigInteger): ByteArray {
        var bytes = value.toByteArray() // two's complement, sign-extended
        if (bytes.size > 1 && bytes[0] == 0.toByte() && bytes[1] >= 0) bytes = bytes.copyOfRange(1, bytes.size)
        if (value.signum() == 0) bytes = byteArrayOf()
        return string(bytes)
    }

    fun u32(value: Long): ByteArray = byteArrayOf(
        (value ushr 24).toByte(), (value ushr 16).toByte(), (value ushr 8).toByte(), value.toByte(),
    )

    fun nombre(bytes: ByteArray): BigInteger = if (bytes.isEmpty()) BigInteger.ZERO else BigInteger(bytes)

    fun concatenate(vararg parts: ByteArray): ByteArray =
        ByteArrayOutputStream().apply { parts.forEach { write(it) } }.toByteArray()

    fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)
}

/** X25519 scalar multiplication (RFC 7748), Montgomery ladder over 2^255-19. */
object X25519 {
    private val P: BigInteger = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    private val A24: BigInteger = BigInteger.valueOf(121665)

    fun scalarmult(scalar: ByteArray, point: ByteArray): ByteArray {
        require(scalar.size == 32 && point.size == 32)
        val k = scalar.copyOf()
        k[0] = (k[0].toInt() and 248).toByte()
        k[31] = (k[31].toInt() and 127 or 64).toByte()
        val x1 = decodeU(point)
        var x2 = BigInteger.ONE
        var z2 = BigInteger.ZERO
        var x3 = x1
        var z3 = BigInteger.ONE
        var swap = 0
        val bit = { i: Int -> (k[i / 8].toInt() shr (i % 8)) and 1 }
        for (t in 254 downTo 0) {
            val kt = bit(t)
            swap = swap xor kt
            swapPoint(x2, z2, x3, z3, swap).let { (a, b, c, d) -> x2 = a; z2 = b; x3 = c; z3 = d }
            swap = kt
            val a = (x2 + z2).mod(P)
            val aa = a.multiply(a).mod(P)
            val b = (x2 - z2).mod(P)
            val bb = b.multiply(b).mod(P)
            val e = aa.subtract(bb).mod(P)
            val c = (x3 + z3).mod(P)
            val d = (x3 - z3).mod(P)
            val da = d.multiply(a).mod(P)
            val cb = c.multiply(b).mod(P)
            x3 = (da + cb).pow2().mod(P)
            z3 = x1.multiply((da - cb).pow2().mod(P))
            x2 = aa.multiply(bb).mod(P)
            z2 = e.multiply(aa + A24.multiply(e).mod(P)).mod(P)
        }
        swapPoint(x2, z2, x3, z3, swap).let { (a, b, c, d) -> x2 = a; z2 = b; x3 = c; z3 = d }
        val result = x2.multiply(z2.modInverse(P)).mod(P)
        return encodeU(result)
    }

    private fun BigInteger.pow2(): BigInteger = multiply(this)

    private fun swapPoint(
        x2: BigInteger, z2: BigInteger, x3: BigInteger, z3: BigInteger, swap: Int,
    ): Array<BigInteger> =
        if (swap == 0) arrayOf(x2, z2, x3, z3) else arrayOf(x3, z3, x2, z2)

    private fun decodeU(bytes: ByteArray): BigInteger {
        val copy = bytes.copyOf()
        copy[31] = (copy[31].toInt() and 127).toByte()
        return BigInteger(1, copy.reversedArray())
    }

    private fun encodeU(value: BigInteger): ByteArray {
        // Big-endian minimal bytes, right-aligned into 32 bytes, then reversed to little-endian.
        val bytes = value.toByteArray()
        val src = if (bytes.size > 32) bytes.copyOfRange(1, bytes.size) else bytes
        val padded = ByteArray(32)
        src.copyInto(padded, 32 - src.size)
        return padded.reversedArray()
    }
}

/** Ed25519 signing and verification (RFC 8032) over BigInteger field arithmetic. */
object Ed25519 {
    private val P: BigInteger = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    private val L: BigInteger =
        BigInteger.ONE.shiftLeft(252).add(BigInteger("27742317777372353535851937790883648493"))
    private val D: BigInteger = BigInteger.valueOf(-121665).multiply(BigInteger.valueOf(121666).modInverse(P)).mod(P)

    private val SQRT_M1: BigInteger by lazy {
        BigInteger.TWO.modPow(P.subtract(BigInteger.ONE).divide(BigInteger.valueOf(4)), P)
    }

    private data class Point(val x: BigInteger, val y: BigInteger)

    // The base point's encoded form is 0x58 followed by thirty-one 0x66 bytes (RFC 8032);
    // decoding it avoids carrying a long decimal constant that is easy to mistype.
    private val BASE: Point = decodePoint(byteArrayOf(0x58) + ByteArray(31) { 0x66 })!!
    private val IDENTITY = Point(BigInteger.ZERO, BigInteger.ONE)

    private fun add(p: Point, q: Point): Point {
        // Twisted Edwards (a = -1): x3 = (x1y2+x2y1)/(1+dt), y3 = (y1y2+x1x2)/(1-dt), t = dx1x2y1y2.
        val dxxyy = D.multiply(p.x).multiply(q.x).multiply(p.y).multiply(q.y).mod(P)
        val x = p.x.multiply(q.y).add(q.x.multiply(p.y)).multiply(invOnePlus(dxxyy)).mod(P)
        val y = p.y.multiply(q.y).add(p.x.multiply(q.x)).multiply(invOneMinus(dxxyy)).mod(P)
        return Point(x, y)
    }

    private fun invOneMinus(v: BigInteger): BigInteger =
        BigInteger.ONE.subtract(v).mod(P).modInverse(P)

    private fun invOnePlus(v: BigInteger): BigInteger =
        BigInteger.ONE.add(v).mod(P).modInverse(P)

    private fun scalarMul(point: Point, scalar: BigInteger): Point {
        var result = IDENTITY
        var addend = point
        var bits = scalar
        while (bits.signum() > 0) {
            if (bits.testBit(0)) result = add(result, addend)
            addend = add(addend, addend)
            bits = bits.shiftRight(1)
        }
        return result
    }

    private fun encodePoint(point: Point): ByteArray {
        val out = encodeLittle(point.y)
        if (point.x.testBit(0)) out[31] = (out[31].toInt() or 0x80).toByte()
        return out
    }

    private fun decodePoint(bytes: ByteArray): Point? {
        if (bytes.size != 32) return null
        val copy = bytes.copyOf()
        val xSign = copy[31].toInt() and 0x80 != 0
        copy[31] = (copy[31].toInt() and 0x7f).toByte()
        val y = BigInteger(1, copy.reversedArray())
        if (y >= P) return null
        // x = sqrt((y^2-1) / (d y^2 + 1))
        val num = y.multiply(y).subtract(BigInteger.ONE).mod(P)
        val den = D.multiply(y).multiply(y).add(BigInteger.ONE).mod(P)
        val xx = num.multiply(den.modInverse(P)).mod(P)
        var x = xx.modPow(P.add(BigInteger.valueOf(3)).divide(BigInteger.valueOf(8)), P)
        if (x.multiply(x).subtract(xx).mod(P) != BigInteger.ZERO) {
            x = x.multiply(SQRT_M1).mod(P)
        }
        if (x.multiply(x).subtract(xx).mod(P) != BigInteger.ZERO) return null
        if (x.testBit(0) != xSign) x = P.subtract(x)
        return Point(x, y)
    }

    private fun encodeLittle(value: BigInteger): ByteArray {
        val bytes = value.toByteArray()
        val out = ByteArray(32)
        var index = 0
        for (i in bytes.indices.reversed()) {
            if (index >= 32) break
            val b = bytes[i].toInt()
            if (b != 0 || i != 0) out[index++] = b.toByte()
        }
        return out
    }

    private fun decodeLittle(bytes: ByteArray): BigInteger = BigInteger(1, bytes.reversedArray())

    private fun clampedSeed(seed32: ByteArray): Pair<BigInteger, ByteArray> {
        val hash = MessageDigest.getInstance("SHA-512").digest(seed32)
        val a = hash.copyOf(32)
        a[0] = (a[0].toInt() and 248).toByte()
        a[31] = (a[31].toInt() and 63 or 64).toByte()
        return decodeLittle(a) to hash.copyOfRange(32, 64)
    }

    fun publicKey(seed32: ByteArray): ByteArray {
        require(seed32.size == 32)
        val (a, _) = clampedSeed(seed32)
        return encodePoint(scalarMul(BASE, a))
    }

    fun sign(seed32: ByteArray, message: ByteArray): ByteArray {
        require(seed32.size == 32)
        val (a, prefix) = clampedSeed(seed32)
        val public = encodePoint(scalarMul(BASE, a))
        val digest = MessageDigest.getInstance("SHA-512")
        digest.update(prefix)
        val r = decodeLittle(digest.digest(message)).mod(L)
        val encodedR = encodePoint(scalarMul(BASE, r))
        val hDigest = MessageDigest.getInstance("SHA-512")
        hDigest.update(encodedR)
        hDigest.update(public)
        val h = decodeLittle(hDigest.digest(message)).mod(L)
        val s = r.add(h.multiply(a)).mod(L)
        return encodedR + encodeLittle(s)
    }

    fun verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (publicKey.size != 32 || signature.size != 64) return false
        val aPoint = decodePoint(publicKey) ?: return false
        val rPoint = decodePoint(signature.copyOf(32)) ?: return false
        val s = decodeLittle(signature.copyOfRange(32, 64))
        if (s >= L) return false
        val digest = MessageDigest.getInstance("SHA-512")
        digest.update(signature.copyOf(32))
        digest.update(publicKey)
        val h = decodeLittle(digest.digest(message)).mod(L)
        val left = scalarMul(BASE, s)
        val right = add(rPoint, scalarMul(aPoint, h))
        return left.x == right.x && left.y == right.y
    }
}
