// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.library

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Android Keystore-backed password storage. Only Base64(IV‖AES-GCM ciphertext) ever reaches
 * SQLite; the key itself never leaves the Keystore. The BIOMETRIC alias requires a fresh
 * device authentication for every decrypt (its Cipher must be unlocked through the platform
 * BiometricPrompt crypto-object flow, see `Cipher.decryptReady`).
 */
internal object SecretStore {
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val KEYSTORE_ALIAS = "luiginette_password_v1"
    private const val BIOMETRIC_ALIAS = "luiginette_password_biometric_v1"
    private const val IV_LENGTH = 12
    private const val TAG_BITS = 128

    private fun key(biometric: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val alias = if (biometric) BIOMETRIC_ALIAS else KEYSTORE_ALIAS
        (store.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.secretKey?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val builder = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
        if (biometric) {
            builder.setUserAuthenticationRequired(true)
            builder.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
            builder.setInvalidatedByBiometricEnrollment(true)
        }
        generator.init(builder.build())
        return generator.generateKey()
    }

    /** Encrypts [password]; returns Base64(IV‖ciphertext+tag), or null when the Keystore refuses. */
    fun encrypt(password: CharArray, biometric: Boolean): String? = try {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key(biometric)) }
        val plain = String(password).toByteArray(Charsets.UTF_8)
        try {
            val sealed = cipher.doFinal(plain)
            Base64.encodeToString(cipher.iv + sealed, Base64.NO_WRAP)
        } finally {
            plain.fill(0)
        }
    } catch (_: Exception) {
        null
    }

    private fun decode(stored: String): ByteArray? = try {
        Base64.decode(stored, Base64.NO_WRAP).takeIf { it.size > IV_LENGTH }
    } catch (_: IllegalArgumentException) {
        null
    }

    /** Decrypts without any user gate. Only valid for KEYSTORE-protected values. */
    fun decrypt(stored: String): CharArray? {
        val data = decode(stored) ?: return null
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(TAG_BITS, data.copyOf(IV_LENGTH)))
            }
            cipher.doFinal(data, IV_LENGTH, data.size - IV_LENGTH).toString(Charsets.UTF_8).toCharArray()
        } catch (_: Exception) {
            null
        }
    }

    /** A decrypt Cipher for [stored] that the caller must unlock (biometric) before [unlockDecrypt]. */
    fun biometricCipher(stored: String): Cipher? {
        val data = decode(stored) ?: return null
        return try {
            Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.DECRYPT_MODE, key(true), GCMParameterSpec(TAG_BITS, data.copyOf(IV_LENGTH)))
            }
        } catch (_: Exception) {
            null
        }
    }

    fun unlockDecrypt(cipher: Cipher, stored: String): CharArray? {
        val data = decode(stored) ?: return null
        return try {
            cipher.doFinal(data, IV_LENGTH, data.size - IV_LENGTH).toString(Charsets.UTF_8).toCharArray()
        } catch (_: Exception) {
            null
        }
    }
}
