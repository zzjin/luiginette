// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette.desktop

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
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
import dev.luiginette.HairlineDivider
import dev.luiginette.LuiginetteCard
import dev.luiginette.OnProminent
import dev.luiginette.ProminentFill
import dev.luiginette.R
import dev.luiginette.SectionLabel
import dev.luiginette.SoftIconButton
import dev.luiginette.cardColor
import dev.luiginette.hairlineColor
import dev.luiginette.insetColor
import dev.luiginette.interaction.Shortcut
import dev.luiginette.interaction.ShortcutCatalog
import dev.luiginette.interaction.Zoom
import dev.luiginette.session.ControlMode
import dev.luiginette.session.SessionState

private enum class MorePage { Root, Display, Input, Files, FileBrowser, Shortcuts, Details }

private data class MenuEntry(
    val tag: String,
    val label: String,
    val selected: Boolean? = null,
    val enabled: Boolean = true,
    val action: () -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MoreMenu(
    ui: Controls,
    input: DesktopInput,
    actions: DesktopActions,
    name: String,
    size: IntSize,
    enabled: Boolean,
    readOnly: Boolean,
    pickFile: () -> Unit,
    pickFolder: () -> Unit,
    onSftpUpload: (String) -> Unit,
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
    var history by remember { mutableStateOf(listOf(MorePage.Root)) }
    val page = history.last()
    val openPage: (MorePage) -> Unit = { history = history + it }
    val goBack: () -> Unit = { if (history.size > 1) history = history.dropLast(1) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = dismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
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
        Column(Modifier.fillMaxWidth()) {
            if (page != MorePage.Root) {
                val title = stringResource(when (page) {
                    MorePage.Display -> R.string.menu_more_display
                    MorePage.Input -> R.string.menu_more_input
                    MorePage.Files -> R.string.menu_section_clipboard
                    MorePage.FileBrowser -> R.string.files_title
                    MorePage.Shortcuts -> R.string.shortcuts
                    MorePage.Details -> R.string.desk_details
                    MorePage.Root -> R.string.desk_more
                })
                PageHeader(title, goBack)
            } else {
                Column(
                    Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 2.dp, bottom = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        name,
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { heading() },
                    )
                    val mode = stringResource(
                        when {
                            !options.highPerformance -> R.string.desk_mode
                            options.statistics?.videoCodec == "hevc" -> R.string.desk_mode_hp_hevc
                            else -> R.string.desk_mode_hp
                        },
                    )
                    Text(
                        "$mode · ${stringResource(R.string.desk_encryption)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            key(page) {
                Column(
                    Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp).padding(bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    when (page) {
                        MorePage.Root -> RootPage(
                            ui = ui,
                            actions = actions,
                            options = options,
                            enabled = enabled,
                            readOnly = readOnly,
                            dismiss = dismiss,
                            onPage = openPage,
                        )
                        MorePage.Display -> DisplayPage(input, options, actions, dismiss)
                        MorePage.Input -> InputPage(ui, actions, options, enabled, readOnly, dismiss)
                        MorePage.Files -> FilesPage(
                            context, input, actions, options, enabled, dismiss, pickFile, pickFolder,
                            onOpenFiles = { openPage(MorePage.FileBrowser) },
                            onFetch = { fetch = true },
                        )
                        MorePage.FileBrowser -> FilesContent(actions, onSftpUpload, Modifier.fillMaxWidth())
                        MorePage.Shortcuts -> ShortcutsPage(actions, dismiss)
                        MorePage.Details -> DetailsPage(name, size, readOnly || ui.viewOnly, actions, options)
                    }
                }
            }
            DisconnectButton {
                dismiss()
                ui.panel = Panel.Disconnect
            }
        }
    }
}

@Composable
private fun RootPage(
    ui: Controls,
    actions: DesktopActions,
    options: SessionState,
    enabled: Boolean,
    readOnly: Boolean,
    dismiss: () -> Unit,
    onPage: (MorePage) -> Unit,
) {
    val quick = mutableListOf<MenuEntry>()
    if (options.highPerformance && actions.audioEnabled()) {
        quick += MenuEntry("mute-sound", stringResource(R.string.mute_sound), selected = actions.isAudioMuted()) {
            actions.setAudioMuted(!actions.isAudioMuted())
        }
    }
    if (options.highPerformance) {
        quick += MenuEntry("high-dynamic-range", stringResource(R.string.lib_hdr), selected = actions.hdrEnabled()) {
            actions.setHdrEnabled(!actions.hdrEnabled())
        }
    }
    if (!options.highPerformance) {
        quick += MenuEntry("adaptive-quality", stringResource(R.string.adaptive_quality), selected = options.adaptive) {
            actions.quality(!options.adaptive)
        }
    }
    if (options.canCurtain) {
        quick += MenuEntry("curtain-mode", stringResource(R.string.curtain_mode), selected = options.isCurtained) {
            if (options.isCurtained) actions.setCurtained(false) else ui.panel = Panel.Curtain
        }
    }
    if (quick.isNotEmpty()) Tiles(quick, dismiss)

    LuiginetteCard(Modifier.fillMaxWidth()) {
        MenuRow("more-display", stringResource(R.string.menu_more_display)) { onPage(MorePage.Display) }
        HairlineDivider(Modifier.padding(start = 16.dp))
        MenuRow("more-input", stringResource(R.string.menu_more_input)) { onPage(MorePage.Input) }
        HairlineDivider(Modifier.padding(start = 16.dp))
        MenuRow("more-clipboard", stringResource(R.string.menu_section_clipboard)) { onPage(MorePage.Files) }
        HairlineDivider(Modifier.padding(start = 16.dp))
        MenuRow("keyboard-shortcuts", stringResource(R.string.shortcuts), enabled = enabled && !readOnly) {
            onPage(MorePage.Shortcuts)
        }
        HairlineDivider(Modifier.padding(start = 16.dp))
        MenuRow("session-details", stringResource(R.string.desk_details)) { onPage(MorePage.Details) }
    }
}

@Composable
private fun DisplayPage(
    input: DesktopInput,
    options: SessionState,
    actions: DesktopActions,
    dismiss: () -> Unit,
) {
    val display = mutableListOf<MenuEntry>()
    display += MenuEntry("actual-size", stringResource(R.string.desk_actual_size)) { input.setZoom(Zoom.Actual) }
    display += MenuEntry("scale-to-fit", stringResource(R.string.desk_fit), enabled = input.zoom != Zoom.Fit) {
        input.setZoom(Zoom.Fit)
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
}

@Composable
private fun InputPage(
    ui: Controls,
    actions: DesktopActions,
    options: SessionState,
    enabled: Boolean,
    readOnly: Boolean,
    dismiss: () -> Unit,
) {
    val inputTiles = mutableListOf<MenuEntry>()
    if (enabled) {
        inputTiles += MenuEntry(
            "toggle-input-mode",
            stringResource(if (ui.relative) R.string.desk_relative else R.string.desk_touch),
            selected = ui.relative,
        ) {
            ui.touchChosen = true; ui.nativeTouch = false; ui.relative = !ui.relative
        }
        if (options.canTouch) {
            inputTiles += MenuEntry("native-touch", stringResource(R.string.native_touch), selected = ui.nativeTouch) {
                ui.touchChosen = true; ui.relative = false; ui.nativeTouch = !ui.nativeTouch
            }
        }
        inputTiles += MenuEntry("input-panel", stringResource(R.string.desk_keyboard)) {
            ui.macDeck = false; ui.keyboard = true; ui.collapsed = true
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
        Section(stringResource(R.string.menu_section_computer)) {
            Tiles(listOf(MenuEntry("curtain-mode", stringResource(R.string.curtain_mode), selected = options.isCurtained) {
                if (options.isCurtained) actions.setCurtained(false) else ui.panel = Panel.Curtain
            }), dismiss)
        }
    } else if (options.curtain != null) {
        Section(stringResource(R.string.menu_section_computer)) {
            curtainUnavailableString(options.curtainUnavailable)?.let { reason ->
                Surface(
                    Modifier.fillMaxWidth().testTag("curtain-mode-unavailable"),
                    shape = RoundedCornerShape(16.dp),
                    color = insetColor(),
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ) {
                    Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(stringResource(R.string.curtain_mode), style = MaterialTheme.typography.titleSmall)
                        Text(stringResource(reason), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun FilesPage(
    context: android.content.Context,
    input: DesktopInput,
    actions: DesktopActions,
    options: SessionState,
    enabled: Boolean,
    dismiss: () -> Unit,
    pickFile: () -> Unit,
    pickFolder: () -> Unit,
    onOpenFiles: () -> Unit,
    onFetch: () -> Unit,
) {
    val entries = mutableListOf<MenuEntry>()
    if (enabled) {
        entries += MenuEntry("paste-text", stringResource(R.string.desk_type_clipboard)) {
            input.reset(); context.paste(actions, true)
        }
        entries += MenuEntry("send-clipboard", stringResource(R.string.desk_send_clipboard)) {
            context.paste(actions, false)
        }
        entries += MenuEntry("fetch-clipboard", stringResource(R.string.desk_fetch_clipboard)) { onFetch() }
        if (options.canUpload) {
            entries += MenuEntry("send-file", stringResource(R.string.send_file)) { pickFile() }
            entries += MenuEntry("send-folder", stringResource(R.string.send_folder)) { pickFolder() }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (entries.isNotEmpty()) Tiles(entries, dismiss)
        LuiginetteCard(Modifier.fillMaxWidth()) {
            MenuRow("open-files", stringResource(R.string.files_title), onClick = onOpenFiles)
        }
    }
}

@Composable
private fun ShortcutsPage(actions: DesktopActions, dismiss: () -> Unit) {
    val context = LocalContext.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = (maxWidth / 112.dp).toInt().coerceIn(3, 6)
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            for (category in ShortcutCatalog.categories) {
                val titleRes = when (category) {
                    "system" -> R.string.shortcut_title_system
                    "windows" -> R.string.shortcut_title_windows
                    "editing" -> R.string.shortcut_title_editing
                    else -> R.string.shortcut_title_screenshots
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionLabel(
                        stringResource(titleRes),
                        Modifier.padding(start = 4.dp),
                    )
                    val shortcuts = ShortcutCatalog.inCategory(category)
                    for (row in shortcuts.chunked(columns)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (shortcut in row) {
                                ShortcutKey(
                                    shortcut = shortcut,
                                    context = context,
                                    modifier = Modifier.weight(1f),
                                    onClick = { dismiss(); actions.performShortcut(shortcut.id) },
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
    val shape = RoundedCornerShape(14.dp)
    Surface(
        modifier = modifier.heightIn(min = 58.dp).testTag("shortcut-" + shortcut.id.replace('.', '-')).clip(shape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "$fullTitle  ${shortcut.symbols}" },
        shape = shape,
        color = cardColor(),
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(0.75.dp, hairlineColor()),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                shortcut.symbols,
                Modifier.clearAndSetSemantics {},
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                label,
                Modifier.clearAndSetSemantics {},
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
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
    viewing: Boolean,
    actions: DesktopActions,
    options: SessionState,
) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Section(stringResource(R.string.desk_section_session)) {
            LuiginetteCard(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(name, style = MaterialTheme.typography.titleMedium)
                    Text(
                        stringResource(
                            when {
                                !options.highPerformance -> R.string.desk_mode
                                options.statistics?.videoCodec == "hevc" -> R.string.desk_mode_hp_hevc
                                else -> R.string.desk_mode_hp
                            },
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(stringResource(R.string.desk_encryption), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val stats = options.statistics
                    if (stats != null) {
                        Text(stringResource(R.string.desk_stats, stats.framesPerSecond,
                            stats.bitrateBitsPerSecond / 1_000_000.0, stats.packetLoss * 100.0),
                            style = MaterialTheme.typography.bodyMedium)
                        val codec = stats.videoCodec
                        if (codec != null) {
                            Text(stringResource(R.string.desk_codec, codec.uppercase()),
                                style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    val stats2 = options.secondStatistics
                    if (stats2 != null) {
                        Text(stringResource(R.string.desk_stats_leg, 2, stats2.framesPerSecond,
                            stats2.bitrateBitsPerSecond / 1_000_000.0, stats2.packetLoss * 100.0),
                            style = MaterialTheme.typography.bodyMedium)
                    }
                    val shownSize = if (options.highPerformance && options.mediaWidth > 0) {
                        IntSize(options.mediaWidth, options.mediaHeight)
                    } else size
                    Text(stringResource(R.string.desk_screen_size, shownSize.width, shownSize.height),
                        style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        Section(stringResource(R.string.desk_section_controls)) {
            LuiginetteCard(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(if (viewing) R.string.desk_read_only else R.string.desk_control),
                        style = MaterialTheme.typography.bodyMedium)
                    Text(stringResource(when (options.controlMode) {
                        ControlMode.OBSERVE -> R.string.control_observe
                        ControlMode.CONTROL -> R.string.control_control
                        ControlMode.EXCLUSIVE -> R.string.control_exclusive
                    }), style = MaterialTheme.typography.bodyMedium)
                    Text(stringResource(when {
                        !options.highPerformance -> R.string.desk_audio_standard
                        !actions.audioEnabled() || actions.isAudioMuted() -> R.string.desk_audio_off
                        else -> R.string.desk_audio_on
                    }), style = MaterialTheme.typography.bodyMedium)
                    if (options.curtain != null) {
                        Text(stringResource(if (options.isCurtained) R.string.desk_curtain_on else R.string.desk_curtain_off),
                            style = MaterialTheme.typography.bodyMedium)
                        if (!options.canCurtain) {
                            curtainUnavailableString(options.curtainUnavailable)?.let {
                                Text(stringResource(it), style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    if (options.secureInput) {
                        Text(stringResource(R.string.desk_secure_input), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (options.remoteDisplaysAsleep) {
                        Text(stringResource(R.string.desk_displays_asleep), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    options.mediaError?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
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
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val ink = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp).testTag(tag)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = ink,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(20.dp),
            tint = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else ink,
        )
    }
}

@Composable
private fun DisconnectButton(onClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 4.dp, bottom = 20.dp)
            .testTag("disconnect").clip(shape).clickable(role = Role.Button, onClick = onClick),
        shape = shape,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Box(
            Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 12.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                stringResource(R.string.desk_disconnect),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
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
private fun Tiles(entries: List<MenuEntry>, onDismiss: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        entries.chunked(2).forEach { row ->
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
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
    val shape = RoundedCornerShape(16.dp)
    val selected = entry.selected == true
    val background = if (selected) ProminentFill else cardColor()
    val ink = when {
        selected -> OnProminent
        !entry.enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        else -> MaterialTheme.colorScheme.onSurface
    }
    val state = if (selected) stringResource(R.string.state_on) else stringResource(R.string.state_off)
    val interaction = if (entry.selected != null) {
        Modifier.toggleable(value = entry.selected, enabled = entry.enabled, role = Role.Switch) { onDismiss(); entry.action() }
            .semantics { stateDescription = state }
    } else {
        Modifier.clickable(enabled = entry.enabled, role = Role.Button) { onDismiss(); entry.action() }
    }
    Surface(
        modifier = modifier.heightIn(min = 54.dp).testTag(entry.tag).clip(shape).then(interaction),
        shape = shape,
        color = background,
        contentColor = ink,
        border = if (selected) null else BorderStroke(0.75.dp, hairlineColor()),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(entry.label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (selected) Icon(Icons.Default.Check, null, Modifier.size(18.dp))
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
        color = if (selected) ProminentFill else cardColor(),
        contentColor = if (selected) OnProminent else MaterialTheme.colorScheme.onSurface,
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
