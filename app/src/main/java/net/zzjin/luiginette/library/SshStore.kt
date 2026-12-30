// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.library

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteOpenHelper
import net.zzjin.luiginette.ssh.SshHostKey
import net.zzjin.luiginette.ssh.SshKeys
import java.util.Locale

/** A stored SSH private key: only Keystore ciphertext of the PEM/OpenSSH text is kept. */
data class StoredSshKey(
    val name: String,
    val publicBlob: ByteArray,
    /** SSH key type name, e.g. "ssh-ed25519". */
    val algorithm: String = "",
    /** The comment stored with an imported key, when it had one. */
    val comment: String = "",
    /** Whether the original key file needs a passphrase to use. */
    val isEncrypted: Boolean = false,
) {
    val typeName: String get() = net.zzjin.luiginette.ssh.SshKeys.typeName(algorithm.ifBlank { SshKeys.algorithmOf(publicBlob) }, publicBlob)
    val fingerprint: String get() = SshKeys.fingerprint(publicBlob)
    val authorizedKeysLine: String get() = SshKeys.authorizedKeysLine(publicBlob, comment.ifBlank { name })

    override fun equals(other: Any?): Boolean =
        other is StoredSshKey && name == other.name && publicBlob.contentEquals(other.publicBlob)

    override fun hashCode(): Int = 31 * name.hashCode() + publicBlob.contentHashCode()
}

/** SSH keys and known-hosts records, mirroring the reference's keychain/known-hosts stores. */
internal class SshStore(context: Context) : SQLiteOpenHelper(context, "ssh.db", null, DATABASE_VERSION) {
    override fun onCreate(db: android.database.sqlite.SQLiteDatabase) {
        db.execSQL("CREATE TABLE keys (name TEXT PRIMARY KEY NOT NULL, cipher TEXT NOT NULL, public_blob BLOB NOT NULL, algorithm TEXT NOT NULL DEFAULT '', comment TEXT NOT NULL DEFAULT '', encrypted INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE TABLE hosts (endpoint TEXT PRIMARY KEY NOT NULL, algorithm TEXT NOT NULL, blob BLOB NOT NULL, fingerprint TEXT NOT NULL)")
    }

    // Pre-release schema: the database stays at version 1 and has no migrations.
    override fun onUpgrade(db: android.database.sqlite.SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun keys(): List<StoredSshKey> = readableDatabase.rawQuery(
        "SELECT name, public_blob, algorithm, comment, encrypted FROM keys ORDER BY name", null,
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                cursor.getBlob(1)?.let {
                    add(
                        StoredSshKey(
                            name = cursor.getString(0),
                            publicBlob = it,
                            algorithm = cursor.getString(2) ?: "",
                            comment = cursor.getString(3) ?: "",
                            isEncrypted = cursor.getInt(4) != 0,
                        ),
                    )
                }
            }
        }
    }

    fun keyCipher(name: String): String? = readableDatabase.rawQuery(
        "SELECT cipher FROM keys WHERE name = ?", arrayOf(name),
    ).use { if (it.moveToFirst()) it.getString(0) else null }

    fun nameExists(name: String): Boolean = exists(readableDatabase, name)

    private fun exists(db: android.database.sqlite.SQLiteDatabase, name: String): Boolean = db.rawQuery(
        "SELECT 1 FROM keys WHERE name = ? LIMIT 1", arrayOf(name),
    ).use { it.moveToFirst() }

    /** `base` if no key has that name yet, else "base 2", "base 3", … */
    fun availableName(base: String): String {
        val names = readableDatabase.rawQuery("SELECT name FROM keys", null).use { cursor ->
            buildSet {
                while (cursor.moveToNext()) add(cursor.getString(0))
            }
        }
        val stem = base.trim().ifEmpty { "SSH Key" }
        if (stem !in names) return stem
        var number = 2
        while ("$stem $number" in names) number++
        return "$stem $number"
    }

    /**
     * Saves a private key encrypted with the Android Keystore key. A name that is already in use
     * is never overwritten, and a storage/encryption failure returns false so callers cannot report
     * success when nothing was stored.
     */
    fun saveKey(
        name: String,
        pemText: String,
        publicBlob: ByteArray,
        algorithm: String = "",
        comment: String = "",
        encrypted: Boolean = false,
    ): Boolean {
        val keyName = name.trim()
        if (keyName.isEmpty() || publicBlob.isEmpty()) return false
        val chars = pemText.toCharArray()
        val cipher = try {
            SecretStore.encrypt(chars, biometric = false)
        } catch (_: Exception) {
            null
        } finally {
            chars.fill('\u0000')
        } ?: return false
        val type = algorithm.ifBlank { SshKeys.algorithmOf(publicBlob) }
        if (type.isBlank()) return false
        val db = writableDatabase
        return try {
            db.beginTransaction()
            try {
                if (exists(db, keyName)) return false
                val values = ContentValues().apply {
                    put("name", keyName)
                    put("cipher", cipher)
                    put("public_blob", publicBlob)
                    put("algorithm", type)
                    put("comment", comment)
                    put("encrypted", if (encrypted) 1 else 0)
                }
                val row = db.insertWithOnConflict(
                    "keys", null, values, android.database.sqlite.SQLiteDatabase.CONFLICT_ABORT,
                )
                if (row == -1L) return false
                db.setTransactionSuccessful()
                true
            } finally {
                db.endTransaction()
            }
        } catch (_: Exception) {
            false
        }
    }

    fun deleteKey(name: String) {
        writableDatabase.delete("keys", "name = ?", arrayOf(name))
    }

    fun hostKey(endpoint: String): SshHostKey? = readableDatabase.rawQuery(
        "SELECT algorithm, blob, fingerprint FROM hosts WHERE endpoint = ?",
        arrayOf(normalizeEndpoint(endpoint)),
    ).use { cursor ->
        if (cursor.moveToFirst()) {
            SshHostKey(cursor.getString(0), cursor.getBlob(1), cursor.getString(2))
        } else {
            null
        }
    }

    fun saveHostKey(endpoint: String, key: SshHostKey) {
        val values = ContentValues().apply {
            put("endpoint", normalizeEndpoint(endpoint))
            put("algorithm", key.algorithm)
            put("blob", key.blob)
            put("fingerprint", key.fingerprint)
        }
        writableDatabase.insertWithOnConflict("hosts", null, values, android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun hosts(): List<Pair<String, SshHostKey>> = readableDatabase.rawQuery(
        "SELECT endpoint, algorithm, blob, fingerprint FROM hosts ORDER BY endpoint", null,
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                add(cursor.getString(0) to SshHostKey(cursor.getString(1), cursor.getBlob(2), cursor.getString(3)))
            }
        }
    }

    fun deleteHost(endpoint: String) {
        writableDatabase.delete("hosts", "endpoint = ?", arrayOf(normalizeEndpoint(endpoint)))
    }

    companion object {
        private const val DATABASE_VERSION = 1
        /**
         * Canonical host:port key for `KnownHosts`: lower-case DNS host, trailing root dot
         * stripped, IPv6 bracketed (including bare `host:port` values produced by string
         * concatenation), and IPv6 zone IDs left case-sensitive.
         */
        internal fun normalizeEndpoint(endpoint: String): String {
            val trimmed = endpoint.trim()
            if (trimmed.isEmpty()) return ""
            var host: String
            var port: String? = null
            if (trimmed.startsWith("[")) {
                val close = trimmed.indexOf(']')
                if (close > 1) {
                    val inside = trimmed.substring(1, close)
                    val rest = trimmed.substring(close + 1)
                    if (rest.isEmpty()) {
                        host = inside
                    } else if (rest.startsWith(":") && rest.length > 1 && rest.substring(1).all { it.isDigit() }) {
                        host = inside
                        port = rest.substring(1).toIntOrNull()?.toString() ?: rest.substring(1)
                    } else {
                        host = trimmed
                    }
                } else {
                    host = trimmed
                }
            } else {
                val colons = trimmed.count { it == ':' }
                if (colons == 1) {
                    val index = trimmed.indexOf(':')
                    val left = trimmed.substring(0, index)
                    val right = trimmed.substring(index + 1)
                    val number = right.toIntOrNull()
                    if (left.isNotEmpty() && right.isNotEmpty() && right.all { it.isDigit() } && number != null) {
                        host = left
                        port = number.toString()
                    } else {
                        host = trimmed
                    }
                } else if (colons > 1) {
                    val index = trimmed.lastIndexOf(':')
                    val left = trimmed.substring(0, index)
                    val right = trimmed.substring(index + 1)
                    val number = right.toIntOrNull()
                    if (left.isNotEmpty() && right.isNotEmpty() && right.all { it.isDigit() } &&
                        number != null && number in 1..65535
                    ) {
                        host = left
                        port = number.toString()
                    } else {
                        host = trimmed
                    }
                } else {
                    host = trimmed
                }
            }
            var normalizedHost = host.trim().trimEnd('.')
            if (normalizedHost.length >= 2 && normalizedHost.startsWith("[") && normalizedHost.endsWith("]")) {
                normalizedHost = normalizedHost.substring(1, normalizedHost.length - 1).trim().trimEnd('.')
            }
            if (normalizedHost.isEmpty()) return ""
            val zone = normalizedHost.indexOf('%')
            normalizedHost = if (zone >= 0) {
                normalizedHost.substring(0, zone).lowercase(Locale.ROOT) + normalizedHost.substring(zone)
            } else {
                normalizedHost.lowercase(Locale.ROOT)
            }
            val ipv6 = normalizedHost.contains(':')
            return when {
                port == null && ipv6 -> "[$normalizedHost]"
                port == null -> normalizedHost
                ipv6 -> "[$normalizedHost]:$port"
                else -> "$normalizedHost:$port"
            }
        }
    }
}
