// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.library

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import android.net.Network
import java.util.UUID
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/** How a connection starts. Mirrors the reference `ComputerConfiguration.Mode`. */
enum class ConnectionMode { AUTOMATIC, HIGH_PERFORMANCE, STANDARD }

/** Standard-mode picture quality. Mirrors `ComputerConfiguration.Quality`. */
enum class QualityMode { ADAPTIVE, FULL }

/** Which displays a High Performance session shows. Mirrors `ComputerConfiguration.Display`. */
enum class DisplayKind { REMOTE_DISPLAYS, FIT_TO_DEVICE }

/** How a saved password is unlocked. Mirrors `SecretProtection` minus iCloud sync. */
enum class SecretProtection { NONE, KEYSTORE, BIOMETRIC }

/** How this computer shares the clipboard. Mirrors the reference `ClipboardMode`. */
enum class ClipboardMode { EXPLICIT, AUTOMATIC, OFF }

/**
 * A connection target plus the choices the user saved for it. Plaintext passwords never live
 * here: only Android Keystore ciphertext (`passwordCipher`/`tunnelPasswordCipher`, Base64
 * IV‖ciphertext). The network handle is valid only for the current discovery pass.
 */
data class Computer(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val host: String = "",
    val port: Int = Endpoint.DEFAULT_PORT,
    val account: String = "",
    val readOnly: Boolean = false,
    val network: Network? = null,
    val mode: ConnectionMode = ConnectionMode.AUTOMATIC,
    val quality: QualityMode = QualityMode.ADAPTIVE,
    val displayKind: DisplayKind = DisplayKind.FIT_TO_DEVICE,
    val prefersRetina: Boolean = true,
    val hdrEnabled: Boolean = true,
    val secondaryDisplay: Boolean = false,
    val audioEnabled: Boolean = true,
    val clipboardMode: ClipboardMode = ClipboardMode.EXPLICIT,
    val protection: SecretProtection = SecretProtection.NONE,
    val passwordCipher: String? = null,
    val tunnelEnabled: Boolean = false,
    val tunnelHost: String = "",
    val tunnelPort: Int = 22,
    val tunnelUsername: String = "",
    val tunnelPasswordCipher: String? = null,
    val tunnelKeyName: String? = null,
    /** True once this exact target has completed an SRP login, so Diffie-Hellman is refused. */
    val provenSrp: Boolean = false,
) {
    val displayName: String get() = name.ifBlank { host }
    /** SSH tunnel host: its own address, or this computer's. */
    val tunnelServerHost: String get() = tunnelHost.trim().ifBlank { host }
    val tunnelServerIsComputer: Boolean get() = tunnelServerHost.trim().equals(host.trim(), ignoreCase = true)
    /** How the server on this machine reaches the computer itself through an SSH tunnel. */
    val hostFromServer: String get() = if (tunnelServerIsComputer) "localhost" else host
    val tunnelAccount: String get() = tunnelUsername.ifBlank { account }
    val allowsHighPerformance: Boolean get() = !tunnelEnabled
    val effectiveMode: ConnectionMode get() = if (allowsHighPerformance) mode else ConnectionMode.STANDARD

    /** Where the saved desktop password may be sent: address and port, plus its SSH route. */
    internal val remoteDesktopRoute: String
        get() {
            val direct = credentialRoute(host, port)
            return if (tunnelEnabled) "$direct via ${credentialRoute(tunnelServerHost, tunnelPort)}" else direct
        }

    /** Where the saved SSH password may be sent: the tunnel server's address and port. */
    internal val sshPasswordRoute: String get() = credentialRoute(tunnelServerHost, tunnelPort)
}

private fun credentialRoute(host: String, port: Int): String = "${host.trim().lowercase()}:$port"

/** A DNS-SD instance follows address changes, but a manual address must never be silently replaced. */
internal data class SavedComputer(
    val computer: Computer,
    val service: String? = null,
    val lastConnected: Long? = null,
    val lastMode: String? = null,
    /** JPEG of the last frame a session showed, or null before the first connection. */
    val thumbnail: ByteArray? = null,
)

/** Records that [computerId] has completed SRP authentication on its current target. */
fun markProvenSrp(context: Context, computerId: String) {
    try {
        ComputerStore(context).use { store ->
            val values = ContentValues().apply { put("proven_srp", 1) }
            if (store.writableDatabase.update("computers", values, "id = ?", arrayOf(computerId)) > 0) {
                LibraryUpdates.notifyChanged()
            }
        }
    } catch (_: SQLiteException) {
        // A full disk must not break an established session.
    }
}

/** Called on an I/O dispatcher on the first frame. A late frame cannot recreate a deleted record. */
fun markConnected(context: Context, computer: Computer, lastMode: String? = null) {
    try {
        ComputerStore(context).use { store ->
            val values = ContentValues().apply {
                put("last_connected", System.currentTimeMillis())
                put("last_mode", lastMode)
            }
            // An authorised .local name may be a numeric address by the time a frame arrives.
            store.writableDatabase.update("computers", values, "id = ?", arrayOf(computer.id))
        }
    } catch (_: SQLiteException) {
        // A full disk must not terminate an established session.
    }
}

/**
 * Saves the last frame's JPEG as the computer's library thumbnail. A late frame cannot recreate a
 * deleted record or replace a thumbnail after its address changed.
 */
fun saveThumbnail(context: Context, computerId: String, jpeg: ByteArray) {
    try {
        ComputerStore(context).use { store ->
            if (store.setThumbnail(computerId, jpeg) > 0) LibraryUpdates.notifyChanged()
        }
    } catch (_: SQLiteException) {
        // A full disk must not break leaving a session.
    }
}

/** Lets the open library reload when another component changes what it shows. */
internal object LibraryUpdates {
    private val _changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val changes: SharedFlow<Unit> = _changes
    fun notifyChanged() { _changes.tryEmit(Unit) }
}

internal class ComputerStore(context: Context) : SQLiteOpenHelper(context, "library.db", null, DATABASE_VERSION) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE computers (
                id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL, host TEXT NOT NULL,
                port INTEGER NOT NULL, account TEXT NOT NULL, read_only INTEGER NOT NULL,
                service TEXT, last_connected INTEGER,
                mode TEXT NOT NULL DEFAULT 'AUTOMATIC', quality TEXT NOT NULL DEFAULT 'ADAPTIVE',
                display_kind TEXT NOT NULL DEFAULT 'FIT_TO_DEVICE', prefers_retina INTEGER NOT NULL DEFAULT 1,
                hdr_enabled INTEGER NOT NULL DEFAULT 1,
                secondary_display INTEGER NOT NULL DEFAULT 0, audio_enabled INTEGER NOT NULL DEFAULT 1,
                clipboard_mode TEXT NOT NULL DEFAULT 'EXPLICIT', protection TEXT NOT NULL DEFAULT 'NONE',
                password_cipher TEXT, tunnel_enabled INTEGER NOT NULL DEFAULT 0,
                tunnel_host TEXT NOT NULL DEFAULT '', tunnel_port INTEGER NOT NULL DEFAULT 22,
                tunnel_username TEXT NOT NULL DEFAULT '', tunnel_password_cipher TEXT, tunnel_key_name TEXT,
                proven_srp INTEGER NOT NULL DEFAULT 0,
                last_mode TEXT, thumbnail BLOB
            )""",
        )
    }

    // Pre-release schema: the database stays at version 1 and has no migrations.
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun records(): List<SavedComputer> {
        val sql = """SELECT id, name, host, port, account, read_only, service, last_connected, mode, quality,
            display_kind, prefers_retina, hdr_enabled, secondary_display, audio_enabled, clipboard_mode, protection,
            password_cipher, tunnel_enabled, tunnel_host, tunnel_port, tunnel_username, tunnel_password_cipher,
            tunnel_key_name, last_mode, thumbnail, proven_srp FROM computers ORDER BY rowid"""
        return readableDatabase.rawQuery(sql, null).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val computer = Computer(
                        id = cursor.getString(0), name = cursor.getString(1), host = cursor.getString(2),
                        port = cursor.getInt(3), account = cursor.getString(4), readOnly = cursor.getInt(5) != 0,
                        mode = cursor.enumAt(8, ConnectionMode.AUTOMATIC),
                        quality = cursor.enumAt(9, QualityMode.ADAPTIVE),
                        displayKind = cursor.enumAt(10, DisplayKind.FIT_TO_DEVICE),
                        prefersRetina = cursor.getInt(11) != 0,
                        hdrEnabled = cursor.getInt(12) != 0,
                        secondaryDisplay = cursor.getInt(13) != 0,
                        audioEnabled = cursor.getInt(14) != 0,
                        clipboardMode = cursor.enumAt(15, ClipboardMode.EXPLICIT),
                        protection = cursor.enumAt(16, SecretProtection.NONE),
                        passwordCipher = cursor.getString(17),
                        tunnelEnabled = cursor.getInt(18) != 0,
                        tunnelHost = cursor.getString(19).orEmpty(),
                        tunnelPort = cursor.getInt(20),
                        tunnelUsername = cursor.getString(21).orEmpty(),
                        tunnelPasswordCipher = cursor.getString(22),
                        tunnelKeyName = cursor.getString(23),
                        provenSrp = cursor.getInt(26) != 0,
                    )
                    add(SavedComputer(computer, cursor.getString(6), if (cursor.isNull(7)) null else cursor.getLong(7),
                        cursor.getString(24), if (cursor.isNull(25)) null else cursor.getBlob(25)))
                }
            }
        }
    }

    fun save(record: SavedComputer, original: SavedComputer?) {
        val computer = record.computer
        val targetChanged = original != null &&
            (original.computer.host != computer.host || original.computer.port != computer.port)
        val provenSrp = if (targetChanged) {
            false
        } else {
            computer.provenSrp || (original?.computer?.provenSrp == true)
        }
        val values = ContentValues().apply {
            put("id", computer.id)
            put("name", computer.name)
            put("host", computer.host)
            put("port", computer.port)
            put("account", computer.account)
            put("read_only", computer.readOnly)
            put("service", record.service)
            put("mode", computer.mode.name)
            put("quality", computer.quality.name)
            put("display_kind", computer.displayKind.name)
            put("prefers_retina", computer.prefersRetina)
            put("hdr_enabled", computer.hdrEnabled)
            put("secondary_display", computer.secondaryDisplay)
            put("audio_enabled", computer.audioEnabled)
            put("clipboard_mode", computer.clipboardMode.name)
            put("protection", computer.protection.name)
            put("password_cipher", computer.passwordCipher)
            put("tunnel_enabled", computer.tunnelEnabled)
            put("tunnel_host", computer.tunnelHost)
            put("tunnel_port", computer.tunnelPort)
            put("tunnel_username", computer.tunnelUsername)
            put("tunnel_password_cipher", computer.tunnelPasswordCipher)
            put("tunnel_key_name", computer.tunnelKeyName)
            put("proven_srp", if (provenSrp) 1 else 0)
            put("last_mode", record.lastMode)
            if (targetChanged) {
                putNull("last_connected")
                putNull("thumbnail")
            }
        }
        if (original == null) {
            writableDatabase.insertOrThrow("computers", null, values)
        } else {
            writableDatabase.update("computers", values, "id = ?", arrayOf(computer.id))
        }
    }

    fun delete(id: String) {
        writableDatabase.delete("computers", "id = ?", arrayOf(id))
    }

    /** Stores or clears the thumbnail; returns the number of matching records. */
    fun setThumbnail(id: String, thumbnail: ByteArray?): Int {
        val values = ContentValues().apply {
            if (thumbnail == null) putNull("thumbnail") else put("thumbnail", thumbnail)
        }
        return writableDatabase.update("computers", values, "id = ?", arrayOf(id))
    }

    private companion object { const val DATABASE_VERSION = 1 }
}

private inline fun <reified T : Enum<T>> android.database.Cursor.enumAt(index: Int, fallback: T): T =
    runCatching { enumValueOf<T>(getString(index)) }.getOrDefault(fallback)
