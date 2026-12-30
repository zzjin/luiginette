// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's ARDProtocol FileTransferTests and file-transfer fixtures.

package net.zzjin.luiginette.transfer

import java.nio.ByteBuffer
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class UploadTest {
    private val token = 0xdeadbeef.toInt()
    private val clock = Clock.fixed(Instant.ofEpochSecond(1_795_428_094, 500_000_000), ZoneOffset.UTC)

    @Test fun aSingleFileOpensWithThreeCompleteMessagesInSwiftWireOrder() {
        val upload = Upload(token, "é:日.txt", 0x12345678, clock)
        val expected = hex("""
            2200 0000001e 0001 0002 deadbeef 0000000000000000 000b 7e2f446f776e6c6f616473 00
            2200 0000003c 0001 0064 deadbeef 00000001 00000000
            0000000012345678 0000000012345678 0000000000000001 0000000000000000 0000000000000000 00000000
            2200 0000007b 0001 0065 deadbeef 0100
            0000000000000000 0000000000000000 0000000000000000 0000000000000000
            0000000000000000 0000000012345678
            0000e729bf7e8000 0000e729bf7e8000 0000e729bf7e8000 0000e729bf7e8000 0000000000000000
            0000 0000 81a4 0000007e 000a 0000 c3a92fe697a52e747874 00
        """)
        assertArrayEquals(expected, upload.begin())
    }

    @Test fun carbonDatesClampBefore1904AndKeepTheUpperSecondsAfter2040() {
        for ((seconds, expected) in listOf(-3_000_000_000L to 0L, 2_212_122_496L to 0x0001000000000000L)) {
            val date = Clock.fixed(Instant.ofEpochSecond(seconds), ZoneOffset.UTC)
            val opening = ByteBuffer.wrap(Upload(1, "f", 0, date).begin())
            assertEquals(expected, opening.getLong(36 + 66 + 14 + 50))
        }
    }

    @Test fun dataAndEndMatchTheCapturedViewerMessages() {
        // Screen Sharing.app, ARDProtocolTests/Fixtures/file-transfer/upload-folder-from-viewer.bin.
        val upload = Upload(2, "c.txt", 7, clock)
        upload.begin()
        val buffer = "nested\nstale".toByteArray()
        val data = upload.chunk(buffer, 7)
        buffer.fill(0)
        assertArrayEquals(hex("2200 00000013 0001 0066 00000002 00000007 6e65737465640a"), data)
        assertArrayEquals(hex("2200 0000000c 0001 0068 00000002 00000000"), upload.end(false))
    }

    @Test fun emptyFilesAndCancelledUploadsBothSendAnOrdinaryEnd() {
        val empty = Upload(2, "empty.dat", 0, clock)
        empty.begin()
        assertThrows(IllegalArgumentException::class.java) { empty.chunk(byteArrayOf(1), 1) }
        val partial = Upload(2, "partial.dat", 2, clock)
        partial.begin()
        partial.chunk(byteArrayOf(1), 1)
        assertThrows(IllegalArgumentException::class.java) { partial.end(false) }
        assertArrayEquals(empty.end(false), partial.end(true))
    }

    @Test fun theBufferPieceAndAnnouncedSizeAllBoundEachChunk() {
        val upload = Upload(token, "file", 65_537, clock)
        upload.begin()
        val buffer = ByteArray(65_537) { it.toByte() }
        for (count in listOf(Int.MIN_VALUE, -1, 0, 65_537, Int.MAX_VALUE)) {
            assertThrows(IllegalArgumentException::class.java) { upload.chunk(buffer, count) }
        }
        assertThrows(IllegalArgumentException::class.java) { upload.chunk(byteArrayOf(1), 2) }
        val message = upload.chunk(buffer, 65_536)
        val header = hex("2200 0001000c 0001 0066 deadbeef 00010000")
        assertArrayEquals(header + buffer.copyOf(65_536), message)
        assertThrows(IllegalArgumentException::class.java) { upload.chunk(buffer, 2) }
        upload.chunk(buffer, 1)
        upload.end(false)
    }

    @Test fun optionalMetadataFillsModeAndCreatedModifiedSlots() {
        val upload = Upload(token, "f.txt", 1, clock)
        val created = Instant.ofEpochSecond(1_600_000_000L, 0)
        val modified = Instant.ofEpochSecond(1_700_000_000L, 500_000_000L)
        val message = upload.item("f.txt", 1, 0, mode = 0x1a4, modifiedAt = modified, createdAt = created)
        val buffer = ByteBuffer.wrap(message)
        assertEquals(0x81a4, buffer.getShort(108).toInt() and 0xffff)
        val expectedCreated = (1_600_000_000L + 2_082_844_800L) shl 16
        val expectedModified = ((1_700_000_000L + 2_082_844_800L) shl 16) or
            (500_000_000L * 65_536L / 1_000_000_000L)
        assertEquals(expectedCreated, buffer.getLong(64))
        assertEquals(expectedModified, buffer.getLong(72))
        val folder = upload.item("dir", null, 0, mode = 0x1ed)
        assertEquals(0x41ed, ByteBuffer.wrap(folder).getShort(108).toInt() and 0xffff)
    }

    @Test fun onlyASafeComponentOfAtMost255Utf8BytesAndAtMostOneGiBIsAccepted() {
        for (name in listOf("", " ", ".", "..", "a/b", "../x", "a\\b", "a\u0000b", "\n", "\ud800", "é".repeat(128))) {
            assertThrows(IllegalArgumentException::class.java) { Upload(1, name, 0) }
        }
        for (size in listOf(-1L, (1L shl 30) + 1, Long.MAX_VALUE)) {
            assertThrows(IllegalArgumentException::class.java) { Upload(1, "file", size) }
        }
        Upload(1, "é".repeat(127) + "x", 1L shl 30, clock).begin()
    }

    @Test fun theCapturedMacReceiptStartsAfterTheOuterHeader() {
        // macOS 27.0.1, ARDProtocolTests/Fixtures/file-transfer/received-from-mac.bin.
        val body = hex("0001 00c8 00000002 0000 0009 7766682d6261746368 00")
        assertEquals(Receipt(2, true, "wfh-batch"), Upload.received(body))
    }

    @Test fun aReceiptCarriesTheRenamedFileOrTheMacsRefusal() {
        val renamed = hex("0001 00c8 deadbeef 0000 000b 782fc3a920322e74787421")
        assertEquals(Receipt(token, true, "x:é 2.txt!"), Upload.received(renamed))
        assertEquals(Receipt(token, false, ""), Upload.received(hex("0001 00c8 deadbeef 0005 0000 00")))
    }

    @Test fun progressAndOtherCommandsDoNotCompleteAnUpload() {
        assertNull(Upload.received(hex("0001 012c 00000002 3fd0000000000000")))
        assertNull(Upload.received(hex("0001 0068 00000002 00000000")))
        assertNull(Upload.received(hex("0001 ffff 00000002")))
    }

    @Test fun malformedRepliesNeverReportSuccess() {
        val receipt = hex("0001 00c8 00000002 0000 0003 616263")
        for (length in receipt.indices) {
            assertThrows(IllegalArgumentException::class.java) { Upload.received(receipt.copyOf(length)) }
        }
        for (body in listOf(
            hex("0002 00c8 00000002 0000 0000 00"),
            hex("0001 00c8 00000002 0000 1001") + ByteArray(4097),
            hex("0001 00c8 00000002 0000 ffff"),
            hex("0001 00c8 00000002 0000 0001 ff 00"),
            hex("0001 00c8 00000002 0000 0001 00 00"),
            receipt + byteArrayOf(1), receipt + byteArrayOf(0, 0),
            hex("0001 012c 00000002 0000"),
            hex("0001 012c 00000002 7ff8000000000000"),
            hex("0001 ffff 00000002").copyOf(81_921),
        )) {
            assertThrows(IllegalArgumentException::class.java) { Upload.received(body) }
        }
    }

    private fun hex(text: String) = text.filterNot { it.isWhitespace() }.hexToByteArray()
}
