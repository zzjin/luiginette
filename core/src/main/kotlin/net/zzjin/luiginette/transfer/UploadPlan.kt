// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's LocalTransferPlan.

package net.zzjin.luiginette.transfer

import java.io.InputStream
import java.time.Instant

/** Snapshot metadata before sending totals. Open each data fork only when its turn arrives. */
class UploadPlan private constructor(
    internal val entries: List<Entry>,
    val size: Long,
    val fileCount: Int,
    internal val open: (String) -> InputStream,
) {
    /** A null size denotes a folder. Files must have a known length, including empty ones. */
    class Node(
        val id: String,
        val name: String,
        val size: Long?,
        val mode: Int? = null,
        val modifiedAt: Instant? = null,
        val createdAt: Instant? = null,
    ) {
        init {
            require(id.isNotEmpty())
            Upload.validateName(name)
            require(size == null || size in 0..Upload.MAX_SIZE)
        }
    }

    internal class Entry(val node: Node, val depth: Int)
    val name: String get() = entries.first().node.name
    val folderCount: Int get() = entries.size - fileCount

    companion object {
        private const val MAX_ITEMS = 10_000
        private const val MAX_DEPTH = 256

        /** Collect children while the provider's cursor is open, then visit them in name order. */
        fun scan(
            root: Node,
            children: (String, (Node) -> Unit) -> Unit,
            open: (String) -> InputStream,
        ): UploadPlan {
            val entries = mutableListOf<Entry>()
            val ids = mutableSetOf(root.id)
            var total = 0L
            var files = 0
            fun visit(node: Node, depth: Int) {
                require(depth <= MAX_DEPTH)
                entries.add(Entry(node, depth))
                if (node.size != null) {
                    total += node.size
                    require(total <= Upload.MAX_SIZE)
                    files++
                    return
                }
                val contents = sortedMapOf<String, Node>()
                children(node.id) { child ->
                    require(ids.size < MAX_ITEMS && ids.add(child.id))
                    require(contents.put(child.name, child) == null)
                }
                for (child in contents.values) visit(child, depth + 1)
            }
            visit(root, 0)
            return UploadPlan(entries, total, files, open)
        }
    }
}
