// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package net.zzjin.luiginette.session

import net.zzjin.luiginette.crypto.RecordLayer
import net.zzjin.luiginette.transfer.FileTransferWire
import net.zzjin.luiginette.transfer.Receipt
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.nio.ByteBuffer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class HandshakeEventsFileSenderTest {
    @Test fun smartMagnifyAndLookUpUseExactTwelveByteFrames() {
        val sent = mutableListOf<ByteArray>()
        val events = MacEvents(null) { sent += it }
        events.gesture(Event.Gesture(kind = 4, x = 640, y = 480))
        events.gesture(Event.Gesture(kind = 7, x = 640, y = 480))
        assertEquals(2, sent.size)
        assertArrayEquals(
            byteArrayOf(0x17, 0, 0, 8, 0, 1, 0, 4, 0x02, 0x80.toByte(), 0x01, 0xe0.toByte()),
            sent[0],
        )
        assertArrayEquals(
            byteArrayOf(0x17, 0, 0, 8, 0, 1, 0, 7, 0x02, 0x80.toByte(), 0x01, 0xe0.toByte()),
            sent[1],
        )
    }

    @Test fun pageSwipeSequenceHasFourOrderedFrames() {
        val forward = MacEvents.pageSwipeSequence(640, 480, forward = true)
        assertEquals(4, forward.size)
        assertEquals(listOf(1, 6, 6, 2), forward.map { it.kind })
        assertEquals(2L, forward[1].phase)
        assertEquals(1L, forward[2].phase)
        assertEquals(0.0, forward[1].value, 0.0)
        assertEquals(-1.0, forward[2].value, 0.0)
        assertEquals(4L, forward[1].mask)
        assertEquals(4L, forward[2].mask)
        assertEquals(forward[0].phase, forward[3].phase)
        val backward = MacEvents.pageSwipeSequence(640, 480, forward = false)
        assertEquals(1.0, backward[2].value, 0.0)

        val sent = mutableListOf<ByteArray>()
        val events = MacEvents(null) { sent += it }
        for (event in forward) events.gesture(event)
        assertEquals(listOf(16, 52, 52, 16), sent.map { it.size })
        assertEquals(1, ByteBuffer.wrap(sent[0]).getShort(6).toInt())
        assertEquals(6, ByteBuffer.wrap(sent[1]).getShort(6).toInt())
        assertEquals(2, ByteBuffer.wrap(sent[1]).getInt(8))
        assertEquals(1, ByteBuffer.wrap(sent[2]).getInt(8))
        assertEquals(4, ByteBuffer.wrap(sent[1]).getInt(12))
        assertEquals(0f, ByteBuffer.wrap(sent[1]).getFloat(16), 0f)
        assertEquals(-1f, ByteBuffer.wrap(sent[2]).getFloat(16), 0f)
        assertEquals(2, ByteBuffer.wrap(sent[3]).getShort(6).toInt())
    }

    @Test fun pointerCoordinatesAreClampedToUnsignedSixteenBits() {
        val sent = mutableListOf<ByteArray>()
        val events = MacEvents(null) { sent += it }
        events.pointer(Event.Pointer(-5, 70000, mask = 0))
        assertEquals(6, sent[0].size)
        val frame = ByteBuffer.wrap(sent[0])
        assertEquals(0, frame.getShort(2).toInt() and 0xffff)
        assertEquals(0xffff, frame.getShort(4).toInt() and 0xffff)
    }

    @Test fun greetTypeReadsARefusalReasonAndToleratesItsAbsence() {
        val reason = "denied".toByteArray()
        val withReason = ByteBuffer.allocate(12 + 1 + 4 + reason.size).apply {
            put(Opening.version)
            put(0)
            putInt(reason.size)
            put(reason)
        }.array()
        val output = ByteArrayOutputStream()
        val refused = Handshake(DataInputStream(ByteArrayInputStream(withReason)), output)
        val error = assertThrows(SessionException::class.java) { refused.greetType() }
        assertEquals(Failure.REFUSED, error.reason)
        assertEquals("denied", error.detail)
        assertArrayEquals(Opening.version, output.toByteArray())

        val bareRefusal = ByteBuffer.allocate(13).apply {
            put(Opening.version)
            put(0)
        }.array()
        val bare = Handshake(DataInputStream(ByteArrayInputStream(bareRefusal)), ByteArrayOutputStream())
        val bareError = assertThrows(SessionException::class.java) { bare.greetType() }
        assertEquals(Failure.REFUSED, bareError.reason)
        assertEquals(null, bareError.detail)
    }

    @Test fun shortSaslRejectionLengthsMapToAuthentication() {
        for (status in listOf(1, 4, 7)) {
            val wire = ByteBuffer.allocate(4).putInt(status).array()
            val handshake = Handshake(DataInputStream(ByteArrayInputStream(wire)), ByteArrayOutputStream())
            val error = runCatching {
                runBlocking { handshake.authenticate(Login("dev", "pw".toCharArray()), 36) }
            }.exceptionOrNull()
            assertTrue("status $status: $error", error is SessionException)
            assertEquals(Failure.AUTHENTICATION, (error as SessionException).reason)
        }
    }

    @Test fun preludeCanOmitPasteboardWatcher() {
        val full = Opening.prelude(observe = false)
        val minimal = Opening.prelude(observe = false, watchesPasteboard = false)
        assertEquals(98, full.size)
        assertEquals(90, minimal.size)
        assertTrue(full.toList().contains(0x15.toByte()))
        assertFalse(minimal.toList().contains(0x15.toByte()))
        assertArrayEquals(full.copyOfRange(0, 70) + full.copyOfRange(78, 98), minimal)
    }

    @Test fun serverInitBoundsBitmapAndUsesOnlyBitZeroForObserveOnly() {
        val bitmap = ByteArray(16)
        bitmap[0x12 / 8] = (0x80 ushr (0x12 % 8)).toByte()
        val server = ServerInit(1280, 800, 0x11, bitmap)
        assertTrue(server.accepts(0x12))
        assertFalse(server.accepts(200))
        assertFalse(server.accepts(128))
        assertFalse(server.accepts(Int.MAX_VALUE))
        assertFalse(server.accepts(-1))
        assertTrue(server.observeOnly)
        assertFalse(ServerInit(1280, 800, 0x00, bitmap).observeOnly)
        assertFalse(ServerInit(1280, 800, 0x02, bitmap).observeOnly)
        assertEquals(1, server.serverScale)
        assertEquals(2, ServerInit(1280, 800, 0x11, bitmap, serverScale = 2).serverScale)
    }

    @Test fun sealedStreamDistinguishesCleanBoundaryFromTruncatedRecord() {
        val key = ByteArray(16) { (it + 1).toByte() }
        val iv = ByteArray(16) { (it + 11).toByte() }
        val record = RecordLayer(key, iv).seal("hello".toByteArray())

        val cleanReader = SealedStream(DataInputStream(ByteArrayInputStream(record)), RecordLayer(key, iv))
        val body = ByteArray(5)
        var read = 0
        while (read < body.size) {
            val count = cleanReader.read(body, read, body.size - read)
            assertTrue(count > 0)
            read += count
        }
        assertArrayEquals("hello".toByteArray(), body)
        val cleanError = assertThrows(EOFException::class.java) { cleanReader.read() }
        assertTrue(cleanError is CleanRecordEofException)

        val truncatedReader = SealedStream(
            DataInputStream(ByteArrayInputStream(record.copyOf(record.size - 1))),
            RecordLayer(key, iv),
        )
        val truncatedError = assertThrows(EOFException::class.java) { truncatedReader.read() }
        assertFalse(truncatedError is CleanRecordEofException)

        val halfHeaderReader = SealedStream(
            DataInputStream(ByteArrayInputStream(record.copyOf(1))),
            RecordLayer(key, iv),
        )
        val halfHeaderError = assertThrows(EOFException::class.java) { halfHeaderReader.read() }
        assertFalse(halfHeaderError is CleanRecordEofException)
    }

    @Test fun concurrentUploadsAreQueuedInFifoTurnOrder() = runBlocking {
        val tokensInEndOrder = mutableListOf<Int>()
        val gate = CompletableDeferred<Unit>()
        var gated = false
        lateinit var sender: FileSender
        sender = FileSender { bytes ->
            if (!gated) {
                gated = true
                gate.await()
            }
            val stream = ByteBuffer.wrap(bytes)
            while (stream.hasRemaining()) {
                assertEquals(0x2200, stream.short.toInt())
                val body = ByteArray(stream.int).also { stream.get(it) }
                val header = FileTransferWire.header(body)
                if (header.command == 104) {
                    tokensInEndOrder.add(header.token)
                    sender.receive(receiptBody(header.token, "file-${header.token}"))
                }
            }
        }
        val first = async(start = CoroutineStart.UNDISPATCHED) {
            sender.send("one.txt", 1L, byteArrayOf(1).inputStream(), {})
        }
        val second = async { sender.send("two.txt", 1L, byteArrayOf(2).inputStream(), {}) }
        yield()
        assertTrue(first.isActive)
        assertFalse(second.isCompleted)
        gate.complete(Unit)
        val one = first.await()
        val two = second.await()
        assertEquals(listOf(1, 2), tokensInEndOrder)
        assertEquals(Receipt(1, true, "file-1"), one)
        assertEquals(Receipt(2, true, "file-2"), two)
    }

    @Test fun uploadOfGrowingFileSendsDeclaredBytesAndFinishes() = runBlocking {
        val commands = mutableListOf<Int>()
        val progressCalls = mutableListOf<Long>()
        lateinit var sender: FileSender
        sender = FileSender { bytes ->
            val stream = ByteBuffer.wrap(bytes)
            while (stream.hasRemaining()) {
                assertEquals(0x2200, stream.short.toInt())
                val body = ByteArray(stream.int).also { stream.get(it) }
                val header = FileTransferWire.header(body)
                commands.add(header.command)
                when (header.command) {
                    101 -> sender.receive(progressBody(header.token, 0.25))
                    104 -> sender.receive(receiptBody(header.token, "growing.log"))
                }
            }
        }
        val receipt = sender.send("growing.log", 3L, "abcdef".byteInputStream(), { progressCalls.add(it) })
        assertEquals(Receipt(1, true, "growing.log"), receipt)
        assertEquals(listOf(3L), progressCalls)
        assertEquals(104, commands.last())
        assertEquals(1, commands.count { it == 104 })
    }

    @Test fun earlyFailureReceiptDuringUploadIsReturnedInsteadOfAnEmptyIOException() = runBlocking {
        val commands = mutableListOf<Int>()
        lateinit var sender: FileSender
        sender = FileSender { bytes ->
            val stream = ByteBuffer.wrap(bytes)
            while (stream.hasRemaining()) {
                assertEquals(0x2200, stream.short.toInt())
                val body = ByteArray(stream.int).also { stream.get(it) }
                val header = FileTransferWire.header(body)
                commands.add(header.command)
                if (header.command == 101) {
                    sender.receive(receiptBody(header.token, "refused.txt", success = false))
                }
            }
        }
        val receipt = sender.send("refused.txt", 10L, ByteArray(10).inputStream(), {})
        assertFalse(receipt.success)
        assertEquals("refused.txt", receipt.name)
        assertTrue(commands.none { it == 102 })
        assertEquals(1, commands.count { it == 104 })
    }

    @Test fun malformedTransferMessagesAreIgnoredWithoutCrashing() = runBlocking {
        val malformedReceipt = ByteBuffer.allocate(12).apply {
            putShort(1)
            putShort(200)
            putInt(1)
            putShort(0)
            putShort(99)
        }.array()
        val malformedProgress = ByteBuffer.allocate(16).apply {
            putShort(1)
            putShort(300)
            putInt(1)
            putDouble(Double.NaN)
        }.array()
        lateinit var sender: FileSender
        sender = FileSender { bytes ->
            val stream = ByteBuffer.wrap(bytes)
            while (stream.hasRemaining()) {
                assertEquals(0x2200, stream.short.toInt())
                val body = ByteArray(stream.int).also { stream.get(it) }
                val header = FileTransferWire.header(body)
                if (header.command == 101) {
                    sender.receive(byteArrayOf(1, 2, 3))
                    sender.receive(malformedReceipt)
                    sender.receive(malformedProgress)
                }
                if (header.command == 104) {
                    sender.receive(receiptBody(header.token, "safe.txt"))
                }
            }
        }
        val receipt = sender.send("safe.txt", 1L, byteArrayOf(9).inputStream(), {})
        assertEquals(Receipt(1, true, "safe.txt"), receipt)
        sender.receive(malformedReceipt)
        sender.receive(malformedProgress)
    }

    private fun receiptBody(token: Int, name: String, success: Boolean = true): ByteArray {
        val bytes = name.toByteArray()
        return ByteBuffer.allocate(12 + bytes.size + 1).apply {
            putShort(1)
            putShort(200)
            putInt(token)
            putShort(if (success) 0 else 1)
            putShort(bytes.size.toShort())
            put(bytes)
            put(0)
        }.array()
    }

    private fun progressBody(token: Int, fraction: Double): ByteArray =
        ByteBuffer.allocate(16).apply {
            putShort(1)
            putShort(300)
            putInt(token)
            putDouble(fraction)
        }.array()
}
