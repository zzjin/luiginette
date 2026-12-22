// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette

import android.app.Application
import dev.luiginette.clipboard.ClipboardContent
import android.content.ClipboardManager
import android.widget.Toast
import android.net.Uri
import android.view.Surface
import dev.luiginette.media.MediaPicture
import dev.luiginette.media.AudioOutput
import dev.luiginette.display.CursorState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.luiginette.desktop.DesktopActions
import dev.luiginette.desktop.DesktopImage
import dev.luiginette.display.DesktopFrame
import dev.luiginette.library.Computer
import dev.luiginette.library.QualityMode
import dev.luiginette.library.SecretProtection
import dev.luiginette.library.SecretStore
import dev.luiginette.library.markConnected
import dev.luiginette.session.Choice
import dev.luiginette.session.Failure
import dev.luiginette.session.Finger
import dev.luiginette.session.Login
import dev.luiginette.session.SessionException
import dev.luiginette.session.SessionObserver
import dev.luiginette.session.Stage
import dev.luiginette.session.StandardSession
import dev.luiginette.session.Timing
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull



internal sealed interface Prompt {
    class Credentials(
        val answer: Channel<Login>,
        /** Stored cipher when the password must be unlocked with biometrics before use. */
        val biometricCipher: String? = null,
        val hasSavedPassword: Boolean = false,
        /** Account prefill override (SSH tunnel account); empty means the computer's account. */
        val account: String = "",
        val ssh: Boolean = false,
    ) : Prompt
    class Select(val choices: Set<Choice>, val answer: CompletableDeferred<Choice>, val consoleUser: String = "") : Prompt
    class HostKey(
        val endpoint: String,
        val fingerprint: String,
        val algorithm: String,
        val changed: Boolean,
        val answer: CompletableDeferred<Boolean>,
    ) : Prompt
    class KeyboardInteractive(
        val prompts: List<dev.luiginette.ssh.SshPrompt>,
        val answer: CompletableDeferred<List<String>>,
    ) : Prompt
}

/** Retained across configuration changes. No session data goes through SavedStateHandle. */
internal class ConnectionModel(private val app: Application) : AndroidViewModel(app) {
    private val timing = Timing()
    private val foreground = MutableStateFlow(true)
    private var focused = true
    private var running: Job? = null
    private var retry: Job? = null
    var active by mutableStateOf<Attempt?>(null)
        private set

    fun connect(computer: Computer) {
        if (active == null) start(computer, 0)
    }

    private fun start(computer: Computer, retries: Int, standardOnly: Boolean = false) {
        val attempt = Attempt(computer, standardOnly)
        active = attempt
        running = viewModelScope.launch {
            // Apple Screen Sharing only: a server that is not a Mac fails with its reason.
            val reason = try { runOnce(attempt, computer) } finally { attempt.closeMedia() }
            if (reason == null) return@launch
            if (active !== attempt) return@launch
            attempt.transfer.stop()
            attempt.prompt = null
            val wasLive = attempt.session.state.value.stage == Stage.LIVE
            val transient = reason == Failure.NETWORK || reason == Failure.TIMEOUT
            // A DNS-SD grant must be re-resolved via the library, never retried against a stale IP.
            if (transient && computer.network == null && (wasLive || retries > 0) && retries < 4) {
                attempt.reconnecting = true
                retry = viewModelScope.launch {
                    foreground.first { it }
                    delay(1000L shl retries)
                    foreground.first { it }
                    if (active === attempt) {
                        attempt.image.clear()
                        start(computer, retries + 1, standardOnly)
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
        val ssh = attempt.establishTunnel(computer)
        try {
            val targetHost = if (computer.tunnelServerHost == computer.host) "127.0.0.1" else computer.host
            val channel = ssh.openDirectTcpip(targetHost, computer.port)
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
            ssh.close()
            attempt.tunnelSession = null
            attempt.sftpClient = null
        }
    }

    fun visible(value: Boolean) {
        foreground.value = value
        val current = active ?: return
        current.session.setVisible(value)
        current.onVisibilityChanged(value)
    }

    fun focus(value: Boolean) {
        focused = value
        if (!value) active?.releaseInput()
    }

    fun stop() {
        val old = active ?: return
        active = null
        retry?.cancel()
        old.transfer.stop()
        val job = running ?: return
        running = null
        old.session.disconnect()
        old.tunnelSession?.close()
        old.tunnelSession = null
        old.sftpClient = null
        if (old.session.state.value.stage != Stage.LIVE) job.cancel()
        viewModelScope.launch {
            if (withTimeoutOrNull(timing.closeMs) { job.join() } == null) job.cancel()
            withContext(Dispatchers.Default) { old.image.clear() }
        }
    }

    inner class Attempt(val computer: Computer, private val standardOnly: Boolean = false) : SessionObserver, DesktopActions {
        val image = DesktopImage()
        val session = StandardSession(
            this, computer.readOnly,
            maxPixels = minOf(16_000_000L, Runtime.getRuntime().maxMemory() / 16).toInt(), timing = timing,
            initialAdaptive = computer.quality == QualityMode.ADAPTIVE,
        )
        override var preferences: SessionPreferences = SessionPreferences.load(app)
            private set

        /** Effective clipboard sharing: the computer switch and the app-wide mode. */
        fun effectiveClipboard(): Boolean =
            computer.clipboardEnabled && preferences.clipboardMode != ClipboardMode.OFF

        /** Sound is played only when the saved choice allows it (High Performance only). */
        var mutedState by mutableStateOf(preferences.audioMutedByDefault)

        private var lastAutoSentClipboard: ClipboardContent? = null

        init {
            viewModelScope.launch {
                while (true) {
                    delay(1500)
                    if (active !== this@Attempt) break
                    if (preferences.clipboardMode != ClipboardMode.AUTOMATIC || !effectiveClipboard()) continue
                    if (session.state.value.stage != Stage.LIVE || !foreground.value || !focused) continue
                    val text = try {
                        val manager = app.getSystemService(ClipboardManager::class.java)
                        AndroidClipboard.read(manager?.primaryClip)
                    } catch (_: SecurityException) {
                        null
                    }
                    if (text != null && text != lastAutoSentClipboard && dev.luiginette.clipboard.MacClipboard.canSend(text)) {
                        lastAutoSentClipboard = text
                        session.sendClipboard(text)
                    }
                }
            }
        }
        val transfer = DocumentUpload(app, session, viewModelScope)
        override val options: kotlinx.coroutines.flow.StateFlow<dev.luiginette.session.SessionState>
            get() = session.state
        override fun quality(adaptive: Boolean) = session.quality(adaptive)
        private val hp = HighPerformanceSession(app, viewModelScope, computer, session) {
            // Respect explicit High Performance choice like Swift's ConnectionLadder: do not
            // silently downgrade to Standard when the user explicitly required High Performance.
            if (active === this && !reconnecting) {
                if (computer.effectiveMode == dev.luiginette.library.ConnectionMode.HIGH_PERFORMANCE) {
                    session.disconnect()
                    failure = Failure.NETWORK
                    image.clear()
                    return@HighPerformanceSession
                }
                reconnecting = true
                val previous = running
                transfer.stop()
                session.disconnect()
                retry = viewModelScope.launch {
                    if (withTimeoutOrNull(timing.closeMs) { previous?.join() } == null) previous?.cancel()
                    foreground.first { it }
                    if (active === this@Attempt) {
                        image.clear()
                        start(computer, 0, standardOnly = true)
                    }
                }
            }
        }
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
                runCatching {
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
                runCatching { app.unregisterReceiver(noisyReceiver) }
                noisyReceiverRegistered = false
            }
            if (audioFocusHeld) {
                runCatching { audioManager?.abandonAudioFocusRequest(audioFocusRequest) }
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
            if (preferences.clipboardMode == ClipboardMode.AUTOMATIC && effectiveClipboard() &&
                foreground.value && focused
            ) {
                session.fetchClipboard()
            }
        }

        fun closeMedia() {
            hp.close()
            audioOutput?.close()
            audioOutput = null
            releaseAudioFocus()
        }
        override fun startHighPerformance(width: Int, height: Int, scale: Int) =
            hp.start(width, height, scale, matchRemoteDisplays = computer.displayKind == dev.luiginette.library.DisplayKind.REMOTE_DISPLAYS)
        override fun resizeHighPerformance(width: Int, height: Int, scale: Int) = hp.resize(width, height, scale)
        override fun stopHighPerformance() {
            hp.stop()
            releaseAudioFocus()
        }
        override fun hdrEnabled() = hp.hdr
        override fun setHdrEnabled(enabled: Boolean) { hp.hdr = enabled }
        override fun attachVideoSurface(surface: Surface, width: Int, height: Int) = hp.displays[0].attach(surface)
        override fun detachVideoSurface(surface: Surface) = hp.displays[0].detach(surface)
        override fun attachSecondVideoSurface(surface: Surface, width: Int, height: Int) = hp.displays[1].attach(surface)
        override fun detachSecondVideoSurface(surface: Surface) = hp.displays[1].detach(surface)
        override fun selectDisplay(id: Int?) = session.selectDisplay(id)
        // Like the reference ladder, automatic means High Performance first, Standard as the
        // fallback (supporting both Fit This Device and Remote Displays).
        override fun shouldAutoHighPerformance(): Boolean =
            !standardOnly && !computer.tunnelEnabled && computer.effectiveMode != dev.luiginette.library.ConnectionMode.STANDARD
        override fun setControlMode(mode: dev.luiginette.session.ControlMode) = session.setControlMode(mode)
        override fun setCurtained(curtained: Boolean, note: String) =
            session.setCurtained(curtained, note.ifEmpty { curtainNote() })
        override fun performShortcut(id: String) {
            val shortcut = dev.luiginette.interaction.ShortcutCatalog.byId(id) ?: return
            shortcut.strokes.forEach { stroke ->
                stroke.forEach { keysym -> key(keysym, true) }
                stroke.reversed().forEach { keysym -> key(keysym, false) }
            }
        }
        override fun setAudioMuted(muted: Boolean) {
            mutedState = muted
            if (muted) {
                audioOutput?.stop()
                releaseAudioFocus()
            }
            val updated = preferences.copy(audioMutedByDefault = muted)
            preferences = updated
            updated.save(app)
        }
        override fun hpScale(): Int = if (computer.prefersRetina) 2 else 1
        override fun audioEnabled(): Boolean = computer.audioEnabled
        override fun isAudioMuted(): Boolean = mutedState
        private fun curtainNote() = app.getString(R.string.curtain_note)
        override fun selectedDocument(uri: Uri) {
            if (active === this) transfer.choose(uri)
        }
        override fun cursor(state: CursorState) = image.cursor(state)
        override fun mediaPicture(picture: MediaPicture) = hp.displays[0].submit(picture)
        override fun mediaSecondPicture(picture: MediaPicture) = hp.displays[1].submit(picture)
        override fun mediaAudio(packet: dev.luiginette.media.AacEldPacket) {
            if (!computer.audioEnabled || mutedState || !foreground.value) return
            if (!acquireAudioFocus()) return
            if (audioOutput == null) {
                audioOutput = AudioOutput().apply {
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
        override fun mediaState(state: dev.luiginette.session.HighPerformanceController.State) {
            viewModelScope.launch(Dispatchers.Main) {
                if (active !== this@Attempt) return@launch
                // A failed negotiation must never leave the black media surface up with
                // no way back: drop back to the Standard picture.
                if (state == dev.luiginette.session.HighPerformanceController.State.FAILED) {
                    hp.stop()
                }
                if (state == dev.luiginette.session.HighPerformanceController.State.STARTED) hp.ready()
                val message = when (state) {
                    dev.luiginette.session.HighPerformanceController.State.WAITING_PORTS -> R.string.hp_negotiating
                    dev.luiginette.session.HighPerformanceController.State.STARTED -> R.string.hp_live
                    dev.luiginette.session.HighPerformanceController.State.FAILED -> {
                        val current = session.state.value
                        when {
                            current.mediaFailure is dev.luiginette.media.MediaFailure.HeldByAnotherViewer -> R.string.hp_busy
                            current.mediaBindError == dev.luiginette.session.HighPerformanceController.BindError.PORT_IN_USE -> R.string.hp_port_in_use
                            current.mediaBindError == dev.luiginette.session.HighPerformanceController.BindError.LOCAL_NETWORK_DENIED -> R.string.hp_local_network_denied
                            else -> R.string.hp_failed
                        }
                    }
                    else -> null
                }
                if (message != null && foreground.value) {
                    Toast.makeText(app, message, Toast.LENGTH_SHORT).show()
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
        private var first = true
        private var audioOutput: AudioOutput? = null

        override suspend fun login(): Login {
            // A Keystore-saved password signs in without a prompt. A biometric-locked one is
            // offered on the credentials screen, where the system prompt can unlock it.
            val stored = computer.passwordCipher
            if (computer.protection == SecretProtection.KEYSTORE && stored != null) {
                val chars = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    SecretStore.decrypt(stored)
                }
                if (chars != null) return Login(computer.account, chars)
            }
            val channel = Channel<Login>(1, onUndeliveredElement = Login::close)
            val request = Prompt.Credentials(
                channel,
                biometricCipher = stored?.takeIf { computer.protection == SecretProtection.BIOMETRIC },
                hasSavedPassword = stored != null,
            )
            return try {
                present(request)
                channel.receive()
            } finally {
                channel.cancel()
            }
        }

        override suspend fun choose(choices: Set<Choice>): Choice =
            choose(dev.luiginette.session.SelectOffer(choices))

        override suspend fun choose(offer: dev.luiginette.session.SelectOffer): Choice {
            val request = Prompt.Select(offer.choices, CompletableDeferred(), offer.consoleUser)
            present(request)
            return request.answer.await()
        }

        /** The live SSH session for the tunnel (and SFTP browsing), or null when not tunnelled. */
        var tunnelSession: dev.luiginette.ssh.SshSession? = null
        var sftpClient: dev.luiginette.ssh.SftpClient? = null
        override var sftpPath by mutableStateOf<String?>(null)
        override var sftpEntries by mutableStateOf<List<dev.luiginette.ssh.SftpEntry>>(emptyList())
        override var sftpBusy by mutableStateOf(false)

        suspend fun establishTunnel(computer: Computer): dev.luiginette.ssh.SshSession {
            val endpoint = "${computer.tunnelServerHost}:${computer.tunnelPort}"
            val store = dev.luiginette.library.SshStore(app)
            val keys = listOfNotNull(computer.tunnelKeyName?.let { name ->
                val cipher = withContext(Dispatchers.IO) { store.keyCipher(name) } ?: return@let null
                val text = withContext(Dispatchers.IO) { dev.luiginette.library.SecretStore.decrypt(cipher) }
                    ?: throw IOException("Saved SSH key cannot be unlocked")
                try {
                    dev.luiginette.ssh.SshKeys.parse(String(text))
                } catch (error: Exception) {
                    throw IOException("Saved SSH key is unusable: ${error.message}")
                } finally {
                    text.fill('\u0000')
                }
            })
            var savedPasswordUsed = false
            val rawSocket = Socket().apply {
                val address = computer.network?.getByName(computer.tunnelServerHost)
                    ?: InetAddress.getByName(computer.tunnelServerHost)
                connect(InetSocketAddress(address, computer.tunnelPort), 30_000)
                tcpNoDelay = true
            }
            tunnelSocketRef = rawSocket
            val session = dev.luiginette.ssh.SshSession(
                input = rawSocket.getInputStream(),
                output = rawSocket.getOutputStream(),
                username = computer.tunnelAccount,
                hostKeyVerifier = { hostKey ->
                    val stored = withContext(Dispatchers.IO) { store.hostKey(endpoint) }
                    when {
                        stored != null && stored.algorithm == hostKey.algorithm &&
                            stored.blob.contentEquals(hostKey.blob) -> true
                        else -> {
                            val request = Prompt.HostKey(
                                endpoint, hostKey.fingerprint, hostKey.algorithm,
                                changed = stored != null,
                                answer = CompletableDeferred(),
                            )
                            present(request)
                            val accepted = request.answer.await()
                            if (accepted) {
                                withContext(Dispatchers.IO) { store.saveHostKey(endpoint, hostKey) }
                            }
                            accepted
                        }
                    }
                },
                passwordProvider = {
                    val stored = computer.tunnelPasswordCipher
                    if (!savedPasswordUsed && computer.protection == SecretProtection.KEYSTORE && stored != null) {
                        savedPasswordUsed = true
                        withContext(Dispatchers.IO) { dev.luiginette.library.SecretStore.decrypt(stored) }
                    } else {
                        val channel = Channel<Login>(1, onUndeliveredElement = Login::close)
                        val request = Prompt.Credentials(
                            channel,
                            biometricCipher = stored?.takeIf {
                                computer.protection == SecretProtection.BIOMETRIC && !savedPasswordUsed
                            },
                            hasSavedPassword = stored != null,
                            account = computer.tunnelAccount,
                            ssh = true,
                        )
                        savedPasswordUsed = true
                        present(request)
                        try {
                            channel.receive().let { login ->
                                val password = login.password.copyOf()
                                login.close()
                                password
                            }
                        } finally {
                            channel.cancel()
                        }
                    }
                },
                keyboardInteractive = { prompts ->
                    val request = Prompt.KeyboardInteractive(prompts, CompletableDeferred())
                    present(request)
                    request.answer.await()
                },
                privateKeys = keys,
            )
            tunnelSession = session
            session.connect()
            return session
        }

        private var tunnelSocketRef: Socket? = null

        override fun sshAvailable(): Boolean = tunnelSession != null

        private suspend fun sftp(): dev.luiginette.ssh.SftpClient {
            val ssh = tunnelSession ?: throw IOException("SSH tunnel is not available")
            sftpClient?.let { return it }
            val channel = ssh.openSessionSubsystem("sftp")
            val client = dev.luiginette.ssh.SftpClient(channel)
            sftpClient = client
            return client
        }

        override fun sftpOpen(path: String) {
            viewModelScope.launch {
                sftpBusy = true
                try {
                    val client = withContext(Dispatchers.IO) { sftp() }
                    val resolved = withContext(Dispatchers.IO) { client.realpath(path) }
                    val entries = withContext(Dispatchers.IO) { client.list(resolved) }
                    sftpPath = resolved
                    sftpEntries = entries
                } catch (error: Exception) {
                    Toast.makeText(app, R.string.sftp_failed, Toast.LENGTH_LONG).show()
                } finally {
                    sftpBusy = false
                }
            }
        }

        override fun sftpParent() {
            val current = sftpPath ?: return
            val trimmed = current.trimEnd('/')
            val parent = if (trimmed.isEmpty() || trimmed == "/") "/" else trimmed.substringBeforeLast('/').ifEmpty { "/" }
            if (parent != current) sftpOpen(parent)
        }

        override fun sftpDownload(remotePath: String) {
            viewModelScope.launch {
                sftpBusy = true
                try {
                    val client = withContext(Dispatchers.IO) { sftp() }
                    val staging = java.io.File(downloadsDir, "sftp-${System.nanoTime()}").apply { mkdirs() }
                    val saved = withContext(Dispatchers.IO) {
                        val file = java.io.File(staging, remotePath.substringAfterLast('/').ifBlank { "download" })
                        file.outputStream().use { out -> client.download(remotePath, out) }
                        val destination = uniqueDownloadFile(file.name)
                        if (!file.renameTo(destination)) {
                            file.copyTo(destination, overwrite = true)
                            file.delete()
                        }
                        destination
                    }
                    completedDownloads = downloadsDir.listFiles()?.sortedBy { it.name } ?: emptyList()
                    Toast.makeText(app, R.string.download_success, Toast.LENGTH_SHORT).show()
                } catch (_: Exception) {
                    Toast.makeText(app, R.string.download_failed, Toast.LENGTH_LONG).show()
                } finally {
                    sftpBusy = false
                }
            }
        }

        override fun sftpUpload(uri: Uri, remoteDirectory: String) {
            viewModelScope.launch {
                sftpBusy = true
                try {
                    val client = withContext(Dispatchers.IO) { sftp() }
                    withContext(Dispatchers.IO) {
                        val nameAndSize = queryDocument(uri)
                        app.contentResolver.openInputStream(uri)?.use { input ->
                            client.upload(
                                remoteDirectory.trimEnd('/') + "/" + nameAndSize.first,
                                input,
                                nameAndSize.second,
                            )
                        } ?: throw IOException("Cannot open document")
                    }
                    sftpOpen(remoteDirectory)
                    Toast.makeText(app, R.string.upload_success, Toast.LENGTH_SHORT).show()
                } catch (_: Exception) {
                    Toast.makeText(app, R.string.upload_failed, Toast.LENGTH_LONG).show()
                } finally {
                    sftpBusy = false
                }
            }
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

        fun acceptHostKey(request: Prompt.HostKey, accepted: Boolean) {
            if (active !== this || prompt !== request) return
            prompt = null
            request.answer.complete(accepted)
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
            image.update(frame.width, frame.height, frame.pixels)
            if (first) {
                first = false
                viewModelScope.launch {
                    if (active === this@Attempt) withContext(Dispatchers.IO) {
                        markConnected(app, computer.copy(network = null), "STANDARD")
                    }
                }
            }
        }

        override fun clipboardContent(content: ClipboardContent?) {
            if (!effectiveClipboard()) return
            if (content != null) lastAutoSentClipboard = content
            viewModelScope.launch {
                if (active !== this@Attempt || !foreground.value || !focused || failure != null) return@launch
                val copied = try {
                    val manager = app.getSystemService(ClipboardManager::class.java)
                    if (content != null && manager != null) {
                        manager.setPrimaryClip(AndroidClipboard.write(content))
                        true
                    } else false
                } catch (_: SecurityException) { false }
                if (!copied) Toast.makeText(app, R.string.no_clipboard_text, Toast.LENGTH_SHORT).show()
            }
        }

        override fun touch(fingers: List<Finger>) = session.touch(fingers)
        override fun key(keysym: Int, down: Boolean) = session.key(keysym, down)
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
        override var completedDownloads by mutableStateOf<List<java.io.File>>(emptyList())
        override var downloadProgress by mutableStateOf<Double?>(null)
        override val transferQueue = dev.luiginette.transfer.TransferQueue()
        private val transferJobs = mutableMapOf<String, kotlinx.coroutines.Job>()
        private var downloadJob: kotlinx.coroutines.Job? = null
        private var currentDownloadItemId: String? = null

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
            downloadJob?.cancel()
            val item = transferQueue.enqueue(
                path.substringAfterLast('/').ifBlank { path },
                dev.luiginette.transfer.TransferQueue.Direction.DOWNLOAD,
            )
            currentDownloadItemId = item.id
            val job = viewModelScope.launch {
                transferQueue.start(item.id)
                downloadProgress = 0.0
                try {
                    val top = withContext(Dispatchers.IO) {
                        session.download(path, downloadsDir) { fraction ->
                            downloadProgress = fraction
                            transferQueue.progress(item.id, fraction)
                        }
                    }
                    val saved = withContext(Dispatchers.IO) {
                        val destination = uniqueDownloadFile(top.name)
                        if (!top.renameTo(destination)) {
                            top.copyTo(destination, overwrite = true)
                            top.deleteRecursively()
                        }
                        completedDownloads = downloadsDir.listFiles()?.sortedBy { it.name } ?: emptyList()
                        destination
                    }
                    transferQueue.complete(item.id, saved)
                    Toast.makeText(app, R.string.download_success, Toast.LENGTH_SHORT).show()
                } catch (_: kotlinx.coroutines.CancellationException) {
                    transferQueue.cancel(item.id)
                } catch (error: Exception) {
                    transferQueue.fail(item.id, error.message)
                    Toast.makeText(app, R.string.download_failed, Toast.LENGTH_LONG).show()
                } finally {
                    transferJobs.remove(item.id)
                    if (currentDownloadItemId == item.id) {
                        currentDownloadItemId = null
                        downloadProgress = null
                        downloadJob = null
                    }
                }
            }
            transferJobs[item.id] = job
            downloadJob = job
        }

        override fun cancelDownload() {
            currentDownloadItemId?.let { transferQueue.cancel(it) }
            downloadJob?.cancel()
            downloadJob = null
            currentDownloadItemId = null
            downloadProgress = null
        }

        override fun cancelTransfer(id: String) {
            transferQueue.cancel(id)
            transferJobs.remove(id)?.cancel()
            if (currentDownloadItemId == id) {
                currentDownloadItemId = null
                downloadJob = null
                downloadProgress = null
            }
        }

        override fun clearCompletedTransfers() {
            transferQueue.clearCompleted()
        }

        override fun deleteDownload(file: java.io.File) {
            viewModelScope.launch(Dispatchers.IO) {
                val root = downloadsDir.canonicalFile
                val target = file.canonicalFile
                if (target.parentFile == root) {
                    target.deleteRecursively()
                    completedDownloads = downloadsDir.listFiles()?.sortedBy { it.name } ?: emptyList()
                }
            }
        }

        private fun uniqueDownloadFile(name: String): java.io.File {
            val safe = name.substringAfterLast('/').ifBlank { "download" }
            var candidate = java.io.File(downloadsDir, safe)
            var counter = 1
            while (candidate.exists()) {
                val dot = safe.lastIndexOf('.')
                val stem = if (dot > 0) safe.substring(0, dot) else safe
                val ext = if (dot > 0) safe.substring(dot) else ""
                candidate = java.io.File(downloadsDir, "$stem ($counter)$ext")
                counter += 1
            }
            return candidate
        }

        override fun refreshDownloads() {
            viewModelScope.launch(Dispatchers.IO) {
                completedDownloads = downloadsDir.listFiles()?.sortedBy { it.name } ?: emptyList()
            }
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

        val downloadsDir: java.io.File = java.io.File(app.cacheDir, "mac-downloads").apply { mkdirs() }

        override fun sendClipboard(text: String) = sendClipboard(ClipboardContent(text))
        override fun sendClipboard(text: ClipboardContent) {
            if (!effectiveClipboard()) return
            lastAutoSentClipboard = text
            session.sendClipboard(text)
        }
        override fun fetchClipboard() {
            if (effectiveClipboard()) session.fetchClipboard()
        }
        override fun releaseInput() {
            session.releaseInput()
        }
        override fun disconnect() { if (active === this) stop() }

    }
}
