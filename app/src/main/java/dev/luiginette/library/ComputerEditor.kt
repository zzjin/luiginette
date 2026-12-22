// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.luiginette.R

@Composable
internal fun ComputerEditor(model: LibraryModel, draft: Draft) {
    BackHandler(onBack = model::closeEditor)
    var hostFocused by remember { mutableStateOf(false) }
    var hostTouched by remember { mutableStateOf(false) }
    val badHost = draft.endpoint == null && (hostTouched || draft.host.isNotEmpty())
    Column(Modifier.safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(
            Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = model::closeEditor, modifier = Modifier.testTag("cancel-edit")) {
                Icon(Icons.Default.Close, stringResource(R.string.lib_cancel))
            }
            Text(
                stringResource(if (draft.isNew) R.string.lib_add else R.string.lib_edit),
                Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge,
            )
            TextButton(
                onClick = model::save, modifier = Modifier.testTag("save-computer"),
                enabled = !model.writing && draft.endpoint != null && draft.validPort,
            ) { Text(stringResource(R.string.lib_save)) }
        }
        Column(
            Modifier.widthIn(max = 640.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                value = draft.name,
                onValueChange = { if (it.length <= 128) model.draft = draft.copy(name = it) },
                modifier = Modifier.fillMaxWidth().testTag("computer-name"),
                label = { Text(stringResource(R.string.lib_name)) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                singleLine = true,
            )
            OutlinedTextField(
                value = draft.host,
                onValueChange = { if (it.length <= Endpoint.MAX_ADDRESS_LENGTH) model.draft = draft.copy(host = it) },
                modifier = Modifier.fillMaxWidth().testTag("computer-host").onFocusChanged {
                    if (!it.isFocused && hostFocused) {
                        hostTouched = true
                        model.draft = model.draft?.splitAddress()
                    }
                    hostFocused = it.isFocused
                },
                label = { Text(stringResource(R.string.lib_host)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next,
                    autoCorrectEnabled = false),
                isError = badHost,
                supportingText = if (badHost) ({ Text(stringResource(R.string.lib_bad_host)) }) else null,
                singleLine = true,
            )
            OutlinedTextField(
                value = draft.port,
                onValueChange = { if (it.length <= 10) model.draft = draft.copy(port = it) },
                modifier = Modifier.fillMaxWidth().testTag("computer-port"),
                label = { Text(stringResource(R.string.lib_port)) },
                placeholder = { Text(Endpoint.DEFAULT_PORT.toString()) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
                isError = !draft.validPort,
                supportingText = if (!draft.validPort) ({ Text(stringResource(R.string.lib_bad_port)) }) else null,
                singleLine = true,
            )
            OutlinedTextField(
                value = draft.account,
                onValueChange = { if (it.length <= 256) model.draft = draft.copy(account = it) },
                modifier = Modifier.fillMaxWidth().testTag("computer-account"),
                label = { Text(stringResource(R.string.lib_account)) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next, autoCorrectEnabled = false),
                singleLine = true,
            )
            OutlinedTextField(
                value = draft.password,
                onValueChange = { if (it.length <= 256) model.draft = draft.copy(password = it) },
                modifier = Modifier.fillMaxWidth().testTag("computer-password"),
                label = {
                    Text(
                        stringResource(
                            if (draft.base.computer.passwordCipher != null) R.string.lib_password_saved
                            else R.string.lib_password,
                        ),
                    )
                },
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password, imeAction = ImeAction.Done, autoCorrectEnabled = false,
                ),
                singleLine = true,
            )
            ChoiceRow(stringResource(R.string.lib_protection_none), draft.protection == SecretProtection.NONE,
                "protection-none") { model.draft = draft.copy(protection = SecretProtection.NONE) }
            ChoiceRow(stringResource(R.string.lib_protection_keystore), draft.protection == SecretProtection.KEYSTORE,
                "protection-keystore") { model.draft = draft.copy(protection = SecretProtection.KEYSTORE) }
            ChoiceRow(stringResource(R.string.lib_protection_biometric), draft.protection == SecretProtection.BIOMETRIC,
                "protection-biometric") { model.draft = draft.copy(protection = SecretProtection.BIOMETRIC) }
            Text(stringResource(R.string.lib_section_connection), style = MaterialTheme.typography.titleSmall)
            ChoiceRow(stringResource(R.string.lib_mode_auto), draft.effectiveMode == ConnectionMode.AUTOMATIC,
                "mode-auto", enabled = !draft.tunnelEnabled) { model.draft = draft.copy(mode = ConnectionMode.AUTOMATIC) }
            ChoiceRow(stringResource(R.string.lib_mode_hp), draft.effectiveMode == ConnectionMode.HIGH_PERFORMANCE,
                "mode-hp", enabled = !draft.tunnelEnabled) {
                model.draft = draft.copy(mode = ConnectionMode.HIGH_PERFORMANCE)
            }
            ChoiceRow(stringResource(R.string.lib_mode_standard), draft.effectiveMode == ConnectionMode.STANDARD,
                "mode-standard") { model.draft = draft.copy(mode = ConnectionMode.STANDARD) }
            ChoiceRow(stringResource(R.string.lib_quality_adaptive), draft.quality == QualityMode.ADAPTIVE,
                "quality-adaptive") { model.draft = draft.copy(quality = QualityMode.ADAPTIVE) }
            ChoiceRow(stringResource(R.string.lib_quality_full), draft.quality == QualityMode.FULL,
                "quality-full") { model.draft = draft.copy(quality = QualityMode.FULL) }
            Text(stringResource(R.string.lib_section_display), style = MaterialTheme.typography.titleSmall)
            ChoiceRow(stringResource(R.string.lib_display_remote), draft.displayKind == DisplayKind.REMOTE_DISPLAYS,
                "display-remote") { model.draft = draft.copy(displayKind = DisplayKind.REMOTE_DISPLAYS) }
            ChoiceRow(stringResource(R.string.lib_display_fit), draft.displayKind == DisplayKind.FIT_TO_DEVICE,
                "display-fit") { model.draft = draft.copy(displayKind = DisplayKind.FIT_TO_DEVICE) }
            if (draft.displayKind == DisplayKind.FIT_TO_DEVICE) {
                SwitchRow(stringResource(R.string.lib_retina), draft.prefersRetina, "computer-retina") {
                    model.draft = draft.copy(prefersRetina = it)
                }
                SwitchRow(stringResource(R.string.lib_hdr), draft.hdrEnabled, "computer-hdr") {
                    model.draft = draft.copy(hdrEnabled = it)
                }
                SwitchRow(stringResource(R.string.lib_second_display), draft.secondaryDisplay, "computer-second-display") {
                    model.draft = draft.copy(secondaryDisplay = it)
                }
            }
            Text(stringResource(R.string.lib_section_audio_clipboard), style = MaterialTheme.typography.titleSmall)
            SwitchRow(stringResource(R.string.lib_audio), draft.audioEnabled, "computer-audio") {
                model.draft = draft.copy(audioEnabled = it)
            }
            SwitchRow(stringResource(R.string.lib_clipboard), draft.clipboardEnabled, "computer-clipboard") {
                model.draft = draft.copy(clipboardEnabled = it)
            }
            Text(stringResource(R.string.lib_section_tunnel), style = MaterialTheme.typography.titleSmall)
            SwitchRow(stringResource(R.string.lib_section_tunnel), draft.tunnelEnabled, "computer-tunnel") {
                model.draft = draft.copy(tunnelEnabled = it)
            }
            if (draft.tunnelEnabled) {
                Text(stringResource(R.string.lib_tunnel_hint), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(draft.tunnelHost, { if (it.length <= 256) model.draft = draft.copy(tunnelHost = it) },
                    Modifier.fillMaxWidth().testTag("tunnel-host"), label = { Text(stringResource(R.string.lib_tunnel_host)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next,
                        autoCorrectEnabled = false), singleLine = true)
                OutlinedTextField(draft.tunnelPort, { if (it.length <= 10) model.draft = draft.copy(tunnelPort = it) },
                    Modifier.fillMaxWidth().testTag("tunnel-port"), label = { Text(stringResource(R.string.lib_tunnel_port)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
                    isError = !draft.validTunnelPort, singleLine = true)
                OutlinedTextField(draft.tunnelUsername,
                    { if (it.length <= 256) model.draft = draft.copy(tunnelUsername = it) },
                    Modifier.fillMaxWidth().testTag("tunnel-account"),
                    label = { Text(stringResource(R.string.lib_tunnel_account)) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next, autoCorrectEnabled = false),
                    singleLine = true)
                OutlinedTextField(draft.tunnelPassword,
                    { if (it.length <= 256) model.draft = draft.copy(tunnelPassword = it) },
                    Modifier.fillMaxWidth().testTag("tunnel-password"),
                    label = { Text(stringResource(R.string.lib_password)) },
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done,
                        autoCorrectEnabled = false), singleLine = true)
                ChoiceRow(stringResource(R.string.lib_protection_none), draft.tunnelKeyName == null,
                    "tunnel-key-none") { model.draft = draft.copy(tunnelKeyName = null) }
                for (key in model.sshKeys) {
                    ChoiceRow(key.name, draft.tunnelKeyName == key.name, "tunnel-key-" + key.name) {
                        model.draft = draft.copy(tunnelKeyName = key.name)
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("computer-read-only")
                    .toggleable(draft.readOnly, role = Role.Switch, onValueChange = { model.draft = draft.copy(readOnly = it) })
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.lib_read_only), style = MaterialTheme.typography.bodyLarge)
                    Text(stringResource(R.string.lib_read_only_hint), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.width(12.dp))
                Switch(checked = draft.readOnly, onCheckedChange = null)
            }
        }
    }
}

@Composable
private fun ChoiceRow(label: String, selected: Boolean, tag: String, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(tag)
            .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected, onClick = null, enabled = enabled)
        Spacer(Modifier.width(12.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge,
            color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SwitchRow(title: String, checked: Boolean, tag: String, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag(tag)
            .toggleable(checked, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = null)
    }
}
