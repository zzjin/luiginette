// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette

import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.password
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.luiginette.desktop.Desktop
import dev.luiginette.desktop.deviceDisplaySize
import dev.luiginette.library.Library
import dev.luiginette.session.Choice
import dev.luiginette.session.Failure
import dev.luiginette.session.Login
import dev.luiginette.session.Stage
import dev.luiginette.desktop.SafeAlertDialog

class MainActivity : ComponentActivity() {
    private val model by viewModels<ConnectionModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashRecorder()
        enableEdgeToEdge()
        // Release builds keep the remote desktop out of screenshots and recents; debuggable builds
        // allow capture so the UI can be inspected with `adb exec-out screencap`.
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        setContent {
            val colors = if (isSystemInDarkTheme()) luiginetteDarkColors() else luiginetteLightColors()
            MaterialTheme(colorScheme = colors, typography = luiginetteTypography()) {
                val attempt = model.active
                if (attempt == null) Library(model::connect)
                else key(attempt) { Connection(model, attempt) }
                LastCrashDialog()
            }
        }
    }

    /**
     * Keeps the stack of an uncaught crash in a file, shown at the next launch: the
     * connection screen can die before its details are reachable, and a user without a
     * computer cable still needs a way to report the reason.
     */
    private fun installCrashRecorder() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                java.io.File(filesDir, "last-crash.txt").writeText(
                    "Thread: ${thread.name}\n$error\n" + error.stackTraceToString(),
                )
            } catch (_: Throwable) {
                // Recording must never mask the original crash.
            }
            previous?.uncaughtException(thread, error)
        }
    }

    override fun onStart() {
        super.onStart()
        model.visible(true)
    }

    override fun onStop() {
        if (!isChangingConfigurations) model.visible(false)
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        model.focus(hasFocus)
    }
}

@Composable
private fun Connection(model: ConnectionModel, attempt: ConnectionModel.Attempt) {
    val state by attempt.session.state.collectAsStateWithLifecycle()
    val failure = attempt.failure
    val prompt = attempt.prompt
    val live = state.stage == Stage.LIVE && failure == null && !attempt.reconnecting
    // High Performance only publishes the first decoded picture after it has a Surface.
    // Keep the desktop surface composed behind the connecting screen while waiting for it,
    // without exposing its controls or semantics until the session is actually live.
    val startingMedia = state.stage == Stage.STARTING_MEDIA && state.highPerformance &&
        state.mediaWidth > 0 && state.mediaHeight > 0 &&
        failure == null && !attempt.reconnecting
    if (live || startingMedia) {
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().then(
                if (live) Modifier else Modifier.testTag("starting-high-performance"),
            )) {
                Box(Modifier.fillMaxSize().then(
                    if (live) Modifier else Modifier.clearAndSetSemantics {},
                )) {
                    key(state.generation) {
                        Desktop(attempt.computer.displayName, attempt.image, state.readOnly, state.inputReady, attempt)
                    }
                }
            }
            if (!live) ConnectionScreen(model, attempt, state.stage, failure)
        }
        if (live) {
            UploadDialog(attempt.transfer, state.inputReady) {
                val picked = attempt.transfer.document
                if (picked != null) {
                    attempt.transfer.armDrag()
                    attempt.beginDragMode(listOf(picked.name))
                }
            }
            if (prompt != null && prompt.fileLogin) {
                FileLoginDialog(attempt, prompt, onCancel = attempt::cancelFileLogin)
            }
        }
        return
    }
    ConnectionScreen(model, attempt, state.stage, failure)
}

@Composable
private fun ConnectionScreen(
    model: ConnectionModel,
    attempt: ConnectionModel.Attempt,
    stage: Stage,
    failure: Failure?,
) {
    val computer = attempt.computer
    val prompt = attempt.prompt
    val cancelConnection: () -> Unit = {
        if (stage == Stage.LIVE && failure == null && prompt?.fileLogin == true) {
            attempt.cancelFileLogin()
        } else {
            model.stop()
        }
    }
    BackHandler(onBack = cancelConnection)
    val density = LocalDensity.current
    val context = LocalContext.current
    Surface(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize().onSizeChanged { size ->
                if (size.width > 0 && size.height > 0 && density.density > 0f) {
                    val display = deviceDisplaySize(context)
                    val width = if (display.width > 0) display.width else size.width
                    val height = if (display.height > 0) display.height else size.height
                    attempt.reportPane(
                        width / density.density.toDouble(),
                        height / density.density.toDouble(),
                        density.density.toDouble(),
                    )
                }
            },
        ) {
            Box(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp), contentAlignment = Alignment.Center) {
                Column(Modifier.widthIn(max = 400.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text(computer.displayName, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                    when {
                        failure != null -> {
                            val title = if (stage == Stage.LIVE) R.string.disconnected_title else R.string.failure_title
                            Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
                            Text(stringResource(failure.message()), Modifier.testTag("connection-error")
                                .semantics { liveRegion = LiveRegionMode.Assertive }, textAlign = TextAlign.Center)
                            val sshFailure = attempt.sshFailure
                            if (sshFailure != null) {
                                Text(
                                    sshFailure,
                                    Modifier.testTag("ssh-error").semantics { liveRegion = LiveRegionMode.Assertive },
                                    color = MaterialTheme.colorScheme.error,
                                    textAlign = TextAlign.Center,
                                )
                                if (computer.tunnelEnabled) {
                                    Button(
                                        onClick = { attempt.retryWithoutTunnel() },
                                        modifier = Modifier.fillMaxWidth().testTag("retry-without-tunnel"),
                                    ) {
                                        Text(stringResource(R.string.ssh_retry_without_tunnel))
                                    }
                                }
                            }
                            if (failure in listOf(
                                    Failure.NETWORK,
                                    Failure.TIMEOUT,
                                    Failure.AUTHENTICATION,
                                    Failure.OVERLOAD,
                                    Failure.CONNECTION_LOST_AFTER_STALL,
                                ) && (computer.network == null || failure == Failure.AUTHENTICATION)) {
                                Button(onClick = { model.stop(); model.connect(computer) }, modifier = Modifier.testTag("retry-connection")) {
                                    Text(stringResource(R.string.retry))
                                }
                            }
                        }
                        prompt != null -> PromptContent(attempt, prompt)
                        else -> {
                            CircularProgressIndicator()
                            val status = when (stage) {
                                Stage.CONNECTING -> R.string.connecting
                                Stage.VERIFYING -> R.string.verifying
                                Stage.WAITING_PERMISSION -> R.string.permission_wait
                                Stage.ENCRYPTING -> R.string.encrypting
                                Stage.PREPARING -> R.string.preparing
                                Stage.STARTING_MEDIA -> R.string.starting_media
                                Stage.LIVE -> R.string.reconnecting
                            }
                            Text(stringResource(if (attempt.reconnecting) R.string.reconnecting else status),
                                Modifier.testTag("connection-status").semantics { liveRegion = LiveRegionMode.Polite })
                        }
                    }
                    TextButton(onClick = cancelConnection, modifier = Modifier.testTag("cancel-connection")) {
                        Text(stringResource(if (failure == null) R.string.cancel else R.string.return_library))
                    }
                }
            }
        }
    }
}

/** The independent SSH file login can ask while the desktop stays live; it covers the desktop. */
@Composable
private fun FileLoginDialog(attempt: ConnectionModel.Attempt, prompt: Prompt, onCancel: () -> Unit) {
    Dialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
        ),
    ) {
        Surface(Modifier.fillMaxSize()) {
            Box(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp), contentAlignment = Alignment.Center) {
                Column(Modifier.widthIn(max = 400.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text(attempt.computer.displayName, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                    PromptContent(attempt, prompt)
                    TextButton(onClick = onCancel, modifier = Modifier.testTag("cancel-connection")) {
                        Text(stringResource(R.string.cancel))
                    }
                }
            }
        }
    }
}

@Composable
private fun PromptContent(attempt: ConnectionModel.Attempt, prompt: Prompt) {
    when (prompt) {
        is Prompt.Credentials -> Credentials(attempt, prompt)
        is Prompt.HostKey -> HostKeyPrompt(attempt, prompt)
        is Prompt.KeyPassphrase -> KeyPassphrasePrompt(attempt, prompt)
        is Prompt.KeyboardInteractive -> KeyboardInteractive(attempt, prompt)
        is Prompt.Select -> SelectPrompt(attempt, prompt)
    }
}

@Composable
private fun SelectPrompt(attempt: ConnectionModel.Attempt, request: Prompt.Select) {
    Text(stringResource(R.string.session_choice), style = MaterialTheme.typography.titleMedium)
    if (request.consoleUser.isNotBlank()) {
        Text(
            stringResource(R.string.session_console_user, request.consoleUser),
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.testTag("session-console-user"),
        )
    }
    for (choice in request.choices) {
        OutlinedButton(onClick = { attempt.select(request, choice) },
            modifier = Modifier.fillMaxWidth().testTag("session-${choice.name.lowercase()}")) {
            Text(stringResource(when (choice) {
                Choice.ASK -> R.string.session_ask
                Choice.CONSOLE -> R.string.session_console
                Choice.OWN -> R.string.session_own
            }))
        }
    }
}

@Composable
private fun HostKeyPrompt(attempt: ConnectionModel.Attempt, request: Prompt.HostKey) {
    val previousFingerprint = request.previousFingerprint
    val changed = request.changed || previousFingerprint != null
    Text(
        stringResource(if (changed) R.string.ssh_hostkey_changed_headline else R.string.ssh_hostkey_first_headline),
        style = MaterialTheme.typography.titleMedium,
        color = if (changed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        textAlign = TextAlign.Center,
        modifier = Modifier.testTag("hostkey-headline"),
    )
    Text(
        stringResource(if (changed) R.string.ssh_hostkey_changed_explanation else R.string.ssh_hostkey_first_explanation),
        style = MaterialTheme.typography.bodyMedium,
        textAlign = TextAlign.Center,
    )
    Text(
        stringResource(R.string.ssh_hostkey_address) + "：" + request.endpoint,
        style = MaterialTheme.typography.bodyMedium,
        textAlign = TextAlign.Center,
    )
    Text(
        stringResource(R.string.ssh_hostkey_key_type) + "：" + request.algorithm,
        style = MaterialTheme.typography.bodyMedium,
        textAlign = TextAlign.Center,
    )
    Text(
        stringResource(if (changed) R.string.ssh_hostkey_new_fingerprint else R.string.ssh_hostkey_fingerprint),
        style = MaterialTheme.typography.titleSmall,
    )
    Fingerprint(request.fingerprint, "hostkey-fingerprint")
    if (changed && previousFingerprint != null) {
        Text(stringResource(R.string.ssh_hostkey_previous_fingerprint), style = MaterialTheme.typography.titleSmall)
        Fingerprint(previousFingerprint, "hostkey-previous-fingerprint")
    }
    if (changed) {
        // The safe choice comes first so it never needs scrolling to reach.
        Button(onClick = { attempt.acceptHostKey(request, false) },
            modifier = Modifier.fillMaxWidth().testTag("hostkey-reject")) {
            Text(stringResource(R.string.ssh_hostkey_cancel_connection))
        }
        OutlinedButton(onClick = { attempt.acceptHostKey(request, true, remember = true) },
            modifier = Modifier.fillMaxWidth().testTag("hostkey-trust")) {
            Text(stringResource(R.string.ssh_hostkey_connect_anyway))
        }
    } else {
        Button(onClick = { attempt.acceptHostKey(request, true, remember = true) },
            modifier = Modifier.fillMaxWidth().testTag("hostkey-trust")) {
            Text(stringResource(R.string.ssh_hostkey_trust_remember))
        }
        OutlinedButton(onClick = { attempt.acceptHostKey(request, true, remember = false) },
            modifier = Modifier.fillMaxWidth().testTag("hostkey-once")) {
            Text(stringResource(R.string.ssh_hostkey_trust_once))
        }
        OutlinedButton(onClick = { attempt.acceptHostKey(request, false) },
            modifier = Modifier.fillMaxWidth().testTag("hostkey-reject")) {
            Text(stringResource(R.string.ssh_reject))
        }
    }
}

@Composable
private fun Fingerprint(value: String, tag: String) {
    Text(
        value,
        style = MaterialTheme.typography.bodyMedium,
        fontFamily = FontFamily.Monospace,
        textAlign = TextAlign.Center,
        modifier = Modifier.testTag(tag),
    )
}

@Composable
private fun KeyPassphrasePrompt(attempt: ConnectionModel.Attempt, request: Prompt.KeyPassphrase) {
    var value by remember(request) { mutableStateOf("") }
    val failure = if (request.attempt > 1) stringResource(R.string.ssh_key_passphrase_failure) else null
    fun submit() {
        if (value.isEmpty()) return
        val entered = value
        value = ""
        attempt.submitKeyPassphrase(request, entered)
    }
    Text(stringResource(R.string.ssh_key_passphrase_title), style = MaterialTheme.typography.titleMedium)
    Text(
        stringResource(R.string.ssh_key_passphrase_instruction, request.keyName),
        style = MaterialTheme.typography.bodyMedium,
        textAlign = TextAlign.Center,
    )
    if (failure != null) {
        Text(
            failure,
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center,
            modifier = Modifier.testTag("prompt-error").semantics { liveRegion = LiveRegionMode.Assertive },
        )
    }
    AppTextField(
        value,
        { value = it },
        stringResource(R.string.ssh_key_passphrase_label),
        modifier = Modifier.fillMaxWidth().testTag("key-passphrase").semantics { password() },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Password,
            autoCorrectEnabled = false,
            imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { submit() }),
        singleLine = true,
    )
    Button(onClick = ::submit, enabled = value.isNotEmpty(),
        modifier = Modifier.fillMaxWidth().testTag("passphrase-submit")) {
        Text(stringResource(R.string.ssh_key_passphrase_submit))
    }
    OutlinedButton(onClick = { attempt.submitKeyPassphrase(request, null) },
        modifier = Modifier.fillMaxWidth().testTag("passphrase-cancel")) {
        Text(stringResource(R.string.ssh_key_passphrase_cancel))
    }
}

@Composable
private fun KeyboardInteractive(attempt: ConnectionModel.Attempt, request: Prompt.KeyboardInteractive) {
    var answers by remember(request) { mutableStateOf(request.prompts.map { "" }) }
    Text(
        request.title.ifBlank { stringResource(R.string.ssh_login_title) },
        style = MaterialTheme.typography.titleMedium,
        textAlign = TextAlign.Center,
        modifier = Modifier.testTag("kbd-title"),
    )
    if (request.instruction.isNotBlank()) {
        Text(
            request.instruction,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.testTag("kbd-instruction"),
        )
    }
    request.prompts.forEachIndexed { index, prompt ->
        AppTextField(
            answers[index], { newValue -> answers = answers.toMutableList().also { it[index] = newValue } },
            prompt.text,
            modifier = Modifier.fillMaxWidth().testTag("kbd-$index"),
            visualTransformation = if (prompt.echo) androidx.compose.ui.text.input.VisualTransformation.None
                else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(
                keyboardType = if (prompt.echo) KeyboardType.Text else KeyboardType.Password,
                autoCorrectEnabled = false,
                imeAction = if (index == request.prompts.lastIndex) ImeAction.Done else ImeAction.Next,
            ),
            singleLine = true,
        )
    }
    Button(
        onClick = { attempt.submitKeyboardInteractive(request, answers) },
        enabled = answers.none { it.isEmpty() },
        modifier = Modifier.fillMaxWidth().testTag("kbd-submit"),
    ) { Text(stringResource(R.string.ssh_interactive_submit)) }
}

@Composable
private fun Credentials(attempt: ConnectionModel.Attempt, request: Prompt.Credentials) {
    val ssh = request.ssh
    val needsUsername = !ssh || request.needsUsername
    var account by remember(request) {
        mutableStateOf(
            when {
                !ssh -> request.account.ifEmpty { attempt.computer.account }
                request.needsUsername -> request.account
                else -> request.account
            },
        )
    }
    var secret by remember(request) { mutableStateOf("") }
    val effectiveAccount = if (ssh && !request.needsUsername) request.account.trim() else account.trim()
    val valid = effectiveAccount.isNotEmpty() && secret.isNotEmpty()
    val context = androidx.compose.ui.platform.LocalContext.current
    fun submit() {
        if (!valid) return
        val login = Login(effectiveAccount, secret.toCharArray())
        secret = ""
        attempt.submit(request, login)
    }
    fun unlockBiometric() {
        val stored = request.biometricCipher ?: return
        val activity = context as? android.app.Activity ?: return
        val cipher = dev.luiginette.library.SecretStore.biometricCipher(stored) ?: return
        val prompt = android.hardware.biometrics.BiometricPrompt.Builder(activity)
            .setTitle(activity.getString(R.string.login_biometric_title))
            .setNegativeButton(activity.getString(R.string.cancel), activity.mainExecutor,
                android.content.DialogInterface.OnClickListener { _, _ -> })
            .build()
        prompt.authenticate(
            android.hardware.biometrics.BiometricPrompt.CryptoObject(cipher),
            android.os.CancellationSignal(),
            activity.mainExecutor,
            object : android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: android.hardware.biometrics.BiometricPrompt.AuthenticationResult) {
                    val unlocked = result.cryptoObject?.cipher
                    val chars = unlocked?.let { dev.luiginette.library.SecretStore.unlockDecrypt(it, stored) }
                    if (chars != null && effectiveAccount.isNotBlank()) {
                        attempt.submit(request, Login(effectiveAccount, chars))
                    }
                }
            },
        )
    }
    val heading = when {
        !ssh -> stringResource(R.string.login_title)
        request.host.isNotBlank() && request.fileLogin ->
            stringResource(R.string.ssh_login_heading_file, request.host)
        request.host.isNotBlank() ->
            stringResource(R.string.ssh_login_heading_tunnel, request.host)
        else -> stringResource(R.string.ssh_login_title)
    }
    Text(heading, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
    if (needsUsername) {
        AppTextField(account, { account = it },
            stringResource(if (ssh) R.string.ssh_login_username else R.string.login_account),
            modifier = Modifier.fillMaxWidth().testTag("login-account"),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Next),
            singleLine = true)
    } else if (ssh) {
        AppTextField(request.account, {}, stringResource(R.string.ssh_login_username),
            modifier = Modifier.fillMaxWidth().testTag("login-account"),
            singleLine = true, enabled = false, readOnly = true)
    }
    AppTextField(secret, { secret = it }, stringResource(R.string.login_password),
        modifier = Modifier.fillMaxWidth().testTag("login-password").semantics { password() },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { submit() }),
        singleLine = true)
    val previousFailure = request.previousFailure
        ?: if (request.attempt > 1) stringResource(R.string.ssh_login_wrong_password) else null
    if (previousFailure != null) {
        Text(
            previousFailure,
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.testTag("prompt-error").semantics { liveRegion = LiveRegionMode.Assertive },
        )
    }
    Button(onClick = ::submit, enabled = valid, modifier = Modifier.fillMaxWidth().testTag("login-submit")) {
        Text(stringResource(R.string.login_action))
    }
    if (request.biometricCipher != null) {
        OutlinedButton(onClick = ::unlockBiometric, modifier = Modifier.fillMaxWidth().testTag("login-biometric")) {
            Text(stringResource(R.string.login_unlock_biometric))
        }
    }
}

@Composable
private fun LastCrashDialog() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val file = java.io.File(context.filesDir, "last-crash.txt")
    var crash by remember { mutableStateOf(if (file.exists()) file.readText() else null) }
    val text = crash ?: return
    SafeAlertDialog(
        onDismissRequest = {
            file.delete()
            crash = null
        },
        title = { Text(stringResource(R.string.crash_title)) },
        text = {
            Text(text, Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                style = MaterialTheme.typography.bodySmall)
        },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = {
                val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("crash", text))
                file.delete()
                crash = null
            }, modifier = Modifier.testTag("crash-copy")) {
                Text(stringResource(R.string.crash_copy))
            }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = {
                file.delete()
                crash = null
            }, modifier = Modifier.testTag("crash-close")) {
                Text(stringResource(R.string.crash_close))
            }
        },
    )
}

private fun Failure.message() = when (this) {
    Failure.NOT_APPLE -> R.string.not_apple
    Failure.REFUSED -> R.string.refused
    Failure.NO_SRP -> R.string.no_srp
    Failure.AUTHENTICATION -> R.string.auth_failed
    Failure.INVALID_PROOF -> R.string.invalid_proof
    Failure.NO_ENCRYPTION -> R.string.not_encrypted
    Failure.INTEGRITY -> R.string.integrity_failed
    Failure.BAD_CREDENTIAL_LENGTH -> R.string.bad_login_length
    Failure.NO_SELECTION -> R.string.no_selection
    Failure.DENIED -> R.string.denied
    Failure.ENDED -> R.string.ended
    Failure.TIMEOUT -> R.string.timed_out
    Failure.PROTOCOL -> R.string.protocol_error
    Failure.OVERLOAD -> R.string.overload
    Failure.NETWORK -> R.string.network_error
    Failure.LOCAL_PERMISSION -> R.string.local_permission
    Failure.DISPLAY_TOO_LARGE -> R.string.display_too_large
    Failure.CONNECTION_LOST_AFTER_STALL -> R.string.connection_lost_after_stall
    Failure.HIGH_PERFORMANCE_UNAVAILABLE -> R.string.high_performance_unavailable
    Failure.HIGH_PERFORMANCE_BUSY -> R.string.high_performance_busy
    Failure.HIGH_PERFORMANCE_PORT_IN_USE -> R.string.high_performance_port_in_use
}
