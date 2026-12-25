// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package net.zzjin.luiginette.ssh

import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SshKeysTest {
    @Test fun keyTypesOfferTheReferenceSizes() {
        assertEquals(listOf(256), SshKeyType.ED25519.sizes)
        assertEquals(listOf(256, 384, 521), SshKeyType.ECDSA.sizes)
        assertEquals(listOf(1024, 2048, 3072, 4096), SshKeyType.RSA.sizes)
        assertEquals(256, SshKeyType.ED25519.defaultSize)
        assertEquals(256, SshKeyType.ECDSA.defaultSize)
        assertEquals(3072, SshKeyType.RSA.defaultSize)
        assertEquals("ECDSA P-384", SshKeyAlgorithm(SshKeyType.ECDSA, 384).title)
        assertEquals("RSA 3072", SshKeyAlgorithm(SshKeyType.RSA).title)
        assertFalse(SshKeyAlgorithm(SshKeyType.RSA, 1024).isRecommended)
        assertEquals(3072, SshKeyAlgorithm(SshKeyType.RSA, 999).bits)
    }

    @Test fun generatedKeysParseBackToTheSamePublicKey() {
        val algorithms = listOf(
            SshKeyAlgorithm(SshKeyType.ED25519),
            SshKeyAlgorithm(SshKeyType.ECDSA, 256),
            SshKeyAlgorithm(SshKeyType.ECDSA, 384),
            SshKeyAlgorithm(SshKeyType.ECDSA, 521),
            SshKeyAlgorithm(SshKeyType.RSA, 2048),
        )
        for (algorithm in algorithms) {
            val key = SshKeys.generate(algorithm, comment = "test@example.invalid")
            assertTrue(key.text.startsWith("-----BEGIN OPENSSH PRIVATE KEY-----"))
            assertTrue(key.text.trimEnd().endsWith("-----END OPENSSH PRIVATE KEY-----"))
            assertEquals(algorithm.sshName, key.algorithm)
            assertEquals(algorithm.title, key.typeName)
            assertFalse(key.isEncrypted)

            val parsed = SshKeys.parse(key.text)
            assertArrayEquals(key.publicBlob, parsed.publicBlob)
            assertEquals(algorithm.sshName, parsed.algorithm)
            assertEquals("test@example.invalid", parsed.comment)
            assertFalse(parsed.isEncrypted)

            assertTrue(key.fingerprint.startsWith("SHA256:"))
            assertFalse(key.fingerprint.contains("="))
            val line = parsed.authorizedKeysLine("fallback")
            assertEquals(algorithm.sshName, line.substringBefore(' '))
            assertTrue(line.endsWith(" test@example.invalid"))
            val blob = Base64.getDecoder().decode(line.split(' ')[1])
            assertArrayEquals(key.publicBlob, blob)
        }
    }

    @Test fun generatedKeyWithoutCommentUsesNameInAuthorizedKeysLine() {
        val key = SshKeys.generate(SshKeyType.ED25519)
        val line = key.authorizedKeysLine("work key")
        val parts = line.split(' ', limit = 3)
        assertEquals("ssh-ed25519", parts[0])
        assertEquals("work key", parts[2])
        assertEquals("Ed25519", key.typeName)
    }

    @Test fun nonPrivateInputIsRejected() {
        for (bad in listOf(
            "",
            "not a key",
            "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
            "-----BEGIN PUBLIC KEY-----\nAAAA\n-----END PUBLIC KEY-----",
            "-----BEGIN DSA PRIVATE KEY-----\nAAAA\n-----END DSA PRIVATE KEY-----",
        )) {
            assertThrows(SshKeys.UnsupportedKey::class.java) { SshKeys.parse(bad) }
        }
    }
}
