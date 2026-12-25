// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette.library

import android.content.Context
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36, 37])
class ComputerStoreTest {
    private lateinit var context: Context

    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.deleteDatabase("library.db")
    }

    @After fun tearDown() {
        context.deleteDatabase("library.db")
    }

    private fun record(host: String = "192.0.2.10", port: Int = 5900, name: String = "Studio") =
        SavedComputer(Computer(name = name, host = host, port = port))

    @Test fun thumbnailsAreStoredAsBytesAndPreservedByEdits() {
        val saved = record()
        ComputerStore(context).use { store -> store.save(saved, null) }
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3)
        saveThumbnail(context, saved.computer.id, jpeg)

        ComputerStore(context).use { store ->
            val loaded = store.records().single()
            assertTrue(loaded.thumbnail!!.contentEquals(jpeg))
            // Renaming or changing another setting keeps the last frame.
            store.save(loaded.copy(computer = loaded.computer.copy(name = "Renamed")), loaded)
            val edited = store.records().single()
            assertEquals("Renamed", edited.computer.name)
            assertTrue(edited.thumbnail!!.contentEquals(jpeg))
        }
    }

    @Test fun changingTheAddressClearsTheThumbnail() {
        val saved = record()
        ComputerStore(context).use { store -> store.save(saved, null) }
        saveThumbnail(context, saved.computer.id, byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 9))

        ComputerStore(context).use { store ->
            val loaded = store.records().single()
            val moved = loaded.computer.copy(host = "192.0.2.11")
            store.save(loaded.copy(computer = moved), loaded)
            assertNull(store.records().single().thumbnail)
            assertNull(store.records().single().lastConnected)
        }
    }

    @Test fun savingAChangedPortAlsoClearsTheThumbnail() {
        val saved = record()
        ComputerStore(context).use { store -> store.save(saved, null) }
        saveThumbnail(context, saved.computer.id, byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 9))

        ComputerStore(context).use { store ->
            val loaded = store.records().single()
            store.save(loaded.copy(computer = loaded.computer.copy(port = 5901)), loaded)
            assertNull(store.records().single().thumbnail)
        }
    }

    @Test fun existingV2DatabaseMigratesAndKeepsRecords() {
        val database = context.openOrCreateDatabase("library.db", Context.MODE_PRIVATE, null)
        database.execSQL(
            """CREATE TABLE computers (
                id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL, host TEXT NOT NULL,
                port INTEGER NOT NULL, account TEXT NOT NULL, read_only INTEGER NOT NULL,
                service TEXT, last_connected INTEGER,
                mode TEXT NOT NULL DEFAULT 'AUTOMATIC', quality TEXT NOT NULL DEFAULT 'ADAPTIVE',
                display_kind TEXT NOT NULL DEFAULT 'FIT_TO_DEVICE', prefers_retina INTEGER NOT NULL DEFAULT 1,
                hdr_enabled INTEGER NOT NULL DEFAULT 1,
                secondary_display INTEGER NOT NULL DEFAULT 0, audio_enabled INTEGER NOT NULL DEFAULT 1,
                clipboard_enabled INTEGER NOT NULL DEFAULT 1, protection TEXT NOT NULL DEFAULT 'NONE',
                password_cipher TEXT, tunnel_enabled INTEGER NOT NULL DEFAULT 0,
                tunnel_host TEXT NOT NULL DEFAULT '', tunnel_port INTEGER NOT NULL DEFAULT 22,
                tunnel_username TEXT NOT NULL DEFAULT '', tunnel_password_cipher TEXT, tunnel_key_name TEXT,
                last_mode TEXT
            )""",
        )
        database.execSQL(
            "INSERT INTO computers (id, name, host, port, account, read_only) VALUES (?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>("existing", "Studio", "192.0.2.10", 5900, "dev", 0),
        )
        database.version = 2
        database.close()

        ComputerStore(context).use { store ->
            val loaded = store.records().single()
            assertEquals("Studio", loaded.computer.name)
            assertNull(loaded.thumbnail)
            store.setThumbnail("existing", byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
            assertTrue(store.records().single().thumbnail!!.contentEquals(byteArrayOf(0xFF.toByte(), 0xD8.toByte())))
        }
    }

    @Test fun thumbnailsForMissingRecordsDoNotCreateOrModifyRecords() {
        saveThumbnail(context, "missing", byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        ComputerStore(context).use { store -> assertTrue(store.records().isEmpty()) }

        val saved = record()
        ComputerStore(context).use { store -> store.save(saved, null) }
        saveThumbnail(context, saved.computer.id, byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 7))
        ComputerStore(context).use { store -> store.delete(saved.computer.id) }
        saveThumbnail(context, saved.computer.id, byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 8))
        ComputerStore(context).use { store -> assertTrue(store.records().isEmpty()) }
    }
}
