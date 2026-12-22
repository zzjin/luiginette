// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Minimal SFTP v3 client over an SSH session channel, mirroring the reference's FileAccess
// operations: realpath, stat, list, and streaming upload/download with 128 KiB chunks.

package dev.luiginette.ssh

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

data class SftpAttrs(
    val size: Long? = null,
    val mode: Int? = null,
    val mtime: Long? = null,
) {
    val isDirectory: Boolean get() = mode != null && (mode and 0xf000) == 0x4000
    val isSymlink: Boolean get() = mode != null && (mode and 0xf000) == 0xa000
}

data class SftpEntry(
    val name: String,
    val attrs: SftpAttrs,
) {
    val isDirectory: Boolean get() = attrs.isDirectory
}

class SftpException(val code: Int, message: String) : IOException("SFTP error $code: $message") {
    companion object {
        const val EOF = 1
        const val NO_SUCH_FILE = 2
        const val PERMISSION_DENIED = 3
        const val FAILURE = 4
    }
}

class SftpClient(
    private val channel: SshChannel,
) {
    private val input = DataInputStream(channel.inputStream())
    private val output: OutputStream = channel.outputStream()
    private var nextId = 1
    private var version = 0

    init {
        val payload = SshWire.concatenate(byteArrayOf(FXP_INIT.toByte()), SshWire.u32(3))
        sendPacket(payload)
        val reply = readPacket() ?: throw SftpException(SftpException.FAILURE, "EOF during SFTP init")
        require(reply[0].toInt() == FXP_VERSION) { "Expected SFTP VERSION" }
        version = ByteBufferOf(reply, 1).u32()
    }

    private fun sendPacket(payload: ByteArray) {
        val length = ByteArray(4).also { out ->
            out[0] = (payload.size ushr 24).toByte(); out[1] = (payload.size ushr 16).toByte()
            out[2] = (payload.size ushr 8).toByte(); out[3] = payload.size.toByte()
        }
        synchronized(output) {
            output.write(length)
            output.write(payload)
            output.flush()
        }
    }

    private fun readPacket(): ByteArray? {
        val length = try {
            input.readInt()
        } catch (_: IOException) {
            return null
        }
        if (length < 1 || length > 35_000) throw SftpException(SftpException.FAILURE, "Bad SFTP packet length $length")
        val body = ByteArray(length).also { input.readFully(it) }
        return body
    }

    private fun request(type: Int, body: ByteArray): ByteArray {
        val id = nextId++
        val payload = SshWire.concatenate(byteArrayOf(type.toByte()), SshWire.u32(id.toLong()), body)
        sendPacket(payload)
        while (true) {
            val reply = readPacket() ?: throw SftpException(SftpException.FAILURE, "EOF awaiting SFTP reply")
            val cursor = Cursor(reply, 0)
            val replyType = cursor.u8()
            val replyId = cursor.u32()
            if (replyId != id) continue
            if (replyType == FXP_STATUS) {
                val code = cursor.u32()
                val message = cursor.string().toString(Charsets.UTF_8)
                if (code == 0) return byteArrayOf() // SSH_FX_OK (write/close replies)
                throw SftpException(code, message)
            }
            return reply.copyOfRange(5, reply.size) // strip type + id
        }
    }

    fun realpath(path: String): String {
        val reply = request(FXP_REALPATH, SshWire.string(path.toByteArray(Charsets.UTF_8)))
        // NAME: u32 count, then per entry filename, longname, attrs.
        val cursor = Cursor(reply, 0)
        val count = cursor.u32()
        if (count < 1) throw SftpException(SftpException.FAILURE, "REALPATH returned no names")
        val name = cursor.string().toString(Charsets.UTF_8)
        cursor.string() // longname
        parseAttrs(cursor)
        return name
    }

    fun stat(path: String, follow: Boolean = true): SftpAttrs {
        val reply = request(if (follow) FXP_STAT else FXP_LSTAT, SshWire.string(path.toByteArray(Charsets.UTF_8)))
        return parseAttrs(Cursor(reply, 0))
    }

    fun list(path: String): List<SftpEntry> {
        val handle = openDir(path)
        try {
            val entries = mutableListOf<SftpEntry>()
            while (true) {
                val reply = try {
                    request(FXP_READDIR, SshWire.string(handle))
                } catch (error: SftpException) {
                    if (error.code == SftpException.EOF) break else throw error
                }
                val cursor = Cursor(reply, 0)
                var remaining = cursor.u32()
                while (remaining > 0) {
                    val name = cursor.string().toString(Charsets.UTF_8)
                    cursor.string() // longname
                    val attrs = parseAttrs(cursor)
                    if (name != "." && name != "..") entries += SftpEntry(name, attrs)
                    remaining--
                }
            }
            return entries.sortedBy { it.name }
        } finally {
            closeHandleQuietly(handle)
        }
    }

    private fun openDir(path: String): ByteArray {
        val reply = request(FXP_OPENDIR, SshWire.string(path.toByteArray(Charsets.UTF_8)))
        return Cursor(reply, 0).string()
    }

    fun download(remotePath: String, sink: OutputStream, progress: (Long) -> Unit = {}): Long {
        val attrs = stat(remotePath)
        val handle = open(remotePath, FXF_READ)
        var total = 0L
        var offset = 0L
        try {
            while (true) {
                val reply = try {
                    request(FXP_READ, SshWire.concatenate(
                        SshWire.string(handle), u64(offset), SshWire.u32(CHUNK.toLong()),
                    ))
                } catch (error: SftpException) {
                    if (error.code == SftpException.EOF) break else throw error
                }
                val cursor = Cursor(reply, 0)
                val data = cursor.string()
                sink.write(data)
                offset += data.size
                total += data.size
                progress(total)
                if (data.isEmpty()) break
            }
        } finally {
            closeHandleQuietly(handle)
        }
        return total
    }

    fun upload(remotePath: String, source: InputStream, size: Long, progress: (Long) -> Unit = {}): Long {
        val handle = open(remotePath, FXF_WRITE or FXF_CREAT or FXF_TRUNC, mode = 0x1a4)
        var total = 0L
        val buffer = ByteArray(CHUNK)
        try {
            while (true) {
                val read = source.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                request(FXP_WRITE, SshWire.concatenate(
                    SshWire.string(handle), u64(total), SshWire.string(buffer.copyOf(read)),
                ))
                total += read
                progress(total)
            }
            require(size < 0 || total == size) { "Source changed during upload" }
        } finally {
            closeHandleQuietly(handle)
        }
        return total
    }

    fun mkdir(path: String) {
        request(FXP_MKDIR, SshWire.concatenate(SshWire.string(path.toByteArray(Charsets.UTF_8)), ByteArray(4)))
    }

    fun remove(path: String) {
        request(FXP_REMOVE, SshWire.string(path.toByteArray(Charsets.UTF_8)))
    }

    fun rmdir(path: String) {
        request(FXP_RMDIR, SshWire.string(path.toByteArray(Charsets.UTF_8)))
    }

    fun rename(oldPath: String, newPath: String) {
        request(FXP_RENAME, SshWire.concatenate(
            SshWire.string(oldPath.toByteArray(Charsets.UTF_8)),
            SshWire.string(newPath.toByteArray(Charsets.UTF_8)),
        ))
    }

    fun close() {
        channel.sendEofAndClose()
    }

    private fun open(path: String, flags: Int, mode: Int = 0): ByteArray {
        val attrs = ByteArrayOutputStream().apply {
            write(SshWire.u32(0)) // no attrs except permissions when creating
            if (flags and FXF_CREAT != 0) {
                // Rebuild with the permissions flag set.
            }
        }
        val attrsBytes = if (flags and FXF_CREAT != 0) {
            SshWire.u32(4) + SshWire.u32(mode.toLong()) // ATTR_PERMISSIONS
        } else {
            attrs.toByteArray()
        }
        val reply = request(FXP_OPEN, SshWire.concatenate(
            SshWire.string(path.toByteArray(Charsets.UTF_8)),
            SshWire.u32(flags.toLong()),
            attrsBytes,
        ))
        return Cursor(reply, 0).string()
    }

    private fun closeHandleQuietly(handle: ByteArray) {
        try {
            request(FXP_CLOSE, SshWire.string(handle))
        } catch (_: Exception) {
            // Already closed by a failure path.
        }
    }

    private fun parseAttrs(cursor: Cursor): SftpAttrs {
        val flags = cursor.u32()
        var size: Long? = null
        var mode: Int? = null
        var mtime: Long? = null
        if (flags and 1 != 0) size = cursor.u64()
        if (flags and 2 != 0) {
            cursor.u32(); cursor.u32()
        }
        if (flags and 4 != 0) mode = cursor.u32()
        if (flags and 8 != 0) {
            cursor.u32()
            mtime = cursor.u32().toLong() and 0xffff_ffffL
        }
        if (flags and 16 != 0) {
            val count = cursor.u32()
            repeat(count.toInt().coerceAtLeast(0)) {
                cursor.string(); cursor.string()
            }
        }
        return SftpAttrs(size, mode, mtime)
    }

    private fun u64(value: Long): ByteArray =
        ByteArray(8).also { out ->
            for (i in 0..7) out[i] = (value ushr (56 - i * 8)).toByte()
        }

    private class ByteBufferOf(bytes: ByteArray, start: Int) {
        private val cursor = Cursor(bytes, start)
        fun u32(): Int = cursor.u32()
    }

    private class Cursor(private val bytes: ByteArray, start: Int) {
        var position: Int = start
            private set

        fun u8(): Int = bytes[position++].toInt() and 0xff

        fun u32(): Int {
            val value = ((bytes[position].toInt() and 0xff) shl 24) or
                ((bytes[position + 1].toInt() and 0xff) shl 16) or
                ((bytes[position + 2].toInt() and 0xff) shl 8) or
                (bytes[position + 3].toInt() and 0xff)
            position += 4
            return value
        }

        fun u64(): Long {
            var value = 0L
            repeat(8) { value = (value shl 8) or (bytes[position++].toLong() and 0xff) }
            return value
        }

        fun string(): ByteArray {
            val length = u32()
            require(length >= 0 && position + length <= bytes.size) { "SFTP string outside bounds" }
            val result = bytes.copyOfRange(position, position + length)
            position += length
            return result
        }
    }

    companion object {
        const val CHUNK = 128 * 1024
        const val FXF_READ = 0x0000_0001
        const val FXF_WRITE = 0x0000_0002
        const val FXF_CREAT = 0x0000_0008
        const val FXF_TRUNC = 0x0000_0010

        // SFTP v3 packet types (draft-ietf-secsh-filexfer-03).
        private const val FXP_INIT = 1
        private const val FXP_VERSION = 2
        private const val FXP_OPEN = 3
        private const val FXP_CLOSE = 4
        private const val FXP_READ = 5
        private const val FXP_WRITE = 6
        private const val FXP_LSTAT = 7
        private const val FXP_OPENDIR = 11
        private const val FXP_READDIR = 12
        private const val FXP_REMOVE = 13
        private const val FXP_MKDIR = 14
        private const val FXP_RMDIR = 15
        private const val FXP_STAT = 17
        private const val FXP_RENAME = 18
        private const val FXP_REALPATH = 16
        private const val FXP_STATUS = 101
        private const val FXP_HANDLE = 102
        private const val FXP_DATA = 103
        private const val FXP_ATTRS = 105
        private const val FXP_NAME = 104
    }
}
