// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package net.zzjin.luiginette.transfer

import net.zzjin.luiginette.session.FileSender
import net.zzjin.luiginette.transfer.UploadPlan.Node
import java.io.IOException
import java.nio.ByteBuffer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class UploadPlanTest {
    private val root = Node("root", "Root", null)

    @Test fun oneReceiptCoversSortedFoldersAndTheirInterleavedData() = runBlocking {
        val plan = UploadPlan.scan(root, { parent, add ->
            when (parent) {
                "root" -> {
                    add(Node("last", "z", 1))
                    add(Node("dir", "a", null))
                    add(Node("empty", "b", null))
                }
                "dir" -> {
                    add(Node("first", "c:d", 3))
                    add(Node("zero", "0", 0))
                }
            }
        }) { mapOf("first" to "abc", "last" to "z", "zero" to "").getValue(it).byteInputStream() }
        val commands = mutableListOf<Int>()
        val items = mutableListOf<String>()
        val progress = mutableListOf<Long>()
        lateinit var sender: FileSender
        sender = FileSender { bytes ->
            val stream = ByteBuffer.wrap(bytes)
            while (stream.hasRemaining()) {
                assertEquals(0x2200, stream.short.toInt())
                val body = ByteArray(stream.int)
                stream.get(body)
                val header = FileTransferWire.header(body)
                assertEquals(1, header.token)
                commands.add(header.command)
                val fields = ByteBuffer.wrap(body, 8, body.size - 8).slice()
                when (header.command) {
                    100 -> {
                        assertEquals(0, fields.int)
                        assertEquals(4L, fields.getLong(8))
                        assertEquals(3L, fields.getLong(24))
                        assertEquals(3L, fields.getLong(40))
                    }
                    101 -> {
                        val folder = fields.get(0).toInt() == 2
                        assertEquals(if (folder) 16 else 0, fields.getShort(90).toInt())
                        assertEquals(if (folder) 0x41ed else 0x81a4, fields.getShort(94).toInt() and 0xffff)
                        items.add("${fields.getShort(92)}:" + body.decodeToString(112, body.lastIndex))
                    }
                    104 -> sender.receive("000100c80000000100000004526f6f7400".hexToByteArray())
                }
            }
        }
        assertEquals(Receipt(1, true, "Root"), sender.send(plan, { progress.add(it) }))
        assertEquals(listOf(2, 100, 101, 101, 101, 101, 102, 101, 101, 102, 104), commands)
        assertEquals(listOf("0:Root", "1:a", "2:0", "2:c/d", "1:b", "1:z"), items)
        assertEquals(listOf(3L, 4L), progress)
    }

    @Test fun providerCyclesDuplicatesUnsafeNamesAndOversizedTreesFailBeforeSending() {
        for (child in listOf(root, Node("x", "x", Upload.MAX_SIZE), Node("a", "x", 1))) {
            assertThrows(IllegalArgumentException::class.java) {
                UploadPlan.scan(root, { _, add ->
                    add(Node("a", "a", 1))
                    add(child)
                }) { error("Not opened during scan") }
            }
        }
        assertThrows(IllegalArgumentException::class.java) { Node("id", "../outside", null) }
        assertThrows(IllegalArgumentException::class.java) {
            UploadPlan.scan(Node("0", "root", null), { id, add ->
                add(Node((id.toInt() + 1).toString(), "nested", null))
            }) { error("Not opened during scan") }
        }
    }

    @Test fun aChangedFileCannotSpillIntoItsSiblingAndSendsOneEnd() {
        for (text in listOf("", "ab")) {
            val plan = UploadPlan.scan(root, { _, add ->
                add(Node("a", "a", 1))
                add(Node("b", "b", 2))
            }) { id ->
                assertEquals("a", id)
                text.byteInputStream()
            }
            val messages = mutableListOf<Int>()
            val sender = FileSender { messages.add(ByteBuffer.wrap(it).getShort(8).toInt()) }
            assertThrows(IOException::class.java) { runBlocking { sender.send(plan, {}) } }
            assertEquals(1, messages.count { it == 104 })
            assertEquals(104, messages.last())
        }
    }
}
