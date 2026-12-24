// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Coroutine wrapper around ConnectBot sshlib (cbssh): preserves the InputStream/OutputStream
// entry point and the SshChannel stream surface used by the tunnel, while cbssh owns the SSH
// protocol, key exchange, authentication, and host-key verification mechanics.

package dev.luiginette.ssh

import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.writeFully
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.connectbot.sshlib.AuthHandler
import org.connectbot.sshlib.AuthPublicKey
import org.connectbot.sshlib.AuthResult
import org.connectbot.sshlib.ConnectResult
import org.connectbot.sshlib.HostKeyVerifier
import org.connectbot.sshlib.KeyboardInteractiveCallback
import org.connectbot.sshlib.PublicKey as CbPublicKey
import org.connectbot.sshlib.SftpResult
import org.connectbot.sshlib.SshClient
import org.connectbot.sshlib.SshClientConfig
import org.connectbot.sshlib.StreamForwarder
import org.connectbot.sshlib.transport.Transport
import org.connectbot.sshlib.transport.TransportException
import org.connectbot.sshlib.transport.TransportFactory

open class SshException(message: String, cause: Throwable? = null) : IOException(message, cause)

class SshTimeoutException(message: String = "SSH operation timed out", cause: Throwable? = null) :
    SshException(message, cause)

class SshHostKeyRejectedException(message: String = "SSH host key rejected", cause: Throwable? = null) :
    SshException(message, cause)

class SshAuthenticationException(message: String = "Authentication failed", cause: Throwable? = null) :
    SshException(message, cause)

data class SshHostKey(val algorithm: String, val blob: ByteArray, val fingerprint: String) {
    override fun equals(other: Any?): Boolean =
        other is SshHostKey && algorithm == other.algorithm && blob.contentEquals(other.blob)

    override fun hashCode(): Int = 31 * algorithm.hashCode() + blob.contentHashCode()

    companion object {
        fun fingerprintOf(blob: ByteArray): String =
            "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(blob))
    }
}

data class SshPrompt(val text: String, val echo: Boolean)

private sealed interface Replay {
    data class Password(val secret: String) : Replay
    data class PrivateKey(val key: SshPrivateKey) : Replay
    object None : Replay
}

class SshSession private constructor(
    input: InputStream,
    output: OutputStream,
    private val username: String,
    private val hostKeyVerifier: suspend (SshHostKey) -> Boolean,
    private val passwordProvider: suspend () -> CharArray?,
    private val keyboardInteractive: suspend (List<SshPrompt>) -> List<String>,
    private val privateKeys: List<SshPrivateKey>,
    @Suppress("UNUSED_PARAMETER") random: SecureRandom,
    private val privateKeyProvider: (suspend () -> SshPrivateKey?)?,
    private val interactiveProvider: (suspend (String, String, List<SshPrompt>) -> List<String>)?,
    private val replaySeed: Replay?,
    private val operationTimeoutMs: Long,
) : AutoCloseable {
    constructor(
        input: InputStream,
        output: OutputStream,
        username: String,
        hostKeyVerifier: suspend (SshHostKey) -> Boolean,
        passwordProvider: suspend () -> CharArray?,
        keyboardInteractive: suspend (List<SshPrompt>) -> List<String> = { emptyList() },
        privateKeys: List<SshPrivateKey> = emptyList(),
        random: SecureRandom = SecureRandom(),
        privateKeyProvider: (suspend () -> SshPrivateKey?)? = null,
        interactiveProvider: (suspend (String, String, List<SshPrompt>) -> List<String>)? = null,
        operationTimeoutMs: Long = DEFAULT_OPERATION_TIMEOUT_MS,
    ) : this(
        input,
        output,
        username,
        hostKeyVerifier,
        passwordProvider,
        keyboardInteractive,
        privateKeys,
        random,
        privateKeyProvider,
        interactiveProvider,
        null,
        operationTimeoutMs,
    )

    private val transport = StreamTransport(input, output)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val channels = LinkedBlockingQueue<SshChannel>()
    private val closed = AtomicBoolean(false)
    @Volatile private var client: SshClient? = null
    @Volatile private var replay: Replay? = null
    @Volatile private var hostKey: SshHostKey? = null
    private val dedicatedLock = Any()
    private val dedicated = mutableListOf<SshSession>()
    private var keysLoaded = false
    private var loadedKeys: List<SshPrivateKey> = emptyList()

    val canReplay: Boolean get() = !closed.get() && replay != null

    suspend fun connect() {
        try {
            connectSession()
        } catch (error: Throwable) {
            if (closed.compareAndSet(false, true)) {
                withContext(NonCancellable) { shutdown() }
            } else {
                transport.closeBlocking()
            }
            throw error
        }
    }

    private suspend fun connectSession() {
        var created: SshClient? = null
        var acceptedHostKey: SshHostKey? = null
        var verifierError: Throwable? = null

        val connectResult = exchange(abortOnInterrupt = true) { watchdog ->
            val verifier = object : HostKeyVerifier {
                override suspend fun verify(key: CbPublicKey): Boolean {
                    watchdog.pause()
                    try {
                        val candidate = SshHostKey(
                            algorithm = key.type,
                            blob = key.encoded.copyOf(),
                            fingerprint = SshHostKey.fingerprintOf(key.encoded),
                        )
                        val accepted = hostKeyVerifier(candidate)
                        if (accepted && acceptedHostKey == null) acceptedHostKey = candidate
                        return accepted
                    } catch (error: Throwable) {
                        if (verifierError == null) verifierError = error
                        throw error
                    } finally {
                        watchdog.resume()
                    }
                }
            }
            val config = try {
                SshClientConfig {
                    transportFactory = TransportFactory { transport }
                    hostKeyVerifier = verifier
                    clientVersion = "SSH-2.0-Luiginette_1.0"
                    autoDisconnectOnLastChannelClose = false
                    handshakeTimeoutMs = 0
                    sftpRequestTimeoutMs = 0
                    preferPasswordAuth = true
                    enableCompression = false
                }
            } catch (error: Exception) {
                throw SshException(error.message ?: "Invalid SSH configuration", error)
            }
            val connection = SshClient(config)
            created = connection
            client = connection
            connection.connect()
        }

        val connection = created ?: throw SshException("SSH connection was not created")
        when (connectResult) {
            is ConnectResult.Success -> {
                verifierError?.let { throw mapVerifierError(it) }
                hostKey = acceptedHostKey ?: throw SshException("SSH server presented no host key")
            }
            is ConnectResult.HostKeyRejected -> {
                verifierError?.let { throw mapVerifierError(it) }
                throw SshHostKeyRejectedException("SSH host key rejected")
            }
            is ConnectResult.AlgorithmMismatch -> {
                verifierError?.let { throw mapVerifierError(it) }
                throw SshException(connectResult.message)
            }
            is ConnectResult.TransportError -> {
                verifierError?.let { throw mapVerifierError(it) }
                val cause = connectResult.cause
                throw SshException(cause.message ?: "SSH transport error", cause)
            }
            is ConnectResult.ProtocolError -> {
                verifierError?.let { throw mapVerifierError(it) }
                throw SshException(connectResult.message)
            }
        }

        val seed = replaySeed
        if (seed != null) {
            replaySession(connection, seed)
        } else {
            authenticateNew(connection)
        }
    }

    private fun mapVerifierError(error: Throwable): Throwable = when (error) {
        is CancellationException, is IOException -> error
        else -> SshException(error.message ?: "SSH host key verification failed", error)
    }

    private suspend fun authenticateNew(connection: SshClient) {
        val methods = when (val probe = probeMethods(connection)) {
            ProbeOutcome.NoneAccepted -> {
                replay = Replay.None
                return
            }
            is ProbeOutcome.Methods -> probe.names
        }

        if ("publickey" in methods) {
            val keys = loadPrivateKeys()
            for (key in keys) {
                if (tryPrivateKey(connection, key) == KeyOutcome.Accepted) {
                    replay = Replay.PrivateKey(key)
                    return
                }
            }
        }

        if ("password" in methods) {
            val secret = authenticatePasswordLoop(connection)
            replay = Replay.Password(secret)
            return
        }

        if ("keyboard-interactive" in methods) {
            authenticateKeyboardInteractive(connection)
            replay = null
            return
        }

        throw SshAuthenticationException("Authentication failed")
    }

    private suspend fun replaySession(connection: SshClient, seed: Replay) {
        when (seed) {
            is Replay.PrivateKey -> {
                if (tryPrivateKey(connection, seed.key) != KeyOutcome.Accepted) {
                    throw SshAuthenticationException("SSH key was rejected")
                }
                replay = seed
            }
            is Replay.Password -> {
                val result = exchange(abortOnInterrupt = true) {
                    connection.authenticatePassword(username, seed.secret)
                }
                when (result) {
                    is AuthResult.Success -> replay = seed
                    is AuthResult.Failure -> throw SshAuthenticationException("Authentication failed")
                    is AuthResult.Error -> throw authResultError(result)
                }
            }
            Replay.None -> {
                when (probeMethods(connection)) {
                    ProbeOutcome.NoneAccepted -> replay = seed
                    is ProbeOutcome.Methods -> throw SshAuthenticationException("Authentication failed")
                }
            }
        }
    }

    private sealed interface ProbeOutcome {
        data object NoneAccepted : ProbeOutcome
        data class Methods(val names: Set<String>) : ProbeOutcome
    }

    private class ProbeDone : Exception()
    private class StopFallback : Exception()
    private class ExchangeTimeoutException : CancellationException("SSH exchange timed out")

    private suspend fun probeMethods(connection: SshClient): ProbeOutcome {
        var methods: Set<String> = emptySet()
        val handler = object : AuthHandler {
            override suspend fun onAuthMethodsAvailable(methodsAvailable: Set<String>) {
                methods = methodsAvailable.toSet()
                throw ProbeDone()
            }

            override suspend fun onPublicKeysNeeded(): List<AuthPublicKey> = throw ProbeDone()

            override suspend fun onSignatureRequest(key: AuthPublicKey, dataToSign: ByteArray): ByteArray? =
                throw ProbeDone()

            override suspend fun onKeyboardInteractivePrompt(
                name: String,
                instruction: String,
                prompts: List<KeyboardInteractiveCallback.Prompt>,
            ): List<String>? = throw ProbeDone()

            override suspend fun onPasswordNeeded(): String? = throw ProbeDone()
        }
        val result = exchange(abortOnInterrupt = true) { connection.authenticate(username, handler) }
        return when (result) {
            is AuthResult.Success -> ProbeOutcome.NoneAccepted
            is AuthResult.Failure -> {
                val allowed = result.allowedMethods
                if (allowed.isEmpty()) throw SshAuthenticationException("Authentication failed")
                ProbeOutcome.Methods(allowed)
            }
            is AuthResult.Error -> {
                val cause = result.cause
                if (cause?.findCause(ProbeDone::class.java) != null) {
                    ProbeOutcome.Methods(methods)
                } else {
                    throw authResultError(result)
                }
            }
        }
    }

    private enum class KeyOutcome { Accepted, Rejected }

    private suspend fun tryPrivateKey(connection: SshClient, key: SshPrivateKey): KeyOutcome {
        var methodRounds = 0
        val handler = object : AuthHandler {
            override suspend fun onAuthMethodsAvailable(methodsAvailable: Set<String>) {
                methodRounds++
                if (methodRounds > 1) throw StopFallback()
            }

            override suspend fun onPublicKeysNeeded(): List<AuthPublicKey> = listOf(key.authKey())

            override suspend fun onSignatureRequest(publicKey: AuthPublicKey, dataToSign: ByteArray): ByteArray? {
                if (!publicKey.publicKeyBlob.contentEquals(key.publicBlob)) return null
                return key.sign(publicKey.algorithmName, dataToSign)
            }

            override suspend fun onKeyboardInteractivePrompt(
                name: String,
                instruction: String,
                prompts: List<KeyboardInteractiveCallback.Prompt>,
            ): List<String>? = throw StopFallback()

            override suspend fun onPasswordNeeded(): String? = throw StopFallback()
        }
        val result = exchange(abortOnInterrupt = true) { connection.authenticate(username, handler) }
        return when (result) {
            is AuthResult.Success -> KeyOutcome.Accepted
            is AuthResult.Failure -> KeyOutcome.Rejected
            is AuthResult.Error -> {
                val cause = result.cause
                if (cause?.findCause(StopFallback::class.java) != null ||
                    cause?.findCause(ProbeDone::class.java) != null
                ) {
                    KeyOutcome.Rejected
                } else {
                    throw authResultError(result)
                }
            }
        }
    }

    private suspend fun authenticatePasswordLoop(connection: SshClient): String {
        for (attempt in 1..MAX_PASSWORD_ATTEMPTS) {
            val raw = passwordProvider() ?: throw SshAuthenticationException("Password authentication cancelled")
            val password = try {
                String(raw)
            } finally {
                raw.fill('\u0000')
            }
            currentCoroutineContext().ensureActive()
            val result = exchange(abortOnInterrupt = true) {
                connection.authenticatePassword(username, password)
            }
            when (result) {
                is AuthResult.Success -> return password
                is AuthResult.Failure -> Unit
                is AuthResult.Error -> throw authResultError(result)
            }
        }
        throw SshAuthenticationException("Authentication failed")
    }

    private suspend fun authenticateKeyboardInteractive(connection: SshClient) {
        val result = exchange(abortOnInterrupt = true) { watchdog ->
            val callback = object : KeyboardInteractiveCallback {
                override suspend fun onInfoRequest(
                    name: String,
                    instruction: String,
                    prompts: List<KeyboardInteractiveCallback.Prompt>,
                    respond: suspend (List<String>) -> Unit,
                ) {
                    val mapped = prompts.map { SshPrompt(it.text, it.echo) }
                    if (mapped.isEmpty()) {
                        respond(emptyList())
                        return
                    }
                    watchdog.pause()
                    val answers = try {
                        val provider = interactiveProvider
                        if (provider != null) {
                            provider(name, instruction, mapped)
                        } else {
                            keyboardInteractive(mapped)
                        }
                    } finally {
                        watchdog.resume()
                    }
                    val normalized = List(mapped.size) { index -> answers.getOrElse(index) { "" } }
                    respond(normalized)
                }
            }
            connection.authenticateKeyboardInteractive(username, callback)
        }
        when (result) {
            is AuthResult.Success -> Unit
            is AuthResult.Failure -> throw SshAuthenticationException("Authentication failed")
            is AuthResult.Error -> throw authResultError(result)
        }
    }

    private fun authResultError(result: AuthResult.Error): Throwable {
        val cause = result.cause
        if (cause != null) {
            cause.findCause(ExchangeTimeoutException::class.java)?.let {
                return SshTimeoutException("SSH authentication timed out", it)
            }
            cause.findCause(CancellationException::class.java)?.let { return it }
        }
        val message = result.message.takeIf { it.isNotBlank() } ?: "SSH authentication error"
        return SshException(message, cause)
    }

    private suspend fun loadPrivateKeys(): List<SshPrivateKey> {
        if (keysLoaded) return loadedKeys
        keysLoaded = true
        val keys = mutableListOf<SshPrivateKey>()
        keys.addAll(privateKeys)
        val provider = privateKeyProvider
        if (provider != null) {
            val key = try {
                provider()
            } catch (error: CancellationException) {
                throw error
            } catch (error: IOException) {
                throw error
            } catch (error: Throwable) {
                throw SshAuthenticationException(error.message ?: "Private key is unusable", error)
            }
            if (key != null) keys.add(key)
        }
        loadedKeys = keys
        return keys
    }

    suspend fun openDirectTcpip(host: String, port: Int): SshChannel {
        val connection = client ?: throw SshException("SSH session is not connected")
        val outbound = ByteChannel()
        val inbound = ByteChannel()
        val forwarder = exchange(abortOnInterrupt = false) {
            connection.forwardStream(
                readChannel = outbound,
                writeChannel = inbound,
                remoteHost = host,
                remotePort = port,
            )
        } ?: throw SshException("Server refused the direct-tcpip channel")
        val channel = SshChannel(scope, outbound, inbound, forwarder)
        channels.add(channel)
        return channel
    }

    suspend fun openSftp(): SftpClient {
        val connection = client ?: throw SshException("SSH session is not connected")
        return when (val result = connection.openSftp()) {
            is SftpResult.Success -> SftpClient(result.value)
            is SftpResult.ServerError -> throw SftpException(result.statusCode.code, result.message)
            is SftpResult.ProtocolError -> throw SftpException(SftpException.FAILURE, result.message)
            is SftpResult.IoError -> throw SshException(result.cause.message ?: "SFTP session failed", result.cause)
        }
    }

    /**
     * Opens a second connection to the same server, logging in the same way without asking the
     * user again. Keyboard-interactive answers are never kept, so those sessions return null.
     * The server must present exactly the same host key as this connection.
     */
    suspend fun openDedicated(input: InputStream, output: OutputStream): SshSession? {
        val seed = replay ?: return null
        if (closed.get() || client == null) return null
        val originalHostKey = hostKey ?: return null
        val dedicatedSession = SshSession(
            input = input,
            output = output,
            username = username,
            hostKeyVerifier = { key ->
                key.algorithm == originalHostKey.algorithm && key.blob.contentEquals(originalHostKey.blob)
            },
            passwordProvider = { null },
            keyboardInteractive = { emptyList() },
            privateKeys = emptyList(),
            random = SecureRandom(),
            privateKeyProvider = null,
            interactiveProvider = null,
            replaySeed = seed,
            operationTimeoutMs = operationTimeoutMs,
        )
        dedicatedSession.connect()
        val keep = synchronized(dedicatedLock) {
            if (closed.get()) {
                false
            } else {
                dedicated.add(dedicatedSession)
                true
            }
        }
        if (!keep) {
            withContext(NonCancellable) { dedicatedSession.closeInternal() }
            return null
        }
        return dedicatedSession
    }

    override fun close() {
        runBlocking { withContext(NonCancellable) { closeInternal() } }
    }

    private suspend fun closeInternal() {
        if (!closed.compareAndSet(false, true)) return
        shutdown()
    }

    private suspend fun shutdown() {
        replay = null
        loadedKeys = emptyList()
        val children = synchronized(dedicatedLock) {
            dedicated.toList().also { dedicated.clear() }
        }
        for (child in children) {
            try {
                child.closeInternal()
            } catch (_: Throwable) {
                // Closing one child must not leak the others.
            }
        }
        while (true) {
            val channel = channels.poll() ?: break
            try {
                channel.close()
            } catch (_: Throwable) {
                // Best effort during teardown.
            }
        }
        val connection = client
        client = null
        if (connection != null) {
            withTimeoutOrNull(DISCONNECT_GRACE_MS) {
                try {
                    connection.disconnect()
                } catch (_: Throwable) {
                    // The transport is closed below regardless.
                }
            }
        }
        transport.closeBlocking()
        scope.cancel()
    }

    private suspend fun <T> exchange(
        abortOnInterrupt: Boolean,
        block: suspend (ExchangeTimer) -> T,
    ): T {
        val timer = ExchangeTimer(operationTimeoutMs, abortOnInterrupt)
        val work = scope.async(start = CoroutineStart.LAZY) { block(timer) }
        timer.attach(work)
        timer.start()
        return try {
            work.start()
            val value = work.await()
            if (timer.fired) throw SshTimeoutException("SSH operation timed out")
            if (currentCoroutineContext()[Job]?.isActive == false) {
                throw CancellationException("SSH operation cancelled")
            }
            value
        } catch (error: Throwable) {
            val callerActive = currentCoroutineContext()[Job]?.isActive != false
            if (!callerActive) {
                if (abortOnInterrupt) transport.closeBlocking()
                if (!work.isCompleted) {
                    work.cancel(error as? CancellationException ?: CancellationException("SSH operation cancelled"))
                }
                if (error is CancellationException) throw error
                throw CancellationException("SSH operation cancelled").also { it.initCause(error) }
            }
            if (timer.fired) throw SshTimeoutException("SSH operation timed out", error)
            throw error
        } finally {
            timer.dispose()
            if (!work.isCompleted) work.cancel()
        }
    }

    private inner class ExchangeTimer(
        private val timeoutMs: Long,
        private val abortOnTimeout: Boolean,
    ) {
        private val lock = Any()
        private var timerJob: Job? = null
        private var workJob: Job? = null
        private var paused = false
        private var disposed = false

        @Volatile
        var fired: Boolean = false
            private set

        fun attach(job: Job) {
            synchronized(lock) { workJob = job }
        }

        fun start() {
            synchronized(lock) {
                if (disposed || fired) return
                paused = false
                scheduleLocked()
            }
        }

        fun pause() {
            synchronized(lock) {
                if (disposed || fired) return
                paused = true
                timerJob?.cancel()
                timerJob = null
            }
        }

        fun resume() {
            synchronized(lock) {
                if (disposed || fired) return
                paused = false
                scheduleLocked()
            }
        }

        private fun scheduleLocked() {
            if (disposed || fired || paused) return
            timerJob?.cancel()
            timerJob = scope.launch {
                delay(timeoutMs)
                val scheduled = currentCoroutineContext()[Job]
                var work: Job? = null
                var shouldFire = false
                synchronized(lock) {
                    if (timerJob === scheduled && !disposed && !fired && !paused) {
                        fired = true
                        work = workJob
                        timerJob = null
                        shouldFire = true
                    }
                }
                if (!shouldFire) return@launch
                if (abortOnTimeout) transport.closeBlocking()
                work?.cancel(ExchangeTimeoutException())
            }
        }

        fun dispose() {
            synchronized(lock) {
                disposed = true
                timerJob?.cancel()
                timerJob = null
                workJob = null
            }
        }
    }

    private fun <T : Throwable> Throwable.findCause(type: Class<T>): T? {
        var current: Throwable? = this
        val seen = HashSet<Throwable>()
        while (current != null && seen.add(current)) {
            if (type.isInstance(current)) return type.cast(current)
            current = current.cause
        }
        return null
    }

    companion object {
        const val DEFAULT_OPERATION_TIMEOUT_MS = 15_000L
        private const val MAX_PASSWORD_ATTEMPTS = 3
        private const val DISCONNECT_GRACE_MS = 2_000L
    }
}

/** A direct-tcpip channel exposed as blocking Java streams for the existing TunnelSocket. */
class SshChannel internal constructor(
    private val scope: CoroutineScope,
    private val outbound: ByteChannel,
    private val inbound: ByteChannel,
    private val forwarder: StreamForwarder,
) : AutoCloseable {
    private val incoming = LinkedBlockingQueue<ByteArray>()
    private val outgoing = ArrayBlockingQueue<ByteArray>(64)
    private val eof = ByteArray(0)
    private val closed = AtomicBoolean(false)

    private val readerJob: Job = scope.launch {
        val buffer = ByteArray(32 * 1024)
        try {
            while (true) {
                val count = inbound.readAvailable(buffer, 0, buffer.size)
                if (count == -1) break
                if (count > 0) incoming.put(buffer.copyOf(count))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Connection closed or transport failed; delivered as EOF below.
        } finally {
            incoming.offer(eof)
        }
    }

    private val writerJob: Job = scope.launch {
        try {
            while (true) {
                val chunk = outgoing.take()
                if (chunk.isEmpty()) break
                outbound.writeFully(chunk)
                outbound.flush()
            }
            outbound.flushAndClose()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The channel/session closed while writing.
        }
    }

    fun inputStream(): InputStream = object : InputStream() {
        private var current: ByteArray? = null
        private var position = 0

        override fun read(): Int {
            val single = ByteArray(1)
            return if (read(single, 0, 1) < 0) -1 else single[0].toInt() and 0xff
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            while (true) {
                val chunk = current
                if (chunk != null && position < chunk.size) {
                    val count = minOf(length, chunk.size - position)
                    chunk.copyInto(buffer, offset, position, position + count)
                    position += count
                    return count
                }
                current = null
                position = 0
                val next = try {
                    incoming.take()
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return -1
                }
                if (next.isEmpty()) return -1
                current = next
            }
        }
    }

    fun outputStream(): OutputStream = object : OutputStream() {
        private val outputClosed = AtomicBoolean(false)

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            if (length == 0) return
            if (closed.get() || outputClosed.get()) throw IOException("SSH channel is closed")
            try {
                outgoing.put(buffer.copyOfRange(offset, offset + length))
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("Interrupted while writing to SSH channel")
            }
        }

        override fun close() {
            if (outputClosed.compareAndSet(false, true)) outgoing.offer(eof)
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        incoming.offer(eof)
        outgoing.offer(eof)
        scope.launch {
            try {
                forwarder.stop()
            } catch (_: Exception) {
                // Session teardown is already closing the channel.
            }
            readerJob.cancel()
            writerJob.cancel()
        }
    }
}

private class StreamTransport(
    private val input: InputStream,
    private val output: OutputStream,
) : Transport {
    private val writeLock = Any()
    private val closeLock = Any()
    @Volatile private var connected = true
    private var streamsClosed = false

    override val isConnected: Boolean get() = connected

    override suspend fun read(count: Int): ByteArray = runInterruptible(Dispatchers.IO) {
        if (count == 0) return@runInterruptible ByteArray(0)
        val buffer = ByteArray(count)
        var offset = 0
        try {
            while (offset < count) {
                val read = input.read(buffer, offset, count - offset)
                if (read < 0) {
                    connected = false
                    throw TransportException("SSH transport closed")
                }
                if (read == 0) continue
                offset += read
            }
        } catch (error: TransportException) {
            throw error
        } catch (error: IOException) {
            connected = false
            throw TransportException(error.message ?: "SSH transport read failed", error)
        }
        buffer
    }

    override suspend fun write(data: ByteArray) = runInterruptible(Dispatchers.IO) {
        if (!connected) throw TransportException("SSH transport closed")
        try {
            synchronized(writeLock) {
                output.write(data)
                output.flush()
            }
        } catch (error: IOException) {
            connected = false
            throw TransportException(error.message ?: "SSH transport write failed", error)
        }
    }

    override suspend fun close() = closeBlocking()

    fun closeBlocking() {
        synchronized(closeLock) {
            if (streamsClosed) return
            streamsClosed = true
            connected = false
            try {
                input.close()
            } catch (_: Exception) {
                // Best effort during teardown.
            }
            try {
                output.close()
            } catch (_: Exception) {
                // Best effort during teardown.
            }
        }
    }
}
