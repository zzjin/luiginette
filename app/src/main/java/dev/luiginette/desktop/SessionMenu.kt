// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette.desktop

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.luiginette.OnProminent
import dev.luiginette.ProminentFill
import dev.luiginette.R
import dev.luiginette.interaction.Zoom
import dev.luiginette.session.ControlMode

private data class MenuEntry(
    val tag: String,
    val label: String,
    val selected: Boolean? = null,
    val destructive: Boolean = false,
    val action: () -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MoreMenu(
    ui: Controls,
    input: DesktopInput,
    actions: DesktopActions,
    enabled: Boolean,
    readOnly: Boolean,
    slots: Int,
    pointsW: Int,
    pointsH: Int,
    pickFile: () -> Unit,
    pickFolder: () -> Unit,
) {
    val context = LocalContext.current
    val dismiss = { ui.panel = Panel.None }
    val options by actions.options.collectAsState()
    // The focusable sheet owns window focus until its exit transition ends.
    var fetch by remember { mutableStateOf(false) }
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(fetch, enabled, focused, ui.panel) {
        if (!enabled || ui.panel != Panel.None) fetch = false
        if (fetch && focused) {
            fetch = false
            actions.fetchClipboard()
        }
    }
    if (ui.panel != Panel.More) return
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = dismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        dragHandle = { BottomSheetDefaults.DragHandle(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.32f)) },
        contentWindowInsets = { overlaySafeInsets() },
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp).padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val display = mutableListOf<MenuEntry>()
            display += MenuEntry(
                "toggle-full-screen",
                stringResource(if (ui.fullScreen) R.string.desk_exit_full else R.string.desk_enter_full),
                selected = ui.fullScreen,
            ) { ui.fullScreen = !ui.fullScreen }
            if (slots < (if (readOnly) 3 else 6)) {
                display += MenuEntry("actual-size", stringResource(R.string.desk_actual_size)) { input.setZoom(Zoom.Actual) }
            }
            if (slots < (if (readOnly) 2 else 3)) {
                display += MenuEntry("scale-to-fit", stringResource(R.string.desk_fit)) { input.setZoom(Zoom.Fit) }
            }
            if (options.canHighPerformance) {
                display += MenuEntry(
                    "toggle-high-performance",
                    stringResource(if (options.highPerformance) R.string.standard_mode else R.string.high_performance),
                    selected = options.highPerformance,
                ) {
                    if (options.highPerformance) actions.stopHighPerformance()
                    else if (pointsW > 0 && pointsH > 0) {
                        actions.startHighPerformance(pointsW, pointsH, actions.hpScale())
                    } else {
                        input.viewport.value?.layout?.let { layout ->
                            actions.startHighPerformance(layout.frameWidth / 2, layout.frameHeight / 2, actions.hpScale())
                        }
                    }
                }
            }
            if (options.highPerformance && actions.audioEnabled()) {
                display += MenuEntry("mute-sound", stringResource(R.string.mute_sound), selected = actions.isAudioMuted()) {
                    actions.setAudioMuted(!actions.isAudioMuted())
                }
            }
            if (options.highPerformance) {
                display += MenuEntry("high-dynamic-range", stringResource(R.string.lib_hdr), selected = actions.hdrEnabled()) {
                    actions.setHdrEnabled(!actions.hdrEnabled())
                }
            }
            if (!options.highPerformance) {
                display += MenuEntry("adaptive-quality", stringResource(R.string.adaptive_quality), selected = options.adaptive) {
                    actions.quality(!options.adaptive)
                }
            }
            Section(stringResource(R.string.menu_section_display)) { Tiles(display, dismiss) }

            if (!options.highPerformance && (options.displays.size > 1 || options.selected != null)) {
                Section(stringResource(R.string.menu_section_displays)) {
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Pill("all-displays", stringResource(R.string.all_displays), options.selected == null) {
                            dismiss(); actions.selectDisplay(null)
                        }
                        options.displays.forEachIndexed { index, id ->
                            Pill("display-$index", stringResource(R.string.display_number, index + 1), options.selected == id) {
                                dismiss(); actions.selectDisplay(id)
                            }
                        }
                    }
                }
            }

            val inputTiles = mutableListOf<MenuEntry>()
            if (enabled) {
                if (slots < 4) {
                    inputTiles += MenuEntry(
                        "toggle-input-mode",
                        stringResource(if (ui.relative) R.string.desk_relative else R.string.desk_touch),
                        selected = ui.relative,
                    ) {
                        ui.touchChosen = true; ui.nativeTouch = false; ui.relative = !ui.relative
                    }
                }
                if (options.canTouch) {
                    inputTiles += MenuEntry("native-touch", stringResource(R.string.native_touch), selected = ui.nativeTouch) {
                        ui.touchChosen = true; ui.relative = false; ui.nativeTouch = !ui.nativeTouch
                    }
                }
                if (slots < 3) {
                    inputTiles += MenuEntry("input-panel", stringResource(R.string.desk_keyboard)) {
                        ui.macDeck = false; ui.keyboard = true; ui.collapsed = true
                    }
                }
                inputTiles += MenuEntry("mac-deck-toggle", stringResource(R.string.desk_mac_deck), selected = ui.macDeck) {
                    ui.keyboard = false; ui.macDeck = !ui.macDeck
                    if (ui.macDeck) ui.collapsed = true
                }
            }
            if (!readOnly) {
                inputTiles += MenuEntry("view-only", stringResource(R.string.desk_read_only), selected = ui.viewOnly) {
                    ui.viewOnly = !ui.viewOnly
                }
            }
            if (inputTiles.isNotEmpty()) Section(stringResource(R.string.menu_section_input)) { Tiles(inputTiles, dismiss) }

            if (!readOnly) {
                Section(stringResource(R.string.menu_section_control)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for ((mode, tagRes) in listOf(
                            ControlMode.OBSERVE to "control-observe",
                            ControlMode.CONTROL to "control-control",
                            ControlMode.EXCLUSIVE to "control-exclusive",
                        )) {
                            val label = stringResource(when (mode) {
                                ControlMode.OBSERVE -> R.string.control_observe
                                ControlMode.CONTROL -> R.string.control_control
                                ControlMode.EXCLUSIVE -> R.string.control_exclusive
                            })
                            Pill(tagRes, label, options.controlMode == mode, Modifier.weight(1f)) {
                                dismiss(); actions.setControlMode(mode)
                            }
                        }
                    }
                }
            }
            if (options.canCurtain) {
                val curtain = MenuEntry("curtain-mode", stringResource(R.string.curtain_mode), selected = options.isCurtained) {
                    if (options.isCurtained) actions.setCurtained(false) else ui.panel = Panel.Curtain
                }
                Tiles(listOf(curtain), dismiss)
            } else if (options.curtain != null) {
                curtainUnavailableString(options.curtainUnavailable)?.let { reason ->
                    Surface(
                        Modifier.fillMaxWidth().testTag("curtain-mode-unavailable"),
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.6f),
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ) {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                            Text(stringResource(R.string.curtain_mode), style = MaterialTheme.typography.labelLarge)
                            Text(stringResource(reason), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }

            val clipboard = mutableListOf<MenuEntry>()
            if (enabled) {
                if (slots < 5) {
                    clipboard += MenuEntry("paste-text", stringResource(R.string.desk_type_clipboard)) {
                        input.reset(); context.paste(actions, true)
                    }
                }
                clipboard += MenuEntry("send-clipboard", stringResource(R.string.desk_send_clipboard)) {
                    context.paste(actions, false)
                }
                clipboard += MenuEntry("fetch-clipboard", stringResource(R.string.desk_fetch_clipboard)) { fetch = true }
                if (options.canUpload) {
                    clipboard += MenuEntry("send-file", stringResource(R.string.send_file)) { pickFile() }
                    clipboard += MenuEntry("send-folder", stringResource(R.string.send_folder)) { pickFolder() }
                }
            }
            // Independent SSH file access does not require desktop input permission.
            clipboard += MenuEntry("open-files", stringResource(R.string.files_title)) { ui.panel = Panel.Files }
            if (clipboard.isNotEmpty()) Section(stringResource(R.string.menu_section_clipboard)) { Tiles(clipboard, dismiss) }

            val bottom = mutableListOf(
                MenuEntry("session-details", stringResource(R.string.desk_details)) { ui.panel = Panel.Details },
                MenuEntry("disconnect", stringResource(R.string.desk_disconnect), destructive = true) {
                    ui.panel = Panel.Disconnect
                },
            )
            if (!readOnly) {
                bottom.add(0, MenuEntry("keyboard-shortcuts", stringResource(R.string.shortcuts)) { ui.panel = Panel.Shortcuts })
            }
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (entry in bottom) {
                    val shape = RoundedCornerShape(14.dp)
                    val background = if (entry.destructive) MaterialTheme.colorScheme.errorContainer
                    else MaterialTheme.colorScheme.surfaceContainerHigh
                    val ink = if (entry.destructive) MaterialTheme.colorScheme.onErrorContainer
                    else MaterialTheme.colorScheme.onSurface
                    Surface(
                        Modifier.weight(1f).fillMaxHeight().testTag(entry.tag).clip(shape)
                            .clickable(role = Role.Button) { dismiss(); entry.action() },
                        shape = shape, color = background, contentColor = ink,
                    ) {
                        Box(
                            Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 6.dp, vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                entry.label, Modifier.fillMaxWidth(),
                                style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center,
                                maxLines = 2, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            title, Modifier.padding(start = 2.dp).semantics { heading() },
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        content()
    }
}

@Composable
private fun Tiles(entries: List<MenuEntry>, onDismiss: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        entries.chunked(2).forEach { row ->
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (row.size == 1) {
                    Tile(row[0], Modifier.fillMaxWidth().fillMaxHeight(), onDismiss)
                } else {
                    row.forEach { entry -> Tile(entry, Modifier.weight(1f).fillMaxHeight(), onDismiss) }
                }
            }
        }
    }
}

@Composable
private fun Tile(entry: MenuEntry, modifier: Modifier, onDismiss: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    val background = when {
        entry.destructive -> MaterialTheme.colorScheme.errorContainer
        entry.selected == true -> ProminentFill
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val ink = when {
        entry.destructive -> MaterialTheme.colorScheme.onErrorContainer
        entry.selected == true -> OnProminent
        else -> MaterialTheme.colorScheme.onSurface
    }
    val state = if (entry.selected == true) stringResource(R.string.state_on) else stringResource(R.string.state_off)
    val interaction = if (entry.selected != null) {
        Modifier.toggleable(value = entry.selected, role = Role.Switch) { onDismiss(); entry.action() }
            .semantics { stateDescription = state }
    } else {
        Modifier.clickable(role = Role.Button) { onDismiss(); entry.action() }
    }
    Surface(
        modifier = modifier.heightIn(min = 52.dp).testTag(entry.tag).clip(shape).then(interaction),
        shape = shape, color = background, contentColor = ink,
        border = if (entry.selected == true || entry.destructive) null
        else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(entry.label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (entry.selected == true) Icon(Icons.Default.Check, null, Modifier.width(18.dp))
        }
    }
}

@Composable
private fun Pill(
    tag: String,
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = CircleShape
    Surface(
        modifier = modifier.heightIn(min = 44.dp).testTag(tag).clip(shape)
            .selectable(selected, role = Role.RadioButton, onClick = onClick),
        shape = shape,
        color = if (selected) ProminentFill else MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = if (selected) OnProminent else MaterialTheme.colorScheme.onSurface,
        border = if (selected) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (selected) {
                Icon(Icons.Default.Check, null, Modifier.width(16.dp))
                Spacer(Modifier.width(4.dp))
            }
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
