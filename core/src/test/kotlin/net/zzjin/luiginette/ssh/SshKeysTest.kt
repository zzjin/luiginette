// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package net.zzjin.luiginette.ssh

import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

    @Test fun inspectPublicKeyMatchesGeneratedKeys() {
        val algorithms = listOf(
            SshKeyAlgorithm(SshKeyType.ED25519),
            SshKeyAlgorithm(SshKeyType.ECDSA, 256),
            SshKeyAlgorithm(SshKeyType.ECDSA, 384),
            SshKeyAlgorithm(SshKeyType.ECDSA, 521),
            SshKeyAlgorithm(SshKeyType.RSA, 2048),
        )
        for (algorithm in algorithms) {
            val key = SshKeys.generate(algorithm, comment = "test@example.invalid")
            val info = SshKeys.inspectPublicKey(key.text)
            assertNotNull("no public key info for $algorithm", info)
            info!!
            assertArrayEquals(key.publicBlob, info.publicBlob)
            assertEquals(key.algorithm, info.algorithm)
            assertEquals(key.fingerprint, info.fingerprint)
            assertEquals(key.typeName, info.typeName)
            assertFalse(info.isEncrypted)
            assertNull(info.cipherName)
            assertEquals("test@example.invalid", info.comment)
        }
    }

    @Test fun inspectPublicKeyReadsEncryptedOuterHeaderWithoutPassphrase() {
        val key = SshKeys.generate(SshKeyType.ED25519, comment = "hidden")
        val text = syntheticOpenSshKey(cipher = "aes256-ctr", kdf = "bcrypt", publicKey = key.publicBlob)
        val info = SshKeys.inspectPublicKey(text)
        assertNotNull(info)
        info!!
        assertEquals("ssh-ed25519", info.algorithm)
        assertArrayEquals(key.publicBlob, info.publicBlob)
        assertEquals(key.fingerprint, info.fingerprint)
        assertEquals("Ed25519", info.typeName)
        assertTrue(info.isEncrypted)
        assertEquals("aes256-ctr", info.cipherName)
        assertEquals("", info.comment)
        assertThrows(SshKeys.EncryptedKey::class.java) { SshKeys.parse(text) }
    }

    @Test fun unsupportedEncryptedKeysAreNeverReportedAsWrongPassphrase() {
        val ed25519 = SshKeys.generate(SshKeyType.ED25519)
        val dsaPublicKey = sshString("ssh-dss") + sshString(ByteArray(4))
        val skPublicKey = sshString("sk-ssh-ed25519@openssh.com") + sshString(ByteArray(32))
        val cases = listOf(
            syntheticOpenSshKey("aes256-ctr", "bcrypt", dsaPublicKey),
            syntheticOpenSshKey("aes256-ctr", "bcrypt", skPublicKey),
            syntheticOpenSshKey("aes256-ctr", "scrypt", ed25519.publicBlob),
            syntheticOpenSshKey("3des-cbc", "bcrypt", ed25519.publicBlob),
        )
        for (text in cases) {
            assertThrows(SshKeys.UnsupportedKey::class.java) { SshKeys.inspectPublicKey(text) }
            assertThrows(SshKeys.UnsupportedKey::class.java) { SshKeys.parse(text) }
            assertThrows(SshKeys.UnsupportedKey::class.java) { SshKeys.parse(text, "secret".toCharArray()) }
        }
    }

    @Test fun inspectPublicKeyReturnsNullForTraditionalEncryptedPemAndRejectsInvalidInput() {
        val encryptedPem = "-----BEGIN RSA PRIVATE KEY-----\n" +
            "Proc-Type: 4,ENCRYPTED\n" +
            "DEK-Info: AES-128-CBC,00000000000000000000000000000000\n\n" +
            "AAAA\n-----END RSA PRIVATE KEY-----\n"
        assertNull(SshKeys.inspectPublicKey(encryptedPem))
        val encryptedPkcs8 = "-----BEGIN ENCRYPTED PRIVATE KEY-----\nAAAA\n-----END ENCRYPTED PRIVATE KEY-----\n"
        assertNull(SshKeys.inspectPublicKey(encryptedPkcs8))
        for (bad in listOf(
            "",
            "not a key",
            "-----BEGIN PUBLIC KEY-----\nAAAA\n-----END PUBLIC KEY-----",
            "-----BEGIN DSA PRIVATE KEY-----\nAAAA\n-----END DSA PRIVATE KEY-----",
        )) {
            assertThrows(SshKeys.UnsupportedKey::class.java) { SshKeys.inspectPublicKey(bad) }
        }
    }
}

private fun u32(value: Int): ByteArray = byteArrayOf(
    (value ushr 24).toByte(),
    (value ushr 16).toByte(),
    (value ushr 8).toByte(),
    value.toByte(),
)

private fun sshString(value: ByteArray): ByteArray = u32(value.size) + value

private fun sshString(value: String): ByteArray = sshString(value.toByteArray(Charsets.US_ASCII))

private fun syntheticOpenSshKey(cipher: String, kdf: String, publicKey: ByteArray): String {
    val body = "openssh-key-v1\u0000".toByteArray(Charsets.US_ASCII) +
        sshString(cipher) +
        sshString(kdf) +
        sshString(ByteArray(0)) +
        u32(1) +
        sshString(publicKey) +
        sshString(ByteArray(8))
    val encoded = Base64.getEncoder().encodeToString(body)
    return "-----BEGIN OPENSSH PRIVATE KEY-----\n" +
        encoded.chunked(70).joinToString("\n") +
        "\n-----END OPENSSH PRIVATE KEY-----\n"
}
