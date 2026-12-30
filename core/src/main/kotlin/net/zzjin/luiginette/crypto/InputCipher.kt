// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's ARDCrypto and ARDProtocol encrypted input.

package net.zzjin.luiginette.crypto

import java.nio.ByteBuffer
import javax.crypto.Cipher

/**
 * EncryptedInputEvent (0x10) under the record key, not the login key. Pointer events and
 * keysym-only key events use plain flags (the Mac maps keysyms and counts clicks itself); key
 * events carrying a macOS virtual key code use flags 0x03. `micros` is the unsigned 32-bit
 * interval since the last event.
 */
class InputCipher(key: ByteArray) {
    private val cipher = ecb(key, Cipher.ENCRYPT_MODE)

    fun key(keysym: Int, down: Boolean, micros: Int): ByteArray =
        key(keysym, down, micros, virtualKeyCode = null, keyboardType = 0)

    fun key(
        keysym: Int,
        down: Boolean,
        micros: Int,
        virtualKeyCode: Int?,
        keyboardType: Int,
    ): ByteArray {
        val block = ByteBuffer.allocate(16)
        block.put(0xff.toByte()).put(if (down) 1 else 0).putInt(keysym).putInt(micros)
        block.putShort(0)
        block.putShort(keyboardType.toShort())
        block.putShort((virtualKeyCode ?: 0).toShort())
        val flags = if (virtualKeyCode != null) KEY_CODE_FLAGS else PLAIN_FLAGS
        return message(block.array(), flags)
    }

    /** Coordinates are remote pixels; mask bits 0, 1 and 2 mean left, right and centre. */
    fun pointer(x: Int, y: Int, mask: Int, micros: Int): ByteArray {
        require(x in 0..0xffff && y in 0..0xffff && mask in 0..0xff)
        val block = ByteBuffer.allocate(16)
        block.position(6)
        block.putInt(micros).put(0xff.toByte()).put(mask.toByte()).putShort(x.toShort()).putShort(y.toShort())
        return message(block.array(), PLAIN_FLAGS)
    }

    @Synchronized
    private fun message(block: ByteArray, flags: Int): ByteArray {
        try {
            return byteArrayOf(0x10, flags.toByte()) + cipher.doFinal(block)
        } finally {
            block.fill(0)
        }
    }

    companion object {
        const val PLAIN_FLAGS = 0x00
        const val KEY_CODE_FLAGS = 0x03
    }
}
