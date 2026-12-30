// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's ARDProtocol FileTransfer download receiver and
// DragPasteboard (FileTransfer.swift / PasteboardArchive.swift). One transfer at a time:
// the Mac streams the whole tree without pausing, so the receiver writes into a caller
// staging directory and only the finished top item is moved into place by the caller.

package net.zzjin.luiginette.transfer

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.file.Files
import java.nio.file.Paths
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/** Builds the viewer-to-Mac file-transfer requests (fetch/stop) and parses Mac replies. */
object FileTransferWire {
    const val FETCH = 1
    const val DESTINATION = 2
    const val STOP = 5
    const val SUMMARY = 100
    const val ITEM = 101
    const val DATA = 102
    const val COMPRESSED_DATA = 103
    const val END = 104
    const val RECEIVED = 200
    const val PROGRESS = 300

    fun message(token: Int, command: Int, body: ByteArray = byteArrayOf()): ByteArray =
        ByteBuffer.allocate(14 + body.size).apply {
            put(0x22).put(0)
            putInt(8 + body.size)
            putShort(1).putShort(command.toShort()).putInt(token)
            put(body)
        }.array()

    private fun cString(text: String): ByteArray {
        val bytes = text.toByteArray(Charsets.UTF_8)
        require(bytes.size <= 4096) { "Path is too long" }
        return ByteBuffer.allocate(3 + bytes.size).putShort(bytes.size.toShort()).put(bytes).put(0).array()
    }

    /** Asks the Mac to send the file or folder at [path] (exactly one path per transfer). */
    fun fetch(token: Int, path: String): ByteArray {
        val body = ByteBuffer.allocate(8).putInt(1).putInt(0).array() + cString(path)
        return message(token, FETCH, body)
    }

    /** Aborts a transfer; the Mac sends nothing more, not even an end. */
    fun stop(token: Int): ByteArray = message(token, STOP)

    /** Upload destination folder (the Mac creates it if missing; `~` allowed). */
    fun destination(token: Int, directory: String): ByteArray {
        val body = ByteBuffer.allocate(8).putLong(0).array() + cString(directory)
        return message(token, DESTINATION, body)
    }

    data class Header(val command: Int, val token: Int, val bodyOffset: Int)

    /** Parses the envelope of a complete 0x22 body (after type/pad/length). */
    fun header(body: ByteArray): Header {
        require(body.size >= 8) { "File-transfer body too short" }
        val version = body[0].toInt().shl(8) or (body[1].toInt() and 0xff)
        require(version == 1) { "Unsupported file-transfer version $version" }
        val command = ((body[2].toInt() and 0xff) shl 8) or (body[3].toInt() and 0xff)
        val token = ByteBuffer.wrap(body, 4, 4).int
        return Header(command, token, 8)
    }
}

/** Raised when a download fails; [macStatus] is the Carbon OSErr for an aborted transfer. */
class DownloadException(message: String, val macStatus: Int? = null) : IOException(message)

/**
 * Receives one download transfer into [stagingDir]. Feed complete 0x22 bodies (after the
 * type/pad/length). Returns the finished top-level [File] on [Step.Finished].
 */
class DownloadReceiver(private val stagingDir: File) {
    sealed class Step {
        data object Continue : Step()
        data class Progress(val fraction: Double) : Step()
        data class Finished(val top: File) : Step()
    }

    private var inflater = Inflater()
    /** Monotonic nanos of the last fed body, for the caller's idle watchdog. */
    @Volatile var lastActivityNanos: Long = System.nanoTime()
        private set
    private var sawSummary = false
    private var sawTop = false
    private var finished = false
    private var totalBytes = 0L
    private var receivedBytes = 0L

    // Open item state.
    private var topFile: File? = null
    private val openFolders = mutableListOf<File>()
    private val openFolderModes = mutableListOf<Int>()
    private val openFolderModified = mutableListOf<Long>()
    private var currentFile: File? = null
    private var currentOut: FileOutputStream? = null
    private var currentDataRemaining = 0L
    private var currentResourceRemaining = 0L
    private var currentIsFolder = false
    private var currentMode = 0
    private var currentModifiedMillis = 0L
    private var finishedFlag = false

    @Synchronized
    fun feed(body: ByteArray): Step {
        lastActivityNanos = System.nanoTime()
        check(!finishedFlag) { "Download already finished" }
        val header = FileTransferWire.header(body)
        val fields = ByteBuffer.wrap(body, header.bodyOffset, body.size - header.bodyOffset)
        return when (header.command) {
            FileTransferWire.SUMMARY -> {
                if (sawSummary || sawTop) throw DownloadException("Unexpected transfer summary", -1)
                sawSummary = true
                require(fields.remaining() >= 52) { "Short summary" }
                fields.int // singleFile
                fields.int // reserved
                totalBytes = fields.long
                Step.Continue
            }
            FileTransferWire.ITEM -> {
                item(fields)
                progressStep()
            }
            FileTransferWire.DATA -> {
                if (fields.remaining() < 4) throw DownloadException("Short data piece", -1)
                val count = fields.int
                if (count !in 0..65_536) throw DownloadException("File data piece of $count bytes", -1)
                require(count == fields.remaining()) { "Data chunk size mismatch" }
                data(count, ByteArray(count).also { fields.get(it) })
                progressStep()
            }
            FileTransferWire.COMPRESSED_DATA -> {
                val plain = expand(fields)
                data(plain.size, plain)
                progressStep()
            }
            FileTransferWire.END -> {
                val status = if (fields.remaining() >= 4) Integer.reverseBytes(fields.int) else 0
                finish(status)
            }
            FileTransferWire.PROGRESS -> Step.Continue // Upload-direction only; ignore here.
            FileTransferWire.RECEIVED -> throw DownloadException("Unexpected upload receipt during download", -1)
            else -> throw DownloadException("Unexpected file-transfer command ${header.command}")
        }
    }

    @Synchronized
    fun failAndDiscard() {
        closeCurrent()
        stagingDir.deleteRecursively()
        inflater.end()
    }

    private fun progressStep(): Step {
        val fraction = if (totalBytes > 0) (receivedBytes.toDouble() / totalBytes).coerceIn(0.0, 1.0) else 0.0
        return Step.Progress(fraction)
    }

    private fun item(fields: ByteBuffer): Unit {
        closeCurrent()
        require(fields.remaining() >= 104) { "Short item" }
        val kind = fields.get().toInt() and 0xff
        fields.get() // pad
        fields.position(fields.position() + 32) // finder info
        val resourceSize = fields.long
        val dataSize = fields.long
        fields.long // created
        val modifiedRaw = fields.long
        fields.long // attributes modified
        fields.long // accessed
        fields.long // backed up
        fields.short // flags
        val depth = fields.short.toInt() and 0xffff
        val mode = fields.short.toInt() and 0xffff
        fields.int // 0x7e constant
        val nameLength = fields.short.toInt() and 0xffff
        fields.short // Target length field; only dataSize is authoritative.
        require(nameLength in 1..1024 && fields.remaining() >= nameLength) { "Bad item name length" }
        val wireName = ByteArray(nameLength).also { fields.get(it) }.toString(Charsets.UTF_8)
        val name = wireName.map { if (it == '/') ':' else if (it == ':') '/' else it }.joinToString("")
        validateName(name)
        if (depth == 0 && sawTop) throw DownloadException("Multiple top-level items refused", -1)
        // The name NUL is consumed only for symlinks by the Mac's writer; a following target
        // (symlinks) uses dataSize bytes. Folder/file items carry no target bytes.
        var target: String? = null
        if (kind == 3) {
            // Check the full 64-bit length before narrowing: a truncated Int must not bypass it.
            if (dataSize !in 0L..0x3ffL) throw DownloadException("Bad symlink target length $dataSize", -1)
            if (depth == 0) throw DownloadException("Top-level symbolic link refused", -1)
            if (dataSize == 0L) throw DownloadException("Empty symbolic link target", -1)
            if (fields.remaining() > 0 && fields.get(fields.position()).toInt() == 0) fields.get()
            val targetLength = dataSize.toInt()
            if (fields.remaining() < targetLength) throw DownloadException("Truncated symlink target", -1)
            val targetBytes = ByteArray(targetLength).also { fields.get(it) }
            target = try {
                targetBytes.decodeToString(throwOnInvalidSequence = true)
            } catch (_: CharacterCodingException) {
                throw DownloadException("Bad symlink target text", -1)
            }
            receivedBytes += targetLength
        }

        require(depth <= MAX_DEPTH) { "Item nesting too deep" }
        trimFolders(depth)
        val parent = when {
            depth == 0 -> stagingDir
            else -> openFolders.getOrNull(depth - 1) ?: throw DownloadException("Item depth $depth has no folder")
        }
        val path = File(parent, name)
        val modifiedMillis = carbonMillis(modifiedRaw)
        when (kind) {
            1 -> {
                parent.mkdirs()
                currentFile = path
                currentOut = FileOutputStream(path)
                currentDataRemaining = dataSize
                currentResourceRemaining = resourceSize
                currentIsFolder = false
                currentMode = mode
                currentModifiedMillis = modifiedMillis
                if (!sawTop) {
                    sawTop = true
                    topFile = path
                }
            }
            2 -> {
                path.mkdirs()
                if (depth == 0 && !sawTop) {
                    sawTop = true
                    topFile = path
                }
                // folderStack[d] is the folder an item at depth d+1 lives under.
                if (openFolders.size == depth) {
                    openFolders.add(path)
                    openFolderModes.add(mode)
                    openFolderModified.add(modifiedMillis)
                } else {
                    openFolders[depth] = path
                    openFolderModes[depth] = mode
                    openFolderModified[depth] = modifiedMillis
                }
                currentIsFolder = true
                currentFile = null
                currentOut = null
            }
            3 -> {
                val linkTarget = target ?: throw DownloadException("Missing symbolic link target", -1)
                if (!staysInside(linkTarget, depth)) {
                    throw DownloadException("Symbolic link escapes transfer root", -1)
                }
                parent.mkdirs()
                try {
                    Files.createSymbolicLink(path.toPath(), Paths.get(linkTarget))
                } catch (error: IOException) {
                    throw DownloadException("Could not create symbolic link: ${error.message}", -1)
                }
                currentFile = null
                currentOut = null
                currentDataRemaining = 0
                currentResourceRemaining = 0
            }
            else -> throw DownloadException("Unknown item kind $kind")
        }
    }

    private fun data(count: Int, bytes: ByteArray) {
        require(count == bytes.size) { "Data chunk size mismatch" }
        val out = currentOut ?: throw DownloadException("Data arrived outside a file item")
        // Data fork first, then resource fork (counted and dropped, like the reference).
        val dataPortion = minOf(count.toLong(), currentDataRemaining).toInt()
        if (dataPortion > 0) {
            out.write(bytes, 0, dataPortion)
            currentDataRemaining -= dataPortion
            receivedBytes += dataPortion
        }
        val resourcePortion = count - dataPortion
        if (resourcePortion > 0) {
            require(resourcePortion.toLong() <= currentResourceRemaining) { "More bytes than announced" }
            currentResourceRemaining -= resourcePortion
            receivedBytes += resourcePortion
        }
    }

    private fun finish(status: Int): Step {
        closeCurrent()
        trimFolders(0)
        finishedFlag = true
        inflater.end()
        val top = topFile ?: throw DownloadException("Download ended with no item", status.takeIf { it != 0 })
        if (status != 0) throw DownloadException("Mac aborted the download ($status)", status)
        finished = true
        return Step.Finished(top)
    }

    private fun closeCurrent() {
        currentOut?.let { out ->
            try {
                out.flush()
                out.close()
            } catch (_: IOException) {
                // The transfer is already failing; closing must not mask the real error.
            }
        }
        currentOut = null
        val file = currentFile
        if (file != null && (currentDataRemaining > 0 || currentResourceRemaining > 0)) {
            throw DownloadException("File ended ${currentDataRemaining + currentResourceRemaining} bytes short")
        }
        if (file != null) restoreMetadata(file, currentMode, currentModifiedMillis)
        currentFile = null
        currentDataRemaining = 0
        currentResourceRemaining = 0
        currentMode = 0
        currentModifiedMillis = 0L
    }

    private fun trimFolders(depth: Int) {
        while (openFolders.size > depth) {
            val folder = openFolders.removeAt(openFolders.lastIndex)
            val mode = openFolderModes.removeAt(openFolderModes.lastIndex)
            val modified = openFolderModified.removeAt(openFolderModified.lastIndex)
            restoreMetadata(folder, mode, modified)
        }
    }

    private fun restoreMetadata(file: File, posixMode: Int, modifiedAtMillis: Long) {
        if (modifiedAtMillis > 0) file.setLastModified(modifiedAtMillis)
        file.setReadable(true)
        file.setWritable(true)
        if (posixMode and 0x49 != 0) file.setExecutable(true)
    }

    // Carbon UTCDateTime: 48 bits of seconds since 1904 and 16 bits of fractional seconds.
    private fun carbonMillis(raw: Long): Long {
        if (raw <= 0L) return 0L
        val seconds = raw ushr 16
        val fraction = raw and 0xffffL
        val epochSecond = seconds - 2_082_844_800L
        if (epochSecond < 0L) return 0L
        return epochSecond * 1000L + fraction * 1000L / 65_536L
    }

    /**
     * Rejects absolute targets, NULs and links that would climb above the transfer's top folder.
     * Leading `..` components may climb only through folders this transfer created.
     */
    private fun staysInside(target: String, depth: Int): Boolean {
        if (target.isEmpty() || target.startsWith("/") || '\u0000' in target) return false
        var remainingDepth = depth - 1
        for (component in target.split('/')) {
            when (component) {
                "", "." -> Unit
                ".." -> {
                    if (remainingDepth == 0) return false
                    remainingDepth--
                }
                else -> {
                    if ('\u0000' in component) return false
                    remainingDepth++
                }
            }
        }
        return true
    }

    /** One persistent zlib stream; each piece inflates to exactly its announced length. */
    private fun expand(fields: ByteBuffer): ByteArray {
        require(fields.remaining() >= 10) { "Short compressed data" }
        val compression = fields.short.toInt() and 0xffff
        require(compression == 1) { "Unsupported compression $compression" }
        val uncompressedLength = fields.int
        val count = fields.int
        require(uncompressedLength in 0..65_536 && count >= 0 && fields.remaining() >= count) {
            "Compressed data outside its bounds"
        }
        val compressed = ByteArray(count).also { fields.get(it) }
        inflater.setInput(compressed)
        val out = ByteArray(uncompressedLength)
        var offset = 0
        try {
            while (offset < uncompressedLength) {
                val produced = inflater.inflate(out, offset, uncompressedLength - offset)
                if (produced <= 0) break
                offset += produced
            }
        } catch (_: DataFormatException) {
            throw DownloadException("Corrupt compressed file data")
        }
        require(offset == uncompressedLength) { "Compressed piece inflated to $offset of $uncompressedLength bytes" }
        return out
    }

    private fun validateName(name: String) {
        require(name.isNotEmpty() && name != "." && name != "..") { "Unsafe item name" }
        require('/' !in name && '\u0000' !in name) { "Unsafe item name" }
        require(name.toByteArray(Charsets.UTF_8).size <= 255) { "Item name too long" }
    }

    companion object {
        const val MAX_DEPTH = 256
    }
}
