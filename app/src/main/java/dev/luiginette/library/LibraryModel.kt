// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette.library

import android.app.Application
import android.database.sqlite.SQLiteException
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.net.UnknownHostException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal data class Draft(
    val base: SavedComputer,
    val isNew: Boolean,
    val name: String = base.computer.name,
    val host: String = base.computer.host,
    val port: String = base.computer.port.toString(),
    val account: String = base.computer.account,
    val readOnly: Boolean = base.computer.readOnly,
    val mode: ConnectionMode = base.computer.mode,
    val quality: QualityMode = base.computer.quality,
    val displayKind: DisplayKind = base.computer.displayKind,
    val prefersRetina: Boolean = base.computer.prefersRetina,
    val hdrEnabled: Boolean = base.computer.hdrEnabled,
    val secondaryDisplay: Boolean = base.computer.secondaryDisplay,
    val audioEnabled: Boolean = base.computer.audioEnabled,
    val clipboardEnabled: Boolean = base.computer.clipboardEnabled,
    val protection: SecretProtection = base.computer.protection,
    /** Typed replacement password. Blank means keep the saved one (or ask at connect time). */
    val password: String = "",
    val tunnelEnabled: Boolean = base.computer.tunnelEnabled,
    val tunnelHost: String = base.computer.tunnelHost,
    val tunnelPort: String = base.computer.tunnelPort.toString(),
    val tunnelUsername: String = base.computer.tunnelUsername,
    val tunnelPassword: String = "",
    val tunnelKeyName: String? = base.computer.tunnelKeyName,
) {
    val endpoint = Endpoint.parse(host)
    val validPort = port.isEmpty() || Endpoint.parsePort(port) != null
    val validTunnelPort = tunnelPort.isEmpty() || Endpoint.parsePort(tunnelPort) != null
    val changed: Boolean get() = password.isNotEmpty() || tunnelPassword.isNotEmpty() ||
        (result()?.let { it.computer != base.computer } ?: (this != Draft(base, isNew)))

    /** Effective connection mode after the tunnel restriction (a tunnel carries no HP media). */
    val effectiveMode: ConnectionMode get() = if (tunnelEnabled) ConnectionMode.STANDARD else mode

    fun splitAddress(): Draft {
        val address = endpoint ?: return this
        return copy(
            host = address.host,
            port = address.port?.toString() ?: port,
            account = account.ifBlank { address.account.orEmpty() },
        )
    }

    fun result(): SavedComputer? {
        if (endpoint == null || !validPort) return null
        val parsed = splitAddress()
        val updated = base.computer.copy(
            name = name.trim(), host = parsed.host, port = parsed.port.toIntOrNull() ?: Endpoint.DEFAULT_PORT,
            account = parsed.account.trim(), readOnly = readOnly, network = null,
            mode = mode, quality = quality, displayKind = displayKind, prefersRetina = prefersRetina,
            hdrEnabled = hdrEnabled,
            secondaryDisplay = secondaryDisplay, audioEnabled = audioEnabled, clipboardEnabled = clipboardEnabled,
            protection = protection, tunnelEnabled = tunnelEnabled, tunnelHost = tunnelHost.trim(),
            tunnelPort = tunnelPort.toIntOrNull() ?: 22, tunnelUsername = tunnelUsername.trim(),
            tunnelKeyName = tunnelKeyName,
        )
        val sameTarget = updated.host == base.computer.host && updated.port == base.computer.port
        return SavedComputer(updated, base.service.takeIf { sameTarget })
    }
}

internal sealed interface Prompt {
    data class Delete(val record: SavedComputer) : Prompt
    data class Access(val computer: Computer?) : Prompt
    data class Choose(val record: SavedComputer, val services: List<Service>) : Prompt
    data object Discard : Prompt
    data object Denied : Prompt
    data object Reselect : Prompt
    data object Unavailable : Prompt
    data object Storage : Prompt
    data object Help : Prompt
    data object SshManage : Prompt
    data object Settings : Prompt
}

/** The library owns its foreground subscriptions, but never holds an activity or a session. */
internal class LibraryModel(private val app: Application) : AndroidViewModel(app) {
    var records by mutableStateOf<List<SavedComputer>?>(null)
        private set
    var draft by mutableStateOf<Draft?>(null)
    var prompt by mutableStateOf<Prompt?>(null)
    var writing by mutableStateOf(false)
        private set
    var restricted by mutableStateOf(!app.hasLocalAccess())
        private set
    var searching by mutableStateOf(true)
        private set
    var checking by mutableStateOf(false)
        private set
    var destination by mutableStateOf<Computer?>(null)
        private set
    var sshKeys by mutableStateOf<List<StoredSshKey>>(emptyList())
        private set
    var sshHosts by mutableStateOf<List<Pair<String, dev.luiginette.ssh.SshHostKey>>>(emptyList())
        private set
    val preferences = dev.luiginette.PreferencesState(app)
    val network = MutableStateFlow(NetworkState())
    private var discovery: Discovery? = null
    private var picker: ServicePicker? = null
    private var picked: Instance? = null
    private var pendingAccess: Computer? = null
    private var lookup: Job? = null
    private var searchTimer: Job? = null
    private var read: Job? = null

    fun start() {
        if (!writing) reload()
        refreshSshStore()
        browse()
    }

    fun refreshSshStore() {
        viewModelScope.launch {
            try {
                val loaded = withContext(Dispatchers.IO) {
                    SshStore(app).use { store -> store.keys() to store.hosts() }
                }
                sshKeys = loaded.first
                sshHosts = loaded.second
            } catch (_: SQLiteException) {
                // The library still works without SSH records.
            }
        }
    }

    /** The outcome of importing a key file; [NEEDS_PASSPHRASE] reopens the prompt. */
    enum class KeyImport { IMPORTED, NEEDS_PASSPHRASE, FAILED }

    /** A key file waiting for its passphrase: name and the key text. */
    var pendingKeyImport by mutableStateOf<Pair<String, String>?>(null)
        private set

    fun importSshKey(name: String, text: String, passphrase: String? = null, onDone: (KeyImport) -> Unit) {
        viewModelScope.launch {
            val outcome = try {
                val parsed = withContext(Dispatchers.IO) {
                    dev.luiginette.ssh.SshKeys.parse(text, passphrase?.toCharArray())
                }
                withContext(Dispatchers.IO) {
                    SshStore(app).use { it.saveKey(name, text, parsed.publicBlob) }
                }
                KeyImport.IMPORTED
            } catch (_: dev.luiginette.ssh.SshKeys.EncryptedKey) {
                KeyImport.NEEDS_PASSPHRASE
            } catch (_: Exception) {
                KeyImport.FAILED
            }
            pendingKeyImport = if (outcome == KeyImport.NEEDS_PASSPHRASE) name to text else null
            refreshSshStore()
            onDone(outcome)
        }
    }

    fun cancelKeyImport() {
        pendingKeyImport = null
    }

    fun deleteSshKey(name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            SshStore(app).use { it.deleteKey(name) }
            refreshSshStore()
        }
    }

    fun deleteSshHost(endpoint: String) {
        viewModelScope.launch(Dispatchers.IO) {
            SshStore(app).use { it.deleteHost(endpoint) }
            refreshSshStore()
        }
    }

    fun stop() {
        discovery?.close()
        discovery = null
        searchTimer?.cancel()
        cancelLookup()
        destination = null
    }

    override fun onCleared() {
        stop()
        picker?.cancel()
    }

    fun browse() {
        discovery?.close()
        restricted = !app.hasLocalAccess()
        network.value = NetworkState()
        searching = true
        discovery = Discovery(app) { network.value = it }.also { it.start() }
        searchTimer?.cancel()
        searchTimer = viewModelScope.launch {
            delay(1800)
            searching = false
        }
        picked?.let { selected ->
            checkTarget {
                val match = resolve { it.instance == selected }?.singleOrNull()
                if (match == null) prompt = Prompt.Unavailable else {
                    val saved = records?.singleOrNull { it.service == selected.name ||
                        (it.service == null && match.matches(it.computer)) }
                    if (saved != null) edit(saved, match) else add(match)
                }
                picked = null
            }
        }
    }

    fun pick() {
        if (picker != null) return
        prompt = null
        picker = ServicePicker(app) { instance, failed ->
            picker = null
            if (failed) prompt = Prompt.Unavailable
            if (instance != null) {
                picked = instance
                if (discovery != null) browse()
            }
        }
        picker?.show()
    }

    fun add(service: Service? = null) {
        val computer = service?.computer?.copy(id = UUID.randomUUID().toString(), network = null) ?: Computer()
        draft = Draft(SavedComputer(computer, service?.instance?.name), isNew = true)
    }

    fun edit(record: SavedComputer, selected: Service? = null) {
        val service = record.service?.let { name ->
            selected ?: network.value.services.singleOrNull { it.instance.name == name }
        }
        val current = if (service == null) record else record.copy(
            computer = record.computer.copy(host = service.computer.host, port = service.port),
        )
        draft = Draft(current, isNew = false)
    }

    fun closeEditor() {
        if (writing) return
        if (draft?.changed == true) prompt = Prompt.Discard else draft = null
    }

    fun discard() {
        prompt = null
        draft = null
    }

    fun save() {
        val editor = draft ?: return
        val prepared = editor.result() ?: return
        write {
            // Passwords are encrypted here (on the I/O dispatcher) and only ciphertext is stored.
            var computer = prepared.computer
            val biometric = editor.protection == SecretProtection.BIOMETRIC
            if (editor.protection == SecretProtection.NONE) {
                computer = computer.copy(passwordCipher = null, tunnelPasswordCipher = null)
            } else {
                val aliasChanged = editor.base.computer.protection != editor.protection
                if (editor.password.isNotEmpty()) {
                    computer = computer.copy(
                        passwordCipher = SecretStore.encrypt(editor.password.toCharArray(), biometric),
                    )
                } else if (aliasChanged) {
                    computer = computer.copy(passwordCipher = null)
                }
                if (editor.tunnelPassword.isNotEmpty()) {
                    computer = computer.copy(
                        tunnelPasswordCipher = SecretStore.encrypt(editor.tunnelPassword.toCharArray(), biometric),
                    )
                } else if (aliasChanged) {
                    computer = computer.copy(tunnelPasswordCipher = null)
                }
            }
            save(prepared.copy(computer = computer), editor.base.takeUnless { editor.isNew })
        }
    }

    fun delete(record: SavedComputer) {
        prompt = null
        write { delete(record.computer.id) }
    }

    private fun reload() {
        read?.cancel()
        read = viewModelScope.launch {
            try {
                records = withContext(Dispatchers.IO) { ComputerStore(app).use { it.records() } }
            } catch (_: SQLiteException) {
                prompt = Prompt.Storage
                if (records == null) records = emptyList()
            }
        }
    }

    private fun write(change: ComputerStore.() -> Unit) {
        if (writing) return
        writing = true
        read?.cancel()
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { ComputerStore(app).use(change) }
                draft = null
                reload()
            } catch (_: SQLiteException) {
                prompt = Prompt.Storage
            } finally {
                writing = false
            }
        }
    }

    fun connect(record: SavedComputer, selected: Service? = null) {
        if (checking || destination != null) return
        val computer = record.computer
        checkTarget {
            val serviceName = selected?.instance?.name ?: record.service
            if (serviceName != null) {
                if (!app.mayResolve(serviceName)) {
                    prompt = Prompt.Reselect
                    return@checkTarget
                }
                val matches = resolve { service ->
                    if (selected != null) service.instance == selected.instance
                    else service.instance.name == serviceName
                }.orEmpty()
                when (matches.size) {
                    0 -> prompt = Prompt.Unavailable
                    1 -> {
                        val current = matches.first().computer
                        destination = computer.copy(host = current.host, port = current.port, network = current.network)
                    }
                    else -> prompt = Prompt.Choose(record, matches)
                }
            } else {
                val match = network.value.services.singleOrNull { it.matches(computer) }
                when {
                    match != null && app.mayResolve(match.instance.name) -> {
                        val address = match.addresses.firstOrNull { it.equals(computer.host, true) } ?: match.addresses.first()
                        destination = computer.copy(host = address, network = match.instance.network)
                    }
                    app.hasLocalAccess() -> destination = computer
                    withContext(Dispatchers.IO) { isLocalHost(computer.host) } -> prompt = Prompt.Access(computer)
                    else -> destination = computer
                }
            }
        }
    }

    private suspend fun resolve(matches: (Service) -> Boolean): List<Service>? = withTimeoutOrNull(5000) {
        network.first { state -> state.failure != null || state.services.any(matches) }.services.filter(matches)
    }

    private fun checkTarget(check: suspend () -> Unit) {
        checking = true
        lookup = viewModelScope.launch {
            try {
                check()
            } catch (_: SecurityException) {
                prompt = Prompt.Denied
            } catch (_: UnknownHostException) {
                prompt = Prompt.Unavailable
            } finally {
                checking = false
            }
        }
    }

    fun cancelLookup() {
        lookup?.cancel()
        lookup = null
        checking = false
        picked = null
    }

    fun requestAccess() {
        pendingAccess = (prompt as? Prompt.Access)?.computer
        prompt = null
    }

    fun accessResult(granted: Boolean) {
        val target = pendingAccess
        pendingAccess = null
        if (granted) {
            if (discovery != null) browse()
            destination = target
        } else prompt = Prompt.Denied
    }

    fun takeDestination(): Computer? {
        val current = destination ?: return null
        destination = null
        return current.copy(name = current.displayName)
    }
}
