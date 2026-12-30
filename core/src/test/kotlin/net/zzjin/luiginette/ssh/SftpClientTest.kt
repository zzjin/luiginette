// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// SFTP wrapper cancellation and directory permission tests against a recording delegate.

package net.zzjin.luiginette.ssh

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Arrays
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.connectbot.sshlib.SftpAttributes
import org.connectbot.sshlib.SftpClient as CbSftpClient
import org.connectbot.sshlib.SftpDirectoryEntry
import org.connectbot.sshlib.SftpFileHandle
import org.connectbot.sshlib.SftpOpenFlag
import org.connectbot.sshlib.SftpResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SftpClientTest {
    @Test
    fun mkdirUses0755PermissionsByDefault() = runBlocking {
        val delegate = RecordingSftpClient()
        val client = SftpClient(delegate)
        client.mkdir("/new")
        assertEquals(listOf(0x1ed), delegate.mkdirPermissions)
        client.mkdir("/custom", 0x1c0)
        assertEquals(listOf(0x1ed, 0x1c0), delegate.mkdirPermissions)
    }

    @Test
    fun downloadStopsOnCancellationAndClosesHandle() = runBlocking {
        val delegate = RecordingSftpClient(readChunk = { ByteArray(SftpClient.CHUNK) { 1 } })
        val client = SftpClient(delegate)
        val jobRef = AtomicReference<Job?>()
        val cancelled = AtomicReference<Throwable?>()
        val job = launch(Dispatchers.Default, start = CoroutineStart.LAZY) {
            try {
                client.download("/huge.bin", ByteArrayOutputStream()) { total ->
                    if (total >= SftpClient.CHUNK) jobRef.get()?.cancel()
                }
            } catch (error: CancellationException) {
                cancelled.set(error)
                throw error
            }
        }
        jobRef.set(job)
        job.start()
        withTimeout(5_000) { job.join() }
        assertTrue("expected cancellation, got ${cancelled.get()}", cancelled.get() is CancellationException)
        assertTrue("download kept reading: ${delegate.reads.get()}", delegate.reads.get() <= 2)
        assertEquals(1, delegate.closes.get())
    }

    @Test
    fun uploadStopsOnCancellationAndClosesHandle() = runBlocking {
        val delegate = RecordingSftpClient()
        val client = SftpClient(delegate)
        val sourceReads = AtomicInteger()
        val source = object : InputStream() {
            override fun read(): Int = 1

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                sourceReads.incrementAndGet()
                Arrays.fill(buffer, offset, offset + length, 1.toByte())
                return length
            }
        }
        val jobRef = AtomicReference<Job?>()
        val cancelled = AtomicReference<Throwable?>()
        val job = launch(Dispatchers.Default, start = CoroutineStart.LAZY) {
            try {
                client.upload("/huge.bin", source, size = -1L) { total ->
                    if (total >= SftpClient.CHUNK) jobRef.get()?.cancel()
                }
            } catch (error: CancellationException) {
                cancelled.set(error)
                throw error
            }
        }
        jobRef.set(job)
        job.start()
        withTimeout(5_000) { job.join() }
        assertTrue("expected cancellation, got ${cancelled.get()}", cancelled.get() is CancellationException)
        assertTrue("upload kept reading: ${sourceReads.get()}", sourceReads.get() <= 2)
        assertEquals(1, delegate.writes.get())
        assertEquals(1, delegate.closes.get())
    }

    private class RecordingSftpClient(
        private val readChunk: (Int) -> ByteArray? = { null },
    ) : CbSftpClient {
        val handle: SftpFileHandle = newSftpFileHandle()
        val reads = AtomicInteger()
        val writes = AtomicInteger()
        val closes = AtomicInteger()
        val mkdirPermissions = mutableListOf<Int?>()

        override val protocolVersion: Int = 3
        override val extensions: Set<String> = emptySet()
        override val isOpen: Boolean = true

        override suspend fun open(
            path: String,
            flags: Set<SftpOpenFlag>,
            attrs: SftpAttributes,
        ): SftpResult<SftpFileHandle> = SftpResult.Success(handle)

        override suspend fun close(handle: SftpFileHandle): SftpResult<Unit> {
            closes.incrementAndGet()
            return SftpResult.Success(Unit)
        }

        override suspend fun read(
            handle: SftpFileHandle,
            offset: Long,
            length: Int,
        ): SftpResult<ByteArray?> = SftpResult.Success(readChunk(reads.getAndIncrement()))

        override suspend fun write(handle: SftpFileHandle, offset: Long, data: ByteArray): SftpResult<Unit> {
            writes.incrementAndGet()
            return SftpResult.Success(Unit)
        }

        override suspend fun stat(path: String): SftpResult<SftpAttributes> =
            SftpResult.Success(SftpAttributes())

        override suspend fun lstat(path: String): SftpResult<SftpAttributes> =
            SftpResult.Success(SftpAttributes())

        override suspend fun fstat(handle: SftpFileHandle): SftpResult<SftpAttributes> =
            SftpResult.Success(SftpAttributes())

        override suspend fun setstat(path: String, attrs: SftpAttributes): SftpResult<Unit> =
            SftpResult.Success(Unit)

        override suspend fun fsetstat(handle: SftpFileHandle, attrs: SftpAttributes): SftpResult<Unit> =
            SftpResult.Success(Unit)

        override suspend fun opendir(path: String): SftpResult<SftpFileHandle> = SftpResult.Success(handle)

        override suspend fun readdir(handle: SftpFileHandle): SftpResult<List<SftpDirectoryEntry>> =
            SftpResult.Success(emptyList())

        override suspend fun mkdir(path: String, attrs: SftpAttributes): SftpResult<Unit> {
            mkdirPermissions.add(attrs.permissions)
            return SftpResult.Success(Unit)
        }

        override suspend fun rmdir(path: String): SftpResult<Unit> = SftpResult.Success(Unit)

        override suspend fun remove(path: String): SftpResult<Unit> = SftpResult.Success(Unit)

        override suspend fun rename(oldPath: String, newPath: String): SftpResult<Unit> =
            SftpResult.Success(Unit)

        override suspend fun copyData(
            srcHandle: SftpFileHandle,
            srcOffset: Long,
            length: Long,
            dstHandle: SftpFileHandle,
            dstOffset: Long,
            timeoutMs: Long,
        ): SftpResult<Unit> = SftpResult.Success(Unit)

        override suspend fun realpath(path: String): SftpResult<String> = SftpResult.Success(path)

        override suspend fun readlink(path: String): SftpResult<String> = SftpResult.Success(path)

        override suspend fun symlink(targetPath: String, linkPath: String): SftpResult<Unit> =
            SftpResult.Success(Unit)

        override fun close() = Unit
    }
}

private fun newSftpFileHandle(): SftpFileHandle {
    val constructor = SftpFileHandle::class.java.declaredConstructors.first { it.parameterCount == 1 }
    constructor.isAccessible = true
    return constructor.newInstance(byteArrayOf(1, 2, 3)) as SftpFileHandle
}
