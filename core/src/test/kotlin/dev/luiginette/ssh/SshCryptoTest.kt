// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package dev.luiginette.ssh

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SshCryptoTest {
    private fun hex(text: String): ByteArray =
        ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

    @Test fun x25519MatchesRfc7748AlicePublicKey() {
        // RFC 7748 section 6.1: Alice's private key and her public key X25519(a, 9).
        val alicePrivate = hex("77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a")
        val base = ByteArray(32).also { it[0] = 9 }
        val public = X25519.scalarmult(alicePrivate, base)
        assertEquals("8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a", public.hex())
    }

    @Test fun x25519Agreement() {
        val base = ByteArray(32).also { it[0] = 9 }
        val a = hex("77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a")
        val b = hex("5dab087ebb8a8934c3812e927a6d30f63bb924309b7396dbcb41054adbcb5a6d")
        val sharedA = X25519.scalarmult(a, X25519.scalarmult(b, base))
        val sharedB = X25519.scalarmult(b, X25519.scalarmult(a, base))
        assertArrayEquals(sharedA, sharedB)
        assertFalse(sharedA.all { it.toInt() == 0 })
    }

    @Test fun ed25519VerifiesRfc8032Test1() {
        val public = hex("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a")
        val signature = hex(
            "e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e06522490155" +
                "5fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b",
        )
        assertTrue(Ed25519.verify(public, byteArrayOf(), signature))
        assertFalse(Ed25519.verify(public, byteArrayOf(0x61), signature))
    }

    @Test fun ed25519SignVerifyRoundTrip() {
        val seed = hex("9d61b19deffebc3a6429fb5f6a36d6b48d2d2ddd5b0c6b8e9a1f2c3d4e5f6071")
        val public = Ed25519.publicKey(seed)
        val signature = Ed25519.sign(seed, "hello ssh".toByteArray())
        assertTrue(Ed25519.verify(public, "hello ssh".toByteArray(), signature))
        assertFalse(Ed25519.verify(public, "hello ssx".toByteArray(), signature))
    }
}
