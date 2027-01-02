// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import net.zzjin.luiginette.clipboard.ClipboardContent
import android.widget.Toast
import android.net.Uri
import android.view.Surface
import net.zzjin.luiginette.media.MediaPicture
import net.zzjin.luiginette.media.AudioOutput
import net.zzjin.luiginette.display.CursorState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import net.zzjin.luiginette.desktop.DesktopActions
import net.zzjin.luiginette.desktop.DesktopImage
import net.zzjin.luiginette.display.DesktopFrame
import net.zzjin.luiginette.library.Computer
import net.zzjin.luiginette.library.ClipboardMode
import net.zzjin.luiginette.library.ConnectionMode
import net.zzjin.luiginette.library.DisplayKind
import net.zzjin.luiginette.library.QualityMode
import net.zzjin.luiginette.library.SecretProtection
import net.zzjin.luiginette.library.SecretStore
import net.zzjin.luiginette.interaction.HidKeyCodes
import net.zzjin.luiginette.interaction.KeyEvent
import net.zzjin.luiginette.interaction.KeyModifiers
import net.zzjin.luiginette.interaction.Keys
import net.zzjin.luiginette.library.markConnected
import net.zzjin.luiginette.library.markProvenSrp
import net.zzjin.luiginette.library.saveThumbnail
import net.zzjin.luiginette.session.Choice
import net.zzjin.luiginette.session.Failure
import net.zzjin.luiginette.session.Finger
import net.zzjin.luiginette.session.HighPerformanceController
import net.zzjin.luiginette.session.Login
import net.zzjin.luiginette.session.ModePreference
import net.zzjin.luiginette.session.SessionException
import net.zzjin.luiginette.session.SessionObserver
import net.zzjin.luiginette.session.Stage
import net.zzjin.luiginette.session.StandardSession
import net.zzjin.luiginette.session.Timing
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import net.zzjin.luiginette.ssh.SshSession
import net.zzjin.luiginette.ssh.SshAuthenticationException
import net.zzjin.luiginette.ssh.SshHostKeyRejectedException
import net.zzjin.luiginette.ssh.SshTimeoutException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull



internal sealed interface Prompt {
    /** True when asked by the independent SSH file login while the desktop stays live. */
    val fileLogin: Boolean get() = false

    class Credentials(
        val answer: Channel<Login>,
        /** Stored cipher when the password must be unlocked with biometrics before use. */
        val biometricCipher: String? = null,
        val hasSavedPassword: Boolean = false,
        /** Account prefill override (SSH tunnel account); empty means the computer's account. */
        val account: String = "",
        val ssh: Boolean = false,
        override val fileLogin: Boolean = false,
        /** SSH asks for the user name and password together when no user name is configured. */
        val needsUsername: Boolean = false,
        /** 1 for the first request; greater than 1 means the previous password was rejected. */
        val attempt: Int = 1,
        val previousFailure: String? = null,
        /** SSH server host, for the credential heading. */
        val host: String = "",
    ) : Prompt
    class Select(val choices: Set<Choice>, val answer: CompletableDeferred<Choice>, val consoleUser: String = "") : Prompt
    class HostKey(
        val endpoint: String,
        val fingerprint: String,
        val algorithm: String,
        val changed: Boolean,
        val answer: CompletableDeferred<HostKeyReply>,
        val previousFingerprint: String? = null,
        val host: String = "",
        val port: Int = 0,
        override val fileLogin: Boolean = false,
    ) : Prompt
    class KeyPassphrase(
        val keyName: String,
        val attempt: Int,
        val answer: CompletableDeferred<String?>,
        override val fileLogin: Boolean = false,
    ) : Prompt
    class KeyboardInteractive(
        val prompts: List<net.zzjin.luiginette.ssh.SshPrompt>,
        val answer: CompletableDeferred<List<String>>,
        val title: String = "",
        val instruction: String = "",
        override val fileLogin: Boolean = false,
    ) : Prompt
}

internal data class HostKeyReply(val accepted: Boolean, val remember: Boolean = false)

private inline fun ignoreError(action: () -> Unit) {
    try {
        action()
    } catch (_: Exception) {
        // Best-effort cleanup.
    }
}

/** What was last shown on screen, so leaving the session knows which renderer holds the last frame. */
private enum class ShownMode { NONE, STANDARD, HIGH_PERFORMANCE }

/**
 * A reconnect can reach the Mac while its previous connection has not finished releasing the
 * High Performance stream yet. Retry on the new connection before settling for Standard.
 */
private val HIGH_PERFORMANCE_BUSY_RETRY_DELAYS_MS = longArrayOf(1_000, 2_000, 4_000)

/** Local clipboard identity without reading its text; Android has no change counter. */
private data class ClipboardStamp(
    val timestamp: Long,
    val label: String?,
    val mimeTypes: List<String>,
    val items: Int,
)

private fun clipboardStamp(clip: ClipData?): ClipboardStamp? {
    val description = clip?.description ?: return null
    return ClipboardStamp(
        timestamp = description.timestamp,
        label = description.label?.toString(),
        mimeTypes = (0 until description.mimeTypeCount).map { description.getMimeType(it) },
        items = clip.itemCount,
    )
}

/** Retained across configuration changes. No session data goes through SavedStateHandle. */
internal class ConnectionModel(private val app: Application) : AndroidViewModel(app) {
    private val timing = Timing()
    private val foreground = MutableStateFlow(true)
    private var focused = true
    private var running: Job? = null
    private var retry: Job? = null
    // Outlives an Attempt and the ViewModel: leaving the session must still finish saving its thumbnail.
    private val thumbnails = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // A separate file login belongs to the computer, not to one desktop connection attempt.
    private var ownFiles by mutableStateOf<SshFileAccess?>(null)
    private val fileQueue = net.zzjin.luiginette.transfer.TransferQueue()
    private val fileJobs = mutableMapOf<String, Job>()
    private val sftpWork = LinkedHashMap<String, SftpWork>()
    private val sftpPreparations = java.util.concurrent.CopyOnWriteArraySet<Job>()
    private var sftpRunner: Job? = null
    /** Passphrases already unlocked in this session, keyed by stored SSH key name. */
    private val sshKeyPassphrases = java.util.concurrent.ConcurrentHashMap<String, CharArray>()
    private fun cachedSshKeyPassphrase(name: String): CharArray? = sshKeyPassphrases[name]?.copyOf()
    private fun rememberSshKeyPassphrase(name: String, passphrase: CharArray) {
        sshKeyPassphrases.put(name, passphrase.copyOf())?.fill('\u0000')
    }
    private fun forgetSshKeyPassphrase(name: String) {
        sshKeyPassphrases.remove(name)?.fill('\u0000')
    }
    private fun clearSshKeyPassphrases() {
        for (key in sshKeyPassphrases.keys.toList()) {
            sshKeyPassphrases.remove(key)?.fill('\u0000')
        }
    }
    var active by mutableStateOf<Attempt?>(null)
        private set
    var closingComputerIds by mutableStateOf(emptySet<String>())
        private set

    fun isClosing(computerId: String): Boolean = computerId in closingComputerIds

    private fun markClosing(computerId: String) {
        closingComputerIds = closingComputerIds + computerId
    }

    private fun clearClosing(computerId: String) {
        closingComputerIds = closingComputerIds - computerId
    }

    fun connect(computer: Computer) {
        if (active == null && !isClosing(computer.id)) start(computer, 0)
    }

    private fun start(
        computer: Computer,
        retries: Int,
        standardOnly: Boolean = false,
        desktopAuthAttempt: Int = 1,
        desktopAccount: String = "",
        skipAutoPassword: Boolean = false,
    ) {
        val attempt = Attempt(
            computer, standardOnly,
            desktopAuthAttempt = desktopAuthAttempt,
            prefillAccount = desktopAccount,
            skipAutoPassword = skipAutoPassword,
        )
        active = attempt
        running = viewModelScope.launch {
            // Apple Screen Sharing only: a server that is not a Mac fails with its reason.
            val reason = try { runOnce(attempt, computer) } finally {
                attempt.closeMedia()
                attempt.endDesktopLogin()
            }
            if (reason == null) return@launch
            if (active !== attempt) return@launch
            attempt.transfer.stop()
            attempt.prompt = null
            attempt.captureThumbnail()
            val wasLive = attempt.session.state.value.stage == Stage.LIVE
            if (reason == Failure.AUTHENTICATION && attempt.shouldRetryDesktopAuth) {
                start(
                    computer, retries, standardOnly,
                    desktopAuthAttempt = attempt.desktopAuthAttempt + 1,
                    desktopAccount = attempt.lastDesktopAccount,
                    skipAutoPassword = true,
                )
                return@launch
            }
            val transient = attempt.sshFailure == null && reason != Failure.ENDED && (
                reason == Failure.NETWORK || reason == Failure.TIMEOUT ||
                    reason == Failure.CONNECTION_LOST_AFTER_STALL ||
                    (reason == Failure.HIGH_PERFORMANCE_BUSY && !attempt.isExplicitHighPerformance)
                )
            // A DNS-SD grant must be re-resolved via the library, never retried against a stale IP.
            if (transient && computer.network == null && (wasLive || retries > 0) && retries < 4) {
                attempt.reconnecting = true
                val nextStandardOnly = standardOnly || attempt.hpFailedDueToLoss
                retry = viewModelScope.launch {
                    foreground.first { it }
                    val baseMs = 1000L shl retries
                    val jitterMs = (baseMs * (0.5 + kotlin.random.Random.nextDouble() * 0.5)).toLong()
                    delay(jitterMs)
                    foreground.first { it }
                    if (active === attempt) {
                        attempt.image.clear()
                        start(computer, retries + 1, nextStandardOnly)
                    }
                }
            } else {
                attempt.failure = reason
                attempt.image.clear()
            }
        }
    }

    private suspend fun runOnce(attempt: Attempt, computer: Computer): Failure? = try {
        withContext(Dispatchers.IO) {
            if (computer.tunnelEnabled) {
                runViaTunnel(attempt, computer)
            } else {
                runDirect(attempt, computer)
            }
        }
        null
    } catch (e: SessionException) {
        e.reason
    } catch (_: SecurityException) {
        Failure.LOCAL_PERMISSION
    } catch (_: IOException) {
        Failure.NETWORK
    }

    private suspend fun runDirect(attempt: Attempt, computer: Computer) {
        val network = computer.network
        val socket = network?.socketFactory?.createSocket() ?: Socket()
        socket.use {
            val address = { InetSocketAddress(network?.getByName(computer.host) ?: InetAddress.getByName(computer.host), computer.port) }
            attempt.session.run(it, address)
        }
    }

    private suspend fun runViaTunnel(attempt: Attempt, computer: Computer) {
        var ssh: SshSession? = null
        try {
            val channel = try {
                val connection = attempt.openSsh(computer)
                ssh = connection
                attempt.tunnelSession = connection
                connection.openDirectTcpip(computer.hostFromServer, computer.port).also {
                    attempt.tunnelFiles = SshFileAccess(computer, connection, independent = false)
                }
            } catch (error: IOException) {
                attempt.sshFailure = sshError(error)
                throw SessionException(when (error) {
                    is SshAuthenticationException -> Failure.AUTHENTICATION
                    is SocketTimeoutException, is SshTimeoutException -> Failure.TIMEOUT
                    else -> Failure.NETWORK
                })
            }
            val remoteAddress = try {
                computer.network?.getByName(computer.host) ?: InetAddress.getByName(computer.host)
            } catch (_: Exception) {
                InetAddress.getLoopbackAddress()
            }
            val socket = TunnelSocket(channel.inputStream(), channel.outputStream(), remoteAddress, computer.port)
            socket.use {
                attempt.session.run(it) { InetSocketAddress(remoteAddress, computer.port) }
            }
        } finally {
            ssh?.close()
            attempt.tunnelSession = null
            val files = attempt.tunnelFiles
            attempt.tunnelFiles = null
            withContext(NonCancellable) { files?.close() }
        }
    }

    private fun sshError(error: Exception) = app.getString(when (error) {
        is SshHostKeyRejectedException -> R.string.ssh_error_identity
        is SshAuthenticationException -> R.string.ssh_error_credentials
        is SocketTimeoutException, is SshTimeoutException -> R.string.ssh_error_timeout
        else -> R.string.ssh_error_connection
    })

    fun visible(value: Boolean) {
        foreground.value = value
        val current = active ?: return
        if (!value) current.captureThumbnail()
        current.session.setVisible(value)
        current.onVisibilityChanged(value)
        if (value && current.effectiveClipboard()) current.session.fetchClipboard()
        if (value) current.checkExplicitClipboard()
    }

    fun focus(value: Boolean) {
        focused = value
        if (!value) {
            active?.releaseInput()
        } else {
            active?.let { current ->
                if (current.effectiveClipboard()) current.session.fetchClipboard()
                current.checkExplicitClipboard()
            }
        }
    }

    override fun onCleared() {
        // viewModelScope is already cancelled here; closing a file login must not depend on it.
        stop()
        super.onCleared()
    }

    fun stop(markClosing: Boolean = true) {
        clearSshKeyPassphrases()
        val old = active ?: return
        old.captureThumbnail()
        active = null
        retry?.cancel()
        old.cancelNativeDownloads()
        old.transfer.stop()
        old.stopSftpTransfers()
        old.abortSshLogin()
        old.signOutFiles()
        fileQueue.clearCompleted()
        val job = running ?: return
        running = null
        val computerId = old.computer.id
        val shouldMarkClosing = markClosing
        val closingStartedAt = System.nanoTime()
        if (shouldMarkClosing) markClosing(computerId)
        old.session.disconnect()
        old.tunnelSession?.let { ssh ->
            viewModelScope.launch(NonCancellable + Dispatchers.IO) { ssh.close() }
        }
        if (old.session.state.value.stage != Stage.LIVE) job.cancel()
        viewModelScope.launch {
            try {
                if (!job.isCompleted) {
                    if (withTimeoutOrNull(timing.closeMs) { job.join() } == null) job.cancel()
                    // Wait for the cancelled job's finally (closeMedia/endDesktopLogin) to finish.
                    withTimeoutOrNull(5_000) { job.join() }
                }
                withContext(Dispatchers.Default) { old.image.clear() }
                if (shouldMarkClosing) {
                    val remainingMs = 2_000L - (System.nanoTime() - closingStartedAt) / 1_000_000L
                    if (remainingMs > 0) delay(remainingMs)
                }
            } finally {
                if (shouldMarkClosing) clearClosing(computerId)
            }
        }
    }

    /**
     * A live connection holder. Its Compose-observable state is backed by snapshot
     * state/flows, so it is safe to treat as @Stable for recomposition.
     */
    @Stable
    inner class Attempt(
        val computer: Computer,
        private val standardOnly: Boolean = false,
        val desktopAuthAttempt: Int = 1,
        private val prefillAccount: String = "",
        private val skipAutoPassword: Boolean = false,
    ) : SessionObserver, DesktopActions {
        val image = DesktopImage()
        val session = StandardSession(
            this, computer.readOnly,
            maxPixels = minOf(16_000_000L, Runtime.getRuntime().maxMemory() / 16).toInt(), timing = timing,
            initialAdaptive = computer.quality == QualityMode.ADAPTIVE,
            watchesPasteboard = effectiveClipboard(),
            socketBinder = computer.network?.let { net -> { sock -> net.bindSocket(sock) } },
        )
        override var preferences by mutableStateOf(SessionPreferences.load(app))
            private set

        /** Effective clipboard sharing: the computer's own clipboard mode. */
        fun effectiveClipboard(): Boolean = computer.clipboardMode != ClipboardMode.OFF

        /** Sound is played only when the saved choice allows it (High Performance only). */
        var mutedState by mutableStateOf(preferences.audioMutedByDefault)

        private var clipboardUnsentState by mutableStateOf(false)
        override val clipboardUnsent: Boolean get() = clipboardUnsentState
        private var pasteMessageState by mutableStateOf<Int?>(null)
        override val pasteMessage: Int? get() = pasteMessageState
        override fun clearPasteMessage() { pasteMessageState = null }
        private var clipboardBaselinePending = true
        private var acknowledgedClipboard: ClipboardStamp? = null
        private var lastAutoSentClipboard: ClipboardContent? = null
        /** What this client last sent to the Mac; echoed back unchanged, it is not remote news. */
        private var lastSentClipboard: ClipboardContent? = null
        /** The last contents the Mac delivered, unchanged announcements are not written again. */
        private var lastRemoteClipboard: ClipboardContent? = null
        private var clipboardFetchedThisSession = false
        private val pane = MutableStateFlow<HighPerformanceSession.Pane?>(null)
        private var startupJob: Job? = null
        private var stateWatch: Job? = null
        private var hpRetry: Job? = null
        private var hpRetries = 0
        private var pendingHpFailure: Failure? = null
        @Volatile private var shownMode = ShownMode.NONE
        @Volatile private var shownWidth = 0
        @Volatile private var shownHeight = 0

        /**
         * Saves the last frame seen as this computer's library thumbnail, like the reference's
         * `captureThumbnail`. Only a session that actually showed a desktop has one, and a late
         * copy never recreates a deleted record or replaces one whose address changed.
         */
        fun captureThumbnail() {
            when (shownMode) {
                ShownMode.STANDARD -> image.snapshot()?.let(::publishThumbnail)
                ShownMode.HIGH_PERFORMANCE -> hp.snapshot(shownWidth, shownHeight) { bitmap ->
                    if (bitmap != null) publishThumbnail(bitmap)
                }
                ShownMode.NONE -> Unit
            }
        }

        private fun publishThumbnail(bitmap: Bitmap) {
            val id = computer.id
            thumbnails.launch {
                val jpeg = ThumbnailEncoder.jpegData(bitmap)
                bitmap.recycle()
                if (jpeg != null) saveThumbnail(app, id, jpeg)
            }
        }

        fun reportPane(width: Double, height: Double, deviceScale: Double) {
            if (width > 0.0 && height > 0.0 && deviceScale > 0.0) {
                pane.value = HighPerformanceSession.Pane(width, height, deviceScale)
            }
        }

        override fun modePreference(): ModePreference = when {
            standardOnly || computer.tunnelEnabled -> ModePreference.STANDARD
            computer.effectiveMode == ConnectionMode.HIGH_PERFORMANCE -> ModePreference.HIGH_PERFORMANCE
            computer.effectiveMode == ConnectionMode.AUTOMATIC -> ModePreference.AUTOMATIC
            else -> ModePreference.STANDARD
        }

        override fun allowDiffieHellman(): Boolean = !computer.provenSrp

        override fun securityNegotiated(securityType: Int) {
            if (securityType != 36 || computer.provenSrp) return
            viewModelScope.launch(Dispatchers.IO) {
                markProvenSrp(app, computer.id)
            }
        }

        private val explicitHighPerformance: Boolean
            get() = !standardOnly && !computer.tunnelEnabled &&
                computer.effectiveMode == ConnectionMode.HIGH_PERFORMANCE

        val isExplicitHighPerformance: Boolean get() = explicitHighPerformance
        val hpFailedDueToLoss: Boolean get() = hp.failedDueToLoss
        var lastDesktopAccount: String = ""
            private set
        private var desktopLoginAttempted = false
        private var desktopLoginFromUser = false
        private var desktopPrompted = false
        val shouldRetryDesktopAuth: Boolean
            get() = sshFailure == null && desktopLoginAttempted && desktopAuthAttempt < 3 &&
                (desktopLoginFromUser || !desktopPrompted)

        private fun classifyHighPerformanceFailure(current: net.zzjin.luiginette.session.SessionState): Failure = when {
            current.mediaFailure is net.zzjin.luiginette.media.MediaFailure.HeldByAnotherViewer ->
                Failure.HIGH_PERFORMANCE_BUSY
            current.mediaBindError == HighPerformanceController.BindError.PORT_IN_USE ->
                Failure.HIGH_PERFORMANCE_PORT_IN_USE
            current.mediaBindError == HighPerformanceController.BindError.LOCAL_NETWORK_DENIED ->
                Failure.LOCAL_PERMISSION
            else -> Failure.HIGH_PERFORMANCE_UNAVAILABLE
        }

        private fun failConnection(failure: Failure) {
            if (active !== this@Attempt) return
            this.failure = failure
            session.disconnect()
            image.clear()
        }

        private fun readPrimaryClip(): ClipData? = try {
            app.getSystemService(ClipboardManager::class.java)?.primaryClip
        } catch (_: SecurityException) {
            null
        }

        private fun acknowledgeClipboard(clip: ClipData?) {
            acknowledgedClipboard = clipboardStamp(clip)
            clipboardBaselinePending = false
            clipboardUnsentState = false
        }

        /** Explicit mode flags a local copy for the paste dot instead of sending it. */
        fun checkExplicitClipboard() {
            if (computer.clipboardMode != ClipboardMode.EXPLICIT) return
            val state = session.state.value
            if (state.stage != Stage.LIVE || !state.inputReady ||
                !foreground.value || !focused
            ) return
            val clip = readPrimaryClip()
            val stamp = clipboardStamp(clip)
            if (clipboardBaselinePending) {
                // What was on the clipboard when the session opened is not news.
                acknowledgedClipboard = stamp
                clipboardBaselinePending = false
                return
            }
            if (clip != null && AndroidClipboard.isOwnWrite(clip)) {
                // What this client wrote from the Mac is not a local change.
                acknowledgedClipboard = stamp
                clipboardUnsentState = false
                return
            }
            if (stamp != acknowledgedClipboard) {
                acknowledgedClipboard = stamp
                clipboardUnsentState = stamp != null
            }
        }

        init {
            viewModelScope.launch {
                while (true) {
                    delay(1500)
                    if (active !== this@Attempt) break
                    if (!effectiveClipboard()) continue
                    if (session.state.value.stage != Stage.LIVE || !foreground.value || !focused) continue
                    when (computer.clipboardMode) {
                        ClipboardMode.EXPLICIT -> checkExplicitClipboard()
                        ClipboardMode.AUTOMATIC -> {
                            val clip = readPrimaryClip()
                            val text = if (clip != null && AndroidClipboard.isOwnWrite(clip)) {
                                null
                            } else {
                                AndroidClipboard.read(clip, allowSensitive = false)
                            }
                            if (text != null && text != lastAutoSentClipboard &&
                                net.zzjin.luiginette.clipboard.MacClipboard.canSend(text)
                            ) {
                                lastAutoSentClipboard = text
                                session.sendClipboard(text)
                            }
                        }
                        ClipboardMode.OFF -> Unit
                    }
                }
            }
            startupJob = viewModelScope.launch {
                // The session stream starts in PREPARING once the handshake and server
                // capabilities are known. Automatic/High Performance keeps Standard held
                // until this attempt starts media, so no Standard picture is shown first.
                val prepared = session.state.first { it.stage == Stage.PREPARING || it.stage == Stage.LIVE }
                if (active !== this@Attempt || prepared.stage != Stage.PREPARING) return@launch
                val mode = modePreference()
                if (mode == ModePreference.STANDARD || !prepared.canHighPerformance) return@launch
                val size = withTimeoutOrNull(3_000) { pane.filterNotNull().first() }
                if (active !== this@Attempt) return@launch
                if (size == null) {
                    if (explicitHighPerformance) failConnection(Failure.HIGH_PERFORMANCE_UNAVAILABLE)
                    else session.showStandard()
                    return@launch
                }
                if (computer.displayKind == DisplayKind.REMOTE_DISPLAYS && !session.hasLayout()) {
                    // Match Swift's physical layout grace: ask for the Mac's own displays first.
                    withTimeoutOrNull(2_000) {
                        while (!session.hasLayout()) delay(20)
                    }
                }
                if (active !== this@Attempt || session.state.value.stage != Stage.PREPARING) return@launch
                val started = hp.start(
                    size.width, size.height, size.deviceScale,
                    matchRemoteDisplays = computer.displayKind == DisplayKind.REMOTE_DISPLAYS,
                )
                if (!started) {
                    if (explicitHighPerformance) failConnection(Failure.HIGH_PERFORMANCE_UNAVAILABLE)
                    else session.showStandard()
                }
            }
            stateWatch = viewModelScope.launch {
                var recorded = false
                session.state.collect { state ->
                    if (state.stage == Stage.LIVE) {
                        if (state.highPerformance) {
                            if (state.mediaWidth > 0 && state.mediaHeight > 0) {
                                shownMode = ShownMode.HIGH_PERFORMANCE
                                shownWidth = state.mediaWidth
                                shownHeight = state.mediaHeight
                            }
                        } else {
                            shownMode = ShownMode.STANDARD
                        }
                        if (state.inputReady && !clipboardFetchedThisSession && active === this@Attempt) {
                            clipboardFetchedThisSession = true
                            // Baseline: whatever the phone copied before connecting must not silently
                            // replace the Mac's pasteboard on the first poll.
                            lastAutoSentClipboard = try {
                                val manager = app.getSystemService(ClipboardManager::class.java)
                                AndroidClipboard.read(manager?.primaryClip, allowSensitive = false)
                            } catch (_: SecurityException) {
                                null
                            }
                            if (effectiveClipboard() && foreground.value && focused) session.fetchClipboard()
                            checkExplicitClipboard()
                        }
                    }
                    if (!recorded && state.stage == Stage.LIVE && active === this@Attempt) {
                        recorded = true
                        val lastMode = if (state.highPerformance) "HIGH_PERFORMANCE" else "STANDARD"
                        withContext(Dispatchers.IO) {
                            markConnected(app, computer.copy(network = null), lastMode)
                        }
                    }
                }
            }
        }
        val transfer = DocumentUpload(app, session, viewModelScope)
        override val options: kotlinx.coroutines.flow.StateFlow<net.zzjin.luiginette.session.SessionState>
            get() = session.state
        override fun quality(adaptive: Boolean) = session.quality(adaptive)
        private val hp: HighPerformanceSession = HighPerformanceSession(app, viewModelScope, computer, session) {
            if (active !== this@Attempt || reconnecting) return@HighPerformanceSession
            // Initial negotiation happens on the connecting screen. Automatic mode reveals the
            // already-buffered Standard stream in place; explicit High Performance reports a failure.
            if (session.state.value.stage != Stage.LIVE) {
                if (explicitHighPerformance) {
                    failConnection(pendingHpFailure ?: Failure.HIGH_PERFORMANCE_UNAVAILABLE)
                } else if (pendingHpFailure == Failure.HIGH_PERFORMANCE_BUSY &&
                    hpRetries < HIGH_PERFORMANCE_BUSY_RETRY_DELAYS_MS.size
                ) {
                    // The Mac may still be releasing the stream of the connection this attempt
                    // just replaced, so retry here before falling back for the rest of the session.
                    val delayMs = HIGH_PERFORMANCE_BUSY_RETRY_DELAYS_MS[hpRetries++]
                    hpRetry?.cancel()
                    hpRetry = viewModelScope.launch {
                        delay(delayMs)
                        if (active !== this@Attempt || reconnecting) return@launch
                        if (session.state.value.stage == Stage.LIVE) return@launch
                        val size = pane.value
                        if (size == null) {
                            session.showStandard()
                            return@launch
                        }
                        pendingHpFailure = null
                        val started = hp.start(
                            size.width, size.height, size.deviceScale,
                            matchRemoteDisplays = computer.displayKind == DisplayKind.REMOTE_DISPLAYS,
                        )
                        if (!started) session.showStandard()
                    }
                } else {
                    session.showStandard()
                }
                return@HighPerformanceSession
            }
            if (explicitHighPerformance) {
                failConnection(pendingHpFailure ?: Failure.HIGH_PERFORMANCE_UNAVAILABLE)
                return@HighPerformanceSession
            }
            reconnecting = true
            val previous = running
            transfer.stop()
            captureThumbnail()
            val standardOnlyReconnect = hp.failedDueToLoss
            session.disconnect()
            retry = viewModelScope.launch {
                if (withTimeoutOrNull(timing.closeMs) { previous?.join() } == null) previous?.cancel()
                foreground.first { it }
                if (active === this@Attempt) {
                    image.clear()
                    start(computer, 0, standardOnly = standardOnlyReconnect)
                }
            }
        }.also { it.displayZoom = preferences.displayZoom }
        private val audioManager by lazy { app.getSystemService(android.media.AudioManager::class.java) }
        private var audioFocusHeld = false
        private var noisyReceiverRegistered = false
        private val audioFocusListener = android.media.AudioManager.OnAudioFocusChangeListener { change ->
            when (change) {
                android.media.AudioManager.AUDIOFOCUS_LOSS,
                android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                -> {
                    audioFocusHeld = false
                    audioOutput?.stop()
                }
                android.media.AudioManager.AUDIOFOCUS_GAIN -> {
                    audioFocusHeld = true
                    if (computer.audioEnabled && !mutedState) audioOutput?.start()
                }
            }
        }
        private val audioFocusRequest by lazy {
            android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build(),
                )
                .setOnAudioFocusChangeListener(audioFocusListener)
                .build()
        }
        private val noisyReceiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
                if (intent?.action == android.media.AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                    audioOutput?.reset()
                }
            }
        }

        private fun acquireAudioFocus(): Boolean {
            if (audioFocusHeld) return true
            val manager = audioManager ?: return false
            val result = runCatching { manager.requestAudioFocus(audioFocusRequest) }.getOrNull()
            audioFocusHeld = result == android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            if (audioFocusHeld && !noisyReceiverRegistered) {
                ignoreError {
                    app.registerReceiver(
                        noisyReceiver,
                        android.content.IntentFilter(android.media.AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                    )
                    noisyReceiverRegistered = true
                }
            }
            return audioFocusHeld
        }

        private fun releaseAudioFocus() {
            if (noisyReceiverRegistered) {
                ignoreError { app.unregisterReceiver(noisyReceiver) }
                noisyReceiverRegistered = false
            }
            if (audioFocusHeld) {
                ignoreError { audioManager?.abandonAudioFocusRequest(audioFocusRequest) }
                audioFocusHeld = false
            }
        }

        fun onVisibilityChanged(value: Boolean) {
            hp.setVisible(value)
            if (!value) {
                audioOutput?.stop()
                releaseAudioFocus()
            }
        }

        override fun reassertHighPerformance() {
            viewModelScope.launch(Dispatchers.Main) {
                if (active === this@Attempt) hp.reassert()
            }
        }

        override fun remotePasteboardChanged() {
            if (effectiveClipboard() && foreground.value && focused) session.fetchClipboard()
        }

        fun closeMedia() {
            startupJob?.cancel()
            startupJob = null
            stateWatch?.cancel()
            stateWatch = null
            hpRetry?.cancel()
            hpRetry = null
            hp.close()
            audioOutput?.close()
            audioOutput = null
            releaseAudioFocus()
        }
        override fun resizeHighPerformance(width: Double, height: Double, deviceScale: Double) =
            hp.resize(width, height, deviceScale)
        override fun hdrEnabled() = hp.hdr
        override fun setHdrEnabled(enabled: Boolean) { hp.hdr = enabled }
        override fun attachVideoSurface(surface: Surface, width: Int, height: Int) = hp.displays[0].attach(surface)
        override fun detachVideoSurface(surface: Surface) = hp.displays[0].detach(surface)
        override fun attachSecondVideoSurface(surface: Surface, width: Int, height: Int) = hp.displays[1].attach(surface)
        override fun detachSecondVideoSurface(surface: Surface) = hp.displays[1].detach(surface)
        override fun selectDisplay(id: Int?) = session.selectDisplay(id)
        override fun setControlMode(mode: net.zzjin.luiginette.session.ControlMode) = session.setControlMode(mode)
        override fun setCurtained(curtained: Boolean, note: String) =
            session.setCurtained(curtained, note.ifEmpty { curtainNote() })
        override fun performShortcut(id: String) {
            val shortcut = net.zzjin.luiginette.interaction.ShortcutCatalog.byId(id) ?: return
            shortcut.strokes.forEach { stroke ->
                stroke.forEach { keysym -> key(keysym, true) }
                viewModelScope.launch {
                    delay(net.zzjin.luiginette.interaction.ShortcutCatalog.HOLD_MS)
                    if (active === this@Attempt) stroke.reversed().forEach { keysym -> key(keysym, false) }
                }
            }
        }
        override fun setAudioMuted(muted: Boolean) {
            mutedState = muted
            audioOutput?.setMuted(muted)
            val updated = preferences.copy(audioMutedByDefault = muted)
            preferences = updated
            updated.save(app)
        }
        override fun setFullScreen(fullScreen: Boolean) {
            if (preferences.fullScreen == fullScreen) return
            val updated = preferences.copy(fullScreen = fullScreen)
            preferences = updated
            updated.save(app)
        }
        override fun setKeyboardTab(tab: KeyboardTab) {
            if (preferences.keyboardTab == tab) return
            val updated = preferences.copy(keyboardTab = tab)
            preferences = updated
            updated.save(app)
        }
        override fun setFloatingKeyboardPosition(tab: KeyboardTab, position: FloatingKeyboardPosition) {
            val clamped = position.clamped()
            val updated = when (tab) {
                KeyboardTab.MAC -> preferences.copy(macKeyboardPosition = clamped)
                KeyboardTab.SHORTCUTS -> preferences.copy(shortcutsPosition = clamped)
                KeyboardTab.SYSTEM -> return
            }
            if (updated == preferences) return
            preferences = updated
            updated.save(app)
        }
        override fun setFloatingDetailsPosition(position: FloatingKeyboardPosition) {
            val updated = preferences.copy(detailsPosition = position.clamped())
            if (updated == preferences) return
            preferences = updated
            updated.save(app)
        }
        override fun audioEnabled(): Boolean = computer.audioEnabled
        override fun isAudioMuted(): Boolean = mutedState
        private fun curtainNote() = app.getString(R.string.curtain_note)
        override fun selectedDocument(uri: Uri) {
            if (active === this) transfer.choose(uri)
        }
        override fun selectedDocuments(uris: List<Uri>) {
            if (active === this) transfer.choose(uris)
        }
        override fun canUseHdr(): Boolean = HighPerformanceSession.canUseHdr(app)
        override fun isFitToDeviceDisplay(): Boolean = computer.displayKind == DisplayKind.FIT_TO_DEVICE
        override fun displayZoom(): net.zzjin.luiginette.interaction.DisplayZoom = preferences.displayZoom
        override fun setDisplayZoom(zoom: net.zzjin.luiginette.interaction.DisplayZoom) {
            val updated = preferences.copy(displayZoom = zoom)
            preferences = updated
            updated.save(app)
            hp.displayZoom = zoom
        }
        override fun cursor(state: CursorState) = image.cursor(state)
        override fun mediaPicture(picture: MediaPicture) = hp.displays[0].submit(picture)
        override fun mediaSecondPicture(picture: MediaPicture) = hp.displays[1].submit(picture)
        override fun mediaAudio(packet: net.zzjin.luiginette.media.AacEldPacket) {
            if (!computer.audioEnabled || mutedState || !foreground.value) return
            if (!acquireAudioFocus()) return
            if (audioOutput == null) {
                audioOutput = AudioOutput().apply {
                    setMuted(mutedState)
                    onFailure = {
                        viewModelScope.launch(Dispatchers.Main) {
                            if (active === this@Attempt) {
                                audioOutput?.close()
                                audioOutput = null
                                releaseAudioFocus()
                            }
                        }
                    }
                }
            }
            audioOutput?.start()
            audioOutput?.submit(packet.accessUnit, packet.timestamp)
        }
        override fun mediaState(state: HighPerformanceController.State) {
            viewModelScope.launch(Dispatchers.Main) {
                if (active !== this@Attempt) return@launch
                when (state) {
                    HighPerformanceController.State.STARTED -> {
                        audioOutput?.flushForNewStream()
                        hp.ready()
                    }
                    HighPerformanceController.State.FAILED -> {
                        // Classify before stopHighPerformance clears the structured failure fields.
                        pendingHpFailure = classifyHighPerformanceFailure(session.state.value)
                        hp.stop()
                    }
                    else -> Unit
                }
            }
        }
        override fun sessionEndedByUser() {
            viewModelScope.launch(Dispatchers.Main) {
                if (active === this@Attempt && foreground.value) {
                    Toast.makeText(app, R.string.session_ended_by_user, Toast.LENGTH_LONG).show()
                }
            }
        }
        override fun notice(message: String) {
            android.util.Log.d("LuiginetteNotice", message)
        }
        override fun qualityFallback() {
            viewModelScope.launch {
                if (active === this@Attempt && foreground.value) {
                    Toast.makeText(app, R.string.quality_fallback, Toast.LENGTH_SHORT).show()
                }
            }
        }
        var prompt by mutableStateOf<Prompt?>(null)
        var failure by mutableStateOf<Failure?>(null)
        var reconnecting by mutableStateOf(false)
        private var audioOutput: AudioOutput? = null

        var sshFailure by mutableStateOf<String?>(null)
        fun retryWithoutTunnel() {
            if (active !== this || sshFailure == null || !computer.tunnelEnabled) return
            stop(markClosing = false)
            // A gateway tunnel has a different route than direct; a tunnel on the computer itself
            // still connects to the same Mac, so its saved desktop password remains valid.
            val direct = if (computer.tunnelServerIsComputer) {
                computer.copy(tunnelEnabled = false)
            } else {
                computer.copy(tunnelEnabled = false, passwordCipher = null)
            }
            connect(direct)
        }

        private var desktopLogin: Login? = null
        override suspend fun login(): Login {
            desktopLoginAttempted = true
            val promptedBefore = desktopPrompted
            val result = requestDesktopLogin()
            lastDesktopAccount = result.account
            desktopLoginFromUser = promptedBefore || desktopPrompted
            if (!computer.tunnelEnabled || computer.tunnelServerIsComputer) {
                desktopLogin?.close()
                desktopLogin = Login(result.account, result.password.copyOf())
            }
            return result
        }

        private suspend fun requestDesktopLogin(): Login {
            desktopPrompted = false
            // A Keystore-saved password signs in without a prompt. A biometric-locked one is
            // offered on the credentials screen, where the system prompt can unlock it.
            val stored = computer.passwordCipher
            if (!skipAutoPassword && computer.protection == SecretProtection.KEYSTORE && stored != null) {
                val chars = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    SecretStore.decrypt(stored)
                }
                if (chars != null) return Login(computer.account, chars)
            }
            val channel = Channel<Login>(1, onUndeliveredElement = Login::close)
            desktopPrompted = true
            val request = Prompt.Credentials(
                channel,
                biometricCipher = stored?.takeIf { computer.protection == SecretProtection.BIOMETRIC },
                hasSavedPassword = stored != null,
                account = prefillAccount,
                attempt = desktopAuthAttempt,
                previousFailure = if (desktopAuthAttempt > 1) app.getString(R.string.auth_failed) else null,
            )
            return try {
                present(request)
                channel.receive()
            } finally {
                channel.cancel()
            }
        }

        override suspend fun choose(choices: Set<Choice>): Choice =
            choose(net.zzjin.luiginette.session.SelectOffer(choices))

        override suspend fun choose(offer: net.zzjin.luiginette.session.SelectOffer): Choice {
            val request = Prompt.Select(offer.choices, CompletableDeferred(), offer.consoleUser)
            present(request)
            return request.answer.await()
        }

        /** The live SSH session for the tunnel (and SFTP browsing), or null when not tunnelled. */
        @Volatile var tunnelSession: SshSession? = null
        var tunnelFiles by mutableStateOf<SshFileAccess?>(null)
        override var fileLoginBusy by mutableStateOf(false)
        override var fileLoginError by mutableStateOf<String?>(null)
        override val canSignOutFiles: Boolean get() = ownFiles != null
        private var fileLogin: Job? = null
        override var sftpPath by mutableStateOf<String?>(null)
        override var sftpEntries by mutableStateOf<List<net.zzjin.luiginette.ssh.SftpEntry>>(emptyList())
        override var sftpBusy by mutableStateOf(false)

        /**
         * Opens an authenticated SSH connection for [computer]. The caller owns closing the
         * returned session; this does not publish it as [tunnelSession]. [presetPassword] is a
         * password already in hand for the same account and is offered before prompting.
         */
        suspend fun openSsh(computer: Computer, presetPassword: CharArray? = null): net.zzjin.luiginette.ssh.SshSession {
            val endpoint = "${computer.tunnelServerHost}:${computer.tunnelPort}"
            val host = computer.tunnelServerHost
            val fileLogin = session.state.value.stage == Stage.LIVE
            val keyName = computer.tunnelKeyName?.trim()?.takeIf { it.isNotEmpty() }
            val wrongPassword = app.getString(R.string.ssh_login_wrong_password)

            suspend fun askSshCredentials(
                needsUsername: Boolean,
                username: String,
                attempt: Int,
                previousFailure: String?,
                biometricCipher: String? = null,
                hasSavedPassword: Boolean = false,
            ): Pair<String, CharArray> {
                val channel = Channel<Login>(1, onUndeliveredElement = Login::close)
                val request = Prompt.Credentials(
                    answer = channel,
                    biometricCipher = biometricCipher,
                    hasSavedPassword = hasSavedPassword,
                    account = if (needsUsername) "" else username,
                    ssh = true,
                    fileLogin = fileLogin,
                    needsUsername = needsUsername,
                    attempt = attempt,
                    previousFailure = previousFailure,
                    host = host,
                )
                try {
                    present(request)
                    val login = channel.receive()
                    try {
                        val account = if (needsUsername) login.account.trim() else username
                        return account to login.password.copyOf()
                    } finally {
                        login.close()
                    }
                } finally {
                    channel.cancel()
                }
            }

            suspend fun askInteractive(
                title: String,
                instruction: String,
                prompts: List<net.zzjin.luiginette.ssh.SshPrompt>,
            ): List<String> {
                val request = Prompt.KeyboardInteractive(
                    prompts = prompts,
                    answer = CompletableDeferred(),
                    title = title,
                    instruction = instruction,
                    fileLogin = fileLogin,
                )
                present(request)
                return request.answer.await()
            }

            var username = computer.tunnelAccount.trim()
            var presetChars: CharArray? = presetPassword?.takeIf { it.isNotEmpty() }?.copyOf()
            var presetFromUser = false
            if (username.isEmpty()) {
                val (enteredName, enteredPassword) = askSshCredentials(
                    needsUsername = true,
                    username = "",
                    attempt = 1,
                    previousFailure = null,
                )
                username = enteredName
                if (username.isEmpty()) {
                    enteredPassword.fill('\u0000')
                    presetChars?.fill('\u0000')
                    throw SshAuthenticationException("SSH user name is required")
                }
                presetChars?.fill('\u0000')
                presetChars = enteredPassword
                presetFromUser = true
            }
            if (username.isEmpty()) {
                presetChars?.fill('\u0000')
                throw SshAuthenticationException("SSH user name is required")
            }

            var usedPreset = false
            var usedSaved = false
            var autoRejected = false
            var autoWasBorrowed = false
            var autoWasUserTyped = false
            var userAttempts = 0
            var biometricOffered = false

            val passwordProvider: suspend () -> CharArray? = provider@{
                if (!usedPreset) {
                    usedPreset = true
                    val current = presetChars
                    presetChars = null
                    if (current != null) {
                        autoRejected = true
                        autoWasUserTyped = presetFromUser
                        autoWasBorrowed = !presetFromUser
                        if (presetFromUser) userAttempts = 1
                        val copy = current.copyOf()
                        current.fill('\u0000')
                        return@provider copy
                    }
                }
                if (!usedSaved) {
                    usedSaved = true
                    val saved = computer.tunnelPasswordCipher
                    if (!presetFromUser && computer.protection == SecretProtection.KEYSTORE && saved != null) {
                        val chars = withContext(Dispatchers.IO) { SecretStore.decrypt(saved) }
                        if (chars != null && chars.isNotEmpty()) {
                            autoRejected = true
                            autoWasBorrowed = false
                            autoWasUserTyped = false
                            return@provider chars
                        }
                        chars?.fill('\u0000')
                    }
                }
                if (autoRejected) {
                    autoRejected = false
                    userAttempts = when {
                        autoWasBorrowed -> 0
                        autoWasUserTyped -> 1
                        else -> 1 // a saved password counts as the first attempt
                    }
                    autoWasBorrowed = false
                    autoWasUserTyped = false
                }
                userAttempts++
                val attempt = userAttempts
                val failure = if (attempt > 1) wrongPassword else null
                val saved = computer.tunnelPasswordCipher
                val biometric = saved?.takeIf {
                    computer.protection == SecretProtection.BIOMETRIC && !biometricOffered
                }
                biometricOffered = true
                val (_, password) = askSshCredentials(
                    needsUsername = false,
                    username = username,
                    attempt = attempt,
                    previousFailure = failure,
                    biometricCipher = biometric,
                    hasSavedPassword = saved != null,
                )
                password
            }

            val privateKeyProvider: suspend () -> net.zzjin.luiginette.ssh.SshPrivateKey? = provider@{
                val name = keyName ?: return@provider null
                val cipher = withContext(Dispatchers.IO) {
                    net.zzjin.luiginette.library.SshStore(app).use { it.keyCipher(name) }
                } ?: return@provider null
                val secret = withContext(Dispatchers.IO) { SecretStore.decrypt(cipher) } ?: return@provider null
                val text = String(secret)
                secret.fill('\u0000')
                var passphrase: CharArray? = null
                var attempt = 1
                var triedCached = false
                var fromCache = false
                try {
                    while (true) {
                        if (!triedCached) {
                            triedCached = true
                            val cached = cachedSshKeyPassphrase(name)
                            if (cached != null && cached.isNotEmpty()) {
                                passphrase?.fill('\u0000')
                                passphrase = cached
                                fromCache = true
                            } else {
                                cached?.fill('\u0000')
                            }
                        }
                        try {
                            val parsed = withContext(Dispatchers.IO) {
                                net.zzjin.luiginette.ssh.SshKeys.parse(text, passphrase)
                            }
                            passphrase?.let { rememberSshKeyPassphrase(name, it) }
                            return@provider parsed
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: net.zzjin.luiginette.ssh.SshKeys.EncryptedKey) {
                            // Ask for the passphrase; the first ask is attempt 1.
                        } catch (_: net.zzjin.luiginette.ssh.SshKeys.WrongPassphrase) {
                            if (fromCache) {
                                forgetSshKeyPassphrase(name)
                            } else if (attempt < 3) {
                                attempt++
                            } else {
                                return@provider null
                            }
                        } catch (_: Exception) {
                            // A deleted or unusable key is simply not offered; password remains.
                            return@provider null
                        } finally {
                            fromCache = false
                            passphrase?.fill('\u0000')
                            passphrase = null
                        }
                        if (attempt > 3) return@provider null
                        val request = Prompt.KeyPassphrase(
                            keyName = name,
                            attempt = attempt,
                            answer = CompletableDeferred(),
                            fileLogin = fileLogin,
                        )
                        present(request)
                        val entered = request.answer.await() ?: return@provider null
                        passphrase = entered.toCharArray()
                    }
                    @Suppress("UNREACHABLE_CODE")
                    null
                } finally {
                    passphrase?.fill('\u0000')
                }
            }

            val hostKeyVerifier: suspend (net.zzjin.luiginette.ssh.SshHostKey) -> Boolean = { hostKey ->
                val stored = withContext(Dispatchers.IO) {
                    net.zzjin.luiginette.library.SshStore(app).use { it.hostKey(endpoint) }
                }
                if (stored != null && stored.algorithm == hostKey.algorithm &&
                    stored.blob.contentEquals(hostKey.blob)
                ) {
                    true
                } else {
                    val request = Prompt.HostKey(
                        endpoint = endpoint,
                        fingerprint = hostKey.fingerprint,
                        algorithm = hostKey.algorithm,
                        changed = stored != null,
                        answer = CompletableDeferred(),
                        previousFingerprint = stored?.fingerprint,
                        host = host,
                        port = computer.tunnelPort,
                        fileLogin = fileLogin,
                    )
                    present(request)
                    val reply = request.answer.await()
                    if (reply.accepted) {
                        if (reply.remember) {
                            withContext(Dispatchers.IO) {
                                net.zzjin.luiginette.library.SshStore(app).use { it.saveHostKey(endpoint, hostKey) }
                            }
                        }
                        true
                    } else {
                        false
                    }
                }
            }

            val rawSocket = openSshSocket(computer)
            tunnelSocketRef = rawSocket
            val session = net.zzjin.luiginette.ssh.SshSession(
                input = rawSocket.getInputStream(),
                output = rawSocket.getOutputStream(),
                username = username,
                hostKeyVerifier = hostKeyVerifier,
                passwordProvider = passwordProvider,
                keyboardInteractive = { prompts -> askInteractive("", "", prompts) },
                privateKeyProvider = privateKeyProvider,
                interactiveProvider = { title, instruction, prompts ->
                    askInteractive(title, instruction, prompts)
                },
            )
            try {
                session.connect()
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
            } catch (error: Throwable) {
                withContext(NonCancellable + Dispatchers.IO) {
                    ignoreError { session.close() }
                    ignoreError { rawSocket.close() }
                }
                throw error
            } finally {
                if (tunnelSocketRef === rawSocket) tunnelSocketRef = null
                presetChars?.fill('\u0000')
                presetChars = null
            }
            return session
        }

        @Volatile private var tunnelSocketRef: Socket? = null

        fun abortSshLogin() {
            tunnelSocketRef?.let { socket -> ignoreError { socket.close() } }
        }

        suspend fun openSshSocket(computer: Computer): Socket = connectSshSocket(computer)

        override fun sshAvailable(): Boolean = ownFiles != null || tunnelFiles != null

        override fun signInFiles() {
            if (active !== this || session.state.value.stage != Stage.LIVE || sshAvailable() || fileLoginBusy) return
            val login = desktopLogin
            val target = computer.fileTarget(login?.account.orEmpty())
            val preset = login?.takeIf { it.account == target.tunnelAccount }?.password?.copyOf()
            fileLoginError = null
            fileLoginBusy = true
            fileLogin = viewModelScope.launch {
                var opened: SshSession? = null
                try {
                    withContext(Dispatchers.IO) { opened = openSsh(target, preset) }
                    ensureActive()
                    if (active !== this@Attempt || session.state.value.stage != Stage.LIVE) return@launch
                    ownFiles = SshFileAccess(target, checkNotNull(opened), independent = true)
                    opened = null
                    sftpOpen(".")
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (fileLogin === coroutineContext[Job]) fileLoginError = sshError(error)
                } finally {
                    preset?.fill('\u0000')
                    if (fileLogin === coroutineContext[Job]) {
                        fileLoginBusy = false
                        prompt = null
                        fileLogin = null
                    }
                    withContext(NonCancellable + Dispatchers.IO) { opened?.close() }
                }
            }
        }

        fun cancelFileLogin() {
            fileLogin?.cancel()
            if (fileLoginBusy) abortSshLogin()
            fileLogin = null
            if (fileLoginBusy) prompt = null
            fileLoginBusy = false
            fileLoginError = null
        }

        override fun signOutFiles() {
            val hadOwnLogin = ownFiles != null || fileLoginBusy
            cancelFileLogin()
            if (hadOwnLogin) {
                stopSftpTransfers()
                sftpPath = null
                sftpEntries = emptyList()
            }
            val previous = ownFiles
            ownFiles = null
            if (previous != null) viewModelScope.launch(NonCancellable + Dispatchers.IO) { previous.close() }
        }

        fun endDesktopLogin() {
            listing?.cancel()
            desktopLogin?.close()
            desktopLogin = null
            cancelFileLogin()
            if (active === this && computer.tunnelEnabled) stopSftpTransfers()
        }

        private suspend fun sftp() = (ownFiles ?: tunnelFiles)?.sftp() ?: throw IOException("SSH file access is unavailable")

        private var listing: Job? = null

        override fun sftpOpen(path: String) {
            if (active !== this || !sshAvailable()) return
            listing?.cancel()
            listing = viewModelScope.launch {
                sftpBusy = true
                try {
                    val client = withContext(Dispatchers.IO) { sftp() }
                    val resolved = withContext(Dispatchers.IO) { client.realpath(path) }
                    val entries = withContext(Dispatchers.IO) { client.list(resolved) }
                    sftpPath = resolved
                    sftpEntries = net.zzjin.luiginette.desktop.sortSftpEntries(entries)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Toast.makeText(app, R.string.sftp_failed, Toast.LENGTH_LONG).show()
                } finally {
                    if (listing === coroutineContext[Job]) sftpBusy = false
                }
            }
        }

        override fun sftpParent() {
            val current = sftpPath ?: return
            val trimmed = current.trimEnd('/')
            val parent = if (trimmed.isEmpty() || trimmed == "/") "/" else trimmed.substringBeforeLast('/').ifEmpty { "/" }
            if (parent != current) sftpOpen(parent)
        }

        override fun sftpReload() {
            val current = sftpPath ?: return
            sftpOpen(current)
        }

        override fun sftpDownload(remotePath: String) {
            if (remotePath.isBlank()) return
            val item = transferQueue.enqueue(
                remotePath.substringAfterLast('/').ifBlank { "download" },
                net.zzjin.luiginette.transfer.TransferQueue.Direction.DOWNLOAD,
            )
            sftpWork[item.id] = SftpWork.Download(remotePath)
            pumpSftp()
        }

        override fun sftpUpload(uri: Uri, remoteDirectory: String) = sftpUpload(listOf(uri), remoteDirectory)

        override fun sftpUpload(uris: List<Uri>, remoteDirectory: String) {
            if (uris.isEmpty()) return
            val preparation = viewModelScope.launch {
                for (uri in uris) {
                    val directory = java.io.File(
                        java.io.File(app.cacheDir, "sftp-staging"),
                        "upload-" + java.util.UUID.randomUUID(),
                    )
                    val prepared = try {
                        withContext(Dispatchers.IO) { prepareSftpUpload(uri, directory) }
                    } catch (cancelled: CancellationException) {
                        deleteSftpStaging(directory)
                        throw cancelled
                    } catch (_: Exception) {
                        deleteSftpStaging(directory)
                        Toast.makeText(app, R.string.upload_failed, Toast.LENGTH_LONG).show()
                        continue
                    }
                    val item = transferQueue.enqueue(
                        prepared.name,
                        net.zzjin.luiginette.transfer.TransferQueue.Direction.UPLOAD,
                    )
                    sftpWork[item.id] = SftpWork.Upload(prepared.staged, prepared.size, remoteDirectory)
                    pumpSftp()
                }
            }
            sftpPreparations.add(preparation)
            preparation.invokeOnCompletion { sftpPreparations.remove(preparation) }
        }

        private fun prepareSftpUpload(uri: Uri, directory: java.io.File): PreparedSftpUpload {
            val (reportedName, _) = queryDocument(uri)
            val safeName = reportedName.substringAfterLast('/').substringAfterLast('\\')
                .ifBlank { "upload" }
                .let { if (it == "." || it == "..") "upload" else it }
            if (!directory.exists() && !directory.mkdirs()) throw IOException("Cannot create staging folder")
            try {
                val staged = java.io.File(directory, safeName)
                app.contentResolver.openInputStream(uri)?.use { input ->
                    staged.outputStream().use { output -> input.copyTo(output) }
                } ?: throw IOException("Cannot open document")
                return PreparedSftpUpload(reportedName.ifBlank { safeName }, staged, staged.length())
            } catch (error: Throwable) {
                deleteSftpStaging(directory)
                throw error
            }
        }

        private fun pumpSftp() {
            if (sftpRunner?.isActive == true) return
            sftpRunner = viewModelScope.launch {
                try {
                    while (true) {
                        val next = sftpWork.entries.firstOrNull { (id, _) ->
                            transferQueue.items.value.any {
                                it.id == id && it.state == net.zzjin.luiginette.transfer.TransferQueue.State.WAITING
                            }
                        } ?: break
                        val id = next.key
                        val work = next.value
                        val job = viewModelScope.launch {
                            try {
                                when (work) {
                                    is SftpWork.Upload -> runSftpUpload(id, work)
                                    is SftpWork.Download -> runSftpDownload(id, work)
                                }
                            } finally {
                                sftpWork.remove(id)
                                transferJobs.remove(id)
                            }
                        }
                        transferJobs[id] = job
                        job.join()
                    }
                } finally {
                    if (sftpRunner === coroutineContext[kotlinx.coroutines.Job]) sftpRunner = null
                }
            }
        }

        private suspend fun runSftpUpload(id: String, work: SftpWork.Upload) {
            transferQueue.start(id)
            try {
                withContext(Dispatchers.IO) {
                    val client = sftp()
                    val remotePath = work.remoteDirectory.trimEnd('/') + "/" + work.staged.name
                    work.staged.inputStream().use { input ->
                        client.upload(remotePath, input, work.size) { written ->
                            if (work.size > 0) transferQueue.progress(id, written.toDouble() / work.size)
                        }
                    }
                }
                transferQueue.complete(id)
                active?.takeIf { it.sftpPath == work.remoteDirectory }?.sftpOpen(work.remoteDirectory)
                Toast.makeText(app, R.string.upload_success, Toast.LENGTH_SHORT).show()
            } catch (cancelled: CancellationException) {
                transferQueue.cancel(id)
                throw cancelled
            } catch (error: Exception) {
                transferQueue.fail(id, error.message)
                Toast.makeText(app, R.string.upload_failed, Toast.LENGTH_LONG).show()
            } finally {
                deleteSftpStaging(work.staged.parentFile)
            }
        }

        private suspend fun runSftpDownload(id: String, work: SftpWork.Download) {
            transferQueue.start(id)
            val staging = java.io.File(
                java.io.File(app.cacheDir, "sftp-staging"),
                "download-" + java.util.UUID.randomUUID(),
            )
            try {
                if (!staging.exists() && !staging.mkdirs()) throw IOException("Cannot create staging folder")
                withContext(Dispatchers.IO) {
                    val client = sftp()
                    val total = try {
                        client.stat(work.remotePath).size
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                    val name = work.remotePath.substringAfterLast('/').ifBlank { "download" }
                    val file = java.io.File(staging, name)
                    file.outputStream().use { out ->
                        client.download(work.remotePath, out) { written ->
                            if (total != null && total > 0) {
                                transferQueue.progress(id, written.toDouble() / total)
                            }
                        }
                    }
                    coroutineContext.ensureActive()
                    DownloadStore.save(app, file)
                }
                transferQueue.complete(id)
                Toast.makeText(app, R.string.download_success, Toast.LENGTH_SHORT).show()
            } catch (cancelled: CancellationException) {
                transferQueue.cancel(id)
                throw cancelled
            } catch (error: Exception) {
                transferQueue.fail(id, error.message)
                Toast.makeText(app, R.string.download_failed, Toast.LENGTH_LONG).show()
            } finally {
                deleteSftpStaging(staging)
            }
        }

        private fun deleteSftpStaging(directory: java.io.File?) {
            if (directory == null) return
            directory.deleteRecursively()
        }

        private fun discardSftpWork(id: String) {
            val work = sftpWork.remove(id) ?: return
            if (work is SftpWork.Upload) deleteSftpStaging(work.staged.parentFile)
        }

        private fun queryDocument(uri: Uri): Pair<String, Long> {
            val columns = arrayOf(android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE)
            app.contentResolver.query(uri, columns, null, null)?.use { row ->
                require(row.moveToFirst()) { "Empty document" }
                val name = row.getString(row.getColumnIndexOrThrow(columns[0]))
                val sizeIndex = row.getColumnIndexOrThrow(columns[1])
                val size = if (row.isNull(sizeIndex)) -1L else row.getLong(sizeIndex)
                return name to size
            }
            throw IOException("Cannot read document")
        }

        private suspend fun present(request: Prompt) = withContext(Dispatchers.Main.immediate) {
            if (active !== this@Attempt) throw CancellationException()
            prompt = request
        }

        fun submit(request: Prompt.Credentials, login: Login) {
            if (active !== this || prompt !== request || !request.answer.trySend(login).isSuccess) login.close()
            if (prompt === request) prompt = null
        }

        fun acceptHostKey(request: Prompt.HostKey, accepted: Boolean, remember: Boolean = false) {
            if (active !== this || prompt !== request) return
            prompt = null
            request.answer.complete(HostKeyReply(accepted, accepted && remember))
        }

        fun submitKeyPassphrase(request: Prompt.KeyPassphrase, passphrase: String?) {
            if (active !== this || prompt !== request) return
            prompt = null
            request.answer.complete(passphrase)
        }

        fun submitKeyboardInteractive(request: Prompt.KeyboardInteractive, answers: List<String>) {
            if (active !== this || prompt !== request) return
            prompt = null
            request.answer.complete(answers)
        }

        fun select(request: Prompt.Select, choice: Choice) {
            if (active !== this || prompt !== request) return
            prompt = null
            request.answer.complete(choice)
        }

        override fun frame(frame: DesktopFrame) {
            image.update(frame.width, frame.height, frame.pixels, frame.dirty)
        }

        override fun clipboardContent(content: ClipboardContent?) {
            if (!effectiveClipboard() || content == null) return
            val repeat = content == lastRemoteClipboard
            lastRemoteClipboard = content
            // A repeated or echoed announcement must not replace newer local contents.
            if (repeat || content == lastSentClipboard) return
            viewModelScope.launch {
                if (active !== this@Attempt || !foreground.value || !focused || failure != null) return@launch
                try {
                    val manager = app.getSystemService(ClipboardManager::class.java) ?: return@launch
                    val clip = AndroidClipboard.write(content)
                    manager.setPrimaryClip(clip)
                    acknowledgeClipboard(clip)
                    lastAutoSentClipboard = content
                    lastSentClipboard = null
                } catch (_: SecurityException) {
                    // Clipboard access can be denied while the app is not in the foreground.
                }
            }
        }

        override fun touch(fingers: List<Finger>) = session.touch(fingers)
        override fun key(keysym: Int, down: Boolean) = session.key(keysym, down)
        override fun keyEvent(event: net.zzjin.luiginette.interaction.KeyEvent) = session.keyEvent(event)
        override fun pointer(x: Int, y: Int, mask: Int) = session.pointer(x, y, mask)
        override fun scroll(
            x: Int,
            y: Int,
            deltaX: Int,
            deltaY: Int,
            phase: Int,
            momentumPhase: Int,
            flags: Int,
        ) = session.scroll(x, y, deltaX, deltaY, phase, momentumPhase, flags)
        override fun gesture(kind: Int, x: Int, y: Int, value: Double, phase: Long, mask: Long) =
            session.gesture(kind, x, y, value, phase, mask)
        override fun text(text: String) = session.text(text)
        override var remoteDragFiles by mutableStateOf<List<String>?>(null)
        override var remoteDragPreview by mutableStateOf<ByteArray?>(null)
        override var dragPendingNames by mutableStateOf<List<String>?>(null)
        override var downloadProgress by mutableStateOf<Double?>(null)
        override val transferQueue get() = fileQueue
        private val transferJobs get() = fileJobs
        private var downloadJob: kotlinx.coroutines.Job? = null
        private var currentDownloadItemId: String? = null
        private val nativeDownloads = LinkedHashMap<String, String>()
        private val nativeStaging = java.util.concurrent.CopyOnWriteArraySet<java.io.File>()
        private var nativeDownloadRunner: Job? = null

        override fun remoteDrag(files: List<String>, previewPng: ByteArray?) {
            viewModelScope.launch(Dispatchers.Main) {
                if (active !== this@Attempt) return@launch
                remoteDragFiles = files.ifEmpty { null }
                remoteDragPreview = previewPng
            }
        }

        override fun takeRemoteDrag() = session.takeRemoteDrag()

        override fun downloadRemoteDrag() {
            val files = remoteDragFiles ?: return
            session.takeRemoteDrag()
            remoteDragFiles = null
            remoteDragPreview = null
            files.forEach { path -> fetchMacFile(path) }
        }

        override fun dismissRemoteDrag() {
            session.takeRemoteDrag()
            remoteDragFiles = null
            remoteDragPreview = null
        }

        override fun fetchMacFile(path: String) {
            if (path.isBlank()) return
            val item = transferQueue.enqueue(
                path.substringAfterLast('/').ifBlank { path },
                net.zzjin.luiginette.transfer.TransferQueue.Direction.DOWNLOAD,
            )
            nativeDownloads[item.id] = path
            pumpNativeDownloads()
        }

        private fun pumpNativeDownloads() {
            if (nativeDownloadRunner?.isActive == true) return
            nativeDownloadRunner = viewModelScope.launch {
                try {
                    while (true) {
                        val next = nativeDownloads.entries.firstOrNull { (id, _) ->
                            transferQueue.items.value.any {
                                it.id == id && it.state == net.zzjin.luiginette.transfer.TransferQueue.State.WAITING
                            }
                        } ?: break
                        val id = next.key
                        val path = next.value
                        val staging = java.io.File(
                            java.io.File(app.cacheDir, "mac-download-staging"),
                            "fetch-" + java.util.UUID.randomUUID(),
                        )
                        nativeStaging.add(staging)
                        currentDownloadItemId = id
                        downloadProgress = 0.0
                        val job = viewModelScope.launch {
                            try {
                                if (!staging.exists() && !staging.mkdirs()) {
                                    throw IOException("Cannot create staging folder")
                                }
                                transferQueue.start(id)
                                val top = withContext(Dispatchers.IO) {
                                    session.download(path, staging) { fraction ->
                                        downloadProgress = fraction
                                        transferQueue.progress(id, fraction)
                                    }
                                }
                                DownloadStore.save(app, top)
                                transferQueue.complete(id)
                                Toast.makeText(app, R.string.download_success, Toast.LENGTH_SHORT).show()
                            } catch (cancelled: CancellationException) {
                                transferQueue.cancel(id)
                                throw cancelled
                            } catch (error: Exception) {
                                transferQueue.fail(id, error.message)
                                Toast.makeText(app, R.string.download_failed, Toast.LENGTH_LONG).show()
                            } finally {
                                withContext(NonCancellable + Dispatchers.IO) {
                                    staging.deleteRecursively()
                                }
                                nativeStaging.remove(staging)
                                nativeDownloads.remove(id)
                                transferJobs.remove(id)
                                clearCurrentDownload(id)
                            }
                        }
                        transferJobs[id] = job
                        downloadJob = job
                        job.join()
                    }
                } finally {
                    if (nativeDownloadRunner === coroutineContext[Job]) nativeDownloadRunner = null
                    if (nativeDownloads.isEmpty()) clearCurrentDownload()
                }
            }
        }

        private fun clearCurrentDownload(id: String? = null) {
            if (id != null && currentDownloadItemId != id) return
            currentDownloadItemId = null
            downloadJob = null
            downloadProgress = null
        }

        /** Cancels the running and queued Mac downloads and removes their staging trees. */
        fun cancelNativeDownloads() {
            nativeDownloadRunner?.cancel()
            nativeDownloadRunner = null
            for (id in nativeDownloads.keys.toList()) {
                transferQueue.cancel(id)
                transferJobs.remove(id)?.cancel()
            }
            nativeDownloads.clear()
            currentDownloadItemId?.let { transferQueue.cancel(it) }
            downloadJob?.cancel()
            clearCurrentDownload()
            val staging = nativeStaging.toList()
            nativeStaging.clear()
            if (staging.isNotEmpty()) {
                thumbnails.launch(Dispatchers.IO) {
                    staging.forEach { it.deleteRecursively() }
                }
            }
        }

        override fun cancelDownload() = cancelNativeDownloads()

        override fun cancelTransfer(id: String) {
            transferQueue.cancel(id)
            val nativePath = nativeDownloads.remove(id)
            val job = transferJobs.remove(id)
            if (job != null) {
                job.cancel()
            } else if (nativePath == null) {
                discardSftpWork(id)
            }
            clearCurrentDownload(id)
        }

        /** Stops queued and running SFTP work, removing each staged copy; native transfers are untouched. */
        fun stopSftpTransfers() {
            listing?.cancel()
            listing = null
            sftpBusy = false
            val preparations = sftpPreparations.toList()
            sftpPreparations.clear()
            preparations.forEach { it.cancel() }
            for (id in sftpWork.keys.toList()) {
                transferQueue.cancel(id)
                val job = transferJobs.remove(id)
                if (job != null) job.cancel() else discardSftpWork(id)
            }
            sftpRunner?.cancel()
            sftpRunner = null
        }

        override fun clearCompletedTransfers() {
            transferQueue.clearCompleted()
        }

        override fun beginDragMode(names: List<String>) {
            dragPendingNames = names
        }

        override fun dropDragAt(x: Int, y: Int) {
            val names = dragPendingNames ?: return
            dragPendingNames = null
            viewModelScope.launch {
                val folder = try {
                    session.dragFilesIn(names, x, y)
                } catch (_: Exception) {
                    null
                }
                if (folder == null) {
                    Toast.makeText(app, R.string.drag_not_accepted, Toast.LENGTH_LONG).show()
                    return@launch
                }
                val uploaded = transfer.uploadToDirectory(folder)
                Toast.makeText(
                    app,
                    app.getString(if (uploaded) R.string.upload_success else R.string.upload_failed),
                    Toast.LENGTH_LONG,
                ).show()
            }
        }

        override fun sendClipboard(text: String) = sendClipboard(ClipboardContent(text))
        override fun sendClipboard(text: ClipboardContent) {
            if (!effectiveClipboard()) return
            lastAutoSentClipboard = text
            lastSentClipboard = text
            session.sendClipboard(text)
        }
        override fun fetchClipboard() {
            if (effectiveClipboard()) session.fetchClipboard()
        }

        /** A physical ⌘V, like Swift's Shortcut: the modifier carries its key code. */
        private fun sendPasteChord() {
            val command = Keys.Command
            val hid = HidKeyCodes.V
            val letter = 'v'.code
            val modifiers = KeyModifiers.LeftCommand
            session.keyEvent(KeyEvent(command, down = true, key = HidKeyCodes.LEFT_COMMAND))
            session.keyEvent(
                KeyEvent(
                    letter, down = true, key = hid, characters = "v",
                    charactersIgnoringModifiers = "v", modifiers = modifiers,
                ),
            )
            session.keyEvent(
                KeyEvent(
                    letter, down = false, key = hid, characters = "v",
                    charactersIgnoringModifiers = "v", modifiers = modifiers,
                ),
            )
            session.keyEvent(KeyEvent(command, down = false, key = HidKeyCodes.LEFT_COMMAND))
        }

        override fun pasteClipboard() {
            viewModelScope.launch {
                if (active !== this@Attempt) return@launch
                val clip = readPrimaryClip()
                val content = AndroidClipboard.read(clip, allowSensitive = true)
                if (content == null || (content.text.isEmpty() && content.html.isNullOrEmpty())) {
                    pasteMessageState = R.string.desk_no_text
                    return@launch
                }
                if (effectiveClipboard() &&
                    net.zzjin.luiginette.clipboard.MacClipboard.canSend(content)
                ) {
                    // Like Swift's sendPasted: acknowledge the dot and press ⌘V only after
                    // the pasteboard message is on the wire. The clipboard itself stays.
                    if (!session.sendClipboardAwait(content)) return@launch
                    lastAutoSentClipboard = content
                    lastSentClipboard = content
                    acknowledgeClipboard(clip)
                    sendPasteChord()
                } else if (content.text.isNotEmpty() && content.text.length <= 4096) {
                    session.text(content.text)
                    acknowledgeClipboard(clip)
                } else {
                    val error = when {
                        effectiveClipboard() && !net.zzjin.luiginette.clipboard.MacClipboard.canSend(content) ->
                            R.string.desk_clipboard_size
                        content.text.length > 4096 -> R.string.desk_too_long
                        else -> R.string.desk_no_text
                    }
                    pasteMessageState = error
                }
            }
        }
        override fun typePassword(secret: String, sendReturn: Boolean) {
            val state = session.state.value
            if (secret.isEmpty() || state.readOnly || !state.inputReady) return
            session.releaseInput()
            var index = 0
            while (index < secret.length) {
                val end = minOf(index + 4096, secret.length)
                session.text(secret.substring(index, end))
                index = end
            }
            if (sendReturn) {
                session.key(net.zzjin.luiginette.interaction.Keys.Return, true)
                session.key(net.zzjin.luiginette.interaction.Keys.Return, false)
            }
        }
        override val canTypeLoginPassword: Boolean
            get() = desktopLogin?.password?.isNotEmpty() == true &&
                !session.state.value.readOnly && session.state.value.inputReady
        override fun typeLoginPassword(sendReturn: Boolean) {
            val pwd = desktopLogin?.password?.takeIf { it.isNotEmpty() } ?: return
            typePassword(String(pwd), sendReturn)
        }
        override fun releaseInput() {
            session.releaseInput()
        }
        override fun disconnect() { if (active === this) stop() }

    }
}
