// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's ARDProtocol pasteboard messages and ClipboardConversion.

package net.zzjin.luiginette.clipboard

import java.io.ByteArrayOutputStream
import java.io.DataInput
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

/** Representations of one pasteboard item. HTML-only or image-only replies have empty [text]. */
data class ClipboardContent(val text: String, val html: String? = null, val png: ByteArray? = null) {
    override fun equals(other: Any?): Boolean =
        other is ClipboardContent && text == other.text && html == other.html &&
            (if (png == null) other.png == null else other.png != null && png.contentEquals(other.png))

    override fun hashCode(): Int {
        var result = text.hashCode()
        result = 31 * result + (html?.hashCode() ?: 0)
        result = 31 * result + (png?.contentHashCode() ?: 0)
        return result
    }
}

/** On-demand text, HTML, and PNG exchange with the Mac. All lengths on the wire count bytes. */
object MacClipboard {
    private const val UTF8 = "public.utf8-plain-text"
    private const val HTML = "public.html"
    private const val HTML_MIME = "text/html"
    private const val PNG = "public.png"
    private const val PLAIN = "text/plain"
    private const val PLAIN_UTF8 = "text/plain;charset=utf-8"
    private const val MAX_TEXT = 256 * 1024
    private const val MAX_CUT_TEXT = 1 shl 20
    private const val MAX_PAYLOAD = 100 shl 20

    // Match Swift PasteboardArchive.maximumSentLength (7 MiB).
    private const val MAX_ARCHIVE = 7 shl 20
    private const val MAX_NAME = 1024
    private const val MAX_ITEMS = 4096

    /** The Mac echoes all 32 bits of [token] in the reply. */
    fun fetch(token: Int): ByteArray = ByteBuffer.allocate(8).putInt(0x0b000000).putInt(token).array()

    /** Sends up to 256 KiB of UTF-8. An empty string clears the Mac's pasteboard. */
    fun send(text: String): ByteArray = send(ClipboardContent(text))

    fun canSend(content: ClipboardContent): Boolean {
        val html = content.html.orEmpty()
        if (content.text.length > MAX_TEXT || html.length > MAX_TEXT - content.text.length) return false
        val pngSize = content.png?.size ?: 0
        if (pngSize > MAX_ARCHIVE) return false
        return try {
            content.text.encodeToByteArray(throwOnInvalidSequence = true).size +
                html.encodeToByteArray(throwOnInvalidSequence = true).size <= MAX_TEXT
        } catch (_: CharacterCodingException) {
            false
        }
    }

    fun send(content: ClipboardContent): ByteArray {
        require(canSend(content))
        // An empty flavour promises data later. Clearing takes one item with no flavours instead.
        val textFlavours = buildList {
            if (content.text.isNotEmpty()) add(UTF8.toByteArray() to content.text.toByteArray())
        }
        val optionalFlavours = buildList {
            if (!content.html.isNullOrEmpty()) add(HTML.toByteArray() to content.html.toByteArray())
            if (content.png != null && content.png.isNotEmpty()) add(PNG.toByteArray() to content.png)
        }.sortedByDescending { it.second.size }.toMutableList()
        var archive = encodeArchive(textFlavours + optionalFlavours)
        var compressed = compress(archive)
        // Drop non-text flavors largest-first when the compressed archive exceeds 7 MiB (Swift parity).
        while (compressed.size > MAX_ARCHIVE && optionalFlavours.isNotEmpty()) {
            optionalFlavours.removeAt(0)
            archive = encodeArchive(textFlavours + optionalFlavours)
            compressed = compress(archive)
        }
        require(compressed.size <= MAX_ARCHIVE) { "Clipboard archive exceeds 7 MiB limit" }
        return ByteBuffer.allocate(16 + compressed.size)
            .putInt(0x1f000000).putInt(0).putInt(archive.size).putInt(compressed.size).put(compressed).array()
    }

    private fun encodeArchive(flavours: List<Pair<ByteArray, ByteArray>>): ByteArray {
        val size = 4 + flavours.sumOf { (name, data) -> 16 + name.size + data.size }
        return ByteBuffer.allocate(size).apply {
            putInt(flavours.size)
            for ((name, data) in flavours) {
                putInt(name.size).put(name)
                putInt(0).putInt(0) // Reserved word and tag count.
                putInt(data.size).put(data)
            }
        }.array()
    }

    /**
     * Consumes one message after its [type] byte. Only a reply to [expectedToken] can supply text;
     * pass null when no fetch is outstanding. A truncated frame or impossible wire length is fatal,
     * but an unusable archive leaves the next message readable.
     */
    fun receive(type: Int, input: DataInput, expectedToken: Int?): String? =
        receiveContent(type, input, expectedToken)?.text?.takeIf { it.isNotEmpty() }

    fun receiveContent(type: Int, input: DataInput, expectedToken: Int?): ClipboardContent? =
        receiveContent(type, input, expectedToken?.let(::setOf) ?: emptySet())?.second

    fun receiveContent(type: Int, input: DataInput, expectedTokens: Set<Int>): Pair<Int, ClipboardContent>? {
        require(type == 3 || type == 0x1f)
        input.readByte()
        val flags = input.readUnsignedByte()
        input.readByte()
        if (type == 3) {
            // RFB ServerCutText has no token and cannot answer a pasteboard fetch.
            val length = input.readInt()
            require(length in 0..MAX_CUT_TEXT)
            input.discard(length)
            return null
        }
        val token = input.readInt()
        val inflated = input.readInt()
        val length = input.readInt()
        require(length in 0..MAX_PAYLOAD)
        val promisesOnly = flags and 1 != 0
        if (token !in expectedTokens || promisesOnly || inflated !in 4..MAX_ARCHIVE || length !in 1..MAX_ARCHIVE) {
            input.discard(length)
            return null
        }
        val compressed = ByteArray(length).also(input::readFully)
        val archive = inflate(compressed, inflated) ?: return null
        return try {
            firstText(archive)?.let { token to it }
        } catch (_: BufferUnderflowException) {
            null
        } catch (_: CharacterCodingException) {
            null
        }
    }

    private fun DataInput.discard(length: Int) {
        val scratch = ByteArray(minOf(length, 8192))
        var remaining = length
        while (remaining > 0) {
            val count = minOf(remaining, scratch.size)
            readFully(scratch, 0, count)
            remaining -= count
        }
    }

    // A Mac silently ignores a stream with a final block and checksum.
    private fun compress(archive: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.BEST_COMPRESSION)
        try {
            deflater.setInput(archive)
            val output = ByteArrayOutputStream()
            val block = ByteArray(8192)
            do {
                val count = deflater.deflate(block, 0, block.size, Deflater.SYNC_FLUSH)
                output.write(block, 0, count)
            } while (count == block.size)
            return output.toByteArray()
        } finally {
            deflater.end()
        }
    }

    private fun inflate(compressed: ByteArray, length: Int): ByteBuffer? {
        val inflater = Inflater()
        try {
            inflater.setInput(compressed)
            // One spare byte detects excess output even when the advertised prefix is a valid item.
            val bytes = ByteArray(length + 1)
            var written = 0
            while (written <= length) {
                val count = inflater.inflate(bytes, written, bytes.size - written)
                if (count == 0) break
                written += count
            }
            if (written != length || !inflater.needsInput() || inflater.needsDictionary()) return null
            // A truncated stream can yield the right byte count but lack the sync flush marker.
            val flushed = compressed.size >= 4 && ByteBuffer.wrap(compressed).getInt(compressed.size - 4) == 0x0000ffff
            if (!inflater.finished() && !flushed) return null
            return ByteBuffer.wrap(bytes, 0, length)
        } catch (_: DataFormatException) {
            return null
        } finally {
            inflater.end()
        }
    }

    // Items have no outer count. Validate the whole archive before releasing the first text item.
    private fun firstText(archive: ByteBuffer): ClipboardContent? {
        var items = 0
        var result: ClipboardContent? = null
        var firstPng: ByteArray? = null
        while (archive.hasRemaining()) {
            if (++items > MAX_ITEMS) return null
            val flavours = archive.int
            if (flavours !in 0..archive.remaining() / 16) return null
            var utf8: ByteBuffer? = null
            var legacy: ByteBuffer? = null
            var utf16: ByteBuffer? = null
            var html: ByteBuffer? = null
            var png: ByteBuffer? = null
            repeat(flavours) {
                val name = archive.flavourName()
                val data = archive.field()
                if (data.hasRemaining()) {
                    when (name) {
                        UTF8 -> if (utf8 == null) utf8 = data
                        HTML, HTML_MIME, "Apple HTML pasteboard type" -> if (html == null) html = data
                        PNG -> if (png == null) png = data
                        "public.plain-text", "NSStringPboardType", PLAIN, PLAIN_UTF8 -> if (legacy == null) legacy = data
                        "public.utf16-plain-text", "public.utf16-external-plain-text" -> if (utf16 == null) utf16 = data
                    }
                }
            }
            if (result != null) continue
            val pngBytes = png?.takeIf { it.remaining() in 1..MAX_ARCHIVE }?.let { buf ->
                ByteArray(buf.remaining()).also { buf.slice().get(it) }
            }
            if (firstPng == null && pngBytes != null) firstPng = pngBytes
            val data = utf8 ?: legacy
            val text = when {
                data != null -> {
                    if (data.remaining() > MAX_TEXT) return null
                    data.utf8()
                }
                utf16 != null -> decodeUtf16(utf16) ?: return null
                else -> ""
            }
            // Formatting is optional. Keep usable plain text if HTML is too large or malformed.
            val markup = try {
                html?.takeIf { it.remaining() <= MAX_TEXT - text.toByteArray().size }?.utf8()
            } catch (_: CharacterCodingException) {
                null
            }
            if (text.isNotEmpty() || markup != null) {
                result = ClipboardContent(text, markup, pngBytes)
            }
        }
        return result ?: firstPng?.let { ClipboardContent("", null, it) }
    }

    private fun ByteBuffer.flavourName(): String {
        var name = field(MAX_NAME).utf8()
        int // Reserved.
        val tags = int
        if (tags !in 0..remaining() / 8) throw BufferUnderflowException()
        repeat(tags) {
            val key = field(MAX_NAME)
            val value = field()
            // A dynamic type may have no name, just a MIME tag.
            if (name.isEmpty() && value.remaining() <= MAX_NAME && key.utf8() == "public.mime-type") {
                val mime = value.utf8()
                if (mime == PLAIN || mime == PLAIN_UTF8 || mime == HTML_MIME) name = mime
            }
        }
        return name
    }

    private fun ByteBuffer.field(limit: Int = MAX_ARCHIVE): ByteBuffer {
        val size = int
        if (size !in 0..minOf(limit, remaining())) throw BufferUnderflowException()
        val data = slice().apply { limit(size) }
        position(position() + size)
        return data
    }

    private fun ByteBuffer.utf8() = Charsets.UTF_8.newDecoder().decode(this).toString()

    private fun decodeUtf16(data: ByteBuffer): String? {
        // Without a byte-order mark the Mac writes its native little-endian UTF-16.
        if (data.remaining() !in 2..(MAX_TEXT * 2 + 2)) return null
        val charset = when (data.getShort(0).toInt() and 0xffff) {
            0xfeff, 0xfffe -> Charsets.UTF_16
            else -> Charsets.UTF_16LE
        }
        val text = charset.newDecoder().decode(data).toString()
        return text.takeIf { it.isNotEmpty() && it.toByteArray().size <= MAX_TEXT }
    }
}
