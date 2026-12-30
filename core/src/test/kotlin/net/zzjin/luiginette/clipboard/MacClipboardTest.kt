// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's ARDProtocol pasteboard tests.

package net.zzjin.luiginette.clipboard

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.nio.ByteBuffer
import java.util.zip.DeflaterOutputStream
import java.util.zip.Inflater
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MacClipboardTest {
    private val token = 0xdeadbeef.toInt()
    private val utf8 = "public.utf8-plain-text"

    @Test fun fetchCarriesAllTokenBitsInNetworkOrder() {
        assertArrayEquals(byteArrayOf(11, 0, 0, 0, -34, -83, -66, -17), MacClipboard.fetch(token))
    }

    @Test fun sendFramesOneUtf8ItemInAnUnfinishedSyncFlushedStream() {
        val text = "héllo\u0000🍎\n"
        val message = MacClipboard.send(text)
        val input = DataInputStream(message.inputStream())
        assertEquals(0x1f000000, input.readInt())
        assertEquals(0, input.readInt())
        val expected = item(utf8, text.toByteArray())
        assertEquals(expected.size, input.readInt())
        val length = input.readInt()
        assertEquals(input.available(), length)
        assertArrayEquals(byteArrayOf(0, 0, -1, -1), message.takeLast(4).toByteArray())
        val inflater = Inflater()
        try {
            inflater.setInput(message, 16, length)
            val archive = ByteArray(expected.size + 1)
            assertEquals(expected.size, inflater.inflate(archive))
            assertArrayEquals(expected, archive.copyOf(expected.size))
            assertFalse(inflater.finished())
            assertTrue(inflater.needsInput())
        } finally {
            inflater.end()
        }
    }

    @Test fun textAndHtmlTravelAsFlavoursOfOneItem() {
        val content = ClipboardContent("hé 🍎", "<b>hé 🍎</b>")
        assertEquals(content, receiveContent(MacClipboard.send(content), 0))
        assertEquals(content.text, receive(MacClipboard.send(content), 0))
        val separate = item(utf8, "first".toByteArray()) + item("public.html", "second".toByteArray())
        assertEquals(ClipboardContent("first"), receiveContent(reply(separate)))
    }

    @Test fun htmlOnlySupportsAppleAndMimeNamesAndStillRequiresTheRequestedToken() {
        for (name in listOf("public.html", "Apple HTML pasteboard type", "text/html", "")) {
            val archive = bytes {
                writeInt(1)
                flavour(name, "<b>rich</b>".toByteArray(), listOf("public.mime-type" to "text/html"))
            }
            assertEquals(ClipboardContent("", "<b>rich</b>"), receiveContent(reply(archive)))
            assertNull(receiveContent(reply(archive), token + 1))
            assertNull(receiveContent(reply(archive + byteArrayOf(1))))
        }
    }

    @Test fun badHtmlDoesNotLosePlainTextAndLargeHtmlIsNoLongerRejected() {
        val over = ClipboardContent("é", "a".repeat(300_000))
        assertTrue(MacClipboard.canSend(over))
        assertEquals(over, receiveContent(MacClipboard.send(over), 0))
        assertFalse(MacClipboard.canSend(ClipboardContent("a", "\uD800")))
        assertThrows(IllegalArgumentException::class.java) { MacClipboard.send(ClipboardContent("a", "\uD800")) }
        for ((html, expected) in listOf(
            byteArrayOf(-1) to ClipboardContent(over.text),
            over.html!!.toByteArray() to ClipboardContent(over.text, over.html),
            byteArrayOf() to ClipboardContent(over.text),
        )) {
            val archive = bytes {
                writeInt(2)
                flavour("public.html", html)
                flavour(utf8, over.text.toByteArray())
            }
            assertEquals(expected, receiveContent(reply(archive)))
        }
    }

    @Test fun oversizeNonTextFlavoursAreTrimmedWithoutClearingTheClipboard() {
        val random = Random(11)
        val bigPng = ByteArray(8 shl 20).also(random::nextBytes)
        val text = "small text"
        // A PNG alone that cannot fit leaves nothing to send, never a clearing zero-flavor archive.
        assertFalse(MacClipboard.canSend(ClipboardContent("", null, bigPng)))
        assertThrows(IllegalArgumentException::class.java) {
            MacClipboard.send(ClipboardContent("", null, bigPng))
        }
        // Text plus an oversize PNG drops the PNG and preserves the text.
        val withPng = ClipboardContent(text, null, bigPng)
        assertTrue(MacClipboard.canSend(withPng))
        assertEquals(ClipboardContent(text), receiveContent(MacClipboard.send(withPng), 0))
        // Text plus oversize HTML likewise keeps the text.
        val hugeHtml = String(CharArray(9 shl 20) { random.nextInt(0, 128).toChar() })
        val withHtml = ClipboardContent(text, hugeHtml, null)
        assertTrue(MacClipboard.canSend(withHtml))
        assertEquals(ClipboardContent(text), receiveContent(MacClipboard.send(withHtml), 0))
    }

    @Test fun inboundOversizeFlavourIsSkippedWithoutLosingPlainText() {
        val random = Random(13)
        val bigPng = ByteArray(8 shl 20).also(random::nextBytes)
        val archive = bytes {
            writeInt(2)
            flavour("public.png", bigPng)
            flavour(utf8, "kept".toByteArray())
        }
        val decoded = receiveContent(reply(archive))
        assertEquals("kept", decoded?.text)
        assertArrayEquals(bigPng, decoded?.png)
    }

    @Test fun namelessImagePngMimeTagBecomesPublicPng() {
        val pngBytes = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte())
        for (mime in listOf("image/png", "image/png;charset=binary")) {
            val archive = bytes {
                writeInt(1)
                flavour("", pngBytes, listOf("public.mime-type" to mime))
            }
            assertEquals(ClipboardContent("", null, pngBytes), receiveContent(reply(archive)))
        }
    }

    @Test fun publicUrlIsTextFallbackOnlyWithoutPlainText() {
        val url = "https://example.com/a?b=c"
        assertEquals(url, receive(reply(item("public.url", url.toByteArray()))))
        val withText = bytes {
            writeInt(2)
            flavour("public.url", url.toByteArray())
            flavour(utf8, "label".toByteArray())
        }
        assertEquals("label", receive(reply(withText)))
        assertNull(receive(reply(item("public.url", byteArrayOf(-1)))))
    }

    @Test fun sentFlavoursAreOrderedByName() {
        val content = ClipboardContent("text", "<b>html</b>", byteArrayOf(1, 2, 3))
        val message = MacClipboard.send(content)
        val inflated = ByteBuffer.wrap(message, 8, 4).int
        val compressed = ByteBuffer.wrap(message, 12, 4).int
        val inflater = Inflater()
        try {
            inflater.setInput(message, 16, compressed)
            val archive = ByteArray(inflated)
            var offset = 0
            while (offset < inflated) {
                val produced = inflater.inflate(archive, offset, inflated - offset)
                if (produced <= 0) break
                offset += produced
            }
            assertEquals(inflated, offset)
            val buffer = ByteBuffer.wrap(archive)
            assertEquals(3, buffer.int)
            val names = mutableListOf<String>()
            repeat(3) {
                val nameLength = buffer.int
                names.add(ByteArray(nameLength).also { buffer.get(it) }.toString(Charsets.UTF_8))
                buffer.int
                buffer.int
                val dataLength = buffer.int
                buffer.position(buffer.position() + dataLength)
            }
            assertEquals(listOf("public.html", "public.png", "public.utf8-plain-text"), names)
        } finally {
            inflater.end()
        }
    }

    private fun receiveContent(frame: ByteArray, expected: Int = token): ClipboardContent? {
        val input = DataInputStream(frame.inputStream())
        return MacClipboard.receiveContent(input.readUnsignedByte(), input, expected)
    }

    @Test fun emptyTextClearsRatherThanPromisingAFutureValue() {
        val message = MacClipboard.send("")
        assertEquals(4, ByteBuffer.wrap(message).getInt(8))
        assertNull(receive(message, 0))
    }

    @Test fun onlyTheRequestedTokenCanSupplyText() {
        val message = reply(item(utf8, "requested".toByteArray()))
        assertNull(receive(message, null))
        assertNull(receive(message, token + 1))
        assertEquals("requested", receive(message))
        assertNull(receive(message.clone().apply { this[2] = 1 }))
        assertNull(receive(MacClipboard.send("unsolicited"), null))
        val cut = bytes { writeInt(0x03000000); field("unrelated".toByteArray()) }
        assertNull(receive(cut))
    }

    @Test fun multiTokenMatchesExactWireToken() {
        val message = reply(item(utf8, "matched".toByteArray()))
        val input1 = DataInputStream(message.inputStream())
        val pair = MacClipboard.receiveContent(input1.readUnsignedByte(), input1, setOf(1, token, 2))
        assertEquals(token, pair?.first)
        assertEquals(ClipboardContent("matched"), pair?.second)
        val input2 = DataInputStream(message.inputStream())
        assertNull(MacClipboard.receiveContent(input2.readUnsignedByte(), input2, setOf(1, 2)))
    }

    @Test fun skippedArchivesAreDrainedInSmallChunksEvenWhenTheirContentsAreInvalid() {
        for ((size, expected) in listOf(500_000 to null, 500_000 to token + 1, 8_000_000 to token + 1)) {
            val frame = bytes {
                writeInt(0x1f000000)
                writeInt(token)
                writeInt(size)
                writeInt(size)
                write(ByteArray(size))
                writeByte(2)
            }
            val input = DataInputStream(object : ByteArrayInputStream(frame) {
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    assertTrue(b.size <= 8192)
                    return super.read(b, off, len)
                }
            })
            assertNull(MacClipboard.receive(input.readUnsignedByte(), input, expected))
            assertEquals(2, input.readUnsignedByte())
        }
    }

    @Test fun impossibleWireLengthsAndTruncatedFramesAreFatal() {
        for (length in listOf(-1, Int.MAX_VALUE)) {
            val cut = bytes { writeInt(0x03000000); writeInt(length) }
            val paste = bytes { writeInt(0x1f000000); writeInt(token); writeInt(4); writeInt(length) }
            assertThrows(IllegalArgumentException::class.java) { receive(cut) }
            assertThrows(IllegalArgumentException::class.java) { receive(paste, null) }
        }
        // Bounds are checked even when the reply token would be skipped.
        for (inflated in listOf(-1, MacClipboard.MAX_PAYLOAD + 1)) {
            val paste = bytes {
                writeInt(0x1f000000)
                writeInt(token + 1)
                writeInt(inflated)
                writeInt(0)
            }
            assertThrows(IllegalArgumentException::class.java) { receive(paste, token) }
        }
        val message = reply(item(utf8, "short".toByteArray())).dropLast(1).toByteArray()
        for (expected in listOf(token, null)) {
            val input = DataInputStream(message.inputStream())
            assertThrows(EOFException::class.java) { MacClipboard.receive(input.readUnsignedByte(), input, expected) }
        }
    }

    @Test fun theFirstTextItemPrefersUtf8AndIgnoresTagsBinaryFlavoursAndPromises() {
        val archive = bytes {
            write(item("public.png", byteArrayOf(-1)))
            writeInt(4)
            flavour(utf8, byteArrayOf())
            flavour("NSStringPboardType", "old".toByteArray())
            flavour("public.utf16-plain-text", "fallback".toByteArray(Charsets.UTF_16LE))
            flavour(utf8, "first".toByteArray(), tags = listOf("key" to "value"))
            write(item(utf8, "next".toByteArray()))
        }
        assertEquals("first", receive(reply(archive)))
        assertNull(receive(reply(item("public.html", "<p>text</p>".toByteArray()))))
        assertNull(receive(reply(item(utf8, byteArrayOf()))))
    }

    @Test fun onlyANamelessFlavourCanAcquireItsTypeFromAMimeTag() {
        fun tagged(name: String) = bytes {
            writeInt(1)
            flavour(name, "tagged".toByteArray(), listOf("public.mime-type" to "text/plain"))
        }
        assertEquals("tagged", receive(reply(tagged(""))))
        assertNull(receive(reply(tagged("public.png"))))
    }

    @Test fun utf16UsesTheByteOrderMarkOrDefaultsToLittleEndian() {
        val text = "שלום 🌏"
        for (data in listOf(
            text.toByteArray(Charsets.UTF_16LE),
            ("\ufeff" + text).toByteArray(Charsets.UTF_16BE),
            ("\ufeff" + text).toByteArray(Charsets.UTF_16LE),
        )) {
            assertEquals(text, receive(reply(item("public.utf16-external-plain-text", data))))
        }
        assertEquals(text, receive(reply(item("public.plain-text", text.toByteArray()))))
    }

    @Test fun malformedTextIsNeverPastedWithReplacementCharacters() {
        assertNull(receive(reply(item(utf8, byteArrayOf(-64, -128)))))
        assertNull(receive(reply(item("public.utf16-plain-text", byteArrayOf(0, 1, 2)))))
        assertNull(receive(reply(item("public.utf16-plain-text", byteArrayOf(0, -40)))))
    }

    @Test fun textAndHtmlAboveTheOld256KiBLimitRoundTripInBothDirections() {
        val random = Random(7)
        val text = buildString { repeat(512 * 1024) { append(random.nextInt(32, 127).toChar()) } }
        val message = MacClipboard.send(text)
        assertTrue(message.size > 256 * 1024)
        assertEquals(text, receive(message, 0))
        val unicode = "é".repeat(256 * 1024)
        assertEquals(unicode, receive(reply(item(utf8, unicode.toByteArray()))))
        assertEquals(unicode, receive(reply(item("public.utf16-plain-text", unicode.toByteArray(Charsets.UTF_16LE)))))
        val html = "<p>" + "a".repeat(512 * 1024) + "</p>"
        val archive = bytes {
            writeInt(2)
            flavour("public.html", html.toByteArray())
            flavour(utf8, "text".toByteArray())
        }
        assertEquals(ClipboardContent("text", html), receiveContent(reply(archive)))
    }

    @Test fun corruptOrMismatchedZlibStreamsDoNotReturnEvenAValidPrefix() {
        val data = item(utf8, "valid".toByteArray())
        val complete = reply(data)
        assertEquals("valid", receive(complete))
        assertNull(receive(complete.clone().apply { this[lastIndex]++ }))
        assertNull(receive(complete.clone().apply { this[16] = 0 }))
        for (length in listOf(-1, Int.MAX_VALUE)) {
            assertThrows(IllegalArgumentException::class.java) {
                receive(complete.clone().apply { ByteBuffer.wrap(this).putInt(8, length) })
            }
        }
        for (length in listOf(0, data.size - 1, data.size + 1)) {
            assertNull(receive(complete.clone().apply { ByteBuffer.wrap(this).putInt(8, length) }))
        }
        assertNull(receive(reply(data + ByteArray(500_000), inflated = data.size)))
        val flushed = MacClipboard.send("valid").dropLast(1).toByteArray()
        ByteBuffer.wrap(flushed).putInt(12, flushed.size - 16)
        assertNull(receive(flushed, 0))
    }

    @Test fun everyArchiveCountIsBoundedAndTheWholeArchiveMustBeWellFormed() {
        val text = item(utf8, "text".toByteArray())
        val tagged = bytes { writeInt(1); flavour("x", byteArrayOf(1), listOf("k" to "v")) }
        for (offset in listOf(0, 4, 13, 17, 22, 27)) {
            for (count in listOf(Int.MAX_VALUE, -1)) {
                val bad = tagged.clone().apply { ByteBuffer.wrap(this).putInt(offset, count) }
                assertNull(receive(reply(text + bad)))
            }
        }
        assertNull(receive(reply(text + byteArrayOf(1))))
        assertNull(receive(reply(text + item("x".repeat(1025), byteArrayOf(0)))))
        assertNull(receive(reply(ByteArray(4096 * 4) + text)))
    }

    @Test fun mutationsWithinAnArchiveNeverDisturbTheNextMessage() {
        val random = Random(5)
        val original = item(utf8, "abc".toByteArray()) + item("public.rtf", ByteArray(40))
        repeat(500) {
            val mutated = original.clone()
            mutated[random.nextInt(mutated.size)] = random.nextInt(256).toByte()
            receive(reply(mutated))
        }
    }

    private fun receive(frame: ByteArray, expected: Int? = token): String? {
        val input = DataInputStream((frame + 2.toByte()).inputStream())
        val text = MacClipboard.receive(input.readUnsignedByte(), input, expected)
        assertEquals(2, input.readUnsignedByte())
        assertEquals(0, input.available())
        return text
    }

    private fun reply(archive: ByteArray, inflated: Int = archive.size): ByteArray = bytes {
        writeInt(0x1f000000)
        writeInt(token)
        writeInt(inflated)
        val compressed = ByteArrayOutputStream()
        DeflaterOutputStream(compressed).use { it.write(archive) }
        field(compressed.toByteArray())
    }

    private fun item(name: String, data: ByteArray): ByteArray = bytes {
        writeInt(1)
        flavour(name, data)
    }

    private fun DataOutputStream.flavour(name: String, data: ByteArray, tags: List<Pair<String, String>> = emptyList()) {
        field(name.toByteArray())
        writeInt(0)
        writeInt(tags.size)
        for ((key, value) in tags) {
            field(key.toByteArray())
            field(value.toByteArray())
        }
        field(data)
    }

    private fun DataOutputStream.field(data: ByteArray) {
        writeInt(data.size)
        write(data)
    }

    private fun bytes(block: DataOutputStream.() -> Unit): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use(block)
        return bytes.toByteArray()
    }
}
