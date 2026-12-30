// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's ARDCryptoTests, with Python hashlib and cryptography vectors.

package net.zzjin.luiginette.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class RecordLayerTest {
    private val key = "00112233445566778899aabbccddeeff".hexToByteArray()
    private val iv = "0f0e0d0c0b0a09080706050403020100".hexToByteArray()
    private val body = byteArrayOf(10, 0, 0, 1)
    private val first = "002085922cb12e2d1bf3205e798be646c3b1428f473677157f0f76b51df1a9c438fe".hexToByteArray()
    private val second = "0020097537759027c80fb1e3b994e4846c4f6ff0d7025333ac58e1f429a00537a645".hexToByteArray()

    @Test fun eachDirectionCarriesItsOwnSequenceAndChain() {
        val layer = RecordLayer(key, iv)
        key.fill(0)
        iv.fill(0)
        assertArrayEquals(first, layer.seal(body))
        assertArrayEquals(body, layer.open(first))
        assertArrayEquals(body, layer.open(second))
        assertArrayEquals(second, layer.seal(body))
    }

    @Test fun tamperingAnywhereEndsTheConnection() {
        for (index in first.indices) {
            val layer = RecordLayer(key, iv)
            val damaged = first.copyOf()
            damaged[index] = (damaged[index].toInt() xor 1).toByte()
            assertThrows(IllegalArgumentException::class.java) { layer.open(damaged) }
            assertThrows(IllegalArgumentException::class.java) { layer.open(first) }
            assertThrows(IllegalArgumentException::class.java) { layer.seal(body) }
        }
    }

    @Test fun outOfOrderOrRepeatedRecordsAreRefused() {
        assertThrows(IllegalArgumentException::class.java) { RecordLayer(key, iv).open(second) }
        val layer = RecordLayer(key, iv)
        layer.open(first)
        assertThrows(IllegalArgumentException::class.java) { layer.open(first) }
    }

    @Test fun aRecordMustFitItsTwoBytePrefixInWholeBlocks() {
        val layer = RecordLayer(key, iv)
        for (size in listOf(0, 1, 9, 10, 11, 26, 27, 4096, 65_497, 65_498)) {
            val message = ByteArray(size) { it.toByte() }
            assertArrayEquals(message, layer.open(layer.seal(message)))
        }
        assertThrows(IllegalArgumentException::class.java) { layer.seal(ByteArray(65_499)) }
        for (size in listOf(0, 1, 16, 17, 31, 33)) {
            val record = byteArrayOf(0, size.toByte()) + ByteArray(size)
            assertThrows(IllegalArgumentException::class.java) { RecordLayer(key, iv).open(record) }
        }
        assertThrows(IllegalArgumentException::class.java) { RecordLayer(key, iv).open(first + second) }
    }

    @Test fun theRekeySkipsTheGenerationAndUnwrapsTwoIndependentBlocks() {
        val wrapKey = ByteArray(16) { it.toByte() }
        val body = "000000035e18d1fef61d087ec0a33ed734a7918fe315209ed0e7c94f74a65c99f6eadc1e".hexToByteArray()
        val (recordKey, recordIv) = unwrapRekey(wrapKey, body)
        assertArrayEquals(ByteArray(16) { (it + 160).toByte() }, recordKey)
        assertArrayEquals(ByteArray(16) { (it + 176).toByte() }, recordIv)
        assertThrows(IllegalArgumentException::class.java) { unwrapRekey(wrapKey, body.copyOf(35)) }
    }

    @Test fun keyAndPointerBlocksMatchTheRecordedLayoutWithZeroFlags() {
        val input = InputCipher("3c4fcf098815f7aba6d2ae2816157e2b".hexToByteArray())
        val pointer = "10000bf436b1533937937a21878a25e9b9ac".hexToByteArray()
        val down = "1000e6b64c08c29decb233d733e7b8d141f7".hexToByteArray()
        val up = "1000234a1ffb04a809006981dd023d741086".hexToByteArray()
        assertArrayEquals(pointer, input.pointer(1914, 140, 1, 159_218))
        assertArrayEquals(down, input.key(0x63, true, 1_595_257))
        assertArrayEquals(up, input.key(0xffeb, false, -1))
        assertArrayEquals(pointer, input.pointer(1914, 140, 1, 159_218))
        assertThrows(IllegalArgumentException::class.java) { input.pointer(-1, 0, 0, 0) }
        assertThrows(IllegalArgumentException::class.java) { input.pointer(0, 65536, 0, 0) }
        assertThrows(IllegalArgumentException::class.java) { input.pointer(0, 0, 256, 0) }
    }

    /** Filling both 63-byte fields leaves only their NUL terminators, so no random filler remains. */
    @Test fun sessionSelectUsesTwoTerminatedUtf8Fields() {
        val wrapKey = ByteArray(16) { it.toByte() }
        val expected = "b840fba0c5534b7c133becfb1b674df3b840fba0c5534b7c133becfb1b674df3" +
            "b840fba0c5534b7c133becfb1b674df32be29c3f4ccfd3d7df540f255789eaa0" +
            "a09873ce3dec94012b37ab8f64126a87243a439f57e6245f3e92e00080dd0257" +
            "eb5207fab96b364795add415d80a195690a62f6432dc533a7ea0b8df7084e421"
        val password = "密".repeat(21).toCharArray()
        assertArrayEquals(expected.hexToByteArray(), credentials(wrapKey, "a".repeat(63), password))
        assertThrows(IllegalArgumentException::class.java) { credentials(wrapKey, "a".repeat(64), password) }
        assertThrows(IllegalArgumentException::class.java) { credentials(wrapKey, "dev", password + 'a') }
        assertThrows(IllegalArgumentException::class.java) { credentials(wrapKey, "dev", charArrayOf('\u0000')) }
    }

    @Test fun onlyAes128KeysAndBlockSizeIvsAreAccepted() {
        for (length in listOf(0, 15, 17, 24, 32)) {
            val bad = ByteArray(length)
            assertThrows(IllegalArgumentException::class.java) { RecordLayer(key, bad) }
            assertThrows(IllegalArgumentException::class.java) { RecordLayer(bad, iv) }
            assertThrows(IllegalArgumentException::class.java) { InputCipher(bad) }
            assertThrows(IllegalArgumentException::class.java) { unwrapRekey(bad, ByteArray(36)) }
            assertThrows(IllegalArgumentException::class.java) { credentials(bad, "dev", charArrayOf()) }
        }
    }
    @Test fun keyBlocksCarryFlagsKeyboardTypeAndVirtualKeyCode() {
        val input = InputCipher("3c4fcf098815f7aba6d2ae2816157e2b".hexToByteArray())
        val message = input.key(0x63, true, 1_595_257, virtualKeyCode = 0x08, keyboardType = 0x5b)
        assertEquals(0x10, message[0].toInt() and 0xff)
        assertEquals(0x03, message[1].toInt() and 0xff)
        val cipher = javax.crypto.Cipher.getInstance("AES/ECB/NoPadding").apply {
            init(javax.crypto.Cipher.DECRYPT_MODE, javax.crypto.spec.SecretKeySpec("3c4fcf098815f7aba6d2ae2816157e2b".hexToByteArray(), "AES"))
        }
        assertArrayEquals(
            "ff0100000063001857790000005b0008".hexToByteArray(),
            cipher.doFinal(message, 2, 16),
        )
        val plain = input.key(0x63, true, 1_595_257)
        assertEquals(0x00, plain[1].toInt() and 0xff)
        val block = cipher.doFinal(plain, 2, 16)
        assertEquals(0, block.copyOfRange(10, 16).sumOf { it.toInt() and 0xff })
    }

}
