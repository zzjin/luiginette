// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package net.zzjin.luiginette.ssh

import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.writeFully
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.connectbot.sshlib.StreamForwarder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SshChannelTest {
    private class NoopForwarder : StreamForwarder {
        override val isActive: Boolean = true
        override suspend fun stop() = Unit
    }

    @Test
    fun inputStreamAppliesBackpressureAndDeliversAllBytes() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val inbound = ByteChannel(autoFlush = true)
        val outbound = ByteChannel(autoFlush = true)
        val channel = SshChannel(scope, outbound, inbound, NoopForwarder())
        val executor = Executors.newSingleThreadExecutor()
        try {
            val chunk = ByteArray(32 * 1024) { index -> (index % 251).toByte() }
            val chunks = 128
            val produced = AtomicInteger()
            val producer = launch(Dispatchers.IO) {
                repeat(chunks) {
                    inbound.writeFully(chunk.copyOf())
                    produced.incrementAndGet()
                }
                inbound.flushAndClose()
            }
            delay(300)
            assertTrue("producer should be backpressured, produced ${produced.get()}", produced.get() < chunks)

            val input = channel.inputStream()
            val future = executor.submit<Int> {
                val buffer = ByteArray(8192)
                var total = 0
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    for (offset in 0 until count) {
                        val expected = chunk[(total + offset) % chunk.size]
                        check(buffer[offset] == expected) { "unexpected byte at ${total + offset}" }
                    }
                    total += count
                }
                total
            }
            val total = future.get(10, TimeUnit.SECONDS)
            assertEquals(chunk.size * chunks, total)
            withTimeout(5_000) { producer.join() }
            assertEquals(chunks, produced.get())
        } finally {
            executor.shutdownNow()
            channel.close()
            scope.cancel()
            inbound.cancel(IOException("closed"))
            outbound.cancel(IOException("closed"))
        }
    }

    @Test
    fun outputStreamWriteFailsWhenWriterDies() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val inbound = ByteChannel(autoFlush = true)
        val outbound = ByteChannel(autoFlush = true)
        val channel = SshChannel(scope, outbound, inbound, NoopForwarder())
        val executor = Executors.newSingleThreadExecutor()
        try {
            outbound.cancel(IOException("boom"))
            val output = channel.outputStream()
            val chunk = ByteArray(32 * 1024)
            val future = executor.submit<Throwable?> {
                try {
                    repeat(200) { output.write(chunk) }
                    null
                } catch (error: Throwable) {
                    error
                }
            }
            val error = try {
                future.get(5, TimeUnit.SECONDS)
            } catch (timeout: java.util.concurrent.TimeoutException) {
                throw AssertionError("output write stayed blocked after writer failure", timeout)
            }
            assertTrue("expected IOException, got $error", error is IOException)
        } finally {
            executor.shutdownNow()
            channel.close()
            scope.cancel()
            inbound.cancel(IOException("closed"))
            outbound.cancel(IOException("closed"))
        }
    }

    @Test
    fun readTimeoutThrowsSocketTimeoutAndKeepsStreamUsable() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val inbound = ByteChannel(autoFlush = true)
        val outbound = ByteChannel(autoFlush = true)
        val channel = SshChannel(scope, outbound, inbound, NoopForwarder())
        try {
            assertThrows(IllegalArgumentException::class.java) { channel.readTimeoutMs = -1 }
            channel.readTimeoutMs = 80
            val input = channel.inputStream()
            val started = System.nanoTime()
            val error = runCatching { input.read(ByteArray(16)) }.exceptionOrNull()
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            assertTrue("expected SocketTimeoutException, got $error", error is SocketTimeoutException)
            assertTrue("timeout took ${elapsedMs}ms", elapsedMs in 40..2_000)

            channel.readTimeoutMs = 2_000
            val payload = "after-timeout".toByteArray()
            inbound.writeFully(payload)
            val buffer = ByteArray(payload.size)
            var offset = 0
            while (offset < buffer.size) {
                val count = input.read(buffer, offset, buffer.size - offset)
                assertTrue("stream closed after timeout", count > 0)
                offset += count
            }
            assertArrayEquals(payload, buffer)
        } finally {
            channel.close()
            scope.cancel()
            inbound.cancel(IOException("closed"))
            outbound.cancel(IOException("closed"))
        }
    }

    @Test
    fun closeUnblocksBlockingReadWithEof() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val inbound = ByteChannel(autoFlush = true)
        val outbound = ByteChannel(autoFlush = true)
        val channel = SshChannel(scope, outbound, inbound, NoopForwarder())
        val executor = Executors.newSingleThreadExecutor()
        try {
            channel.readTimeoutMs = 0
            val input = channel.inputStream()
            val future = executor.submit<Int> { input.read(ByteArray(16)) }
            delay(100)
            val started = System.nanoTime()
            channel.close()
            val result = future.get(2, TimeUnit.SECONDS)
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            assertEquals(-1, result)
            assertTrue("close wake-up took ${elapsedMs}ms", elapsedMs < 1_500)
        } finally {
            executor.shutdownNow()
            channel.close()
            scope.cancel()
            inbound.cancel(IOException("closed"))
            outbound.cancel(IOException("closed"))
        }
    }

    @Test
    fun outputStreamCloseFlushesQueuedBytesAndClosesOutbound() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val inbound = ByteChannel(autoFlush = true)
        val outbound = ByteChannel(autoFlush = true)
        val channel = SshChannel(scope, outbound, inbound, NoopForwarder())
        try {
            val payload = ByteArray(64 * 1024) { index -> (index % 239).toByte() }
            val drain = async(Dispatchers.IO) {
                val result = ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                while (true) {
                    val count = outbound.readAvailable(buffer, 0, buffer.size)
                    if (count == -1) break
                    if (count > 0) result.write(buffer, 0, count)
                }
                result.toByteArray()
            }
            val output = channel.outputStream()
            output.write(payload)
            output.close()
            val received = withTimeout(5_000) { drain.await() }
            assertArrayEquals(payload, received)
        } finally {
            channel.close()
            scope.cancel()
            inbound.cancel(IOException("closed"))
            outbound.cancel(IOException("closed"))
        }
    }
}
