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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.luiginette.AppDialog
import dev.luiginette.OnProminent
import dev.luiginette.ProminentFill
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
    AppDialog(
        title = stringResource(R.string.settings_title),
        closeLabel = stringResource(R.string.lib_close),
        closeTag = "close-settings",
        onDismiss = dismiss,
    ) { modifier ->
        BoxWithConstraints(modifier) {
            val wide = maxWidth >= 600.dp
            val clipboard: @Composable () -> Unit = {
                SettingsCard(stringResource(R.string.settings_clipboard_mode)) {
                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (mode in dev.luiginette.ClipboardMode.entries) {
                            val label = stringResource(when (mode) {
                                dev.luiginette.ClipboardMode.OFF -> R.string.clipboard_mode_off
                                dev.luiginette.ClipboardMode.EXPLICIT -> R.string.clipboard_mode_explicit
                                dev.luiginette.ClipboardMode.AUTOMATIC -> R.string.clipboard_mode_automatic
                            })
                            val selected = prefs.clipboardMode == mode
                            val shape = RoundedCornerShape(14.dp)
                            Surface(
                                Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp)
                                    .testTag("clipboard-mode-" + mode.name.lowercase()).clip(shape)
                                    .selectable(selected, role = Role.RadioButton) {
                                        model.preferences.update { it.copy(clipboardMode = mode) }
                                    },
                                shape = shape,
                                color = if (selected) ProminentFill else MaterialTheme.colorScheme.surfaceContainerLow,
                                contentColor = if (selected) OnProminent else MaterialTheme.colorScheme.onSurface,
                                border = if (selected) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            ) {
                                Text(label, Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 10.dp),
                                    style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
            val touch: @Composable () -> Unit = {
                SettingsCard(stringResource(R.string.settings_section_input)) {
                    SettingsSwitch(stringResource(R.string.settings_natural_scrolling), prefs.naturalScrolling, "natural-scrolling") { value ->
                        model.preferences.update { it.copy(naturalScrolling = value) }
                    }
                    SettingsSwitch(stringResource(R.string.settings_relative_default), prefs.relativeByDefault, "relative-default") { value ->
                        model.preferences.update { it.copy(relativeByDefault = value) }
                    }
                    Text(stringResource(R.string.settings_pointer_speed), style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Slider(
                            value = prefs.pointerSpeed,
                            onValueChange = { value -> model.preferences.update { it.copy(pointerSpeed = value) } },
                            valueRange = 0.25f..3f, steps = 10,
                            modifier = Modifier.weight(1f).testTag("pointer-speed"),
                        )
                        Spacer(Modifier.width(10.dp))
                        Text("${(prefs.pointerSpeed * 100).toInt()}%",
                            Modifier.widthIn(min = 48.dp).testTag("pointer-speed-value"),
                            style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.End)
                    }
                }
            }
            val audio: @Composable () -> Unit = {
                SettingsCard(stringResource(R.string.settings_section_audio)) {
                    SettingsSwitch(stringResource(R.string.settings_muted_default), prefs.audioMutedByDefault, "muted-default") { value ->
                        model.preferences.update { it.copy(audioMutedByDefault = value) }
                    }
                }
            }
            val scroll = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            if (wide) {
                Row(scroll, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) { clipboard(); audio() }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) { touch() }
                }
            } else {
                Column(scroll.padding(bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    clipboard(); touch(); audio()
                }
            }
        }
    }
}

@Composable
private fun SettingsCard(
    title: String,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Surface(
        Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                trailing?.invoke()
            }
            content()
        }
    }
}

@Composable
private fun SettingsSwitch(title: String, checked: Boolean, tag: String, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(tag)
            .selectable(checked, role = Role.Switch, onClick = { onChange(!checked) }),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun SshManageDialog(model: LibraryModel, dismiss: () -> Unit) {
    val context = LocalContext.current
    val importedText = stringResource(R.string.ssh_key_imported)
    val badKeyText = stringResource(R.string.ssh_key_bad)
    fun announce(outcome: LibraryModel.KeyImport) {
        if (outcome == LibraryModel.KeyImport.NEEDS_PASSPHRASE) return
        val text = if (outcome == LibraryModel.KeyImport.IMPORTED) importedText else badKeyText
        android.widget.Toast.makeText(context, text, android.widget.Toast.LENGTH_LONG).show()
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) Thread {
            try {
                val name = queryName(context, uri) ?: "key"
                val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.readText()
                if (text != null) android.os.Handler(android.os.Looper.getMainLooper()).post {
                    model.importSshKey(name, text, onDone = ::announce)
                }
            } catch (_: Exception) {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    android.widget.Toast.makeText(context, badKeyText, android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }
    LaunchedEffect(Unit) { model.refreshSshStore() }
    AppDialog(
        title = stringResource(R.string.ssh_keys_title),
        closeLabel = stringResource(R.string.lib_close),
        closeTag = "close-ssh-keys",
        onDismiss = dismiss,
    ) { modifier ->
        BoxWithConstraints(modifier) {
            val wide = maxWidth >= 620.dp
            val keys: @Composable () -> Unit = {
                SettingsCard(
                    stringResource(R.string.ssh_keys_section),
                    trailing = {
                        TextButton(
                            onClick = { importLauncher.launch(arrayOf("*/*")) },
                            modifier = Modifier.testTag("import-ssh-key"),
                        ) {
                            Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.ssh_import_key))
                        }
                    },
                ) {
                    if (model.sshKeys.isEmpty()) {
                        EmptySshCard(stringResource(R.string.ssh_no_keys))
                    }
                    for (key in model.sshKeys) {
                        SshRow("ssh-key-" + key.name, "delete-key-" + key.name, { model.deleteSshKey(key.name) }) {
                            Icon(Icons.Default.Lock, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
                            Text(key.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            val hosts: @Composable () -> Unit = {
                SettingsCard(stringResource(R.string.ssh_known_hosts)) {
                    if (model.sshHosts.isEmpty()) {
                        EmptySshCard(stringResource(R.string.ssh_no_hosts))
                    }
                    for ((endpoint, hostKey) in model.sshHosts) {
                        SshRow("ssh-host-" + endpoint, "delete-host-" + endpoint, { model.deleteSshHost(endpoint) }) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(endpoint, style = MaterialTheme.typography.bodyLarge, maxLines = 2,
                                    overflow = TextOverflow.Ellipsis)
                                Text(hostKey.fingerprint, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2,
                                    overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 4.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val pending = model.pendingKeyImport
                if (pending != null) {
                    val (name, text) = pending
                    val passphrase = remember(pending) { mutableStateOf("") }
                    SettingsCard(stringResource(R.string.ssh_key_passphrase_title)) {
                        Text(stringResource(R.string.ssh_key_passphrase_needed, name),
                            style = MaterialTheme.typography.bodyMedium)
                        OutlinedTextField(
                            passphrase.value, { passphrase.value = it }, Modifier.fillMaxWidth().testTag("key-passphrase"),
                            label = { Text(stringResource(R.string.lib_password)) },
                            visualTransformation = PasswordVisualTransformation(), singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically) {
                            TextButton(
                                onClick = { model.cancelKeyImport() },
                                modifier = Modifier.testTag("cancel-passphrase"),
                            ) { Text(stringResource(R.string.lib_cancel)) }
                            Spacer(Modifier.width(8.dp))
                            FilledTonalButton(
                                onClick = { model.importSshKey(name, text, passphrase.value, onDone = ::announce) },
                                modifier = Modifier.testTag("import-with-passphrase"),
                            ) { Text(stringResource(R.string.lib_save)) }
                        }
                    }
                }
                if (wide) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Column(Modifier.weight(1f)) { keys() }
                        Column(Modifier.weight(1f)) { hosts() }
                    }
                } else {
                    keys()
                    hosts()
                }
            }
        }
    }
}

@Composable
private fun SshRow(keyTag: String, deleteTag: String, onDelete: () -> Unit, content: @Composable RowScope.() -> Unit) {
    Surface(
        Modifier.fillMaxWidth().testTag(keyTag),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 10.dp, end = 2.dp).heightIn(min = 52.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            content()
            IconButton(onClick = onDelete, modifier = Modifier.testTag(deleteTag)) {
                Icon(Icons.Default.Delete, stringResource(R.string.lib_delete), Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun EmptySshCard(message: String) {
    Text(message, Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp),
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
