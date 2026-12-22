// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette.desktop

import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.luiginette.R
import dev.luiginette.interaction.Auxiliary
import dev.luiginette.interaction.Keys
import dev.luiginette.interaction.Latch
import dev.luiginette.interaction.Zoom

internal val Chrome = Color(0xED212228)
private val Rim = BorderStroke(1.dp, Color.White.copy(alpha = 0.32f))
private val KeyFace = Color(0xFF42444B)
private val Highlight = Color(0xFFC5DAFF)

@Composable
internal fun ControlStrip(
    ui: Controls,
    input: DesktopInput,
    actions: DesktopActions,
    readOnly: Boolean,
    enabled: Boolean,
    pointsW: Int = 0,
    pointsH: Int = 0,
    pickFolder: () -> Unit = {},
    pickFile: () -> Unit,
) {
    val context = LocalContext.current
    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemGestures).padding(8.dp)) {
        val vertical = maxWidth > maxHeight && maxHeight >= 260.dp && !ui.keyboard
        val length = if (vertical) maxHeight else maxWidth
        val slots = ((length - 72.dp) / 48.dp).toInt()
        val compact = slots < 5
        val actualInMenu = slots < (if (readOnly) 3 else 6)
        val fitInMenu = slots < (if (readOnly) 2 else 3)
        val alignment = when {
            ui.collapsed -> Alignment.BottomEnd
            vertical -> Alignment.CenterEnd
            else -> Alignment.BottomCenter
        }
        val strip: @Composable () -> Unit = {
            if (!ui.collapsed) {
                Surface(shape = CircleShape, color = Chrome, border = Rim, modifier = Modifier.testTag("control-strip")) {
                    val buttons: @Composable () -> Unit = {
                        if (!readOnly && slots >= 4) {
                            val mode = stringResource(when {
                                ui.nativeTouch -> R.string.native_touch
                                ui.relative -> R.string.desk_relative
                                else -> R.string.desk_touch
                            })
                            Tool("toggle-input-mode", R.string.desk_input_mode, enabled, mode, {
                                ui.touchChosen = true
                                ui.nativeTouch = false
                                ui.relative = !ui.relative
                            }) {
                                Glyph(if (ui.relative) Glyph.Trackpad else Glyph.Touch, enabled)
                            }
                        }
                        if (!readOnly && slots >= 3) {
                            Tool("input-panel", R.string.desk_keyboard, enabled, onClick = {
                                ui.keyboard = !ui.keyboard
                                if (ui.keyboard) ui.collapsed = true
                            }) { Glyph(Glyph.Keyboard, enabled) }
                        }
                        if (!readOnly && !compact) {
                            Tool("paste-text", R.string.desk_type_clipboard, enabled, onClick = {
                                input.reset()
                                context.paste(actions, true)
                            }) { Glyph(Glyph.Paste, enabled) }
                        }
                        if (!actualInMenu) {
                            Tool("actual-size", R.string.desk_actual_size, onClick = { input.setZoom(Zoom.Actual) }) {
                                Glyph(Glyph.Actual, true)
                            }
                        }
                        if (!fitInMenu) {
                            val canFit = input.zoom != Zoom.Fit
                            Tool("scale-to-fit", R.string.desk_fit, canFit, onClick = { input.setZoom(Zoom.Fit) }) {
                                Glyph(Glyph.Fit, canFit)
                            }
                        }
                        Box {
                            Tool("more-menu", R.string.desk_more, onClick = {
                                ui.keyboard = false
                                ui.panel = Panel.More
                            }) { Icon(Icons.Default.MoreVert, null) }
                            MoreMenu(ui, input, actions, enabled, readOnly, slots, pointsW, pointsH, pickFile, pickFolder)
                        }
                    }
                    if (vertical) Column(Modifier.padding(vertical = 5.dp)) { buttons() }
                    else Row(Modifier.padding(horizontal = 5.dp)) { buttons() }
                }
            }
            Surface(shape = CircleShape, color = Chrome, border = Rim) {
                Tool(
                    if (ui.collapsed) "expand-controls" else "collapse-controls",
                    if (ui.collapsed) R.string.desk_expand else R.string.desk_collapse,
                    onClick = { ui.collapsed = !ui.collapsed },
                ) {
                    Icon(when {
                        vertical && ui.collapsed -> Icons.Default.KeyboardArrowUp
                        vertical -> Icons.Default.KeyboardArrowDown
                        ui.collapsed -> Icons.AutoMirrored.Filled.KeyboardArrowLeft
                        else -> Icons.AutoMirrored.Filled.KeyboardArrowRight
                    }, null)
                }
            }
        }
        if (vertical) Column(Modifier.align(alignment), verticalArrangement = Arrangement.spacedBy(8.dp)) { strip() }
        else Row(Modifier.align(alignment), horizontalArrangement = Arrangement.spacedBy(8.dp)) { strip() }
    }
}

private fun DesktopInput.setZoom(mode: Zoom) {
    pointer?.zoom(mode)
    publish()
}

@Composable
private fun Tool(tag: String, label: Int, enabled: Boolean = true, state: String? = null,
                 onClick: () -> Unit, icon: @Composable () -> Unit) {
    val title = stringResource(label)
    IconButton(onClick, Modifier.size(48.dp).testTag(tag).semantics {
        contentDescription = title
        if (state != null) stateDescription = state
    }, enabled = enabled) { icon() }
}

@Composable
private fun MoreMenu(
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
    // The focusable popup owns window focus until its exit transition ends. A reply received
    // before focus returns would be rejected by the foreground-only clipboard bridge.
    var fetch by remember { mutableStateOf(false) }
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(fetch, enabled, focused, ui.panel) {
        if (!enabled || ui.panel != Panel.None) fetch = false
        if (fetch && focused) {
            fetch = false
            actions.fetchClipboard()
        }
    }
    DropdownMenu(expanded = ui.panel == Panel.More, onDismissRequest = dismiss) {
        @Composable
        fun item(label: Int, tag: String, checked: Boolean = false, destructive: Boolean = false, action: () -> Unit) {
            DropdownMenuItem(
                text = { Text(stringResource(label), color = if (destructive) MaterialTheme.colorScheme.error else Color.White) },
                trailingIcon = if (checked) ({ Icon(Icons.Default.Check, null) }) else null,
                modifier = Modifier.testTag(tag),
                onClick = { dismiss(); action() },
            )
        }
        if (enabled) {
            if (slots < 4) item(if (ui.relative) R.string.desk_touch else R.string.desk_relative, "toggle-input-mode") {
                ui.touchChosen = true
                ui.nativeTouch = false
                ui.relative = !ui.relative
            }
            if (options.canTouch) item(R.string.native_touch, "native-touch", ui.nativeTouch) {
                ui.relative = false
                ui.nativeTouch = !ui.nativeTouch
            }
            if (slots < 3) item(R.string.desk_keyboard, "input-panel") {
                ui.macDeck = false
                ui.keyboard = true
                ui.collapsed = true
            }
            item(R.string.desk_mac_deck, "mac-deck-toggle", ui.macDeck) {
                ui.keyboard = false
                ui.macDeck = !ui.macDeck
                if (ui.macDeck) ui.collapsed = true
            }
            if (slots < 5) item(R.string.desk_type_clipboard, "paste-text") { context.paste(actions, true) }
            item(R.string.desk_send_clipboard, "send-clipboard") { context.paste(actions, false) }
            item(R.string.desk_fetch_clipboard, "fetch-clipboard") { fetch = true }
            if (options.canUpload) {
                item(R.string.send_file, "send-file", action = pickFile)
                item(R.string.send_folder, "send-folder", action = pickFolder)
            }
            item(R.string.files_title, "open-files") { ui.panel = Panel.Files }
            HorizontalDivider()
        }
        if (slots < (if (readOnly) 3 else 6)) item(R.string.desk_actual_size, "actual-size") { input.setZoom(Zoom.Actual) }
        if (slots < (if (readOnly) 2 else 3)) item(R.string.desk_fit, "scale-to-fit") { input.setZoom(Zoom.Fit) }
        if (options.canHighPerformance) {
            item(
                if (options.highPerformance) R.string.standard_mode else R.string.high_performance,
                "toggle-high-performance",
                options.highPerformance,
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
            item(R.string.mute_sound, "mute-sound", actions.isAudioMuted()) {
                actions.setAudioMuted(!actions.isAudioMuted())
            }
        }
        if (options.highPerformance) {
            item(R.string.lib_hdr, "high-dynamic-range", actions.hdrEnabled()) {
                actions.setHdrEnabled(!actions.hdrEnabled())
            }
        }
        if (!readOnly) {
            item(R.string.control_observe, "control-observe",
                options.controlMode == dev.luiginette.session.ControlMode.OBSERVE) {
                actions.setControlMode(dev.luiginette.session.ControlMode.OBSERVE)
            }
            item(R.string.control_control, "control-control",
                options.controlMode == dev.luiginette.session.ControlMode.CONTROL) {
                actions.setControlMode(dev.luiginette.session.ControlMode.CONTROL)
            }
            item(R.string.control_exclusive, "control-exclusive",
                options.controlMode == dev.luiginette.session.ControlMode.EXCLUSIVE) {
                actions.setControlMode(dev.luiginette.session.ControlMode.EXCLUSIVE)
            }
        }
        if (options.canCurtain) {
            item(R.string.curtain_mode, "curtain-mode", options.isCurtained) {
                if (options.isCurtained) actions.setCurtained(false)
                else ui.panel = Panel.Curtain
            }
        } else if (options.curtain != null) {
            val reasonRes = curtainUnavailableString(options.curtainUnavailable)
            if (reasonRes != null) {
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(stringResource(R.string.curtain_mode))
                            Text(stringResource(reasonRes), style = MaterialTheme.typography.bodySmall)
                        }
                    },
                    enabled = false,
                    modifier = Modifier.testTag("curtain-mode-unavailable"),
                    onClick = {},
                )
            }
        }
        if (!readOnly) {
            item(R.string.shortcuts, "keyboard-shortcuts") { ui.panel = Panel.Shortcuts }
        }
        if (!options.highPerformance) {
            item(R.string.adaptive_quality, "adaptive-quality", options.adaptive) { actions.quality(!options.adaptive) }
        }
        if (options.displays.size > 1 || options.selected != null) {
            item(R.string.all_displays, "all-displays", options.selected == null) { actions.selectDisplay(null) }
            options.displays.forEachIndexed { index, id ->
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.display_number, index + 1)) },
                    trailingIcon = if (options.selected == id) ({ Icon(Icons.Default.Check, null) }) else null,
                    modifier = Modifier.testTag("display-$index"),
                    onClick = { dismiss(); actions.selectDisplay(id) },
                )
            }
        }
        if (!readOnly) item(R.string.desk_read_only, "view-only", ui.viewOnly) { ui.viewOnly = !ui.viewOnly }
        item(if (ui.fullScreen) R.string.desk_exit_full else R.string.desk_enter_full, "toggle-full-screen") {
            ui.fullScreen = !ui.fullScreen
        }
        item(R.string.desk_details, "session-details") { ui.panel = Panel.Details }
        HorizontalDivider()
        item(R.string.desk_disconnect, "disconnect", destructive = true) { ui.panel = Panel.Disconnect }
    }
}

@Composable
internal fun KeyRow(input: DesktopInput, close: () -> Unit) {
    Row(Modifier.fillMaxWidth().background(Chrome).windowInsetsPadding(WindowInsets.systemGestures).padding(4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()).testTag("modifier-row")) {
            val names = listOf(R.string.desk_control_key, R.string.desk_option_key, R.string.desk_shift_key,
                R.string.desk_command_key, R.string.desk_fn_key)
            val faces = listOf("⌃", "⌥", "⇧", "⌘", stringResource(R.string.desk_fn_key))
            for (key in Auxiliary.entries) {
                Cap(faces[key.ordinal], stringResource(names[key.ordinal]), "key-${key.name.lowercase()}",
                    input.modifiers[key] ?: Latch.Off) { input.modifier(key) }
            }
            val special = listOf(
                Triple(Keys.Escape, R.string.desk_esc, stringResource(R.string.desk_esc)),
                Triple(Keys.Tab, R.string.desk_tab, "⇥"), Triple(Keys.Backspace, R.string.desk_delete, "⌫"),
                Triple(Keys.Left, R.string.desk_left, "←"), Triple(Keys.Down, R.string.desk_down, "↓"),
                Triple(Keys.Up, R.string.desk_up, "↑"), Triple(Keys.Right, R.string.desk_right, "→"),
            )
            for ((symbol, title, glyph) in special) {
                Cap(glyph, stringResource(title), "key-$symbol") { input.keyboard.stroke(symbol); input.publish() }
            }
            for (n in 1..12) {
                val title = stringResource(R.string.desk_function_key, n)
                Cap(title, title, "key-f$n") { input.keyboard.stroke(Keys.F1 + n - 1); input.publish() }
            }
        }
        Tool("hide-keyboard", R.string.desk_hide_keyboard, onClick = close) { Icon(Icons.Default.KeyboardArrowDown, null) }
    }
}

@Composable
private fun Cap(glyph: String, title: String, tag: String, latch: Latch? = null, press: () -> Unit) {
    val state = when (latch) {
        Latch.Off -> stringResource(R.string.desk_off)
        Latch.Once -> stringResource(R.string.desk_once)
        Latch.Locked -> stringResource(R.string.desk_locked)
        null -> null
    }
    val active = latch == Latch.Once || latch == Latch.Locked
    Box(Modifier.size(50.dp).testTag(tag).semantics {
        contentDescription = title
        if (state != null) stateDescription = state
    }.clickable(role = Role.Button, onClick = press).padding(2.dp).clip(RoundedCornerShape(9.dp))
        .background(if (active) Highlight else KeyFace), contentAlignment = Alignment.Center) {
        Text(glyph, color = if (active) Color.Black else Color.White, fontSize = if (glyph.length > 1) 14.sp else 20.sp,
            maxLines = 1)
        if (latch == Latch.Locked) Box(Modifier.align(Alignment.BottomCenter).padding(4.dp)
            .size(14.dp, 3.dp).background(Color.Black, CircleShape))
    }
}

private enum class Glyph { Touch, Trackpad, Keyboard, Paste, Actual, Fit }

/** Device-independent 24 unit strokes for the desktop commands absent from material-icons-core. */
@Composable
private fun Glyph(glyph: Glyph, enabled: Boolean) {
    val ink = Color.White.copy(alpha = if (enabled) 1f else 0.45f)
    Canvas(Modifier.size(24.dp)) {
        val stroke = Stroke(1.75f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        scale(size.width / 24f, pivot = Offset.Zero) {
            fun line(x: Int, y: Int, u: Int, v: Int) = drawLine(ink, Offset(x.toFloat(), y.toFloat()),
                Offset(u.toFloat(), v.toFloat()), 1.75f, StrokeCap.Round)
            fun outline(x: Float, y: Float, w: Float, h: Float) = drawRoundRect(ink,
                Offset(x, y), Size(w, h), CornerRadius(2f), style = stroke)
            when (glyph) {
                Glyph.Keyboard -> {
                    outline(1f, 5f, 22f, 14f)
                    for (x in 5..19 step 3) for (y in 9..12 step 3) drawCircle(ink, 0.95f, Offset(x.toFloat(), y.toFloat()))
                    line(8, 16, 16, 16)
                }
                Glyph.Paste -> {
                    outline(5f, 4f, 14f, 17f)
                    drawRoundRect(ink, Offset(8f, 2f), Size(8f, 5f), CornerRadius(2f))
                    line(9, 11, 15, 11); line(9, 15, 13, 15)
                }
                Glyph.Actual -> {
                    drawCircle(ink, 7.5f, Offset(10f, 10f), style = stroke)
                    line(16, 16, 21, 21); line(9, 8, 11, 7); line(11, 7, 11, 13)
                }
                Glyph.Fit -> {
                    for (x in listOf(3, 21)) for (y in listOf(4, 20)) {
                        line(x, y, if (x == 3) 8 else 16, y); line(x, y, x, if (y == 4) 9 else 15)
                    }
                }
                Glyph.Trackpad -> {
                    outline(2f, 4f, 20f, 16f)
                    drawPath(Path().apply {
                        moveTo(8f, 7f); lineTo(9f, 17f); lineTo(12f, 14f); lineTo(17f, 13f); close()
                    }, ink)
                }
                Glyph.Touch -> {
                    drawArc(ink, 150f, 240f, false, Offset(3f, 2f), Size(12f, 12f), style = stroke)
                    drawPath(Path().apply {
                        moveTo(7f, 15f); lineTo(7f, 8f); cubicTo(7f, 5f, 11f, 5f, 11f, 8f)
                        lineTo(11f, 12f); lineTo(17f, 12f); quadraticTo(21f, 12f, 20f, 16f)
                        lineTo(18f, 22f); lineTo(9f, 22f); lineTo(3f, 16f); quadraticTo(2f, 12f, 7f, 15f)
                    }, ink, style = stroke)
                }
            }
        }
    }
}
