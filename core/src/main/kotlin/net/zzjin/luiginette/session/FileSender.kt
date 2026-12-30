// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package net.zzjin.luiginette.session

import net.zzjin.luiginette.transfer.DownloadException
import net.zzjin.luiginette.transfer.DownloadReceiver
import net.zzjin.luiginette.transfer.FileTransferWire
import net.zzjin.luiginette.transfer.Receipt
import net.zzjin.luiginette.transfer.Upload
import net.zzjin.luiginette.transfer.UploadPlan
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One file transfer at a time (upload or download) over the session's single writer.
 * Input and display requests can run between chunks; the Mac streams a whole download
 * without pausing, matching the reference's one-transfer-at-a-time rule.
 */
internal class FileSender(private val write: suspend (ByteArray) -> Unit) {
    private class Pending(
        val token: Int,
        val answer: CompletableDeferred<Receipt> = CompletableDeferred(),
    ) {
        @Volatile var lastActivityNanos: Long = System.nanoTime()
    }

    private class PendingDownload(
        val token: Int,
        val path: String,
        val receiver: DownloadReceiver,
        val answer: CompletableDeferred<File> = CompletableDeferred(),
        val progress: (Double) -> Unit,
    ) {
        @Volatile var remoteTerminated: Boolean = false
    }

    private val next = AtomicInteger(1)
    private val pending = AtomicReference<Pending?>()
    private val pendingDownload = AtomicReference<PendingDownload?>()
    private val downloadSeq = AtomicInteger(0)
    private val transferMutex = Mutex()

    fun receive(body: ByteArray) {
        val header = try {
            FileTransferWire.header(body)
        } catch (_: Exception) {
            return
        }
        pendingDownload.get()?.let { active ->
            if (active.token == header.token) {
                feedDownload(active, body)
                return
            }
        }
        val active = pending.get() ?: return
        if (header.command == FileTransferWire.PROGRESS) {
            if (header.token == active.token) {
                val valid = try {
                    Upload.received(body)
                    true
                } catch (_: IllegalArgumentException) {
                    false
                }
                if (valid) active.lastActivityNanos = System.nanoTime()
            }
            return
        }
        val reply = try {
            Upload.received(body)
        } catch (_: IllegalArgumentException) {
            null
        } ?: return
        if (reply.token == active.token) active.answer.complete(reply)
    }

    private fun feedDownload(active: PendingDownload, body: ByteArray) {
        try {
            when (val step = active.receiver.feed(body)) {
                is DownloadReceiver.Step.Finished -> {
                    active.remoteTerminated = true
                    pendingDownload.compareAndSet(active, null)
                    active.answer.complete(step.top)
                }
                is DownloadReceiver.Step.Progress -> active.progress(step.fraction)
                DownloadReceiver.Step.Continue -> Unit
            }
        } catch (error: Exception) {
            active.remoteTerminated = true
            pendingDownload.compareAndSet(active, null)
            active.receiver.failAndDiscard()
            active.answer.completeExceptionally(
                error as? DownloadException ?: DownloadException(error.message ?: "Download failed"),
            )
        }
    }

    fun close() {
        pending.getAndSet(null)?.answer?.completeExceptionally(IOException())
        pendingDownload.getAndSet(null)?.let { active ->
            active.receiver.failAndDiscard()
            active.answer.completeExceptionally(IOException())
        }
    }

    suspend fun send(
        name: String,
        size: Long,
        input: InputStream,
        progress: (Long) -> Unit,
        directory: String = "~/Downloads",
    ): Receipt {
        val plan = UploadPlan.scan(UploadPlan.Node(name, name, size), { _, _ -> }) { input }
        return sendPlan(plan, progress, directory, closeStreams = false)
    }

    suspend fun send(plan: UploadPlan, progress: (Long) -> Unit, directory: String = "~/Downloads"): Receipt =
        sendPlan(plan, progress, directory, closeStreams = true)

    private suspend fun sendPlan(
        plan: UploadPlan, progress: (Long) -> Unit, directory: String, closeStreams: Boolean,
    ): Receipt = transferMutex.withLock {
        val file = Upload(next.getAndIncrement(), plan.name, plan.size, directory = directory)
        val opening = file.opening(plan.fileCount, plan.folderCount)
        val active = Pending(file.token)
        check(pending.compareAndSet(null, active))
        var started = false
        var ended = false
        try {
            check(pendingDownload.get() == null) { "Another transfer is in progress" }
            val buffer = ByteArray(Upload.MAX_CHUNK)
            var total = 0L
            for (entry in plan.entries) {
                currentCoroutineContext().ensureActive()
                if (active.answer.isCompleted) return@withLock active.answer.await()
                val node = entry.node
                val header = file.item(
                    node.name,
                    node.size,
                    entry.depth,
                    mode = node.mode,
                    modifiedAt = node.modifiedAt,
                    createdAt = node.createdAt,
                )
                started = true
                write(if (entry.depth == 0) opening + header else header)
                var remaining = node.size ?: continue
                val input = plan.open(node.id)
                try {
                    while (remaining > 0) {
                        currentCoroutineContext().ensureActive()
                        if (active.answer.isCompleted) return@withLock active.answer.await()
                        val length = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                        if (length <= 0) throw IOException()
                        write(file.chunk(buffer, length))
                        remaining -= length
                        total += length
                        progress(total)
                    }
                    // A source file that gained content while uploading sends only its declared size.
                } finally {
                    if (closeStreams) input.close()
                }
            }
            // The Mac's ordinary end is also its cancellation command. Never send it twice.
            ended = true
            withContext(NonCancellable) { write(file.end(false)) }
            active.lastActivityNanos = System.nanoTime()
            while (!active.answer.isCompleted) {
                currentCoroutineContext().ensureActive()
                val done = withTimeoutOrNull(500) { active.answer.await() }
                if (done != null) return@withLock done
                if (System.nanoTime() - active.lastActivityNanos > IDLE_TIMEOUT_NANOS) {
                    throw IOException("The Mac did not answer the upload request")
                }
                delay(50)
            }
            active.answer.await()
        } finally {
            pending.compareAndSet(active, null)
            if (started && !ended) withContext(NonCancellable) {
                try {
                    withTimeoutOrNull(1000) { write(file.end(true)) }
                } catch (_: IOException) { /* The control connection has already closed. */ }
            }
        }
    }

    /**
     * Downloads [path] into a fresh staging directory under [stagingRoot]; the finished
     * top-level file (or folder) is returned. Cancel/error deletes the staging tree.
     */
    suspend fun download(path: String, stagingRoot: File, progressPath: (Double) -> Unit = {}): File =
        transferMutex.withLock {
            check(pending.get() == null && pendingDownload.get() == null) { "Another transfer is in progress" }
            val token = next.getAndIncrement()
            val staging = File(stagingRoot, "download-${downloadSeq.getAndIncrement()}-${System.nanoTime()}")
                .apply { mkdirs() }
            val receiver = DownloadReceiver(staging)
            val active = PendingDownload(token, path, receiver, progress = progressPath)
            check(pendingDownload.compareAndSet(null, active))
            try {
                write(FileTransferWire.fetch(token, path))
                while (!active.answer.isCompleted) {
                    currentCoroutineContext().ensureActive()
                    val done = withTimeoutOrNull(500) { active.answer.await() }
                    if (done != null) return@withLock done
                    if (System.nanoTime() - receiver.lastActivityNanos > IDLE_TIMEOUT_NANOS) {
                        throw DownloadException("The Mac did not answer the download request")
                    }
                    delay(50)
                }
                active.answer.await()
            } catch (error: Exception) {
                if (!active.remoteTerminated) {
                    withContext(NonCancellable) {
                        try {
                            withTimeoutOrNull(1000) { write(FileTransferWire.stop(token)) }
                        } catch (_: IOException) { /* The control connection has already closed. */ }
                    }
                }
                receiver.failAndDiscard()
                throw error
            } finally {
                pendingDownload.compareAndSet(active, null)
            }
        }

    private companion object {
        const val IDLE_TIMEOUT_NANOS = 30_000_000_000L
    }
}
