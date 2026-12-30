// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package net.zzjin.luiginette.transfer

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.zip.DeflaterOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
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

    private fun itemBody(
        kind: Int,
        depth: Int,
        name: String,
        dataSize: Long,
        resourceSize: Long = 0,
        mode: Int = 0x81a4,
        modified: Long = 0,
        target: String? = null,
    ): ByteArray {
        val nameBytes = name.toByteArray(Charsets.UTF_8)
        val targetBytes = target?.toByteArray(Charsets.UTF_8) ?: ByteArray(0)
        return ByteBuffer.allocate(104 + nameBytes.size + 1 + targetBytes.size).apply {
            put(kind.toByte()).put(0)
            put(ByteArray(32))
            putLong(resourceSize)
            putLong(dataSize)
            repeat(5) { putLong(if (it == 1) modified else 0L) }
            putShort(0)
            putShort(depth.toShort())
            putShort(mode.toShort())
            putInt(0x7e)
            putShort(nameBytes.size.toShort())
            putShort(if (kind == 3) (targetBytes.size - 1).coerceAtLeast(0).toShort() else 0.toShort())
            put(nameBytes)
            put(0)
            put(targetBytes)
        }.array()
    }

    private fun symlinkBody(depth: Int, name: String, target: String): ByteArray {
        val size = target.toByteArray(Charsets.UTF_8).size.toLong()
        return itemBody(3, depth, name, size, target = target)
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

    @Test fun downloadReceiverRejectsTopLevelAndEscapingSymlinks() {
        val staging = Files.createTempDirectory("download-test").toFile()
        try {
            val topReceiver = DownloadReceiver(staging)
            assertThrows(DownloadException::class.java) {
                topReceiver.feed(bodyOf(envelope(1, FileTransferWire.ITEM, symlinkBody(0, "link", "a.txt"))))
            }
            val receiver = DownloadReceiver(File(staging, "nested").apply { mkdirs() })
            receiver.feed(bodyOf(envelope(1, FileTransferWire.SUMMARY, summaryBody(false, 10))))
            receiver.feed(bodyOf(envelope(1, FileTransferWire.ITEM, itemBody(2, 0, "dir", 0))))
            assertThrows(DownloadException::class.java) {
                receiver.feed(bodyOf(envelope(1, FileTransferWire.ITEM, symlinkBody(1, "escape", "../../outside"))))
            }
        } finally {
            staging.deleteRecursively()
        }
    }

    @Test fun downloadReceiverRejectsTruncatedSymlinkTargetLength() {
        val staging = Files.createTempDirectory("download-test").toFile()
        try {
            val receiver = DownloadReceiver(staging)
            receiver.feed(bodyOf(envelope(1, FileTransferWire.SUMMARY, summaryBody(false, 4))))
            receiver.feed(bodyOf(envelope(1, FileTransferWire.ITEM, itemBody(2, 0, "dir", 0))))
            assertThrows(DownloadException::class.java) {
                receiver.feed(bodyOf(envelope(1, FileTransferWire.ITEM, itemBody(3, 1, "link", (1L shl 32) + 4))))
            }
        } finally {
            staging.deleteRecursively()
        }
    }

    @Test fun downloadReceiverRejectsDuplicateTopLevelAndOversizeDataChunks() {
        val staging = Files.createTempDirectory("download-test").toFile()
        try {
            val receiver = DownloadReceiver(staging)
            receiver.feed(bodyOf(envelope(1, FileTransferWire.SUMMARY, summaryBody(false, 1))))
            receiver.feed(bodyOf(envelope(1, FileTransferWire.ITEM, itemBody(2, 0, "dir", 0))))
            assertThrows(DownloadException::class.java) {
                receiver.feed(bodyOf(envelope(1, FileTransferWire.ITEM, itemBody(1, 0, "other.txt", 0))))
            }
            assertThrows(DownloadException::class.java) {
                receiver.feed(bodyOf(envelope(1, FileTransferWire.SUMMARY, summaryBody(false, 1))))
            }
            val chunked = DownloadReceiver(File(staging, "chunked").apply { mkdirs() })
            chunked.feed(bodyOf(envelope(2, FileTransferWire.SUMMARY, summaryBody(true, 65_537))))
            chunked.feed(bodyOf(envelope(2, FileTransferWire.ITEM, itemBody(1, 0, "big.bin", 65_537))))
            assertThrows(DownloadException::class.java) {
                chunked.feed(bodyOf(envelope(2, FileTransferWire.DATA, dataBody(ByteArray(65_537)))))
            }
            assertThrows(DownloadException::class.java) {
                chunked.feed(bodyOf(envelope(2, FileTransferWire.RECEIVED, ByteBuffer.allocate(3).putShort(0).put(0).array())))
            }
        } finally {
            staging.deleteRecursively()
        }
    }

    @Test fun nestedRelativeSymlinksAreCreatedInsideTheTransfer() {
        val staging = Files.createTempDirectory("download-test").toFile()
        try {
            val receiver = DownloadReceiver(staging)
            receiver.feed(bodyOf(envelope(3, FileTransferWire.SUMMARY, summaryBody(false, 4))))
            receiver.feed(bodyOf(envelope(3, FileTransferWire.ITEM, itemBody(2, 0, "dir", 0))))
            receiver.feed(bodyOf(envelope(3, FileTransferWire.ITEM, itemBody(1, 1, "a.txt", 1))))
            receiver.feed(bodyOf(envelope(3, FileTransferWire.DATA, dataBody("x".toByteArray()))))
            receiver.feed(bodyOf(envelope(3, FileTransferWire.ITEM, symlinkBody(1, "link.txt", "a.txt"))))
            receiver.feed(bodyOf(envelope(3, FileTransferWire.ITEM, itemBody(2, 1, "sub", 0))))
            receiver.feed(bodyOf(envelope(3, FileTransferWire.ITEM, itemBody(1, 2, "b.txt", 1))))
            receiver.feed(bodyOf(envelope(3, FileTransferWire.DATA, dataBody("y".toByteArray()))))
            receiver.feed(bodyOf(envelope(3, FileTransferWire.ITEM, symlinkBody(2, "deep-link", "../a.txt"))))
            receiver.feed(bodyOf(envelope(3, FileTransferWire.ITEM, symlinkBody(1, "nested", "sub/b.txt"))))
            val step = receiver.feed(bodyOf(envelope(3, FileTransferWire.END, ByteBuffer.allocate(4).putInt(0).array())))
            val top = (step as DownloadReceiver.Step.Finished).top
            val link = File(top, "link.txt")
            assertTrue(Files.isSymbolicLink(link.toPath()))
            assertEquals("a.txt", Files.readSymbolicLink(link.toPath()).toString())
            assertEquals("x", link.readText())
            val deepLink = File(File(top, "sub"), "deep-link")
            assertTrue(Files.isSymbolicLink(deepLink.toPath()))
            assertEquals("x", deepLink.readText())
            val nested = File(top, "nested")
            assertTrue(Files.isSymbolicLink(nested.toPath()))
            assertEquals("y", nested.readText())
        } finally {
            staging.deleteRecursively()
        }
    }

    @Test fun downloadRestoresModificationTimeAndExecutableBit() {
        val staging = Files.createTempDirectory("download-test").toFile()
        try {
            val receiver = DownloadReceiver(staging)
            val epochSecond = 1_700_000_000L
            val modified = (epochSecond + 2_082_844_800L) shl 16
            receiver.feed(bodyOf(envelope(4, FileTransferWire.SUMMARY, summaryBody(true, 1))))
            receiver.feed(bodyOf(
                envelope(4, FileTransferWire.ITEM, itemBody(1, 0, "tool.sh", 1, mode = 0x81ed, modified = modified))
            ))
            receiver.feed(bodyOf(envelope(4, FileTransferWire.DATA, dataBody(byteArrayOf('x'.code.toByte())))))
            val step = receiver.feed(bodyOf(envelope(4, FileTransferWire.END, ByteBuffer.allocate(4).putInt(0).array())))
            val top = (step as DownloadReceiver.Step.Finished).top
            assertTrue(top.canExecute())
            assertTrue(kotlin.math.abs(top.lastModified() - epochSecond * 1000L) < 2000L)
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

    @Test fun dragPasteboardPercentEncodesAndDecodesSpecialFileNames() {
        val names = listOf("with space.txt", "c++.txt", "中文 🍎.txt", "100%.txt", "hash#q?.dat")
        val message = DragPasteboard.filesMessage(token = 42, names = names)
        val uncompressed = ByteBuffer.wrap(message, 8, 4).int
        val compressed = message.copyOfRange(16, message.size)
        val offer = DragPasteboard.parse(uncompressed, compressed)
        assertEquals(names.map { "/private/tmp/${it.replace('/', ':')}" }, offer.files)
    }

    @Test fun fileUrlParsingRejectsBarePathsAndRemoteHostsAndPreservesPlus() {
        assertEquals(emptyList<String>(), dragPaths(dragMessageForUrl("/etc/passwd")))
        assertEquals(emptyList<String>(), dragPaths(dragMessageForUrl("file://server/share/a.txt")))
        assertEquals(listOf("/etc/passwd"), dragPaths(dragMessageForUrl("file:///etc/passwd")))
        assertEquals(listOf("/etc/passwd"), dragPaths(dragMessageForUrl("file://localhost/etc/passwd")))
        assertEquals(listOf("/etc/passwd"), dragPaths(dragMessageForUrl("FILE:/etc/passwd")))
        assertEquals(listOf("/private/tmp/c++.txt"), dragPaths(dragMessageForUrl("file:///private/tmp/c%2B%2B.txt")))
        assertEquals(listOf("/private/tmp/a+b"), dragPaths(dragMessageForUrl("file:///private/tmp/a+b")))
        assertEquals(listOf("/private/tmp/100%"), dragPaths(dragMessageForUrl("file:///private/tmp/100%25")))
        assertEquals(emptyList<String>(), dragPaths(dragMessageForUrl("file:///private/tmp/bad%2")))
        assertEquals(emptyList<String>(), dragPaths(dragMessageForUrl("file:///private/tmp/bad%zz")))
        assertEquals(emptyList<String>(), dragPaths(dragMessageForUrl("file:///private/tmp/%FF")))
        assertEquals(emptyList<String>(), dragPaths(dragMessageForUrl("file:///private/tmp/a%00b")))
    }

    private fun dragMessageForUrl(url: String): ByteArray {
        val archive = ByteArrayOutputStream()
        val out = DataOutputStream(archive)
        out.writeInt(1)
        fun field(bytes: ByteArray) {
            out.writeInt(bytes.size)
            out.write(bytes)
        }
        field("public.file-url".toByteArray())
        out.writeInt(0)
        out.writeInt(1)
        field("com.apple.ostype".toByteArray())
        field("furl".toByteArray())
        field(url.toByteArray(Charsets.UTF_8))
        out.flush()
        val raw = archive.toByteArray()
        val compressed = ByteArrayOutputStream()
        DeflaterOutputStream(compressed).use { it.write(raw) }
        val payload = compressed.toByteArray()
        return ByteBuffer.allocate(16 + payload.size).apply {
            put(0x20)
            put(ByteArray(3))
            putInt(1)
            putInt(raw.size)
            putInt(payload.size)
            put(payload)
        }.array()
    }

    private fun dragPaths(message: ByteArray): List<String> {
        val uncompressed = ByteBuffer.wrap(message, 8, 4).int
        return DragPasteboard.parse(uncompressed, message.copyOfRange(16, message.size)).files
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
