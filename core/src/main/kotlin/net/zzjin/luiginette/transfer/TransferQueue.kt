// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's MarionetteKit TransferQueue.

package net.zzjin.luiginette.transfer

import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Tracks in-session uploads and downloads with per-item progress, cancellation, and cleanup.
 * Pure Kotlin/JVM so core unit tests exercise state transitions without Android dependencies.
 */
class TransferQueue {
    enum class Direction { UPLOAD, DOWNLOAD }
    enum class State { WAITING, RUNNING, COMPLETED, FAILED, CANCELLED }

    data class Item(
        val id: String = UUID.randomUUID().toString(),
        val name: String,
        val direction: Direction,
        val state: State = State.WAITING,
        val progress: Double = 0.0,
        val localFile: File? = null,
        val error: String? = null,
    ) {
        val isActive: Boolean get() = state == State.WAITING || state == State.RUNNING
    }

    private val mutableItems = MutableStateFlow<List<Item>>(emptyList())
    val items: StateFlow<List<Item>> = mutableItems.asStateFlow()

    fun enqueue(name: String, direction: Direction, localFile: File? = null): Item {
        val item = Item(name = name, direction = direction, localFile = localFile)
        mutableItems.update { it + item }
        return item
    }

    fun start(id: String) = updateItem(id) { it.copy(state = State.RUNNING, progress = 0.0, error = null) }

    fun progress(id: String, fraction: Double) =
        updateItem(id) { if (it.isActive) it.copy(state = State.RUNNING, progress = fraction.coerceIn(0.0, 1.0)) else it }

    fun complete(id: String, localFile: File? = null) =
        updateItem(id) { it.copy(state = State.COMPLETED, progress = 1.0, localFile = localFile ?: it.localFile) }

    fun fail(id: String, error: String? = null) =
        updateItem(id) { if (it.state == State.CANCELLED) it else it.copy(state = State.FAILED, error = error) }

    fun cancel(id: String) =
        updateItem(id) { if (it.isActive) it.copy(state = State.CANCELLED) else it }

    fun remove(id: String) {
        mutableItems.update { list -> list.filterNot { it.id == id } }
    }

    fun clearCompleted() {
        mutableItems.update { list -> list.filter { it.isActive } }
    }

    private fun updateItem(id: String, transform: (Item) -> Item) {
        mutableItems.update { list -> list.map { if (it.id == id) transform(it) else it } }
    }
}
