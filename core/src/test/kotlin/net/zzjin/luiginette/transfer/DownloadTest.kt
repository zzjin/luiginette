// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package net.zzjin.luiginette.transfer

import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadTest {
    private fun envelope(token: Int, command: Int, body: ByteArray): ByteArray {
        val fields = ByteBuffer.allocate(8 + body.size)
            .putShort(1).putShort(command.toShort()).putInt(token).put(body).array()
        return ByteBuffer.allocate(4).put(0x22).put(0).putShort((fields.size).toShort()).array() + fields
    }

    private fun bodyOf(message: ByteArray): ByteArray = message.copyOfRange(4, message.size)

    private fun summaryBody(singleFile: Boolean, total: Long): ByteArray =
        ByteBuffer.allocate(52).apply {
            putInt(if (singleFile) 1 else 0)
            putInt(0)
            putLong(total)
            putLong(total)
            putLong(1)
            putLong(0)
            putLong(0)
            putInt(0)
        }.array()

    private fun itemBody(kind: Int, depth: Int, name: String, dataSize: Long, resourceSize: Long = 0): ByteArray {
        val nameBytes = name.toByteArray(Charsets.UTF_8)
        return ByteBuffer.allocate(104 + nameBytes.size + 1).apply {
            put(kind.toByte()).put(0)
            put(ByteArray(32))
            putLong(resourceSize)
            putLong(dataSize)
            repeat(5) { putLong(0) }
            putShort(0)
            putShort(depth.toShort())
            putShort(0x81a4.toShort())
            putInt(0x7e)
            putShort(nameBytes.size.toShort())
            putShort(0)
            put(nameBytes)
            put(0)
        }.array()
    }

    private fun dataBody(bytes: ByteArray): ByteArray =
        ByteBuffer.allocate(4 + bytes.size).putInt(bytes.size).put(bytes).array()

    @Test fun singleFileDownloadWritesInOrder() {
        val staging = Files.createTempDirectory("download-test").toFile()
        try {
            val receiver = DownloadReceiver(staging)
            val payload = "hello mac".toByteArray(Charsets.UTF_8)
            receiver.feed(bodyOf(envelope(9, FileTransferWire.SUMMARY, summaryBody(true, payload.size.toLong()))))
            receiver.feed(bodyOf(envelope(9, FileTransferWire.ITEM, itemBody(1, 0, "note.txt", payload.size.toLong()))))
            receiver.feed(bodyOf(envelope(9, FileTransferWire.DATA, dataBody(payload))))
            val step = receiver.feed(bodyOf(envelope(9, FileTransferWire.END, ByteBuffer.allocate(4).putInt(0).array())))
            val top = (step as DownloadReceiver.Step.Finished).top
            assertEquals("note.txt", top.name)
            assertTrue(top.readText() == "hello mac")
        } finally {
            staging.deleteRecursively()
        }
    }

    @Test fun folderDownloadNestsByDepth() {
        val staging = Files.createTempDirectory("download-test").toFile()
        try {
            val receiver = DownloadReceiver(staging)
            receiver.feed(bodyOf(envelope(3, FileTransferWire.SUMMARY, summaryBody(false, 2))))
            receiver.feed(bodyOf(envelope(3, FileTransferWire.ITEM, itemBody(2, 0, "dir", 0))))
            receiver.feed(bodyOf(envelope(3, FileTransferWire.ITEM, itemBody(1, 1, "a.txt", 1))))
            receiver.feed(bodyOf(envelope(3, FileTransferWire.DATA, dataBody(byteArrayOf('x'.code.toByte())))))
            receiver.feed(bodyOf(envelope(3, FileTransferWire.ITEM, itemBody(1, 1, "b.txt", 1))))
            receiver.feed(bodyOf(envelope(3, FileTransferWire.DATA, dataBody(byteArrayOf('y'.code.toByte())))))
            val step = receiver.feed(bodyOf(envelope(3, FileTransferWire.END, ByteBuffer.allocate(4).putInt(0).array())))
            val top = (step as DownloadReceiver.Step.Finished).top
            assertEquals("dir", top.name)
            assertEquals("x", File(top, "a.txt").readText())
            assertEquals("y", File(top, "b.txt").readText())
        } finally {
            staging.deleteRecursively()
        }
    }

    @Test fun dragPasteboardRoundTripsFileNames() {
        val message = DragPasteboard.filesMessage(token = 42, names = listOf("report.pdf", "photo.png"))
        assertEquals(0x20, message[0].toInt() and 0xff)
        val uncompressed = ByteBuffer.wrap(message, 8, 4).int
        val compressed = message.copyOfRange(16, message.size)
        val offer = DragPasteboard.parse(uncompressed, compressed)
        assertEquals(listOf("/private/tmp/report.pdf", "/private/tmp/photo.png"), offer.files)
        assertEquals(emptyList<String>(), DragPasteboard.parse(0, byteArrayOf()).files)
    }

    @Test fun fetchAndStopWireShapes() {
        val fetch = FileTransferWire.fetch(token = 7, path = "/Users/dev/note.txt")
        assertEquals(0x22, fetch[0].toInt() and 0xff)
        assertEquals(1, ByteBuffer.wrap(fetch, 6, 2).short.toInt())
        assertEquals(7, ByteBuffer.wrap(fetch, 10, 4).int)
        val stop = FileTransferWire.stop(token = 7)
        assertEquals(14, stop.size)
        assertEquals(5, ByteBuffer.wrap(stop, 8, 2).short.toInt())
    }
}
