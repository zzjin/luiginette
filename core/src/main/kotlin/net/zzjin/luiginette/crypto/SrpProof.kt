// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's ARDCrypto SRPLogin.
// See Marionette's Docs/protocol/apple-screen-sharing.md (reference/UPSTREAM.md).

package net.zzjin.luiginette.crypto

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import kotlin.experimental.xor

// Only the 4096-bit group from RFC 5054 appendix A, never a peer-supplied modulus.
internal val srpGenerator = BigInteger.valueOf(5)
internal val srpModulus = BigInteger(
    "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD129024E088A67CC74" +
        "020BBEA63B139B22514A08798E3404DDEF9519B3CD3A431B302B0A6DF25F1437" +
        "4FE1356D6D51C245E485B576625E7EC6F44C42E9A637ED6B0BFF5CB6F406B7ED" +
        "EE386BFB5A899FA5AE9F24117C4B1FE649286651ECE45B3DC2007CB8A163BF05" +
        "98DA48361C55D39A69163FA8FD24CF5F83655D23DCA3AD961C62F356208552BB" +
        "9ED529077096966D670C354E4ABC9804F1746C08CA18217C32905E462E36CE3B" +
        "E39E772C180E86039B2783A2EC07A28FB5C55DF06F4C52C9DE2BCBF695581718" +
        "3995497CEA956AE515D2261898FA051015728E5A8AAAC42DAD33170D04507A33" +
        "A85521ABDF1CBA64ECFB850458DBEF0A8AEA71575D060C7DB3970F85A6E1E4C7" +
        "ABF5AE8CDB0933D71E8C94E04A25619DCEE3D2261AD2EE6BF12FFA06D98A0864" +
        "D87602733EC86A64521F2B18177B200CBBE117577A615D6C770988C0BAD946E2" +
        "08E24FA074E5AB3143DB5BFCE0FD108E4B82D120A92108011A723C12A787E6D7" +
        "88719A10BDBA5B2699C327186AF4E23C1A946834B6150BDA2583E9CA2AD44CE8" +
        "DBBBC2DB04DE8EF92E8EFC141FBECAA6287C59474E6BC05D99B2964FA090C3A2" +
        "233BA186515BE7ED1F612970CEE2D7AFB81BDD762170481CD0069127D5B05AA9" +
        "93B4EA988D8FDDC186FFB7DC90A6C08F4DF435C934063199FFFFFFFFFFFFFFFF",
    16,
)

internal class SrpChallenge(val salt: ByteArray, val server: BigInteger, val rounds: Int)

internal class SrpProof(
    val publicKey: ByteArray,
    val client: ByteArray,
    private val server: ByteArray,
    private val key: ByteArray,
) {
    fun verify(proof: ByteArray): ByteArray {
        require(proof.size == server.size && MessageDigest.isEqual(server, proof))
        val hash = MessageDigest.getInstance("SHA-256").digest(key)
        return hash.copyOf(16).also { hash.fill(0) }
    }

    fun clear() {
        client.fill(0)
        server.fill(0)
        key.fill(0)
    }
}

/** SRP-6a with Apple's empty identity in both x and M1, despite sending two names in message 1. */
internal fun srpProof(challenge: SrpChallenge, password: CharArray, random: SecureRandom): SrpProof {
    val n = srpModulus.padded()
    val g = srpGenerator.padded()
    val k = BigInteger(1, sha512(n, g))
    val a = BigInteger(512, random)
    require(a.signum() != 0)
    val publicKey = srpGenerator.power(a, random).padded()
    val serverKey = challenge.server.padded()
    val u = BigInteger(1, sha512(publicKey, serverKey))
    require(u.signum() != 0)

    val x = passwordKey(password, challenge)
    val verifier = srpGenerator.power(x, random)
    val base = (challenge.server - k * verifier).mod(srpModulus)
    require(base > BigInteger.ONE && base < srpModulus - BigInteger.ONE)
    val shared = base.power(a + u * x, random).padded()
    val key = sha512(shared)
    shared.fill(0)

    val hashN = sha512(n)
    val hashG = sha512(g)
    val mixed = ByteArray(64) { hashN[it] xor hashG[it] }
    val client = sha512(mixed, sha512(), challenge.salt, publicKey, serverKey, key)
    val server = sha512(publicKey, client, key)
    return SrpProof(publicKey, client, server, key)
}

private fun passwordKey(password: CharArray, challenge: SrpChallenge): BigInteger {
    val spec = PBEKeySpec(password, challenge.salt, challenge.rounds, 128 * 8)
    val stretched = try {
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512").generateSecret(spec).encoded
    } finally {
        spec.clearPassword()
    }
    try {
        val inner = sha512(byteArrayOf(0x3a), stretched)
        val hash = sha512(challenge.salt, inner)
        inner.fill(0)
        return BigInteger(1, hash).also { hash.fill(0) }
    } finally {
        stretched.fill(0)
    }
}

private fun sha512(vararg chunks: ByteArray): ByteArray {
    val hash = MessageDigest.getInstance("SHA-512")
    for (chunk in chunks) hash.update(chunk)
    return hash.digest()
}

// BigInteger has no constant-time guarantee. Blind each exponent independently with a random
// multiple of the group order; all three bases are non-zero modulo the fixed prime.
private fun BigInteger.power(exponent: BigInteger, random: SecureRandom): BigInteger {
    val blind = BigInteger(128, random).setBit(128)
    return modPow(exponent + blind * (srpModulus - BigInteger.ONE), srpModulus)
}

// BigInteger may prepend a sign byte. Every hashed group element is exactly 512 unsigned bytes.
private fun BigInteger.padded(): ByteArray {
    val signed = toByteArray()
    val start = if (signed[0] == 0.toByte()) 1 else 0
    val result = ByteArray(512)
    signed.copyInto(result, result.size - (signed.size - start), start)
    signed.fill(0)
    return result
}
