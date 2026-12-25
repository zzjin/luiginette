// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.library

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
