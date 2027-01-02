// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.desktop

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import net.zzjin.luiginette.CardShape
import net.zzjin.luiginette.KeyboardTab
import net.zzjin.luiginette.R
import net.zzjin.luiginette.bottomOverlaySafeInsets
import net.zzjin.luiginette.interaction.Auxiliary
import net.zzjin.luiginette.interaction.Keyboard
import net.zzjin.luiginette.interaction.Keys
import net.zzjin.luiginette.interaction.Latch
import net.zzjin.luiginette.interaction.Zoom
import net.zzjin.luiginette.overlayBarInsets
import net.zzjin.luiginette.sessionTopBarInsets
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sqrt

private val StripOuterPadding = 8.dp
private val StripToolSize = 48.dp
private val StripBarPadding = 5.dp
private val FloatingKeyboardStripGap = 8.dp
private const val KeyScrollGuardMs = 110L

/** Landscape windows stack the expanded control strip vertically along the end edge. */
internal fun controlStripVertical(width: Dp, height: Dp): Boolean =
    width > height && height >= 268.dp

/**
 * Distance from the window bottom or end edge to the expanded control strip, plus a small gap.
 * Mirrors the strip's corner-aligned padding and tool height, including the extra padding applied
 * when a landscape/gesture end inset is larger than the bottom inset.
 */
internal fun controlStripClearancePx(
    insets: WindowInsets,
    density: Density,
    direction: LayoutDirection,
): Float {
    val bottom = insets.getBottom(density)
    val end = if (direction == LayoutDirection.Ltr) {
        insets.getRight(density, direction)
    } else {
        insets.getLeft(density, direction)
    }
    return maxOf(bottom, end) + with(density) {
        (StripOuterPadding + StripToolSize + FloatingKeyboardStripGap).toPx()
    }
}

@Composable
internal fun ControlStrip(
    ui: Controls,
    input: DesktopInput,
    actions: DesktopActions,
    readOnly: Boolean,
    enabled: Boolean,
    canTouch: Boolean = false,
    name: String = "",
    size: IntSize = IntSize.Zero,
    pickFolder: () -> Unit = {},
    pickFile: () -> Unit,
    onSftpUpload: (String) -> Unit = {},
    onFullScreen: (Boolean) -> Unit = {},
    onChromeBounds: (androidx.compose.ui.geometry.Rect?) -> Unit = {},
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    // The IME is already removed from the column via imePadding, so only bars/cutouts/gesture
    // insets belong here; reading raw ime insets on the end edge would shift the strip left.
    val barInsets = overlayBarInsets()
    val imeBottomPx = WindowInsets.ime.getBottom(density)
    val barBottomPx = barInsets.getBottom(density)
    // Some system gesture bars grow a few pixels while the IME is visible. The column already
    // lifts this strip above the IME, so keep the pre-IME bottom baseline instead of re-adding
    // the changed bar inset (which would make the strip jump when the IME opens or closes).
    var barBottomBaseline by remember { mutableIntStateOf(barBottomPx) }
    SideEffect { if (imeBottomPx == 0) barBottomBaseline = barBottomPx }
    val safeInsets = WindowInsets(
        left = barInsets.getLeft(density, layoutDirection),
        top = barInsets.getTop(density),
        right = barInsets.getRight(density, layoutDirection),
        bottom = if (imeBottomPx > 0) barBottomBaseline else barBottomPx,
    )
    val endInset = if (layoutDirection == LayoutDirection.Ltr) {
        safeInsets.getRight(density, layoutDirection)
    } else {
        safeInsets.getLeft(density, layoutDirection)
    }
    val bottomInset = safeInsets.getBottom(density)
    // Keep the same visual corner gap on the end and bottom edges. The system bar,
    // cutout and gesture insets differ per edge; padding only the smaller side up to
    // the larger inset keeps the toggle button clear of both without drifting.
    val extraEnd = with(density) { (bottomInset - endInset).coerceAtLeast(0).toDp() }
    val extraBottom = with(density) { (endInset - bottomInset).coerceAtLeast(0).toDp() }
    BoxWithConstraints(
        Modifier.fillMaxSize().windowInsetsPadding(safeInsets)
            .padding(end = extraEnd, bottom = extraBottom)
            .padding(StripOuterPadding),
    ) {
        val vertical = controlStripVertical(maxWidth, maxHeight)
        val length = if (vertical) maxHeight else maxWidth
        val native = !readOnly && nativeTouchActive(ui.relative, canTouch)
        val maxBarLength = (length - FloatingKeyboardStripGap - StripToolSize).coerceAtLeast(0.dp)
        val buttonsScroll = rememberScrollState()
        LaunchedEffect(buttonsScroll.maxValue, vertical) {
            // Keep the essential trailing actions visible; scroll back for the leading tools.
            if (buttonsScroll.maxValue > 0) buttonsScroll.scrollTo(buttonsScroll.maxValue)
        }
        val hasActiveTransfer = rememberTransferStatus(actions).hasActive
        val bar: @Composable () -> Unit = {
            Surface(shape = CircleShape, color = Chrome, contentColor = Color.White, border = Rim,
                shadowElevation = 6.dp,
                modifier = Modifier.testTag("control-strip").then(
                    if (vertical) Modifier.heightIn(max = maxBarLength) else Modifier.widthIn(max = maxBarLength),
                )) {
                val buttons: @Composable () -> Unit = {
                    if (!readOnly) {
                        val touchMode = when {
                            ui.relative -> stringResource(R.string.desk_relative)
                            native -> stringResource(R.string.desk_touch) + " · " + stringResource(R.string.native_touch)
                            else -> stringResource(R.string.desk_touch) + " · " + stringResource(R.string.simulated_touch)
                        }
                        val mode = when {
                            input.hardwareMouse -> touchMode + " · " + stringResource(R.string.desk_hardware_mouse_connected)
                            input.hardwarePointer -> touchMode + " · " + stringResource(R.string.desk_hardware_touchpad_connected)
                            else -> touchMode
                        }
                        Tool("toggle-input-mode", R.string.desk_input_mode, enabled, mode, {
                            ui.touchChosen = true
                            ui.relative = !ui.relative
                        }) {
                            Box(
                                Modifier.size(24.dp)
                                    .then(if (native) Modifier.testTag("native-touch-ripple") else Modifier),
                                contentAlignment = Alignment.Center,
                            ) {
                                Glyph(
                                    inputModeGlyph(
                                        relative = ui.relative,
                                        native = native,
                                        hardwarePointer = input.hardwarePointer,
                                        hardwareMouse = input.hardwareMouse,
                                    ),
                                    enabled,
                                )
                            }
                        }
                    }
                    if (!readOnly) {
                        val tabLabel = stringResource(
                            if (input.hardwareKeyboard) R.string.desk_local_ime
                            else keyboardTabLabel(ui.keyboardTab),
                        )
                        val keyboardState = if (input.hardwareKeyboard) {
                            tabLabel + " · " + stringResource(R.string.desk_hardware_keyboard_connected)
                        } else tabLabel
                        Tool("input-panel", R.string.desk_keyboard, enabled, keyboardState, onClick = {
                            if (input.hardwareKeyboard) {
                                // With a physical keyboard the button only toggles the local IME;
                                // physical keys go straight to the Mac and touch modes stay untouched.
                                ui.keyboard = !ui.keyboard
                                ui.panel = Panel.None
                            } else if (ui.keyboard) {
                                val next = KeyboardTab.entries[(ui.keyboardTab.ordinal + 1) % KeyboardTab.entries.size]
                                ui.keyboardTab = next
                                actions.setKeyboardTab(next)
                            } else {
                                ui.keyboard = true
                                ui.panel = Panel.None
                            }
                        }) {
                            when {
                                input.hardwareKeyboard -> Glyph(Glyph.ExternalKeyboard, enabled)
                                ui.keyboardTab == KeyboardTab.SYSTEM -> Glyph(Glyph.Keyboard, enabled)
                                ui.keyboardTab == KeyboardTab.MAC -> Glyph(Glyph.Command, enabled)
                                else -> Glyph(Glyph.Shortcuts, enabled)
                            }
                        }
                    }
                    if (!readOnly) {
                        val unsent = actions.clipboardUnsent
                        val state = if (unsent) stringResource(R.string.desk_clipboard_new) else null
                        Tool("paste-text", R.string.desk_paste, enabled, state, onClick = {
                            input.reset()
                            actions.pasteClipboard()
                        }) {
                            Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                                Glyph(Glyph.Paste, enabled)
                                if (unsent) {
                                    Box(
                                        Modifier.align(Alignment.TopEnd).size(7.dp)
                                            .testTag("paste-clipboard-dot").clip(CircleShape)
                                            .background(ClipboardNewsDot)
                                            .border(1.5.dp, Chrome, CircleShape),
                                    )
                                }
                            }
                        }
                    }
                    if (!readOnly) StripDivider(vertical)
                    val zoomed = input.zoom != Zoom.Fit
                    val nativeFitHint = stringResource(R.string.desk_fit_native_touch_hint)
                    when {
                        zoomed -> Tool("scale-to-fit", R.string.desk_fit, enabled = true, onClick = {
                            input.setZoom(Zoom.Fit)
                        }) { Glyph(Glyph.Fit, true) }
                        native -> Tool("scale-to-fit", R.string.desk_fit, enabled = true, state = nativeFitHint, onClick = {
                            Toast.makeText(context, nativeFitHint, Toast.LENGTH_SHORT).show()
                        }) { Glyph(Glyph.Fit, false) }
                        else -> Tool("scale-to-fit", R.string.desk_fit, enabled = false, onClick = {}) {
                            Glyph(Glyph.Fit, false)
                        }
                    }
                    StripDivider(vertical)
                    Box {
                        Tool("more-menu", R.string.desk_more, onClick = {
                            ui.keyboard = false
                            ui.panel = Panel.More
                        }) {
                            Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.MoreVert, null)
                                if (hasActiveTransfer) {
                                    Box(
                                        Modifier.align(Alignment.TopEnd).size(7.dp)
                                            .testTag("more-transfer-dot").clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.primary)
                                            .border(1.5.dp, Chrome, CircleShape),
                                    )
                                }
                            }
                        }
                        MoreMenu(ui, actions, name, size, input, readOnly, enabled, pickFile, pickFolder, onSftpUpload)
                    }
                    AnimatedVisibility(
                        visible = ui.fullScreen,
                        enter = if (vertical) sessionVerticalEnter() else sessionHorizontalEnter(),
                        exit = if (vertical) sessionVerticalExit() else sessionHorizontalExit(),
                    ) {
                        val exitFullScreen: @Composable () -> Unit = {
                            Tool("exit-full-screen", R.string.desk_exit_full, onClick = { onFullScreen(false) }) {
                                Glyph(Glyph.ExitFullScreen, true)
                            }
                        }
                        val closeSession: @Composable () -> Unit = {
                            Tool("full-screen-close", R.string.desk_disconnect, onClick = {
                                ui.keyboard = false
                                ui.panel = Panel.Disconnect
                            }) {
                                Glyph(Glyph.Close, true, color = MaterialTheme.colorScheme.error)
                            }
                        }
                        if (vertical) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                exitFullScreen()
                                closeSession()
                            }
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                exitFullScreen()
                                closeSession()
                            }
                        }
                    }
                }
                if (vertical) {
                    Column(
                        Modifier.padding(vertical = StripBarPadding).verticalScroll(buttonsScroll),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) { buttons() }
                } else {
                    Row(
                        Modifier.padding(horizontal = StripBarPadding).horizontalScroll(buttonsScroll),
                        verticalAlignment = Alignment.CenterVertically,
                    ) { buttons() }
                }
            }
        }
        val strip: @Composable () -> Unit = {
            AnimatedVisibility(
                visible = !ui.collapsed,
                enter = if (vertical) sessionVerticalEnter() else sessionHorizontalEnter(),
                exit = if (vertical) sessionVerticalExit() else sessionHorizontalExit(),
            ) { bar() }
            Surface(shape = CircleShape, color = Chrome, contentColor = Color.White, border = Rim,
                shadowElevation = 6.dp) {
                Tool(
                    if (ui.collapsed) "expand-controls" else "collapse-controls",
                    if (ui.collapsed) R.string.desk_expand else R.string.desk_collapse,
                    onClick = {
                        ui.collapsed = !ui.collapsed
                        ui.stripVisible = true
                    },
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
        AnimatedVisibility(
            visible = ui.stripVisible,
            modifier = Modifier.align(Alignment.BottomEnd),
            enter = fadeIn(animationSpec = sessionTween()),
            exit = fadeOut(animationSpec = sessionTween()),
        ) {
            DisposableEffect(Unit) {
                onDispose { onChromeBounds(null) }
            }
            val chromeModifier = Modifier.onGloballyPositioned { onChromeBounds(it.boundsInRoot()) }
            if (vertical) Column(chromeModifier, verticalArrangement = Arrangement.spacedBy(FloatingKeyboardStripGap)) { strip() }
            else Row(chromeModifier, horizontalArrangement = Arrangement.spacedBy(FloatingKeyboardStripGap)) { strip() }
        }
    }
}

internal fun DesktopInput.setZoom(mode: Zoom, animate: Boolean = mode == Zoom.Fit) {
    zoomTo(mode, animate)
}

/** Non-full-screen session actions: quick disconnect and enter full screen, centered like Android chrome. */
@Composable
internal fun SessionToolbar(
    visible: Boolean,
    onClose: () -> Unit,
    onEnterFullScreen: () -> Unit,
    onChromeBounds: (androidx.compose.ui.geometry.Rect?) -> Unit = {},
) {
    Box(
        Modifier.fillMaxSize().windowInsetsPadding(sessionTopBarInsets())
            .padding(top = SessionToolbarVerticalPadding),
    ) {
        AnimatedVisibility(
            visible = visible,
            modifier = Modifier.align(Alignment.TopCenter),
            enter = slideInVertically(animationSpec = sessionTween()) { -it } + fadeIn(animationSpec = sessionTween()),
            exit = slideOutVertically(animationSpec = sessionTween()) { -it } + fadeOut(animationSpec = sessionTween()),
        ) {
            DisposableEffect(Unit) {
                onDispose { onChromeBounds(null) }
            }
            Surface(
                Modifier.testTag("session-toolbar")
                    .onGloballyPositioned { onChromeBounds(it.boundsInRoot()) },
                shape = CircleShape, color = Chrome, contentColor = Color.White, border = Rim,
                shadowElevation = 6.dp,
            ) {
                Row(Modifier.padding(horizontal = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    Tool("enter-full-screen", R.string.desk_enter_full, onClick = onEnterFullScreen) {
                        Glyph(Glyph.EnterFullScreen, true)
                    }
                    Tool("close-session", R.string.desk_disconnect, onClick = onClose) {
                        Glyph(Glyph.Close, true, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

@Composable
private fun Tool(tag: String, label: Int, enabled: Boolean = true, state: String? = null,
                 onClick: () -> Unit, icon: @Composable () -> Unit) {
    val title = stringResource(label)
    IconButton(
        onClick,
        Modifier.size(StripToolSize).testTag(tag).semantics {
            contentDescription = title
            if (state != null) stateDescription = state
        },
        enabled = enabled,
        colors = IconButtonDefaults.iconButtonColors(
            contentColor = Color.White,
            disabledContentColor = Color.White.copy(alpha = 0.48f),
        ),
    ) { icon() }
}

@Composable
private fun StripDivider(vertical: Boolean) {
    Box(
        Modifier.padding(4.dp).then(
            if (vertical) Modifier.size(22.dp, 1.dp)
            else Modifier.size(1.dp, 22.dp),
        ).background(StripDividerInk, CircleShape),
    )
}

@Composable
internal fun SystemKeyboardPanel(input: DesktopInput, onClose: () -> Unit) {
    Box(Modifier.fillMaxWidth().windowInsetsPadding(bottomOverlaySafeInsets()).padding(horizontal = 6.dp, vertical = 4.dp)) {
        Surface(shape = CardShape, color = Chrome, contentColor = Color.White, border = Rim,
            shadowElevation = 8.dp, modifier = Modifier.fillMaxWidth().testTag("keyboard-panel")) {
            Row(Modifier.fillMaxWidth().padding(6.dp).testTag("system-keyboard-panel"),
                verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()).testTag("modifier-row"),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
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
                        KeySymbolCap(glyph, stringResource(title), "key-$symbol", symbol, input)
                    }
                    for (n in 1..12) {
                        val title = stringResource(R.string.desk_function_key, n)
                        val symbol = Keys.F1 + n - 1
                        KeySymbolCap(title, title, "key-f$n", symbol, input)
                    }
                }
                Tool("hide-keyboard", R.string.desk_hide_keyboard, onClick = onClose) {
                    Icon(Icons.Default.KeyboardArrowDown, null)
                }
            }
        }
    }
}

@Composable
private fun KeySymbolCap(glyph: String, title: String, tag: String, symbol: Int, input: DesktopInput) {
    val pressId = remember(tag) { 0x20000 or (tag.hashCode() and 0xffff) }
    val currentInput by rememberUpdatedState(input)
    var held by remember(tag) { mutableStateOf(false) }
    DisposableEffect(tag) {
        onDispose {
            if (currentInput.keyboard.onScreenUp(pressId)) currentInput.publish()
        }
    }
    val tap: () -> Unit = {
        currentInput.keyboard.stroke(symbol)
        currentInput.publish()
    }
    Cap(
        glyph = glyph,
        title = title,
        tag = tag,
        pressed = held,
        gesture = Modifier
            .semantics { onClick { tap(); true } }
            .pointerInput(tag, symbol) {
                coroutineScope {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        held = true
                        var consumedByScroll = false
                        val upInGuard = withTimeoutOrNull(KeyScrollGuardMs) {
                            val up = waitForUpOrCancellation()
                            if (up == null) consumedByScroll = true
                            up
                        }
                        if (upInGuard != null) {
                            held = false
                            tap()
                        } else if (consumedByScroll) {
                            held = false
                        } else {
                            currentInput.keyboard.onScreenDown(pressId, symbol)
                            currentInput.publish()
                            val repeater = launch {
                                delay((Keyboard.REPEAT_DELAY_MS - KeyScrollGuardMs).coerceAtLeast(0L))
                                while (currentInput.keyboard.onScreenRepeat(pressId)) {
                                    delay(Keyboard.REPEAT_INTERVAL_MS)
                                }
                            }
                            try {
                                waitForUpOrCancellation()
                            } finally {
                                repeater.cancel()
                                held = false
                                if (currentInput.keyboard.onScreenUp(pressId)) currentInput.publish()
                            }
                        }
                    }
                }
            },
        press = tap,
    )
}

@Composable
private fun Cap(
    glyph: String,
    title: String,
    tag: String,
    latch: Latch? = null,
    pressed: Boolean = false,
    gesture: Modifier? = null,
    press: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val state = when (latch) {
        Latch.Off -> stringResource(R.string.desk_off)
        Latch.Once -> stringResource(R.string.desk_once)
        Latch.Locked -> stringResource(R.string.desk_locked)
        null -> null
    }
    val active = latch == Latch.Once || latch == Latch.Locked || pressed
    val activeFace = MaterialTheme.colorScheme.primary
    val activeInk = MaterialTheme.colorScheme.onPrimary
    Box(Modifier.size(50.dp).testTag(tag).semantics {
        contentDescription = title
        role = Role.Button
        if (state != null) stateDescription = state
    }.then(gesture ?: Modifier.clickable(interactionSource = interactionSource, indication = null,
        role = Role.Button, onClick = press))
        .padding(2.dp).clip(MaterialTheme.shapes.extraSmall)
        .background(
            if (active) activeFace else KeyControlFace,
        ), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Text(glyph, color = if (active) activeInk else Color.White,
                fontSize = if (glyph.length > 1) 14.sp else 20.sp, maxLines = 1)
            Box(Modifier.size(10.dp, 11.dp), contentAlignment = Alignment.Center) {
                if (latch == Latch.Locked) Icon(Icons.Default.Lock, null,
                    tint = if (active) activeInk else Color.White, modifier = Modifier.size(9.dp))
            }
        }
    }
}

internal enum class Glyph {
    Close, Touch, NativeTouch, ExternalTouch, ExternalNativeTouch,
    Trackpad, ExternalTrackpad, ExternalMouse,
    Keyboard, ExternalKeyboard, Command, Shortcuts, Paste,
    Files, SendFile, SendFolder, Fit,
    EnterFullScreen, ExitFullScreen, VolumeUp, VolumeOff, Hdr, Adaptive, Curtain, Overlay,
}

internal fun inputModeGlyph(
    relative: Boolean,
    native: Boolean,
    hardwarePointer: Boolean,
    hardwareMouse: Boolean,
): Glyph = when {
    relative && hardwareMouse -> Glyph.ExternalMouse
    relative && hardwarePointer -> Glyph.ExternalTrackpad
    relative -> Glyph.Trackpad
    (hardwarePointer || hardwareMouse) && native -> Glyph.ExternalNativeTouch
    hardwarePointer || hardwareMouse -> Glyph.ExternalTouch
    native -> Glyph.NativeTouch
    else -> Glyph.Touch
}

/**
 * Masks [base] with a circular negative-space "air ring" of [cutoutRadius] around [plugCenter] and
 * draws an upright (12 o'clock keyway) 6-pin Mini-DIN (PS/2) insulator core of [coreRadius].
 */
private fun DrawScope.drawPs2AirSocket(
    plugCenter: Offset,
    coreRadius: Float,
    cutoutRadius: Float,
    plugInk: Color,
    base: DrawScope.() -> Unit,
) {
    val cutout = Path().apply {
        addOval(
            Rect(
                plugCenter.x - cutoutRadius,
                plugCenter.y - cutoutRadius,
                plugCenter.x + cutoutRadius,
                plugCenter.y + cutoutRadius,
            ),
        )
    }
    clipPath(cutout, clipOp = ClipOp.Difference) {
        base()
    }
    val cx = plugCenter.x
    val cy = plugCenter.y
    val r = coreRadius
    val notchHalf = 0.27f
    val notchDepth = 0.63f
    val stepY = 0.20f
    val bottomScale = 0.80f
    val rBottom = bottomScale * r
    val notchRad = asin(notchHalf)
    val notchDeg = Math.toDegrees(notchRad.toDouble()).toFloat()
    val stepOuterRad = asin(stepY)
    val stepOuterDeg = Math.toDegrees(stepOuterRad.toDouble()).toFloat()
    val xStepInner = sqrt(bottomScale * bottomScale - stepY * stepY) * r
    val stepInnerDeg = Math.toDegrees(asin((stepY / bottomScale).toDouble())).toFloat()
    val lobeSweep = 90f - notchDeg + stepOuterDeg
    val outerOval = Rect(cx - r, cy - r, cx + r, cy + r)
    val bottomOval = Rect(cx - rBottom, cy - rBottom, cx + rBottom, cy + rBottom)

    val core = Path().apply {
        fillType = PathFillType.EvenOdd
        // 12 o'clock shield keyway notch
        val topRimY = cy - r * cos(notchRad)
        moveTo(cx - notchHalf * r, topRimY)
        lineTo(cx - notchHalf * r, cy - notchDepth * r)
        lineTo(cx + notchHalf * r, cy - notchDepth * r)
        lineTo(cx + notchHalf * r, topRimY)
        // Right wide lobe -> inward horizontal step -> narrower bottom skirt -> left wide lobe
        arcTo(outerOval, -90f + notchDeg, lobeSweep, forceMoveTo = false)
        lineTo(cx + xStepInner, cy + stepY * r)
        arcTo(bottomOval, stepInnerDeg, 180f - 2f * stepInnerDeg, forceMoveTo = false)
        lineTo(cx - r * cos(stepOuterRad), cy + stepY * r)
        arcTo(outerOval, 180f - stepOuterDeg, lobeSweep, forceMoveTo = false)
        close()

        // Vertical polarizing rectangular key slot beneath the 12 o'clock notch
        val slotW = 0.31f * r
        val slotH = 0.41f * r
        val slotX = cx - slotW / 2f
        val slotY = cy - 0.13f * r - slotH / 2f
        addRoundRect(
            RoundRect(
                Rect(slotX, slotY, slotX + slotW, slotY + slotH),
                CornerRadius(0.035f * r),
            ),
        )

        // Six symmetric Mini-DIN pin holes (upper, middle and lower left/right pairs)
        val pinR = 0.156f * r
        val pins = arrayOf(
            -0.50f to -0.32f,
            0.50f to -0.32f,
            -0.52f to 0.12f,
            0.52f to 0.12f,
            -0.22f to 0.46f,
            0.22f to 0.46f,
        )
        for ((px, py) in pins) {
            val hx = cx + px * r
            val hy = cy + py * r
            addOval(Rect(hx - pinR, hy - pinR, hx + pinR, hy + pinR))
        }
    }
    drawPath(core, plugInk)
}

/** Device-independent 24 unit strokes for the desktop commands absent from material-icons-core. */
@Composable
internal fun Glyph(glyph: Glyph, enabled: Boolean, color: Color = Color.White, iconSize: Dp = 24.dp) {
    val ink = color.copy(alpha = if (enabled) 1f else 0.45f)
    Canvas(Modifier.size(iconSize)) {
        val stroke = Stroke(1.75f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        scale(size.width / 24f, pivot = Offset.Zero) {
            fun line(x: Int, y: Int, u: Int, v: Int) = drawLine(ink, Offset(x.toFloat(), y.toFloat()),
                Offset(u.toFloat(), v.toFloat()), 1.75f, StrokeCap.Round)
            fun outline(x: Float, y: Float, w: Float, h: Float) = drawRoundRect(ink,
                Offset(x, y), Size(w, h), CornerRadius(2f), style = stroke)
            when (glyph) {
                Glyph.Close -> {
                    line(5, 5, 19, 19); line(19, 5, 5, 19)
                }
                Glyph.Keyboard -> {
                    outline(1f, 5f, 22f, 14f)
                    for (x in 5..19 step 3) for (y in 9..12 step 3) drawCircle(ink, 0.95f, Offset(x.toFloat(), y.toFloat()))
                    line(8, 16, 16, 16)
                }
                Glyph.ExternalKeyboard -> {
                    val plugInk = ExternalKeyboardPlug.copy(alpha = if (enabled) 1f else 0.45f)
                    drawPs2AirSocket(
                        plugCenter = Offset(17.60f, 8.55f),
                        coreRadius = 5.50f,
                        cutoutRadius = 6.80f,
                        plugInk = plugInk,
                    ) {
                        outline(1.15f, 5.8f, 20.6f, 13.4f)
                        for (x in listOf(4.40f, 7.05f, 9.70f)) {
                            for (y in listOf(9.9f, 12.9f)) {
                                drawCircle(ink, 0.90f, Offset(x, y))
                            }
                        }
                        drawLine(ink, Offset(5.70f, 16.0f), Offset(14.90f, 16.0f), 1.75f, StrokeCap.Round)
                    }
                }
                Glyph.Paste -> {
                    outline(5f, 4f, 14f, 17f)
                    drawRoundRect(ink, Offset(8f, 2f), Size(8f, 5f), CornerRadius(2f))
                    line(9, 11, 15, 11); line(9, 15, 13, 15)
                }
                Glyph.Files, Glyph.SendFolder -> {
                    drawPath(Path().apply {
                        moveTo(3f, 7.2f); quadraticTo(3f, 5.4f, 4.8f, 5.4f)
                        lineTo(9.2f, 5.4f); lineTo(11.2f, 7.5f); lineTo(19.2f, 7.5f)
                        quadraticTo(21f, 7.5f, 21f, 9.3f); lineTo(21f, 17f)
                        quadraticTo(21f, 18.8f, 19.2f, 18.8f); lineTo(4.8f, 18.8f)
                        quadraticTo(3f, 18.8f, 3f, 17f); close()
                    }, ink, style = stroke)
                    if (glyph == Glyph.SendFolder) {
                        line(12, 16, 12, 11)
                        line(9, 13, 12, 10); line(15, 13, 12, 10)
                    }
                }
                Glyph.SendFile -> {
                    drawPath(Path().apply {
                        moveTo(6.2f, 3.5f); lineTo(13.8f, 3.5f); lineTo(17.8f, 7.5f)
                        lineTo(17.8f, 18.7f); quadraticTo(17.8f, 20.5f, 16f, 20.5f)
                        lineTo(6.2f, 20.5f); quadraticTo(4.4f, 20.5f, 4.4f, 18.7f)
                        lineTo(4.4f, 5.3f); quadraticTo(4.4f, 3.5f, 6.2f, 3.5f); close()
                    }, ink, style = stroke)
                    line(11, 16, 11, 10)
                    line(8, 12, 11, 9); line(14, 12, 11, 9)
                }
                Glyph.Fit -> {
                    for (x in listOf(3, 21)) for (y in listOf(4, 20)) {
                        line(x, y, if (x == 3) 8 else 16, y); line(x, y, x, if (y == 4) 9 else 15)
                    }
                    drawCircle(ink, 3.6f, Offset(11f, 11f), style = stroke)
                    line(13, 13, 17, 17)
                }
                Glyph.EnterFullScreen -> {
                    line(9, 9, 4, 4); line(4, 4, 4, 9); line(4, 4, 9, 4)
                    line(15, 15, 20, 20); line(20, 20, 20, 15); line(20, 20, 15, 20)
                }
                Glyph.ExitFullScreen -> {
                    line(4, 4, 9, 9); line(9, 9, 5, 9); line(9, 9, 9, 5)
                    line(20, 20, 15, 15); line(15, 15, 19, 15); line(15, 15, 15, 19)
                }
                Glyph.Trackpad -> {
                    outline(2f, 4f, 20f, 16f)
                    drawPath(Path().apply {
                        moveTo(8f, 7f); lineTo(9f, 17f); lineTo(12f, 14f); lineTo(17f, 13f); close()
                    }, ink)
                }
                Glyph.ExternalTrackpad -> {
                    val plugInk = ExternalMousePlug.copy(alpha = if (enabled) 1f else 0.45f)
                    drawPs2AirSocket(
                        plugCenter = Offset(17.60f, 8.55f),
                        coreRadius = 5.50f,
                        cutoutRadius = 6.80f,
                        plugInk = plugInk,
                    ) {
                        outline(1.15f, 5.4f, 20.4f, 14.0f)
                        drawPath(Path().apply {
                            moveTo(6.1f, 8.8f); lineTo(7.0f, 16.9f)
                            lineTo(9.6f, 14.5f); lineTo(13.8f, 13.7f); close()
                        }, ink)
                    }
                }
                Glyph.ExternalMouse -> {
                    val plugInk = ExternalMousePlug.copy(alpha = if (enabled) 1f else 0.45f)
                    drawPs2AirSocket(
                        plugCenter = Offset(18.00f, 8.15f),
                        coreRadius = 5.25f,
                        cutoutRadius = 6.45f,
                        plugInk = plugInk,
                    ) {
                        // Sleek two-button PC99 mouse silhouette; 10u width keeps both buttons whole.
                        drawRoundRect(ink, Offset(1.5f, 5.2f), Size(10.0f, 15.4f), CornerRadius(5.0f), style = stroke)
                        drawLine(ink, Offset(1.8f, 11.4f), Offset(11.2f, 11.4f), 1.65f, StrokeCap.Round)
                        drawLine(ink, Offset(6.5f, 5.5f), Offset(6.5f, 11.4f), 1.65f, StrokeCap.Round)
                    }
                }
                Glyph.Touch, Glyph.NativeTouch -> {
                    val isNative = glyph == Glyph.NativeTouch
                    val rippleInk = NativeTouchRipple.copy(alpha = if (enabled) 1f else 0.45f)
                    if (isNative) {
                        withTransform({
                            translate(left = 1.2f, top = 2.0f)
                            scale(0.90f, 0.90f, Offset.Zero)
                        }) {
                            val handStroke = Stroke(1.75f / 0.90f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                            val outerStroke = Stroke(1.65f / 0.90f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                            drawArc(ink, 150f, 240f, false, Offset(3.7f, 2.7f), Size(10.6f, 10.6f), style = handStroke)
                            drawArc(rippleInk, 156f, 228f, false, Offset(1.0f, 0.0f), Size(16.0f, 16.0f), style = outerStroke)
                            drawPath(Path().apply {
                                moveTo(7f, 15f); lineTo(7f, 8f); cubicTo(7f, 5f, 11f, 5f, 11f, 8f)
                                lineTo(11f, 13.5f); lineTo(17.2f, 13.5f)
                                quadraticTo(20.6f, 13.5f, 19.8f, 17f)
                                lineTo(18f, 21.8f); lineTo(8.8f, 21.8f)
                                lineTo(3f, 16.2f); quadraticTo(2f, 12.2f, 7f, 15f)
                            }, ink, style = handStroke)
                        }
                    } else {
                        drawArc(ink, 150f, 240f, false, Offset(3f, 2f), Size(12f, 12f), style = stroke)
                        drawPath(Path().apply {
                            moveTo(7f, 15f); lineTo(7f, 8f); cubicTo(7f, 5f, 11f, 5f, 11f, 8f)
                            lineTo(11f, 12f); lineTo(17f, 12f); quadraticTo(21f, 12f, 20f, 16f)
                            lineTo(18f, 22f); lineTo(9f, 22f); lineTo(3f, 16f); quadraticTo(2f, 12f, 7f, 15f)
                        }, ink, style = stroke)
                    }
                }
                Glyph.ExternalTouch, Glyph.ExternalNativeTouch -> {
                    val isNative = glyph == Glyph.ExternalNativeTouch
                    val plugInk = ExternalMousePlug.copy(alpha = if (enabled) 1f else 0.45f)
                    val rippleInk = NativeTouchRipple.copy(alpha = if (enabled) 1f else 0.45f)
                    drawPs2AirSocket(
                        plugCenter = Offset(17.85f, 8.05f),
                        coreRadius = 5.35f,
                        cutoutRadius = 6.55f,
                        plugInk = plugInk,
                    ) {
                        withTransform({
                            translate(left = 0.5f, top = 2.85f)
                            scale(0.86f, 0.86f, Offset.Zero)
                        }) {
                            val handStroke = Stroke(1.75f / 0.86f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                            drawArc(ink, 145f, 200f, false, Offset(3.7f, 2.7f), Size(10.6f, 10.6f), style = handStroke)
                            if (isNative) {
                                val outerStroke = Stroke(1.60f / 0.86f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                                drawArc(rippleInk, 156f, 166f, false, Offset(1.1f, 0.1f), Size(15.8f, 15.8f), style = outerStroke)
                            }
                            drawPath(Path().apply {
                                moveTo(7f, 15f); lineTo(7f, 8f); cubicTo(7f, 5f, 11f, 5f, 11f, 8f)
                                lineTo(11f, 13.5f); lineTo(17.2f, 13.5f)
                                quadraticTo(20.6f, 13.5f, 19.8f, 17f)
                                lineTo(18f, 21.8f); lineTo(8.8f, 21.8f)
                                lineTo(3f, 16.2f); quadraticTo(2f, 12.2f, 7f, 15f)
                            }, ink, style = handStroke)
                        }
                    }
                }
                Glyph.Command -> {
                    outline(1f, 5f, 22f, 14f)
                    val mark = Stroke(1.3f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    for (x in listOf(9.3f, 14.7f)) for (y in listOf(9.3f, 14.7f)) {
                        drawCircle(ink, 1.45f, Offset(x, y), style = mark)
                    }
                    for (y in listOf(9.3f, 14.7f)) {
                        drawLine(ink, Offset(9.3f, y), Offset(14.7f, y), 1.3f, StrokeCap.Round)
                    }
                    for (x in listOf(9.3f, 14.7f)) {
                        drawLine(ink, Offset(x, 9.3f), Offset(x, 14.7f), 1.3f, StrokeCap.Round)
                    }
                }
                Glyph.Shortcuts -> {
                    outline(1f, 5f, 22f, 14f)
                    drawPath(Path().apply {
                        moveTo(12.9f, 7.1f); lineTo(8.4f, 12.7f); lineTo(11.3f, 12.7f)
                        lineTo(10.9f, 16.9f); lineTo(15.6f, 11.1f); lineTo(12.6f, 11.1f); close()
                    }, ink)
                }
                Glyph.VolumeUp, Glyph.VolumeOff -> {
                    drawPath(Path().apply {
                        moveTo(4f, 9.5f); lineTo(7.4f, 9.5f); lineTo(12f, 5.6f)
                        lineTo(12f, 18.4f); lineTo(7.4f, 14.5f); lineTo(4f, 14.5f); close()
                    }, ink, style = stroke)
                    if (glyph == Glyph.VolumeUp) {
                        drawArc(ink, -40f, 80f, false, Offset(12f, 7.5f), Size(6f, 9f), style = stroke)
                        drawArc(ink, -42f, 84f, false, Offset(12f, 5f), Size(11f, 14f), style = stroke)
                    } else {
                        line(15, 9, 20, 15); line(20, 9, 15, 15)
                    }
                }
                Glyph.Hdr -> {
                    outline(2f, 5f, 20f, 14f)
                    val text = Stroke(1.35f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    fun glyphLine(x: Float, y: Float, u: Float, v: Float) =
                        drawLine(ink, Offset(x, y), Offset(u, v), 1.35f, StrokeCap.Round)
                    // H
                    glyphLine(5.3f, 9.4f, 5.3f, 14.6f)
                    glyphLine(7.7f, 9.4f, 7.7f, 14.6f)
                    glyphLine(5.3f, 12f, 7.7f, 12f)
                    // D
                    drawPath(Path().apply {
                        moveTo(9.9f, 14.6f); lineTo(9.9f, 9.4f); lineTo(11.2f, 9.4f)
                        cubicTo(12.8f, 9.4f, 13.4f, 10.5f, 13.4f, 12f)
                        cubicTo(13.4f, 13.5f, 12.8f, 14.6f, 11.2f, 14.6f); close()
                    }, ink, style = text)
                    // R
                    drawPath(Path().apply {
                        moveTo(15.5f, 14.6f); lineTo(15.5f, 9.4f); lineTo(17.1f, 9.4f)
                        cubicTo(18.2f, 9.4f, 18.6f, 10.1f, 18.6f, 10.8f)
                        cubicTo(18.6f, 11.6f, 18.2f, 12.2f, 17.1f, 12.2f); lineTo(15.5f, 12.2f)
                    }, ink, style = text)
                    glyphLine(17.0f, 12.2f, 18.5f, 14.6f)
                }
                Glyph.Adaptive -> {
                    drawPath(Path().apply {
                        moveTo(12f, 3.8f); lineTo(14.3f, 9f); lineTo(20f, 9.5f)
                        lineTo(15.7f, 13.3f); lineTo(17f, 18.9f); lineTo(12f, 16f)
                        lineTo(7f, 18.9f); lineTo(8.3f, 13.3f); lineTo(4f, 9.5f); lineTo(9.7f, 9f); close()
                    }, ink, style = stroke)
                }
                Glyph.Curtain -> {
                    outline(3f, 4f, 18f, 12.5f)
                    line(8, 20, 16, 20); line(12, 16, 12, 20)
                    drawRoundRect(ink, Offset(9.3f, 8.5f), Size(5.4f, 4.6f), CornerRadius(1.2f), style = stroke)
                    drawArc(ink, 180f, 180f, false, Offset(10.3f, 6.3f), Size(3.4f, 4.4f), style = stroke)
                }
                Glyph.Overlay -> {
                    // Picture-in-picture / floating card anchored to the upper-right corner.
                    outline(2f, 4f, 20f, 16f)
                    drawRoundRect(ink, Offset(11.5f, 6.5f), Size(7f, 5.2f), CornerRadius(1.2f))
                }
            }
        }
    }
}

internal fun keyboardTabLabel(tab: KeyboardTab): Int = when (tab) {
    KeyboardTab.SYSTEM -> R.string.input_panel_system
    KeyboardTab.MAC -> R.string.input_panel_mac
    KeyboardTab.SHORTCUTS -> R.string.input_panel_shortcuts
}

/** Ice-blue outer fingertip ripple indicating server-native multi-touch (0x26). */
internal val NativeTouchRipple = Color(0xFF38BDF8)
private val ClipboardNewsDot = Color(0xFFFF453A)
private val ExternalKeyboardPlug = Color(0xFFB388FF)
private val ExternalMousePlug = Color(0xFF4EE39B)
