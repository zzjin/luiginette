// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's DragPasteboard and PasteboardArchive file-drag formats.

package net.zzjin.luiginette.transfer

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.Deflater
import java.util.zip.Inflater

/** A drag of files on the Mac, as announced to this viewer. */
data class RemoteDragOffer(
    val files: List<String>,
    val previewPng: ByteArray? = null,
) {
    override fun equals(other: Any?): Boolean = other is RemoteDragOffer &&
        files == other.files && (previewPng?.contentEquals(other.previewPng ?: byteArrayOf()) ?: (other.previewPng == null))

    override fun hashCode(): Int = 31 * files.hashCode() + (previewPng?.contentHashCode() ?: 0)
}

object DragPasteboard {
    private const val FILE_URL = "public.file-url"
    private const val DRAG_IMAGE = "com.apple.remotedesktop.dragimage-png"
    private const val OSTYPE_KEY = "com.apple.ostype"

    /** Parses one Mac drag announcement. An empty result means the drag ended. */
    fun parse(uncompressedLength: Int, compressed: ByteArray): RemoteDragOffer {
        if (uncompressedLength == 0 && compressed.isEmpty()) return RemoteDragOffer(emptyList())
        require(uncompressedLength in 1..(100 shl 20)) { "Drag archive outside its bounds" }
        require(compressed.size <= (100 shl 20)) { "Drag archive outside its bounds" }
        val archive = inflate(compressed, uncompressedLength)
            ?: throw IllegalArgumentException("Drag archive does not inflate exactly")
        val buffer = ByteBuffer.wrap(archive)
        val files = mutableListOf<String>()
        var preview: ByteArray? = null
        var items = 0
        while (buffer.hasRemaining()) {
            require(++items <= 4096) { "Drag archive has too many items" }
            val flavors = buffer.int
            require(flavors in 0..64 && buffer.remaining() >= flavors * 16) { "Drag archive outside its bounds" }
            repeat(flavors) {
                val nameBytes = field(buffer, 1024)
                val name = ByteArray(nameBytes.remaining()).also { nameBytes.get(it) }.toString(Charsets.UTF_8)
                buffer.int // reserved
                val tags = buffer.int
                require(tags in 0..buffer.remaining() / 8) { "Drag archive outside its bounds" }
                repeat(tags) {
                    field(buffer, 1024)
                    field(buffer)
                }
                val data = field(buffer)
                if (data.hasRemaining() && name == FILE_URL && files.size < 1024) {
                    val url = ByteArray(data.remaining()).also { data.get(it) }.toString(Charsets.UTF_8)
                    fileUrlToPath(url)?.let(files::add)
                } else if (data.hasRemaining() && name == DRAG_IMAGE && preview == null) {
                    preview = ByteArray(data.remaining()).also { data.get(it) }
                }
            }
        }
        return RemoteDragOffer(files, preview)
    }

    /** Builds the viewer's drag-of-files message for [names] (bare file names). */
    fun filesMessage(token: Int, names: List<String>): ByteArray {
        val archive = ByteArrayOutputStream()
        for (name in names) {
            val url = "/private/tmp/" + name.replace("/", ":")
            val data = url.toByteArray(Charsets.UTF_8)
            val item = ByteBuffer.allocate(4 + 4 + FILE_URL.length + 4 + 4 + 4 + OSTYPE_KEY.length + 4 + 4 + 4 + data.size)
            item.putInt(1)
            putField(item, FILE_URL.toByteArray(Charsets.UTF_8))
            item.putInt(0)
            item.putInt(1)
            putField(item, OSTYPE_KEY.toByteArray(Charsets.UTF_8))
            putField(item, "furl".toByteArray(Charsets.UTF_8))
            putField(item, data)
            archive.write(item.array())
        }
        val compressed = compressSyncFlush(archive.toByteArray())
        return envelope(token, archive.size(), compressed)
    }

    /** The viewer's end-of-drag message (token 0, no payload). */
    fun endMessage(): ByteArray = byteArrayOf(0x20) + ByteArray(15)

    private fun envelope(token: Int, uncompressedLength: Int, compressed: ByteArray): ByteArray =
        ByteBuffer.allocate(16 + compressed.size).apply {
            put(0x20)
            put(ByteArray(3))
            putInt(token)
            putInt(uncompressedLength)
            putInt(compressed.size)
            put(compressed)
        }.array()

    private fun putField(buffer: ByteBuffer, bytes: ByteArray) {
        buffer.putInt(bytes.size)
        buffer.put(bytes)
    }

    private fun field(buffer: ByteBuffer, limit: Int = 64 shl 20): ByteBuffer {
        val size = buffer.int
        require(size in 0..minOf(limit, buffer.remaining())) { "Drag archive field outside its bounds" }
        return buffer.slice().apply { limit(size) }.also { buffer.position(buffer.position() + size) }
    }

    private fun fileUrlToPath(url: String): String? {
        if (url.isEmpty() || '\u0000' in url) return null
        val path = when {
            url.startsWith("file://") -> {
                val rest = url.removePrefix("file://")
                val slash = rest.indexOf('/')
                if (slash < 0) return null
                rest.substring(slash)
            }
            url.startsWith("file:") -> url.removePrefix("file:")
            else -> url
        }
        return try {
            java.net.URLDecoder.decode(path, Charsets.UTF_8.name())
        } catch (_: Exception) {
            path
        }.takeIf { it.startsWith("/") }
    }

    /** The Mac accepts only sync-flushed streams with no final block or checksum. */
    private fun compressSyncFlush(archive: ByteArray): ByteArray {
        val deflater = Deflater(9, false)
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

    private fun inflate(compressed: ByteArray, length: Int): ByteArray? {
        val inflater = Inflater()
        return try {
            inflater.setInput(compressed)
            val out = ByteArray(length)
            var written = 0
            while (written < length) {
                val produced = inflater.inflate(out, written, length - written)
                if (produced <= 0) break
                written += produced
            }
            if (written != length) null else out
        } catch (_: Exception) {
            null
        } finally {
            inflater.end()
        }
    }
}
