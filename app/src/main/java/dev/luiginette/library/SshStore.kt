// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette.library

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteOpenHelper
import dev.luiginette.ssh.SshHostKey

/** A stored SSH private key: only Keystore ciphertext of the PEM/OpenSSH text is kept. */
data class StoredSshKey(val name: String, val publicBlob: ByteArray) {
    override fun equals(other: Any?): Boolean =
        other is StoredSshKey && name == other.name && publicBlob.contentEquals(other.publicBlob)

    override fun hashCode(): Int = 31 * name.hashCode() + publicBlob.contentHashCode()
}

/** SSH keys and known-hosts records, mirroring the reference's keychain/known-hosts stores. */
internal class SshStore(context: Context) : SQLiteOpenHelper(context, "ssh.db", null, 1) {
    override fun onCreate(db: android.database.sqlite.SQLiteDatabase) {
        db.execSQL("CREATE TABLE keys (name TEXT PRIMARY KEY NOT NULL, cipher TEXT NOT NULL, public_blob BLOB NOT NULL)")
        db.execSQL("CREATE TABLE hosts (endpoint TEXT PRIMARY KEY NOT NULL, algorithm TEXT NOT NULL, blob BLOB NOT NULL, fingerprint TEXT NOT NULL)")
    }

    override fun onUpgrade(db: android.database.sqlite.SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun keys(): List<StoredSshKey> = readableDatabase.rawQuery(
        "SELECT name, public_blob FROM keys ORDER BY name", null,
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                cursor.getBlob(1)?.let { add(StoredSshKey(cursor.getString(0), it)) }
            }
        }
    }

    fun keyCipher(name: String): String? = readableDatabase.rawQuery(
        "SELECT cipher FROM keys WHERE name = ?", arrayOf(name),
    ).use { if (it.moveToFirst()) it.getString(0) else null }

    fun saveKey(name: String, pemText: String, publicBlob: ByteArray): Boolean {
        val cipher = SecretStore.encrypt(pemText.toCharArray(), biometric = false) ?: return false
        val values = ContentValues().apply {
            put("name", name)
            put("cipher", cipher)
            put("public_blob", publicBlob)
        }
        writableDatabase.insertWithOnConflict("keys", null, values, android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE)
        return true
    }

    fun deleteKey(name: String) {
        writableDatabase.delete("keys", "name = ?", arrayOf(name))
    }

    fun hostKey(endpoint: String): SshHostKey? = readableDatabase.rawQuery(
        "SELECT algorithm, blob, fingerprint FROM hosts WHERE endpoint = ?", arrayOf(endpoint),
    ).use { cursor ->
        if (cursor.moveToFirst()) {
            SshHostKey(cursor.getString(0), cursor.getBlob(1), cursor.getString(2))
        } else {
            null
        }
    }

    fun saveHostKey(endpoint: String, key: SshHostKey) {
        val values = ContentValues().apply {
            put("endpoint", endpoint)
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
        writableDatabase.delete("hosts", "endpoint = ?", arrayOf(endpoint))
    }
}
