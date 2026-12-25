// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.luiginette.AppTextField
import dev.luiginette.HairlineDivider
import dev.luiginette.InsetShape
import dev.luiginette.LuiginetteCard
import dev.luiginette.OnProminent
import dev.luiginette.ProminentFill
import dev.luiginette.R
import dev.luiginette.SectionLabel
import dev.luiginette.SoftIconButton
import dev.luiginette.insetColor
import dev.luiginette.isDarkColors
import dev.luiginette.luiginetteSwitchColors
import dev.luiginette.prominentButtonColors

@Composable
internal fun ComputerEditor(model: LibraryModel, draft: Draft) {
    BackHandler(onBack = model::closeEditor)
    var hostFocused by remember { mutableStateOf(false) }
    var hostTouched by remember { mutableStateOf(false) }
    val badHost = draft.endpoint == null && (hostTouched || draft.host.isNotEmpty())
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            .safeDrawingPadding().imePadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            Modifier.widthIn(max = 680.dp).fillMaxWidth().padding(start = 12.dp, end = 16.dp, top = 10.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SoftIconButton(onClick = model::closeEditor, modifier = Modifier.testTag("cancel-edit")) {
                Icon(Icons.Default.Close, stringResource(R.string.lib_cancel), Modifier.size(21.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(if (draft.isNew) R.string.lib_add else R.string.lib_edit),
                    Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleLarge,
                )
                Text(
                    stringResource(if (draft.isNew) R.string.lib_editor_subtitle_new else R.string.lib_editor_subtitle_edit),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Button(
                onClick = model::save,
                modifier = Modifier.testTag("save-computer").heightIn(min = 48.dp),
                enabled = !model.writing && draft.endpoint != null && draft.validPort && draft.validTunnelPort,
                shape = CircleShape,
                colors = prominentButtonColors(),
            ) { Text(stringResource(R.string.lib_save), style = MaterialTheme.typography.labelLarge) }
        }
        Column(
            Modifier.widthIn(max = 680.dp).fillMaxWidth().weight(1f)
                .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(top = 8.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            EditorSection(stringResource(R.string.lib_section_address)) {
                AppTextField(
                    draft.name, { if (it.length <= 128) model.draft = draft.copy(name = it) },
                    stringResource(R.string.lib_name),
                    Modifier.fillMaxWidth().testTag("computer-name"),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next), singleLine = true,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    AppTextField(
                        draft.host,
                        { if (it.length <= Endpoint.MAX_ADDRESS_LENGTH) model.draft = draft.copy(host = it) },
                        stringResource(R.string.lib_host),
                        Modifier.weight(1f).testTag("computer-host").onFocusChanged {
                            if (!it.isFocused && hostFocused) {
                                hostTouched = true
                                model.draft = model.draft?.splitAddress()
                            }
                            hostFocused = it.isFocused
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next,
                            autoCorrectEnabled = false),
                        isError = badHost,
                        supportingText = if (badHost) stringResource(R.string.lib_bad_host) else null,
                        singleLine = true,
                    )
                    AppTextField(
                        draft.port, { if (it.length <= 10) model.draft = draft.copy(port = it) },
                        stringResource(R.string.lib_port),
                        Modifier.width(108.dp).testTag("computer-port"),
                        placeholder = Endpoint.DEFAULT_PORT.toString(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
                        isError = !draft.validPort,
                        supportingText = if (!draft.validPort) stringResource(R.string.lib_bad_port) else null,
                        singleLine = true,
                    )
                }
                AppTextField(
                    draft.account, { if (it.length <= 256) model.draft = draft.copy(account = it) },
                    stringResource(R.string.lib_account),
                    Modifier.fillMaxWidth().testTag("computer-account"),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next, autoCorrectEnabled = false),
                    singleLine = true,
                )
                AppTextField(
                    draft.password, { if (it.length <= 256) model.draft = draft.copy(password = it) },
                    stringResource(
                        if (draft.base.computer.passwordCipher != null) R.string.lib_password_saved
                        else R.string.lib_password,
                    ),
                    Modifier.fillMaxWidth().testTag("computer-password"),
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done,
                        autoCorrectEnabled = false),
                    singleLine = true,
                )
            }
            EditorSection(stringResource(R.string.lib_section_security)) {
                Text(stringResource(R.string.lib_protection_label), style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    ChoiceRow(stringResource(R.string.lib_protection_none), draft.protection == SecretProtection.NONE,
                        "protection-none") { model.draft = draft.copy(protection = SecretProtection.NONE) }
                    ChoiceRow(stringResource(R.string.lib_protection_keystore), draft.protection == SecretProtection.KEYSTORE,
                        "protection-keystore") { model.draft = draft.copy(protection = SecretProtection.KEYSTORE) }
                    ChoiceRow(stringResource(R.string.lib_protection_biometric), draft.protection == SecretProtection.BIOMETRIC,
                        "protection-biometric") { model.draft = draft.copy(protection = SecretProtection.BIOMETRIC) }
                }
                Text(stringResource(R.string.lib_protection_hint), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                HairlineDivider()
                SwitchRow(stringResource(R.string.lib_read_only), draft.readOnly, "computer-read-only",
                    description = stringResource(R.string.lib_read_only_hint)) {
                    model.draft = draft.copy(readOnly = it)
                }
                HairlineDivider()
                Text(stringResource(R.string.lib_section_connection), style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                ChoicePills(listOf(
                    PillOption("mode-auto", stringResource(R.string.lib_mode_auto),
                        draft.effectiveMode == ConnectionMode.AUTOMATIC, enabled = !draft.tunnelEnabled) {
                        model.draft = draft.copy(mode = ConnectionMode.AUTOMATIC)
                    },
                    PillOption("mode-hp", stringResource(R.string.lib_mode_hp),
                        draft.effectiveMode == ConnectionMode.HIGH_PERFORMANCE, enabled = !draft.tunnelEnabled) {
                        model.draft = draft.copy(mode = ConnectionMode.HIGH_PERFORMANCE)
                    },
                    PillOption("mode-standard", stringResource(R.string.lib_mode_standard),
                        draft.effectiveMode == ConnectionMode.STANDARD) {
                        model.draft = draft.copy(mode = ConnectionMode.STANDARD)
                    },
                ))
                ChoicePills(listOf(
                    PillOption("quality-adaptive", stringResource(R.string.lib_quality_adaptive),
                        draft.quality == QualityMode.ADAPTIVE) { model.draft = draft.copy(quality = QualityMode.ADAPTIVE) },
                    PillOption("quality-full", stringResource(R.string.lib_quality_full),
                        draft.quality == QualityMode.FULL) { model.draft = draft.copy(quality = QualityMode.FULL) },
                ))
            }
            EditorSection(stringResource(R.string.lib_section_display)) {
                ChoicePills(listOf(
                    PillOption("display-remote", stringResource(R.string.lib_display_remote),
                        draft.displayKind == DisplayKind.REMOTE_DISPLAYS) {
                        model.draft = draft.copy(displayKind = DisplayKind.REMOTE_DISPLAYS)
                    },
                    PillOption("display-fit", stringResource(R.string.lib_display_fit),
                        draft.displayKind == DisplayKind.FIT_TO_DEVICE) {
                        model.draft = draft.copy(displayKind = DisplayKind.FIT_TO_DEVICE)
                    },
                ))
                if (draft.displayKind == DisplayKind.FIT_TO_DEVICE) {
                    HairlineDivider()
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
                HairlineDivider()
                SwitchRow(stringResource(R.string.lib_audio), draft.audioEnabled, "computer-audio") {
                    model.draft = draft.copy(audioEnabled = it)
                }
                SwitchRow(stringResource(R.string.lib_clipboard), draft.clipboardEnabled, "computer-clipboard") {
                    model.draft = draft.copy(clipboardEnabled = it)
                }
            }
            EditorSection(stringResource(R.string.lib_section_tunnel), footer = stringResource(R.string.lib_tunnel_hint)) {
                SwitchRow(stringResource(R.string.lib_tunnel_enable), draft.tunnelEnabled, "computer-tunnel") {
                    model.draft = draft.copy(tunnelEnabled = it)
                }
                if (draft.tunnelEnabled) {
                    HairlineDivider()
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        AppTextField(
                            draft.tunnelHost, { if (it.length <= 256) model.draft = draft.copy(tunnelHost = it) },
                            stringResource(R.string.lib_tunnel_host),
                            Modifier.weight(1f).testTag("tunnel-host"),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next,
                                autoCorrectEnabled = false), singleLine = true,
                        )
                        AppTextField(
                            draft.tunnelPort, { if (it.length <= 10) model.draft = draft.copy(tunnelPort = it) },
                            stringResource(R.string.lib_tunnel_port),
                            Modifier.width(104.dp).testTag("tunnel-port"),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
                            isError = !draft.validTunnelPort, singleLine = true,
                        )
                    }
                    AppTextField(
                        draft.tunnelUsername, { if (it.length <= 256) model.draft = draft.copy(tunnelUsername = it) },
                        stringResource(R.string.lib_tunnel_account),
                        Modifier.fillMaxWidth().testTag("tunnel-account"),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next, autoCorrectEnabled = false),
                        singleLine = true,
                    )
                    AppTextField(
                        draft.tunnelPassword, { if (it.length <= 256) model.draft = draft.copy(tunnelPassword = it) },
                        stringResource(R.string.lib_password),
                        Modifier.fillMaxWidth().testTag("tunnel-password"),
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done,
                            autoCorrectEnabled = false), singleLine = true,
                    )
                    Text(stringResource(R.string.lib_tunnel_key_label), style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        ChoiceRow(stringResource(R.string.lib_protection_none), draft.tunnelKeyName == null, "tunnel-key-none") {
                            model.draft = draft.copy(tunnelKeyName = null)
                        }
                        for (key in model.sshKeys) {
                            ChoiceRow(key.name, draft.tunnelKeyName == key.name, "tunnel-key-" + key.name) {
                                model.draft = draft.copy(tunnelKeyName = key.name)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EditorSection(title: String, footer: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SectionLabel(title, Modifier.padding(start = 4.dp))
        LuiginetteCard(Modifier.fillMaxWidth()) {
            Column(
                Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = content,
            )
        }
        if (footer != null) {
            Text(
                footer,
                Modifier.padding(horizontal = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

internal data class PillOption(
    val tag: String,
    val label: String,
    val selected: Boolean,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
)

@Composable
internal fun ChoicePills(options: List<PillOption>) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = insetColor(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(3.dp).height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            for (option in options) {
                val shape = RoundedCornerShape(13.dp)
                Surface(
                    Modifier.weight(1f).fillMaxHeight().testTag(option.tag).clip(shape)
                        .selectable(option.selected, enabled = option.enabled, role = Role.RadioButton, onClick = option.onClick),
                    shape = shape,
                    color = if (option.selected) ProminentFill else Color.Transparent,
                    contentColor = if (option.selected) OnProminent
                    else if (option.enabled) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                ) {
                    Box(
                        Modifier.fillMaxWidth().heightIn(min = 42.dp).padding(horizontal = 8.dp, vertical = 9.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            option.label, Modifier.fillMaxWidth(),
                            style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center,
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ChoiceRow(label: String, selected: Boolean, tag: String, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(tag)
            .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
            enabled = enabled,
            colors = RadioButtonDefaults.colors(selectedColor = ProminentFill),
        )
        Spacer(Modifier.width(10.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge,
            color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SwitchRow(
    title: String,
    checked: Boolean,
    tag: String,
    description: String? = null,
    onChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag(tag)
            .toggleable(checked, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (description != null) {
                Text(description, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = null, colors = luiginetteSwitchColors())
    }
}
