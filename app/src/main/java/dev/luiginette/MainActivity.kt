// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette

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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.password
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.luiginette.desktop.Desktop
import dev.luiginette.library.Library
import dev.luiginette.session.Choice
import dev.luiginette.session.Failure
import dev.luiginette.session.Login
import dev.luiginette.session.Stage

class MainActivity : ComponentActivity() {
    private val model by viewModels<ConnectionModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashRecorder()
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContent {
            val colors = if (isSystemInDarkTheme()) darkColorScheme(primary = Color(0xffa6c8ff))
                else lightColorScheme(primary = Color(0xff1455bd), surface = Color(0xfff8f9fc))
            MaterialTheme(colorScheme = colors) {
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
    val computer = attempt.computer
    if (state.stage == Stage.LIVE && failure == null && !attempt.reconnecting) {
        key(state.generation) {
            Desktop(computer.displayName, attempt.image, state.readOnly, state.inputReady, attempt)
        }
        UploadDialog(attempt.transfer, state.inputReady) {
            val picked = attempt.transfer.document
            if (picked != null) {
                attempt.transfer.armDrag()
                attempt.beginDragMode(listOf(picked.name))
            }
        }
        return
    }
    BackHandler(onBack = model::stop)
    Surface(Modifier.fillMaxSize()) {
        Box(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp), contentAlignment = Alignment.Center) {
            Column(Modifier.widthIn(max = 400.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(computer.displayName, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                val prompt = attempt.prompt
                when {
                    failure != null -> {
                        val title = if (state.stage == Stage.LIVE) R.string.disconnected_title else R.string.failure_title
                        Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(failure.message()), Modifier.testTag("connection-error")
                            .semantics { liveRegion = LiveRegionMode.Assertive }, textAlign = TextAlign.Center)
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
                    prompt is Prompt.Credentials -> Credentials(attempt, prompt)
                    prompt is Prompt.HostKey -> {
                        Text(stringResource(R.string.ssh_hostkey_title), style = MaterialTheme.typography.titleMedium)
                        Text(
                            stringResource(
                                if (prompt.changed) R.string.ssh_hostkey_changed else R.string.ssh_hostkey_unknown,
                            ),
                            textAlign = TextAlign.Center,
                        )
                        Text("${prompt.endpoint}\n${prompt.algorithm}\n${prompt.fingerprint}",
                            textAlign = TextAlign.Center)
                        Button(onClick = { attempt.acceptHostKey(prompt, true) },
                            modifier = Modifier.fillMaxWidth().testTag("hostkey-trust")) {
                            Text(stringResource(R.string.ssh_trust))
                        }
                        OutlinedButton(onClick = { attempt.acceptHostKey(prompt, false) },
                            modifier = Modifier.fillMaxWidth().testTag("hostkey-reject")) {
                            Text(stringResource(R.string.ssh_reject))
                        }
                    }
                    prompt is Prompt.KeyboardInteractive -> KeyboardInteractive(attempt, prompt)
                    prompt is Prompt.Select -> {
                        Text(stringResource(R.string.session_choice), style = MaterialTheme.typography.titleMedium)
                        if (prompt.consoleUser.isNotBlank()) {
                            Text(
                                stringResource(R.string.session_console_user, prompt.consoleUser),
                                style = MaterialTheme.typography.bodyMedium,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.testTag("session-console-user"),
                            )
                        }
                        for (choice in prompt.choices) {
                            OutlinedButton(onClick = { attempt.select(prompt, choice) },
                                modifier = Modifier.fillMaxWidth().testTag("session-${choice.name.lowercase()}")) {
                                Text(stringResource(when (choice) {
                                    Choice.ASK -> R.string.session_ask
                                    Choice.CONSOLE -> R.string.session_console
                                    Choice.OWN -> R.string.session_own
                                }))
                            }
                        }
                    }
                    else -> {
                        CircularProgressIndicator()
                        val status = when (state.stage) {
                            Stage.CONNECTING -> R.string.connecting
                            Stage.VERIFYING -> R.string.verifying
                            Stage.WAITING_PERMISSION -> R.string.permission_wait
                            Stage.ENCRYPTING -> R.string.encrypting
                            Stage.PREPARING -> R.string.preparing
                            Stage.LIVE -> R.string.reconnecting
                        }
                        Text(stringResource(if (attempt.reconnecting) R.string.reconnecting else status),
                            Modifier.testTag("connection-status").semantics { liveRegion = LiveRegionMode.Polite })
                    }
                }
                TextButton(onClick = model::stop, modifier = Modifier.testTag("cancel-connection")) {
                    Text(stringResource(if (failure == null) R.string.cancel else R.string.return_library))
                }
            }
        }
    }
}

/** Shows the previous run's crash, with a copy button, and forgets it once dismissed. */
@Composable
private fun LastCrashDialog() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val file = java.io.File(context.filesDir, "last-crash.txt")
    var crash by remember { mutableStateOf(if (file.exists()) file.readText() else null) }
    val text = crash ?: return
    androidx.compose.material3.AlertDialog(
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

@Composable
private fun KeyboardInteractive(attempt: ConnectionModel.Attempt, request: Prompt.KeyboardInteractive) {
    var answers by remember(request) { mutableStateOf(request.prompts.map { "" }) }
    Text(stringResource(R.string.ssh_login_title), style = MaterialTheme.typography.titleMedium)
    request.prompts.forEachIndexed { index, prompt ->
        OutlinedTextField(
            answers[index], { newValue -> answers = answers.toMutableList().also { it[index] = newValue } },
            label = { Text(prompt.text) },
            singleLine = true,
            visualTransformation = if (prompt.echo) androidx.compose.ui.text.input.VisualTransformation.None
                else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(
                keyboardType = if (prompt.echo) KeyboardType.Text else KeyboardType.Password,
                autoCorrectEnabled = false,
                imeAction = if (index == request.prompts.lastIndex) ImeAction.Done else ImeAction.Next,
            ),
            modifier = Modifier.fillMaxWidth().testTag("kbd-$index"),
        )
    }
    Button(
        onClick = { attempt.submitKeyboardInteractive(request, answers) },
        modifier = Modifier.fillMaxWidth().testTag("kbd-submit"),
    ) { Text(stringResource(R.string.login_action)) }
}

@Composable
private fun Credentials(attempt: ConnectionModel.Attempt, request: Prompt.Credentials) {
    var account by remember(request) {
        mutableStateOf(request.account.ifEmpty { attempt.computer.account })
    }
    var secret by remember(request) { mutableStateOf("") }
    val valid = account.isNotBlank() && secret.isNotEmpty()
    val context = androidx.compose.ui.platform.LocalContext.current
    fun submit() {
        if (!valid) return
        val login = Login(account.trim(), secret.toCharArray())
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
                    if (chars != null && account.isNotBlank()) {
                        attempt.submit(request, Login(account.trim(), chars))
                    }
                }
            },
        )
    }
    Text(
        stringResource(if (request.ssh) R.string.ssh_login_title else R.string.login_title),
        style = MaterialTheme.typography.titleMedium,
    )
    OutlinedTextField(account, { account = it }, label = { Text(stringResource(R.string.login_account)) },
        singleLine = true, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Next),
        modifier = Modifier.fillMaxWidth().testTag("login-account"))
    OutlinedTextField(secret, { secret = it }, label = { Text(stringResource(R.string.login_password)) },
        singleLine = true, visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { submit() }),
        modifier = Modifier.fillMaxWidth().testTag("login-password").semantics { password() })
    Button(onClick = ::submit, enabled = valid, modifier = Modifier.fillMaxWidth().testTag("login-submit")) {
        Text(stringResource(R.string.login_action))
    }
    if (request.biometricCipher != null) {
        OutlinedButton(onClick = ::unlockBiometric, modifier = Modifier.fillMaxWidth().testTag("login-biometric")) {
            Text(stringResource(R.string.login_unlock_biometric))
        }
    }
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
}
