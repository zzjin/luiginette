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
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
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
                            val shape = RoundedCornerShape(12.dp)
                            Surface(
                                Modifier.weight(1f).fillMaxHeight().testTag("clipboard-mode-" + mode.name.lowercase()).clip(shape)
                                    .selectable(selected, role = Role.RadioButton) {
                                        model.preferences.update { it.copy(clipboardMode = mode) }
                                    },
                                shape = shape,
                                color = if (selected) ProminentFill else MaterialTheme.colorScheme.surfaceContainerLow,
                                contentColor = if (selected) OnProminent else MaterialTheme.colorScheme.onSurface,
                            ) {
                                Box(
                                    Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(horizontal = 6.dp, vertical = 8.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(label, Modifier.fillMaxWidth(),
                                        style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center,
                                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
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
internal fun SettingsCard(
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
