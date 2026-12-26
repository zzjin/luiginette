// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.desktop

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow

import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import net.zzjin.luiginette.CardSection
import net.zzjin.luiginette.HairlineDivider
import net.zzjin.luiginette.KeepDialogSystemBarsHidden
import net.zzjin.luiginette.LuiginetteCard
import net.zzjin.luiginette.R
import net.zzjin.luiginette.SectionLabel
import net.zzjin.luiginette.SheetShape
import net.zzjin.luiginette.SoftIconButton
import net.zzjin.luiginette.cardColor
import net.zzjin.luiginette.hairlineColor
import net.zzjin.luiginette.insetColor
import net.zzjin.luiginette.overlaySafeInsets
import net.zzjin.luiginette.interaction.Shortcut
import net.zzjin.luiginette.interaction.ShortcutCatalog
import net.zzjin.luiginette.session.ControlMode
import net.zzjin.luiginette.session.SessionState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SessionSheet(
    fullScreen: Boolean,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = SheetShape,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        dragHandle = {
            Box(Modifier.padding(top = 10.dp, bottom = 8.dp)) {
                Box(
                    Modifier.size(38.dp, 4.dp).background(
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.24f),
                        CircleShape,
                    ),
                )
            }
        },
        contentWindowInsets = { overlaySafeInsets() },
    ) {
        KeepDialogSystemBarsHidden(fullScreen)
        Column(Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
internal fun MoreMenu(
    ui: Controls,
    actions: DesktopActions,
    name: String,
    size: IntSize,
    input: DesktopInput,
) {
    if (ui.panel != Panel.More) return
    val dismiss = { ui.panel = Panel.None }
    val options by actions.options.collectAsState()
    var details by remember { mutableStateOf(false) }
    SessionSheet(ui.fullScreen, onDismiss = dismiss) {
        if (details) {
            PageHeader(stringResource(R.string.desk_details)) { details = false }
        } else {
            SessionHeader(name, options) { details = true }
        }
        key(details) {
            Column(
                Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp).padding(bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (details) {
                    DetailsPage(name, size, actions, options, input)
                } else {
                    RootPage(ui, actions, options, dismiss)
                }
            }
        }
    }
}

@Composable
internal fun FilesMenu(
    ui: Controls,
    actions: DesktopActions,
    enabled: Boolean,
    pickFile: () -> Unit,
    pickFolder: () -> Unit,
    onSftpUpload: (String) -> Unit,
) {
    if (ui.panel != Panel.Files) return
    val dismiss = { ui.panel = Panel.None }
    val options by actions.options.collectAsState()
    var browser by remember { mutableStateOf(false) }
    SessionSheet(ui.fullScreen, onDismiss = dismiss) {
        if (browser) {
            PageHeader(stringResource(R.string.files_title)) { browser = false }
        } else {
            Text(
                stringResource(R.string.files_title),
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 2.dp, bottom = 10.dp)
                    .semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
            )
        }
        key(browser) {
            Column(
                Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp).padding(bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (browser) {
                    FilesContent(actions, onSftpUpload, Modifier.fillMaxWidth())
                } else {
                    FilesPage(options, enabled, dismiss, pickFile, pickFolder) { browser = true }
                }
            }
        }
    }
}

@Composable
private fun SessionHeader(name: String, options: SessionState, onDetails: () -> Unit) {
    val mode = stringResource(
        when {
            !options.highPerformance -> R.string.desk_mode
            options.statistics?.videoCodec == "hevc" -> R.string.desk_mode_hp_hevc
            else -> R.string.desk_mode_hp
        },
    )
    BoxWithConstraints(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 2.dp, bottom = 6.dp)) {
        val wide = maxWidth >= 420.dp
        if (wide) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    name,
                    Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    mode,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
                LockBadge()
                InfoButton(onDetails)
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                Column(
                    Modifier.weight(1f).padding(top = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        name,
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { heading() },
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            mode,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                        LockBadge()
                    }
                }
                InfoButton(onDetails)
            }
        }
    }
}

@Composable
private fun LockBadge() {
    Icon(
        Icons.Default.Lock,
        contentDescription = stringResource(R.string.desk_encryption),
        modifier = Modifier.size(14.dp).testTag("session-lock"),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun InfoButton(onDetails: () -> Unit) {
    SoftIconButton(
        onClick = onDetails,
        modifier = Modifier.testTag("session-details"),
        containerColor = insetColor(),
    ) {
        Icon(
            Icons.Default.Info,
            contentDescription = stringResource(R.string.desk_details),
            modifier = Modifier.size(22.dp),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RootPage(
    ui: Controls,
    actions: DesktopActions,
    options: SessionState,
    dismiss: () -> Unit,
) {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Section(stringResource(R.string.quick_actions)) {
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val audioAvailable = options.highPerformance && actions.audioEnabled()
                val audioUnavailable = stringResource(
                    if (options.highPerformance) R.string.desk_audio_disabled else R.string.desk_no_audio,
                )
                AudioQuickButton(
                    available = audioAvailable,
                    muted = actions.isAudioMuted(),
                    unavailable = audioUnavailable,
                    onToggle = {
                        val next = !actions.isAudioMuted()
                        actions.setAudioMuted(next)
                        Toast.makeText(
                            context,
                            if (next) R.string.desk_audio_off else R.string.desk_audio_on,
                            Toast.LENGTH_SHORT,
                        ).show()
                    },
                    onUnavailable = {
                        Toast.makeText(context, audioUnavailable, Toast.LENGTH_SHORT).show()
                    },
                )
                if (options.highPerformance) {
                    QuickChip(
                        tag = "high-dynamic-range",
                        label = stringResource(R.string.hdr_label),
                        glyph = Glyph.Hdr,
                        selected = actions.hdrEnabled(),
                    ) { actions.setHdrEnabled(!actions.hdrEnabled()) }
                } else {
                    QuickChip(
                        tag = "adaptive-quality",
                        label = stringResource(R.string.adaptive_quality),
                        glyph = Glyph.Adaptive,
                        selected = options.adaptive,
                    ) { actions.quality(!options.adaptive) }
                    QuickChip(
                        tag = "curtain-mode",
                        label = stringResource(if (options.isCurtained) R.string.curtain_mode_active else R.string.curtain_mode),
                        glyph = Glyph.Curtain,
                        selected = options.isCurtained,
                        enabled = options.canCurtain,
                    ) {
                        if (options.isCurtained) {
                            actions.setCurtained(false)
                            Toast.makeText(context, R.string.curtain_lowered_toast, Toast.LENGTH_SHORT).show()
                        } else {
                            ui.panel = Panel.Curtain
                        }
                    }
                }
            }
            if (!options.highPerformance && options.curtain != null && !options.canCurtain) {
                curtainUnavailableString(options.curtainUnavailable)?.let { reason ->
                    Text(
                        stringResource(reason),
                        Modifier.padding(start = 4.dp, top = 2.dp).testTag("curtain-mode-unavailable"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        if (!options.highPerformance && (options.displays.size > 1 || options.selected != null)) {
            Section(stringResource(R.string.menu_section_displays)) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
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

        val effectiveMode = if (!options.canControl) ControlMode.OBSERVE else options.controlMode
        Section(stringResource(R.string.menu_section_control)) {
            LuiginetteCard(Modifier.fillMaxWidth()) {
                Column(
                    Modifier.fillMaxWidth().padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for ((mode, tag) in listOf(
                            ControlMode.OBSERVE to "control-observe",
                            ControlMode.CONTROL to "control-control",
                            ControlMode.EXCLUSIVE to "control-exclusive",
                        )) {
                            val label = stringResource(when (mode) {
                                ControlMode.OBSERVE -> R.string.control_observe
                                ControlMode.CONTROL -> R.string.control_control
                                ControlMode.EXCLUSIVE -> R.string.control_exclusive
                            })
                            Pill(
                                tag = tag,
                                label = label,
                                selected = effectiveMode == mode,
                                modifier = Modifier.weight(1f),
                                enabled = mode == ControlMode.OBSERVE || options.canControl,
                            ) { actions.setControlMode(mode) }
                        }
                    }
                    Text(
                        stringResource(when (effectiveMode) {
                            ControlMode.OBSERVE -> R.string.control_observe_desc
                            ControlMode.CONTROL -> R.string.control_control_desc
                            ControlMode.EXCLUSIVE -> R.string.control_exclusive_desc
                        }),
                        Modifier.padding(horizontal = 3.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (!options.canControl) {
                        Text(
                            stringResource(R.string.control_unavailable_note),
                            Modifier.padding(horizontal = 3.dp).testTag("control-unavailable"),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (!options.highPerformance) {
                        Text(
                            stringResource(R.string.control_curtain_note),
                            Modifier.padding(horizontal = 3.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AudioQuickButton(
    available: Boolean,
    muted: Boolean,
    unavailable: String,
    onToggle: () -> Unit,
    onUnavailable: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    if (available) {
        val description = stringResource(if (muted) R.string.unmute_sound else R.string.mute_sound)
        val state = stringResource(if (muted) R.string.desk_audio_off else R.string.desk_audio_on)
        Surface(
            modifier = Modifier.size(42.dp).testTag("audio-toggle").clip(shape)
                .clickable(role = Role.Button, onClick = onToggle)
                .semantics {
                    contentDescription = description
                    stateDescription = state
                },
            shape = shape,
            color = if (!muted) MaterialTheme.colorScheme.primary else cardColor(),
            contentColor = if (!muted) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
            border = if (!muted) null else BorderStroke(0.75.dp, hairlineColor()),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Glyph(if (muted) Glyph.VolumeOff else Glyph.VolumeUp, true,
                    if (!muted) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface)
            }
        }
    } else {
        Surface(
            modifier = Modifier.size(42.dp).testTag("audio-toggle").clip(shape)
                .clickable(role = Role.Button, onClick = onUnavailable)
                .semantics { contentDescription = unavailable },
            shape = shape,
            color = cardColor(),
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            border = BorderStroke(0.75.dp, hairlineColor()),
        ) {
            Box(Modifier.alpha(0.55f), contentAlignment = Alignment.Center) {
                Glyph(Glyph.VolumeOff, true, MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun QuickChip(
    tag: String,
    label: String,
    glyph: Glyph,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    val ink = when {
        selected -> MaterialTheme.colorScheme.onPrimary
        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        else -> MaterialTheme.colorScheme.onSurface
    }
    val state = stringResource(if (selected) R.string.state_on else R.string.state_off)
    Surface(
        modifier = Modifier.heightIn(min = 42.dp).testTag(tag).clip(shape)
            .toggleable(value = selected, enabled = enabled, role = Role.Switch) {
                onClick()
            }
            .semantics { stateDescription = state },
        shape = shape,
        color = if (selected) MaterialTheme.colorScheme.primary else cardColor(),
        contentColor = ink,
        border = if (selected) null else BorderStroke(0.75.dp, hairlineColor()),
    ) {
        Row(
            Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Glyph(glyph, enabled, if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant)
            Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun FilesPage(
    options: SessionState,
    enabled: Boolean,
    dismiss: () -> Unit,
    pickFile: () -> Unit,
    pickFolder: () -> Unit,
    onOpenFiles: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (options.canUpload) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LuiginetteCard(Modifier.fillMaxWidth()) {
                    ActionRow(
                        tag = "send-file",
                        label = stringResource(R.string.send_file),
                        subtitle = stringResource(R.string.send_file_subtitle),
                        enabled = enabled,
                        trailing = stringResource(R.string.send_to_mac_direction),
                    ) { dismiss(); pickFile() }
                    HairlineDivider(Modifier.padding(start = 16.dp))
                    ActionRow(
                        tag = "send-folder",
                        label = stringResource(R.string.send_folder),
                        subtitle = stringResource(R.string.send_folder_subtitle),
                        enabled = enabled,
                        trailing = stringResource(R.string.send_to_mac_direction),
                    ) { dismiss(); pickFolder() }
                }
            }
        }
        LuiginetteCard(Modifier.fillMaxWidth()) {
            MenuRow(
                tag = "open-files",
                label = stringResource(R.string.files_transfers_row),
                subtitle = stringResource(R.string.files_transfers_subtitle),
                onClick = onOpenFiles,
            )
        }
    }
}

@Composable
private fun ActionRow(
    tag: String,
    label: String,
    subtitle: String,
    enabled: Boolean,
    trailing: String,
    onClick: () -> Unit,
) {
    val ink = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    val subInk = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else ink
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 58.dp).testTag(tag)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(label, style = MaterialTheme.typography.bodyLarge, color = ink,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = subInk,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Surface(
            shape = CircleShape,
            color = insetColor(),
            contentColor = subInk,
            border = BorderStroke(0.75.dp, hairlineColor()),
        ) {
            Text(
                trailing,
                Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
            )
        }
    }
}

@Composable
internal fun ShortcutsPanel(actions: DesktopActions, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    BoxWithConstraints(modifier) {
        val columns = (maxWidth / 112.dp).toInt().coerceIn(2, 7)
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 6.dp).padding(bottom = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (category in ShortcutCatalog.categories) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        stringResource(shortcutCategoryTitle(category)),
                        Modifier.padding(start = 4.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.62f),
                    )
                    val shortcuts = ShortcutCatalog.inCategory(category)
                    for (row in shortcuts.chunked(columns)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (shortcut in row) {
                                ShortcutKey(
                                    shortcut = shortcut,
                                    context = context,
                                    modifier = Modifier.weight(1f),
                                    onClick = { actions.performShortcut(shortcut.id) },
                                )
                            }
                            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
        }
    }
}

private fun shortcutCategoryTitle(category: String): Int = when (category) {
    "system" -> R.string.shortcut_title_system
    "windows" -> R.string.shortcut_title_windows
    "editing" -> R.string.shortcut_title_editing
    else -> R.string.shortcut_title_screenshots
}

@Composable
private fun ShortcutKey(
    shortcut: Shortcut,
    context: android.content.Context,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val resSuffix = shortcut.id.replace('.', '_')
    val fullRes = context.resources.getIdentifier("shortcut_$resSuffix", "string", context.packageName)
    val fullTitle = if (fullRes != 0) stringResource(fullRes) else shortcut.id
    val shortRes = context.resources.getIdentifier("shortcut_short_$resSuffix", "string", context.packageName)
    val label = if (shortRes != 0) stringResource(shortRes) else fullTitle
    val shape = RoundedCornerShape(8.dp)
    Surface(
        modifier = modifier.heightIn(min = 34.dp).testTag("shortcut-" + shortcut.id.replace('.', '-')).clip(shape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "$fullTitle  ${shortcut.symbols}" },
        shape = shape,
        color = KeyControlFace,
        contentColor = Color.White,
        border = Rim,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                shortcut.symbols,
                Modifier.clearAndSetSemantics {},
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = Color.White,
            )
            Text(
                label,
                Modifier.clearAndSetSemantics {},
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.72f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun DetailsPage(
    name: String,
    size: IntSize,
    actions: DesktopActions,
    options: SessionState,
    input: DesktopInput,
) {
    val mode = stringResource(
        when {
            !options.highPerformance -> R.string.desk_mode
            options.statistics?.videoCodec == "hevc" -> R.string.desk_mode_hp_hevc
            else -> R.string.desk_mode_hp
        },
    )
    val control = stringResource(when (if (!options.canControl) ControlMode.OBSERVE else options.controlMode) {
        ControlMode.OBSERVE -> R.string.control_observe
        ControlMode.CONTROL -> R.string.control_control
        ControlMode.EXCLUSIVE -> R.string.control_exclusive
    })
    val sound = stringResource(when {
        !options.highPerformance -> R.string.desk_audio_standard
        actions.isAudioMuted() -> R.string.desk_sound_muted
        else -> R.string.desk_sound_on
    })
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        CardSection(stringResource(R.string.desk_section_session), contentSpacing = 4.dp) {
            Text(name, style = MaterialTheme.typography.titleMedium)
            DetailRow(stringResource(R.string.desk_detail_mode), mode)
            DetailRow(stringResource(R.string.desk_detail_encryption), stringResource(R.string.desk_encryption))
            val shownSize = if (options.highPerformance && options.mediaWidth > 0) {
                IntSize(options.mediaWidth, options.mediaHeight)
            } else size
            DetailRow(stringResource(R.string.desk_detail_size), "${shownSize.width} × ${shownSize.height}")
            val stats = options.statistics
            if (stats != null) {
                Text(
                    stringResource(
                        R.string.desk_stats,
                        stats.framesPerSecond,
                        stats.bitrateBitsPerSecond / 1_000_000.0,
                        stats.packetLoss * 100.0,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                val codec = stats.videoCodec
                if (codec != null) {
                    Text(
                        stringResource(R.string.desk_codec, codec.uppercase()),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            val stats2 = options.secondStatistics
            if (stats2 != null) {
                Text(
                    stringResource(
                        R.string.desk_stats_leg,
                        2,
                        stats2.framesPerSecond,
                        stats2.bitrateBitsPerSecond / 1_000_000.0,
                        stats2.packetLoss * 100.0,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        CardSection(stringResource(R.string.desk_section_controls), contentSpacing = 4.dp) {
            DetailRow(stringResource(R.string.desk_detail_control), control)
            DetailRow(stringResource(R.string.desk_detail_sound), sound)
            val curtain = stringResource(
                when {
                    options.highPerformance -> R.string.curtain_only_standard
                    options.isCurtained -> R.string.desk_curtain_on
                    else -> R.string.desk_curtain_off
                },
            )
            DetailRow(stringResource(R.string.desk_detail_curtain), curtain, Modifier.testTag("details-curtain"))
            if (!options.highPerformance && !options.canCurtain) {
                curtainUnavailableString(options.curtainUnavailable)?.let {
                    Text(
                        stringResource(it),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            val devices = buildList {
                if (input.hardwareKeyboard) add(stringResource(R.string.desk_input_keyboard))
                if (input.stylus) add(stringResource(R.string.desk_input_stylus))
            }
            DetailRow(
                stringResource(R.string.desk_detail_input_devices),
                devices.joinToString(" · ").ifEmpty { stringResource(R.string.desk_input_touch_only) },
            )
            val secure = stringResource(
                if (options.secureInput) R.string.desk_secure_input_on else R.string.desk_secure_input_off,
            )
            DetailRow(stringResource(R.string.desk_detail_secure_input), secure)
            if (options.secureInput) {
                Text(
                    stringResource(R.string.desk_secure_input),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (options.remoteDisplaysAsleep) {
                Text(
                    stringResource(R.string.desk_displays_asleep),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            options.mediaError?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            value,
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.End,
        )
    }
}

@Composable
private fun PageHeader(title: String, onBack: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 12.dp, end = 16.dp, top = 2.dp, bottom = 8.dp).heightIn(min = 52.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SoftIconButton(
            onClick = onBack,
            modifier = Modifier.testTag("more-back"),
            containerColor = insetColor(),
        ) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, stringResource(R.string.desk_back), Modifier.size(24.dp))
        }
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
    }
}

@Composable
private fun MenuRow(
    tag: String,
    label: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp).testTag(tag)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(label, style = MaterialTheme.typography.bodyLarge,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionLabel(title, Modifier.padding(start = 4.dp))
        content()
    }
}

@Composable
private fun Pill(
    tag: String,
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val shape = CircleShape
    val background = when {
        selected -> MaterialTheme.colorScheme.primary
        else -> cardColor()
    }
    val ink = when {
        selected -> MaterialTheme.colorScheme.onPrimary
        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        else -> MaterialTheme.colorScheme.onSurface
    }
    Surface(
        modifier = modifier.heightIn(min = 44.dp).testTag(tag).clip(shape)
            .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick),
        shape = shape,
        color = background,
        contentColor = ink,
        border = if (selected) null else BorderStroke(0.75.dp, hairlineColor()),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (selected) {
                Icon(Icons.Default.Check, null, Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
            }
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
