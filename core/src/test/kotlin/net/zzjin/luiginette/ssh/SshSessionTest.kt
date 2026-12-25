// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// SSH session authentication, replay, timeout, and cancellation tests. Servers are local
// loopback sshd processes for login tests, and a silent TCP listener for timeout/cancel tests.

package net.zzjin.luiginette.ssh

import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class SshSessionTest {
    private class LocalSshd(private val twoStepPublicKey: Boolean = false) : AutoCloseable {
        private val dir: File
        private val sshd: String = listOf("/usr/sbin/sshd", "/usr/lib/openssh/sshd")
            .firstOrNull { File(it).canExecute() } ?: ""
        private var process: Process? = null
        private var frozen = false
        private val frozenPids = mutableListOf<Long>()
        private val log: File get() = File(dir, "sshd.log")
        val port: Int
        val user: String
        val keyText: String
        val secondKeyText: String?

        init {
            assumeTrue(System.getenv("LUIGINETTE_LIVE_SSH") == "1")
            assumeTrue("sshd not found", sshd.isNotEmpty())
            assumeTrue("ssh-keygen not found", commandAvailable("ssh-keygen"))
            dir = Files.createTempDirectory("luiginette-ssh-session-").toFile()
            run("ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", File(dir, "hostkey").absolutePath)
            run("ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", File(dir, "id").absolutePath)
            keyText = File(dir, "id").readText()
            if (twoStepPublicKey) {
                run("ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", File(dir, "id2").absolutePath)
                secondKeyText = File(dir, "id2").readText()
            } else {
                secondKeyText = null
            }
            user = System.getProperty("user.name")
            val authorized = File(dir, "authorized_keys")
            val authorizedKeys = buildString {
                append(File(dir, "id.pub").readText())
                if (twoStepPublicKey) append(File(dir, "id2.pub").readText())
            }
            authorized.writeText(authorizedKeys)

            val listener = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
            port = listener.localPort
            listener.close()
            val config = File(dir, "sshd_config")
            config.writeText(
                """
                Port $port
                ListenAddress 127.0.0.1
                HostKey ${File(dir, "hostkey").absolutePath}
                AuthorizedKeysFile ${authorized.absolutePath}
                PubkeyAuthentication yes
                ${if (twoStepPublicKey) "AuthenticationMethods publickey,publickey" else ""}
                PasswordAuthentication no
                KbdInteractiveAuthentication no
                ChallengeResponseAuthentication no
                UsePAM no
                StrictModes no
                PidFile ${File(dir, "sshd.pid").absolutePath}
                Subsystem sftp internal-sftp
                LogLevel INFO
                """.trimIndent() + "\n",
            )
            process = ProcessBuilder(sshd, "-D", "-e", "-f", config.absolutePath)
                .redirectErrorStream(true)
                .redirectOutput(log)
                .start()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            var started = false
            while (System.nanoTime() < deadline) {
                val p = process!!
                if (!p.isAlive) {
                    throw AssertionError("sshd exited early: ${log.readText()}")
                }
                if (log.readText().contains("Server listening on 127.0.0.1 port $port")) {
                    started = true
                    break
                }
                Thread.sleep(25)
            }
            if (!started) throw AssertionError("sshd did not start: ${log.readText()}")
        }

        fun connectSocket(): Socket {
            check(process?.isAlive == true) { "sshd is not running: ${log.readText()}" }
            var lastError: Exception? = null
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (System.nanoTime() < deadline) {
                try {
                    return Socket().apply {
                        connect(InetSocketAddress(InetAddress.getLoopbackAddress(), this@LocalSshd.port), 500)
                        tcpNoDelay = true
                    }
                } catch (error: Exception) {
                    lastError = error
                    Thread.sleep(20)
                }
            }
            throw AssertionError("connect to port $port failed (alive=${process?.isAlive}, log=${log.readText()})", lastError)
        }

        fun session(
            key: SshPrivateKey,
            hostKeyVerifier: suspend (SshHostKey) -> Boolean = { true },
            privateKeyProvider: (suspend () -> SshPrivateKey?)? = null,
            operationTimeoutMs: Long = SshSession.DEFAULT_OPERATION_TIMEOUT_MS,
        ): SshSession = session(
            keys = listOf(key),
            hostKeyVerifier = hostKeyVerifier,
            privateKeyProvider = privateKeyProvider,
            operationTimeoutMs = operationTimeoutMs,
        )

        fun session(
            keys: List<SshPrivateKey>,
            hostKeyVerifier: suspend (SshHostKey) -> Boolean = { true },
            privateKeyProvider: (suspend () -> SshPrivateKey?)? = null,
            operationTimeoutMs: Long = SshSession.DEFAULT_OPERATION_TIMEOUT_MS,
        ): SshSession {
            val socket = connectSocket()
            return SshSession(
                input = socket.getInputStream(),
                output = socket.getOutputStream(),
                username = user,
                hostKeyVerifier = hostKeyVerifier,
                passwordProvider = { null },
                keyboardInteractive = { emptyList() },
                privateKeys = if (privateKeyProvider == null) keys else emptyList(),
                privateKeyProvider = privateKeyProvider,
                operationTimeoutMs = operationTimeoutMs,
            )
        }

        fun freeze() {
            val root = process?.takeIf { it.isAlive } ?: error("sshd is not running")
            val pids = buildList {
                add(root.pid())
                root.toHandle().descendants().forEach { add(it.pid()) }
            }
            val kill = listOf("/bin/kill", "/usr/bin/kill").firstOrNull { File(it).canExecute() }
                ?: error("kill not found")
            for (pid in pids) {
                val status = ProcessBuilder(kill, "-STOP", pid.toString()).inheritIO().start().waitFor()
                check(status == 0) { "failed to stop sshd process $pid" }
                frozenPids.add(pid)
            }
            frozen = true
        }

        override fun close() {
            process?.let {
                if (frozen) {
                    for (pid in frozenPids) {
                        ProcessHandle.of(pid).ifPresent { handle -> handle.destroyForcibly() }
                    }
                    it.destroyForcibly()
                    it.waitFor(2, TimeUnit.SECONDS)
                } else {
                    it.destroy()
                    if (!it.waitFor(2, TimeUnit.SECONDS)) it.destroyForcibly()
                }
            }
            dir.deleteRecursively()
        }

        private fun run(vararg command: String) {
            val process = ProcessBuilder(*command).redirectErrorStream(true).start()
            val output = process.inputStream.readBytes().toString(Charsets.UTF_8)
            check(process.waitFor() == 0) { "${command.joinToString(" ")} failed: $output" }
        }

        private fun commandAvailable(name: String): Boolean =
            listOf("/usr/bin/$name", "/usr/local/bin/$name", "/bin/$name").any { File(it).canExecute() }
    }

    @Test fun publicKeyLoginReplaysDedicatedSftpAndRejectsDifferentHostKey() = runBlocking {
        LocalSshd().use { first ->
            val key = SshKeys.parse(first.keyText)
            val session = first.session(key)
            try {
                session.connect()
                assertTrue(session.canReplay)
                val sftp = session.openSftp()
                val home = sftp.realpath(".")

                first.connectSocket().use { socket ->
                    val dedicated = session.openDedicated(socket.getInputStream(), socket.getOutputStream())
                    assertNotNull(dedicated)
                    try {
                        assertTrue(dedicated!!.canReplay)
                        val remote = dedicated.openSftp().realpath(".")
                        assertEquals(home, remote)
                    } finally {
                        dedicated?.close()
                    }
                }

                LocalSshd().use { second ->
                    second.connectSocket().use { socket ->
                        val error = runCatching {
                            session.openDedicated(socket.getInputStream(), socket.getOutputStream())
                        }.exceptionOrNull()
                        assertTrue(
                            "expected host key rejection, got $error",
                            error is SshHostKeyRejectedException,
                        )
                    }
                }
            } finally {
                session.close()
            }
        }
    }

    @Test fun privateKeyProviderIsOnlyInvokedDuringLoginAndOnce() = runBlocking {
        LocalSshd().use { server ->
            val calls = AtomicInteger()
            var key: SshPrivateKey? = null
            val session = server.session(
                key = SshKeys.parse(server.keyText),
                privateKeyProvider = {
                    calls.incrementAndGet()
                    key
                },
            )
            assertEquals(0, calls.get())
            key = SshKeys.parse(server.keyText)
            session.connect()
            assertEquals(1, calls.get())
            assertTrue(session.canReplay)
            session.close()
        }
    }

    @Test fun hostKeyVerifierWaitDoesNotCountAgainstExchangeTimeout() = runBlocking {
        LocalSshd().use { server ->
            val session = server.session(
                key = SshKeys.parse(server.keyText),
                hostKeyVerifier = {
                    delay(600)
                    true
                },
                operationTimeoutMs = 250,
            )
            try {
                session.connect()
                assertTrue(session.canReplay)
            } finally {
                session.close()
            }
        }
    }

    @Test fun rejectedHostKeyAndRejectedKeyAreDistinguished() = runBlocking {
        LocalSshd().use { rejectedHostKeyServer ->
            val session = rejectedHostKeyServer.session(
                key = SshKeys.parse(rejectedHostKeyServer.keyText),
                hostKeyVerifier = { false },
            )
            val error = runCatching { session.connect() }.exceptionOrNull()
            assertTrue("expected host key rejection, got $error", error is SshHostKeyRejectedException)
            session.close()
        }
        LocalSshd().use { server ->
            val stranger = SshPrivateKeyFactory.generate()
            val session = server.session(key = stranger)
            val error = runCatching { session.connect() }.exceptionOrNull()
            assertTrue("expected authentication failure, got $error", error is SshAuthenticationException)
            session.close()
        }
    }

    @Test fun silentServerTimesOutAsSshTimeoutAndCancellationInterrupts() = runBlocking {
        val listener = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val accepted = mutableListOf<Socket>()
        val accepting = AtomicBoolean(true)
        val acceptThread = Thread {
            try {
                while (accepting.get()) {
                    accepted.add(listener.accept())
                }
            } catch (_: Exception) {
                // Listener closed when the test ends.
            }
        }.apply {
            isDaemon = true
            start()
        }
        try {
            val timeoutSession = newSilentSession(listener.localPort, timeoutMs = 300)
            val started = System.nanoTime()
            val timeoutError = runCatching { timeoutSession.connect() }.exceptionOrNull()
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            assertTrue("expected timeout, got $timeoutError", timeoutError is SshTimeoutException)
            assertTrue("timeout took ${elapsedMs}ms", elapsedMs < 3_000)
            timeoutSession.close()

            val cancelledSession = newSilentSession(listener.localPort, timeoutMs = 15_000)
            val cancelled = AtomicBoolean(false)
            val job = launch(Dispatchers.Default) {
                try {
                    cancelledSession.connect()
                } catch (cancelledError: CancellationException) {
                    cancelled.set(true)
                    throw cancelledError
                }
            }
            delay(150)
            val cancelStart = System.nanoTime()
            withTimeout(2_000) {
                job.cancel()
                job.join()
            }
            val cancelElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - cancelStart)
            assertTrue(cancelled.get())
            assertTrue("cancellation took ${cancelElapsedMs}ms", cancelElapsedMs < 1_500)
            cancelledSession.close()
        } finally {
            accepting.set(false)
            listener.close()
            accepted.forEach { runCatching { it.close() } }
            acceptThread.join(1_000)
        }
    }

    @Test fun partialPublicKeySuccessContinuesToSecondPublicKeyFactor() = runBlocking {
        LocalSshd(twoStepPublicKey = true).use { server ->
            val keys = listOf(SshKeys.parse(server.keyText), SshKeys.parse(requireNotNull(server.secondKeyText)))
            val session = server.session(keys)
            try {
                session.connect()
                val sftp = session.openSftp()
                assertTrue(sftp.realpath(".").isNotBlank())
            } finally {
                session.close()
            }
        }
    }

    @Test fun sftpRequestTimesOutWhenServerStopsResponding() = runBlocking {
        LocalSshd().use { server ->
            val session = server.session(SshKeys.parse(server.keyText), operationTimeoutMs = 1_000)
            try {
                session.connect()
                val sftp = session.openSftp()
                assertTrue(sftp.realpath(".").isNotBlank())
                server.freeze()
                val started = System.nanoTime()
                val error = runCatching {
                    withTimeout(5_000) { sftp.stat(".") }
                }.exceptionOrNull()
                val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
                assertTrue("expected SFTP timeout, got $error", error is SftpException || error is SshTimeoutException)
                assertTrue("SFTP timeout took ${elapsedMs}ms", elapsedMs < 3_500)
            } finally {
                session.close()
            }
        }
    }

    @Test fun sftpOpenTimesOutWhenServerStopsResponding() = runBlocking {
        LocalSshd().use { server ->
            val session = server.session(SshKeys.parse(server.keyText), operationTimeoutMs = 1_000)
            try {
                session.connect()
                server.freeze()
                val started = System.nanoTime()
                val error = runCatching {
                    withTimeout(5_000) { session.openSftp() }
                }.exceptionOrNull()
                val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
                assertTrue("expected SSH timeout, got $error", error is SshTimeoutException)
                assertTrue("SFTP open timeout took ${elapsedMs}ms", elapsedMs < 3_500)
            } finally {
                session.close()
            }
        }
    }

    private fun newSilentSession(port: Int, timeoutMs: Long): SshSession {
        val socket = Socket().apply {
            connect(InetSocketAddress(InetAddress.getLoopbackAddress(), port), 2_000)
            tcpNoDelay = true
        }
        return SshSession(
            input = socket.getInputStream(),
            output = socket.getOutputStream(),
            username = "dev",
            hostKeyVerifier = { true },
            passwordProvider = { null },
            keyboardInteractive = { emptyList() },
            operationTimeoutMs = timeoutMs,
        )
    }
}

private object SshPrivateKeyFactory {
    fun generate(): SshPrivateKey {
        val dir = Files.createTempDirectory("luiginette-ssh-stranger-").toFile()
        try {
            val path = File(dir, "id").absolutePath
            val process = ProcessBuilder("ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", path)
                .redirectErrorStream(true)
                .start()
            val output = process.inputStream.readBytes().toString(Charsets.UTF_8)
            check(process.waitFor() == 0) { "ssh-keygen failed: $output" }
            return SshKeys.parse(File(path).readText())
        } finally {
            dir.deleteRecursively()
        }
    }
}
