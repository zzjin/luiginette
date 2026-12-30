// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Light wrapper over cbssh's suspending SFTP v3 client, preserving the file-access surface
// used by the tunnel browser and transfers.

package net.zzjin.luiginette.ssh

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.connectbot.sshlib.SftpAttributes
import org.connectbot.sshlib.SftpClient as CbSftpClient
import org.connectbot.sshlib.SftpOpenFlag
import org.connectbot.sshlib.SftpResult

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

class SftpClient internal constructor(
    private val delegate: CbSftpClient,
) : AutoCloseable {
    private val closed = java.util.concurrent.atomic.AtomicBoolean(false)

    suspend fun realpath(path: String): String = delegate.realpath(path).orThrow()

    suspend fun stat(path: String, follow: Boolean = true): SftpAttrs =
        (if (follow) delegate.stat(path) else delegate.lstat(path)).orThrow().toAttrs()

    suspend fun list(path: String): List<SftpEntry> =
        delegate.listdir(path).orThrow()
            .asSequence()
            .filter { it.filename != "." && it.filename != ".." }
            .map { SftpEntry(it.filename, it.attrs.toAttrs()) }
            .sortedBy { it.name }
            .toList()

    suspend fun download(remotePath: String, sink: OutputStream, progress: (Long) -> Unit = {}): Long {
        val handle = delegate.open(remotePath, setOf(SftpOpenFlag.READ)).orThrow()
        var total = 0L
        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                val data = delegate.read(handle, total, CHUNK).orThrow()
                if (data == null || data.isEmpty()) break
                sink.write(data)
                total += data.size
                progress(total)
            }
        } finally {
            closeHandle(handle)
        }
        return total
    }

    suspend fun upload(remotePath: String, source: InputStream, size: Long, progress: (Long) -> Unit = {}): Long {
        val handle = delegate.open(
            remotePath,
            setOf(SftpOpenFlag.WRITE, SftpOpenFlag.CREATE, SftpOpenFlag.TRUNCATE),
            SftpAttributes(permissions = 0x1a4),
        ).orThrow()
        var total = 0L
        val buffer = ByteArray(CHUNK)
        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = source.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                delegate.write(handle, total, buffer.copyOf(read)).orThrow()
                total += read
                progress(total)
            }
            require(size < 0 || total == size) { "Source changed during upload" }
        } finally {
            closeHandle(handle)
        }
        return total
    }

    suspend fun mkdir(path: String, permissions: Int = DEFAULT_DIRECTORY_PERMISSIONS) {
        delegate.mkdir(path, SftpAttributes(permissions = permissions)).orThrow()
    }

    suspend fun remove(path: String) {
        delegate.remove(path).orThrow()
    }

    suspend fun rmdir(path: String) {
        delegate.rmdir(path).orThrow()
    }

    suspend fun rename(oldPath: String, newPath: String) {
        delegate.rename(oldPath, newPath).orThrow()
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) delegate.close()
    }

    private suspend fun closeHandle(handle: org.connectbot.sshlib.SftpFileHandle) {
        withContext(NonCancellable) {
            try {
                delegate.close(handle)
            } catch (_: Exception) {
                // Preserve the original transfer result/error.
            }
        }
    }

    private fun SftpAttributes.toAttrs(): SftpAttrs =
        SftpAttrs(size = size, mode = permissions, mtime = mtime?.toLong()?.and(0xffff_ffffL))

    private fun <T> SftpResult<T>.orThrow(): T = when (this) {
        is SftpResult.Success -> value
        is SftpResult.ServerError -> throw SftpException(statusCode.code, message)
        is SftpResult.ProtocolError -> throw SftpException(SftpException.FAILURE, message)
        is SftpResult.IoError -> {
            val status = (cause as? org.connectbot.sshlib.SftpException)?.statusCode?.code ?: SftpException.FAILURE
            throw SftpException(status, cause.message ?: "SFTP I/O error")
        }
    }

    companion object {
        const val CHUNK = 128 * 1024
        const val DEFAULT_DIRECTORY_PERMISSIONS = 0x1ed // 0755
    }
}
