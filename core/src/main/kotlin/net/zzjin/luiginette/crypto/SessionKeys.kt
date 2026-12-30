// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's ARDCrypto for Apple Screen Sharing.

package net.zzjin.luiginette.crypto

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

internal fun aes128(key: ByteArray): SecretKeySpec {
    require(key.size == 16)
    return SecretKeySpec(key, "AES")
}

// Only for the fixed-size blocks prescribed by Screen Sharing, never for local storage.
internal fun ecb(key: ByteArray, mode: Int): Cipher = Cipher.getInstance("AES/ECB/NoPadding").apply {
    init(mode, aes128(key))
}

/** The record key and IV, in that order. The first four bytes of the rectangle are its generation. */
fun unwrapRekey(wrapKey: ByteArray, body: ByteArray): Pair<ByteArray, ByteArray> {
    require(body.size == 36)
    val clear = ecb(wrapKey, Cipher.DECRYPT_MODE).doFinal(body, 4, 32)
    try {
        return clear.copyOfRange(0, 16) to clear.copyOfRange(16, 32)
    } finally {
        clear.fill(0)
    }
}

/** Session-select command 2 only: two NUL-terminated UTF-8 fields under the authenticated login key. */
fun credentials(wrapKey: ByteArray, account: String, password: CharArray): ByteArray {
    require(account.isNotEmpty())
    val cipher = ecb(wrapKey, Cipher.ENCRYPT_MODE)
    val clear = ByteArray(128)
    try {
        SecureRandom().nextBytes(clear)
        val name = ByteBuffer.wrap(clear, 0, 63).putUtf8(CharBuffer.wrap(account))
        val secret = ByteBuffer.wrap(clear, 64, 63).putUtf8(CharBuffer.wrap(password))
        clear[name.position()] = 0
        clear[secret.position()] = 0
        return cipher.doFinal(clear)
    } finally {
        clear.fill(0)
    }
}

/** Reject truncation, malformed surrogates and embedded terminators without making a password String. */
internal fun ByteBuffer.putUtf8(chars: CharBuffer): ByteBuffer {
    require(chars.remaining() <= remaining() && '\u0000' !in chars)
    val encoder = Charsets.UTF_8.newEncoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
    val result = encoder.encode(chars, this, true)
    val flush = if (result.isUnderflow) encoder.flush(this) else result
    require(flush.isUnderflow) { "Invalid UTF-8 credential characters" }
    return this
}
