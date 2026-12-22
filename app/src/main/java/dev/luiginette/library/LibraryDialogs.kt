// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette.library

import android.Manifest
import android.content.Intent
import androidx.core.net.toUri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.luiginette.R

@Composable
internal fun LibraryDialogs(model: LibraryModel) {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission(), model::accessResult)
    val dismiss = { model.prompt = null }
    when (val prompt = model.prompt) {
        null -> if (model.checking) {
            AlertDialog(
                onDismissRequest = model::cancelLookup,
                title = { Text(stringResource(R.string.lib_resolving)) },
                text = { LinearProgressIndicator() },
                confirmButton = {
                    TextButton(onClick = model::cancelLookup, modifier = Modifier.testTag("cancel-lookup")) {
                        Text(stringResource(R.string.lib_cancel))
                    }
                },
            )
        }
        is Prompt.Delete -> Question(
            stringResource(R.string.lib_confirm_delete, prompt.record.computer.displayName),
            dismiss, R.string.lib_delete, destructive = true,
        ) { model.delete(prompt.record) }
        Prompt.Discard -> Question(
            stringResource(R.string.lib_discard_title), dismiss, R.string.lib_discard, destructive = true,
        ) { model.discard() }
        is Prompt.Access -> Question(
            stringResource(R.string.lib_access), dismiss, R.string.lib_continue,
            message = if (prompt.computer == null) stringResource(R.string.lib_access_search)
                else stringResource(R.string.lib_access_host, prompt.computer.displayName),
        ) {
            if (Build.VERSION.SDK_INT >= 37) {
                model.requestAccess()
                permission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
            }
        }
        Prompt.Denied -> Question(
            stringResource(R.string.lib_denied), dismiss, R.string.lib_settings,
            message = stringResource(R.string.lib_denied_message),
        ) {
            dismiss()
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri()))
        }
        Prompt.Reselect -> Question(
            stringResource(R.string.lib_reselect), dismiss, R.string.lib_pick,
            message = stringResource(R.string.lib_reselect_message),
        ) { model.pick() }
        is Prompt.Choose -> AlertDialog(
            onDismissRequest = dismiss,
            title = { Text(stringResource(R.string.lib_choose)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    for (service in prompt.services) {
                        TextButton(
                            modifier = Modifier.testTag("choose-${service.instance.id}"),
                            onClick = { dismiss(); model.connect(prompt.record, service) },
                        ) { Text(service.computer.address()) }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = dismiss, modifier = Modifier.testTag("cancel-choice")) {
                    Text(stringResource(R.string.lib_cancel))
                }
            },
        )
        Prompt.Unavailable -> Notice(R.string.lib_unavailable, R.string.lib_unavailable_message, dismiss)
        Prompt.Storage -> Notice(R.string.lib_storage_error, R.string.lib_storage_message, dismiss)
        Prompt.Help -> Notice(R.string.lib_help, R.string.lib_help_instructions, dismiss)
        Prompt.SshManage -> SshManageDialog(model, dismiss)
        Prompt.Settings -> SettingsDialog(model, dismiss)
    }
}

@Composable
private fun SettingsDialog(model: LibraryModel, dismiss: () -> Unit) {
    val prefs = model.preferences.value
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.settings_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.settings_clipboard_mode), style = MaterialTheme.typography.titleSmall)
                for (mode in dev.luiginette.ClipboardMode.entries) {
                    val label = stringResource(when (mode) {
                        dev.luiginette.ClipboardMode.OFF -> R.string.clipboard_mode_off
                        dev.luiginette.ClipboardMode.EXPLICIT -> R.string.clipboard_mode_explicit
                        dev.luiginette.ClipboardMode.AUTOMATIC -> R.string.clipboard_mode_automatic
                    })
                    androidx.compose.foundation.layout.Row(
                        Modifier.fillMaxWidth()
                            .selectable(prefs.clipboardMode == mode, role = androidx.compose.ui.semantics.Role.RadioButton) {
                                model.preferences.update { it.copy(clipboardMode = mode) }
                            }
                            .padding(vertical = 4.dp)
                            .testTag("clipboard-mode-" + mode.name.lowercase()),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    ) {
                        androidx.compose.material3.RadioButton(prefs.clipboardMode == mode, onClick = null)
                        Text(label, Modifier.padding(start = 12.dp))
                    }
                }
                SettingsSwitch(stringResource(R.string.settings_natural_scrolling), prefs.naturalScrolling, "natural-scrolling") { value ->
                    model.preferences.update { it.copy(naturalScrolling = value) }
                }
                SettingsSwitch(stringResource(R.string.settings_relative_default), prefs.relativeByDefault, "relative-default") { value ->
                    model.preferences.update { it.copy(relativeByDefault = value) }
                }
                SettingsSwitch(stringResource(R.string.settings_muted_default), prefs.audioMutedByDefault, "muted-default") { value ->
                    model.preferences.update { it.copy(audioMutedByDefault = value) }
                }
                Text(stringResource(R.string.settings_pointer_speed), style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 12.dp))
                androidx.compose.material3.Slider(
                    value = prefs.pointerSpeed,
                    onValueChange = { value -> model.preferences.update { it.copy(pointerSpeed = value) } },
                    valueRange = 0.25f..3f,
                    steps = 10,
                    modifier = Modifier.testTag("pointer-speed"),
                )
                Text("${(prefs.pointerSpeed * 100).toInt()}%",
                    Modifier.testTag("pointer-speed-value"),
                    style = MaterialTheme.typography.bodyMedium)
            }
        },
        confirmButton = {
            TextButton(onClick = dismiss, modifier = Modifier.testTag("close-settings")) {
                Text(stringResource(R.string.lib_close))
            }
        },
    )
}

@Composable
private fun SettingsSwitch(title: String, checked: Boolean, tag: String, onChange: (Boolean) -> Unit) {
    androidx.compose.foundation.layout.Row(
        Modifier.fillMaxWidth()
            .selectable(checked, role = androidx.compose.ui.semantics.Role.Switch, onClick = { onChange(!checked) })
            .padding(vertical = 8.dp)
            .testTag(tag),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f))
        androidx.compose.material3.Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun SshManageDialog(model: LibraryModel, dismiss: () -> Unit) {
    val context = LocalContext.current
    val importedText = stringResource(R.string.ssh_key_imported)
    val badKeyText = stringResource(R.string.ssh_key_bad)
    fun announce(outcome: LibraryModel.KeyImport) {
        if (outcome == LibraryModel.KeyImport.NEEDS_PASSPHRASE) return // The passphrase field appears.
        val text = if (outcome == LibraryModel.KeyImport.IMPORTED) importedText else badKeyText
        android.widget.Toast.makeText(context, text, android.widget.Toast.LENGTH_LONG).show()
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            Thread {
                try {
                    val name = queryName(context, uri) ?: "key"
                    val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.readText()
                    if (text != null) {
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            model.importSshKey(name, text, onDone = ::announce)
                        }
                    }
                } catch (_: Exception) {
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        android.widget.Toast.makeText(context, badKeyText, android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            }.start()
        }
    }
    androidx.compose.runtime.LaunchedEffect(Unit) { model.refreshSshStore() }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.ssh_keys_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                val pending = model.pendingKeyImport
                if (pending != null) {
                    val (name, text) = pending
                    val passphraseState = androidx.compose.runtime.remember(pending) {
                        androidx.compose.runtime.mutableStateOf("")
                    }
                    val passphrase = passphraseState.value
                    Text(stringResource(R.string.ssh_key_passphrase_needed, name))
                    androidx.compose.material3.OutlinedTextField(
                        passphrase, { passphraseState.value = it },
                        Modifier.fillMaxWidth().testTag("key-passphrase"),
                        label = { Text(stringResource(R.string.lib_password)) },
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        singleLine = true,
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            keyboardType = androidx.compose.ui.text.input.KeyboardType.Password,
                            autoCorrectEnabled = false,
                        ),
                    )
                    Row {
                        TextButton(
                            onClick = { model.importSshKey(name, text, passphrase, onDone = ::announce) },
                            modifier = Modifier.testTag("import-with-passphrase"),
                        ) { Text(stringResource(R.string.lib_save)) }
                        TextButton(onClick = { model.cancelKeyImport() }, modifier = Modifier.testTag("cancel-passphrase")) {
                            Text(stringResource(R.string.lib_cancel))
                        }
                    }
                }
                if (model.sshKeys.isEmpty()) {
                    Text(stringResource(R.string.ssh_no_keys))
                }
                for (key in model.sshKeys) {
                    Row(
                        Modifier.fillMaxWidth().testTag("ssh-key-" + key.name),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    ) {
                        Text(key.name, Modifier.weight(1f))
                        TextButton(
                            onClick = { model.deleteSshKey(key.name) },
                            modifier = Modifier.testTag("delete-key-" + key.name),
                        ) { Text(stringResource(R.string.lib_delete), color = MaterialTheme.colorScheme.error) }
                    }
                }
                TextButton(
                    onClick = { importLauncher.launch(arrayOf("*/*")) },
                    modifier = Modifier.testTag("import-ssh-key"),
                ) { Text(stringResource(R.string.ssh_import_key)) }
                Text(stringResource(R.string.ssh_known_hosts), style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
                if (model.sshHosts.isEmpty()) {
                    Text(stringResource(R.string.ssh_no_hosts))
                }
                for ((endpoint, hostKey) in model.sshHosts) {
                    Row(
                        Modifier.fillMaxWidth().testTag("ssh-host-" + endpoint),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    ) {
                        Text("$endpoint\n${hostKey.fingerprint}", Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall)
                        TextButton(
                            onClick = { model.deleteSshHost(endpoint) },
                            modifier = Modifier.testTag("delete-host-" + endpoint),
                        ) { Text(stringResource(R.string.lib_delete), color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = dismiss, modifier = Modifier.testTag("close-ssh-keys")) {
                Text(stringResource(R.string.lib_close))
            }
        },
    )
}

private fun queryName(context: android.content.Context, uri: android.net.Uri): String? {
    val columns = arrayOf(android.provider.OpenableColumns.DISPLAY_NAME)
    context.contentResolver.query(uri, columns, null, null)?.use { row ->
        if (row.moveToFirst()) return row.getString(row.getColumnIndexOrThrow(columns[0]))
    }
    return uri.lastPathSegment
}

@Composable
private fun Notice(title: Int, message: Int, dismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(title)) },
        text = { Text(stringResource(message), Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = {
            TextButton(onClick = dismiss, modifier = Modifier.testTag("library-notice-close")) {
                Text(stringResource(R.string.lib_close))
            }
        },
    )
}

@Composable
private fun Question(
    title: String,
    dismiss: () -> Unit,
    action: Int,
    message: String? = null,
    destructive: Boolean = false,
    confirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(title, Modifier.verticalScroll(rememberScrollState())) },
        text = if (message == null) null else ({ Text(message, Modifier.verticalScroll(rememberScrollState())) }),
        confirmButton = {
            TextButton(onClick = confirm, modifier = Modifier.testTag("library-confirm")) {
                Text(stringResource(action), color = if (destructive) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.primary)
            }
        },
        dismissButton = {
            TextButton(onClick = dismiss, modifier = Modifier.testTag("library-cancel")) {
                Text(stringResource(R.string.lib_cancel))
            }
        },
    )
}
