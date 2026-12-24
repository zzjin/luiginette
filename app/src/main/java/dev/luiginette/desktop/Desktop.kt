// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette.desktop

import android.content.ClipboardManager
import android.content.Context
import android.view.WindowInsetsController
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import dev.luiginette.R
import dev.luiginette.luiginetteDarkColors
import dev.luiginette.luiginetteTypography
import dev.luiginette.interaction.Layout
import dev.luiginette.interaction.Point
import dev.luiginette.interaction.Viewport
import kotlinx.coroutines.delay
import kotlin.math.roundToInt
import android.view.WindowInsets as PlatformInsets

internal enum class Panel { None, More, Details, Disconnect, Shortcuts, Files, Curtain }

internal fun curtainUnavailableString(reason: dev.luiginette.session.Curtain.UnavailableReason): Int? = when (reason) {
    dev.luiginette.session.Curtain.UnavailableReason.NONE -> null
    dev.luiginette.session.Curtain.UnavailableReason.REQUIRES_STANDARD -> R.string.curtain_unavailable_standard
    dev.luiginette.session.Curtain.UnavailableReason.NOT_PERMITTED -> R.string.curtain_unavailable_permitted
    dev.luiginette.session.Curtain.UnavailableReason.REMOTE_SCREEN_LOCKED -> R.string.curtain_unavailable_locked
    dev.luiginette.session.Curtain.UnavailableReason.REMOTE_MANAGEMENT_OFF -> R.string.curtain_unavailable_management
    dev.luiginette.session.Curtain.UnavailableReason.NOT_ON_CONSOLE -> R.string.curtain_unavailable_console
}

internal class Controls {
    var panel by mutableStateOf(Panel.None)
    var collapsed by mutableStateOf(false)
    var keyboard by mutableStateOf(false)
    var macDeck by mutableStateOf(false)
    var relative by mutableStateOf(false)
    /** Set once the user picks an input mode (or one is restored), so the default stops applying. */
    var touchChosen by mutableStateOf(false)
    var nativeTouch by mutableStateOf(false)
    var fullScreen by mutableStateOf(false)
    var viewOnly by mutableStateOf(false)

    companion object {
        // Never restore a pending confirmation, an IME composition or an input event.
        val saver = listSaver<Controls, Boolean>(
            save = { listOf(it.collapsed, it.relative, it.fullScreen, it.viewOnly) },
            restore = { values -> Controls().apply {
                collapsed = values[0]
                relative = values[1]
                fullScreen = values[2]
                viewOnly = values[3]
            } },
        )
    }

    fun back() {
        when {
            panel != Panel.None -> panel = Panel.None
            macDeck -> macDeck = false
            keyboard -> keyboard = false
            fullScreen -> fullScreen = false
            else -> panel = Panel.Disconnect
        }
    }
}

private fun Modifier.project(area: DisplayArea, view: Viewport) = layout { measurable, constraints ->
    val picture = measurable.measure(Constraints.fixed(view.width.roundToInt().coerceAtLeast(1), view.height.roundToInt().coerceAtLeast(1)))
    val origin = area.origin + view.origin
    layout(constraints.maxWidth, constraints.maxHeight) { picture.place(origin.x.roundToInt(), origin.y.roundToInt()) }
}

/** The connection and frame mailbox outlive window changes. */
@Composable
fun Desktop(name: String, image: DesktopImage, readOnly: Boolean, inputReady: Boolean, actions: DesktopActions) {
    val controls = rememberSaveable(image, saver = Controls.saver) { Controls() }
    var sftpUploadDir by remember { mutableStateOf<String?>(null) }
    // The system picker pauses the activity, temporarily removing the whole control strip.
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) actions.selectedDocument(uri)
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) actions.selectedDocument(uri)
    }
    val sftpPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val dir = sftpUploadDir
        sftpUploadDir = null
        if (dir != null && uris.isNotEmpty()) actions.sftpUpload(uris, dir)
    }
    key(image, actions) {
        val input = remember { DesktopInput(actions, image.viewport) }
        LaunchedEffect(actions.preferences) {
            input.naturalScrolling = actions.preferences.naturalScrolling
            input.pointerSpeed = actions.preferences.pointerSpeed
            if (actions.preferences.relativeByDefault && !controls.relative && !controls.touchChosen) {
                controls.relative = true
            }
        }
        val size by image.size.collectAsState()
        val options by input.actions.options.collectAsState()
        val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
        val active = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
        val viewing = readOnly || controls.viewOnly
        val media = options.highPerformance && options.mediaWidth > 0 && options.mediaHeight > 0
        val enabled = active && !viewing && inputReady && (media || size != IntSize.Zero)
        val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
        var hadIme by remember { mutableStateOf(false) }
        LaunchedEffect(enabled, controls.keyboard, imeVisible) {
            if (!enabled || (hadIme && !imeVisible)) controls.keyboard = false
            hadIme = controls.keyboard && imeVisible
        }
        BackHandler { controls.back() }
        SessionBars(controls.fullScreen)
        MaterialTheme(colorScheme = luiginetteDarkColors(), typography = luiginetteTypography()) {
            var windowSize by remember { mutableStateOf(IntSize.Zero) }
            Box(Modifier.fillMaxSize().background(Color.Black).onSizeChanged { windowSize = it }) {
                Column(Modifier.fillMaxSize().imePadding()) {
                    var available by remember { mutableStateOf(IntSize.Zero) }
                    Box(Modifier.weight(1f).fillMaxSize().onSizeChanged { available = it }) {
                        // The picture always fills the whole window content area, including
                        // under the system bars and display cutout. The keyboard only reduces
                        // the pannable area; it never changes the frame size or fit scale.
                        val frameSize = if (media)
                            IntSize(options.mediaWidth, options.mediaHeight) else size
                        val layout = if (windowSize.width > 0 && available.width == windowSize.width &&
                            available.height in 1..windowSize.height && frameSize != IntSize.Zero
                        ) Layout(windowSize.width, windowSize.height, available.height, frameSize.width, frameSize.height) else null
                        if (active) {
                            val density = LocalDensity.current
                            val main = if (media && layout != null) DisplayArea(Point(0f, 0f), layout, options.mediaLeft, options.mediaTop) else null
                            val second = if (main != null && options.secondMediaWidth > 0 && options.secondMediaHeight > 0) {
                                val barInsets = overlayBarInsets()
                                val direction = LocalLayoutDirection.current
                                val safeLeft = barInsets.getLeft(density, direction)
                                val safeTop = barInsets.getTop(density)
                                val safeRight = barInsets.getRight(density, direction)
                                val safeBottom = barInsets.getBottom(density)
                                val pad = with(density) { 8.dp.toPx() }
                                val usableWidth = (available.width - safeLeft - safeRight).coerceAtLeast(1)
                                val usableHeight = (available.height - safeTop - safeBottom).coerceAtLeast(1)
                                val scale = minOf((usableWidth - pad * 2) * 0.38f / options.secondMediaWidth,
                                    (usableHeight - pad * 2f) / options.secondMediaHeight).coerceAtLeast(0f)
                                val w = (options.secondMediaWidth * scale).roundToInt().coerceAtLeast(1)
                                val h = (options.secondMediaHeight * scale).roundToInt().coerceAtLeast(1)
                                DisplayArea(Point((available.width - safeRight - pad - w).toFloat(),
                                    (safeTop + pad).toFloat()),
                                    Layout(w, h, h, options.secondMediaWidth, options.secondMediaHeight),
                                    options.secondMediaLeft, options.secondMediaTop)
                            } else null
                            if (media) {
                                val viewport by input.viewport.collectAsState()
                                val projection = main?.let { Modifier.project(it, viewport?.takeIf { v -> v.layout == layout } ?: Viewport(it.layout)) }
                                HighPerformanceSurface(
                                    actions,
                                    frameSize,
                                    projection ?: Modifier.fillMaxSize(),
                                    hdr = actions.hdrEnabled(),
                                )
                                if (second != null) HighPerformanceSurface(actions,
                                    IntSize(options.secondMediaWidth, options.secondMediaHeight),
                                    Modifier.project(second, Viewport(second.layout)), second = true)
                            } else {
                                DisplaySurface(image, input.viewport, Modifier.fillMaxSize())
                            }
                            RemoteDisplay(name, image, input, layout, controls, enabled, main, second)
                            val statusTop = WindowInsets.statusBars.getTop(density)
                            if (!controls.fullScreen && statusTop > 0) {
                                StatusBarScrim(statusTop)
                            }
                            // Automatic High Performance (saved mode/display choices), once
                            // per layout generation. The virtual display is sized to this
                            // device's pane in points, and a negotiation that never reaches
                            // live media is abandoned after a timeout, back in Standard.
                            val autoAttempted = remember { mutableStateOf(false) }
                            // The keyboard covers part of the pane but doesn't resize the virtual desktop.
                            val pointsW = (windowSize.width / density.density).toInt()
                            val pointsH = (windowSize.height / density.density).toInt()
                            LaunchedEffect(media, pointsW, pointsH, controls.keyboard, imeVisible) {
                                if (media && !controls.keyboard && !imeVisible && pointsW > 0 && pointsH > 0) {
                                    delay(350)
                                    actions.resizeHighPerformance(pointsW, pointsH, actions.hpScale())
                                }
                            }
                            LaunchedEffect(options.generation, options.canHighPerformance, options.highPerformance, layout) {
                                if (!autoAttempted.value && layout != null && options.canHighPerformance &&
                                    !options.highPerformance && actions.shouldAutoHighPerformance()
                                ) {
                                    autoAttempted.value = true
                                    // The connection layer owns the timeout and fallback.
                                    runCatching {
                                        actions.startHighPerformance(pointsW, pointsH, actions.hpScale())
                                    }
                                }
                            }
                            LaunchedEffect(actions.dragPendingNames, enabled) {
                                input.dragTap = if (actions.dragPendingNames != null && enabled) {
                                    { point ->
                                        val pixel = input.pixel(point)
                                        if (pixel != null) {
                                            actions.dropDragAt(pixel.x.toInt(), pixel.y.toInt())
                                            true
                                        } else false
                                    }
                                } else null
                            }
                            val status = when {
                                actions.dragPendingNames != null -> R.string.drag_pick_position
                                viewing -> R.string.desk_read_only
                                !enabled -> R.string.desk_waiting
                                options.remoteDisplaysAsleep -> R.string.desk_displays_asleep
                                options.secureInput -> R.string.desk_secure_input
                                else -> null
                            }
                            if (status != null) {
                                Box(Modifier.fillMaxSize().windowInsetsPadding(overlaySafeInsets())) {
                                    Surface(Modifier.align(Alignment.TopCenter).padding(8.dp).testTag("session-status")
                                        .semantics { liveRegion = LiveRegionMode.Polite }, shape = CircleShape, color = Chrome) {
                                        Text(stringResource(status), Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                                    }
                                }
                            }
                            ControlStrip(
                                controls,
                                input,
                                actions,
                                readOnly,
                                enabled,
                                pointsW = pointsW,
                                pointsH = pointsH,
                                pickFolder = { folderPicker.launch(null) },
                                pickFile = { picker.launch(arrayOf("*/*")) },
                            )
                        }
                    }
                    if (enabled && controls.macDeck) MacKeyboardDeck(input) { controls.macDeck = false }
                    else if (enabled && controls.keyboard) KeyRow(input) { controls.keyboard = false }
                }
                if (active) SessionDialogs(name, controls, size, viewing, actions, options) { dir ->
                    sftpUploadDir = dir
                    sftpPicker.launch(arrayOf("*/*"))
                }
            }
        }
    }
}

@Composable
private fun StatusBarScrim(heightPx: Int) {
    val density = LocalDensity.current
    val extent = with(density) { (heightPx + 16.dp.toPx()).toDp() }
    Box(
        Modifier.fillMaxWidth().height(extent).background(
            Brush.verticalGradient(
                0f to Color.Black.copy(alpha = 0.58f),
                0.55f to Color.Black.copy(alpha = 0.45f),
                1f to Color.Transparent,
            ),
        ),
    )
}

@Composable
private fun SessionBars(fullScreen: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, fullScreen) {
        val controller = view.windowInsetsController
        val previous = controller?.systemBarsBehavior
        val appearance = controller?.systemBarsAppearance ?: 0
        val flags = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        controller?.setSystemBarsAppearance(0, flags)
        if (fullScreen) {
            controller?.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller?.hide(PlatformInsets.Type.systemBars())
        }
        onDispose {
            controller?.setSystemBarsAppearance(appearance, flags)
            if (fullScreen) {
                controller?.show(PlatformInsets.Type.systemBars())
                if (previous != null) controller.systemBarsBehavior = previous
            }
        }
    }
}

@Composable
private fun RemoteDisplay(
    name: String, image: DesktopImage, input: DesktopInput, layout: Layout?, controls: Controls, enabled: Boolean,
    main: DisplayArea?, second: DisplayArea?,
) {
    LaunchedEffect(image, input) { image.remoteCursor.collect { input.remoteCursor(it) } }
    val label = stringResource(R.string.desk_display, name)
    val click = stringResource(R.string.desk_click)
    val rightClick = stringResource(R.string.desk_right_click)
    val interactive = enabled && controls.panel == Panel.None
    val options by input.actions.options.collectAsState()
    AndroidView(
        factory = { InputView(it, input) },
        modifier = Modifier.fillMaxSize().testTag("remote-display").semantics {
            contentDescription = label
            if (interactive) customActions = listOf(false to click, true to rightClick).map { (right, title) ->
                CustomAccessibilityAction(title) {
                    input.current?.clickCursor(right)
                    input.publish()
                    true
                }
            }
        },
        update = { it.update(layout, controls.relative, interactive, controls.keyboard, controls.nativeTouch && options.canTouch, main, second) },
    )
    Canvas(Modifier.fillMaxSize()) {
        val cursor = input.cursor ?: return@Canvas
        val shape = cursor.update.state.image
        val bitmap = cursor.update.bitmap
        if (shape != null && bitmap != null) {
            // Keep the Mac's point size as a minimum even when fitting a large desktop to a phone.
            val factor = maxOf(density, cursor.scale)
            translate(cursor.point.x - shape.hotspotX * factor, cursor.point.y - shape.hotspotY * factor) {
                scale(factor, pivot = Offset.Zero) { drawImage(bitmap) }
            }
            return@Canvas
        }
        translate(cursor.point.x, cursor.point.y) {
            val path = Path().apply {
                moveTo(0f, 0f)
                lineTo(1.dp.toPx(), 19.dp.toPx())
                lineTo(6.dp.toPx(), 14.dp.toPx())
                lineTo(10.dp.toPx(), 22.dp.toPx())
                lineTo(14.dp.toPx(), 20.dp.toPx())
                lineTo(10.dp.toPx(), 12.dp.toPx())
                lineTo(17.dp.toPx(), 12.dp.toPx())
                close()
            }
            drawPath(path, Color.White, style = Stroke(2.5.dp.toPx()))
            drawPath(path, Color.Black)
        }
    }
}

@Composable
private fun SessionDialogs(name: String, controls: Controls, size: IntSize, viewing: Boolean, actions: DesktopActions,
                           options: dev.luiginette.session.SessionState,
                           onSftpUpload: (String) -> Unit = {}) {
    val close = { controls.panel = Panel.None }
    val dragFiles = actions.remoteDragFiles
    if (dragFiles != null) {
        val preview = actions.remoteDragPreview
        val bitmap = remember(preview) {
            preview?.let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) }
        }
        SafeAlertDialog(
            onDismissRequest = { actions.dismissRemoteDrag() },
            title = { Text(stringResource(R.string.drag_offer_title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (bitmap != null) {
                        androidx.compose.foundation.Image(bitmap.asImageBitmap(), null,
                            Modifier.fillMaxWidth().aspectRatio(16f / 9f).testTag("remote-drag-preview"))
                    }
                    dragFiles.forEach { Text(it.substringAfterLast('/')) }
                }
            },
            confirmButton = {
                TextButton(onClick = { actions.downloadRemoteDrag() }, modifier = Modifier.testTag("take-remote-drag")) {
                    Text(stringResource(R.string.drag_save_here))
                }
            },
            dismissButton = {
                TextButton(onClick = { actions.dismissRemoteDrag() }, modifier = Modifier.testTag("cancel-remote-drag")) {
                    Text(stringResource(R.string.drag_cancel))
                }
            },
        )
    }
    when (controls.panel) {
        Panel.Disconnect -> SafeAlertDialog(
            onDismissRequest = close,
            title = { Text(stringResource(R.string.desk_confirm, name)) },
            confirmButton = {
                TextButton(onClick = { close(); actions.disconnect() }, modifier = Modifier.testTag("confirm-disconnect")) {
                    Text(stringResource(R.string.desk_disconnect), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = close, modifier = Modifier.testTag("cancel-disconnect")) { Text(stringResource(R.string.desk_cancel)) }
            },
        )
        Panel.Details -> SafeAlertDialog(
            onDismissRequest = close,
            title = { Text(stringResource(R.string.desk_details)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(name, style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(
                        when {
                            !options.highPerformance -> R.string.desk_mode
                            options.statistics?.videoCodec == "hevc" -> R.string.desk_mode_hp_hevc
                            else -> R.string.desk_mode_hp
                        },
                    ))
                    Text(stringResource(R.string.desk_encryption))
                    val stats = options.statistics
                    if (stats != null) {
                        Text(stringResource(R.string.desk_stats, stats.framesPerSecond,
                            stats.bitrateBitsPerSecond / 1_000_000.0, stats.packetLoss * 100.0))
                        val codec = stats.videoCodec
                        if (codec != null) Text(stringResource(R.string.desk_codec, codec.uppercase()))
                    }
                    val stats2 = options.secondStatistics
                    if (stats2 != null) {
                        Text(stringResource(R.string.desk_stats_leg, 2, stats2.framesPerSecond,
                            stats2.bitrateBitsPerSecond / 1_000_000.0, stats2.packetLoss * 100.0))
                    }
                    val shownSize = if (options.highPerformance && options.mediaWidth > 0) {
                        IntSize(options.mediaWidth, options.mediaHeight)
                    } else size
                    Text(stringResource(R.string.desk_screen_size, shownSize.width, shownSize.height))
                    Text(stringResource(if (viewing) R.string.desk_read_only else R.string.desk_control))
                    Text(stringResource(when (options.controlMode) {
                        dev.luiginette.session.ControlMode.OBSERVE -> R.string.control_observe
                        dev.luiginette.session.ControlMode.CONTROL -> R.string.control_control
                        dev.luiginette.session.ControlMode.EXCLUSIVE -> R.string.control_exclusive
                    }))
                    Text(stringResource(when {
                        !options.highPerformance -> R.string.desk_audio_standard
                        !actions.audioEnabled() || actions.isAudioMuted() -> R.string.desk_audio_off
                        else -> R.string.desk_audio_on
                    }))
                    if (options.curtain != null) {
                        Text(stringResource(if (options.isCurtained) R.string.desk_curtain_on else R.string.desk_curtain_off))
                        if (!options.canCurtain) {
                            curtainUnavailableString(options.curtainUnavailable)?.let { Text(stringResource(it)) }
                        }
                    }
                    if (options.secureInput) {
                        Text(stringResource(R.string.desk_secure_input))
                    }
                    if (options.remoteDisplaysAsleep) {
                        Text(stringResource(R.string.desk_displays_asleep))
                    }
                    options.mediaError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(onClick = close, modifier = Modifier.testTag("close-session-details")) { Text(stringResource(R.string.desk_done)) }
            },
        )
        Panel.Shortcuts -> SafeAlertDialog(
            onDismissRequest = close,
            title = { Text(stringResource(R.string.shortcuts)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    val context = LocalContext.current
                    for (category in dev.luiginette.interaction.ShortcutCatalog.categories) {
                        val titleRes = when (category) {
                            "system" -> R.string.shortcut_title_system
                            "windows" -> R.string.shortcut_title_windows
                            "editing" -> R.string.shortcut_title_editing
                            else -> R.string.shortcut_title_screenshots
                        }
                        Text(stringResource(titleRes), style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.padding(top = 16.dp, bottom = 4.dp))
                        for (shortcut in dev.luiginette.interaction.ShortcutCatalog.inCategory(category)) {
                            val resName = "shortcut_" + shortcut.id.replace('.', '_')
                            val resId = context.resources.getIdentifier(resName, "string", context.packageName)
                            val title = if (resId != 0) stringResource(resId) else shortcut.id
                            TextButton(
                                onClick = { close(); actions.performShortcut(shortcut.id) },
                                modifier = Modifier.fillMaxWidth().testTag("shortcut-" + shortcut.id.replace('.', '-')),
                            ) {
                                Text("$title  ${shortcut.symbols}", Modifier.fillMaxWidth())
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = close, modifier = Modifier.testTag("close-shortcuts")) { Text(stringResource(R.string.desk_done)) }
            },
        )
        Panel.Files -> FilesDialog(actions, close, onSftpUpload)
        Panel.Curtain -> {
            val defaultNote = stringResource(R.string.curtain_note)
            var note by remember { mutableStateOf(defaultNote) }
            SafeAlertDialog(
                onDismissRequest = close,
                title = { Text(stringResource(R.string.curtain_raise_title)) },
                text = {
                    androidx.compose.material3.OutlinedTextField(
                        note, { note = it },
                        Modifier.fillMaxWidth().testTag("curtain-note-field"),
                        label = { Text(stringResource(R.string.curtain_note_label)) },
                        maxLines = 4,
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = { close(); actions.setCurtained(true, note.trim()) },
                        modifier = Modifier.testTag("confirm-curtain"),
                    ) { Text(stringResource(R.string.curtain_raise)) }
                },
                dismissButton = {
                    TextButton(onClick = close, modifier = Modifier.testTag("cancel-curtain")) {
                        Text(stringResource(R.string.desk_cancel))
                    }
                },
            )
        }
        else -> Unit
    }
}

/** Read only plain text on an explicit foreground tap. Never dereference a clipboard URI. */
internal fun Context.paste(actions: DesktopActions, asKeys: Boolean) {
    val text = try {
        getSystemService(ClipboardManager::class.java)?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text
    } catch (_: SecurityException) {
        null
    }
    val error = when {
        text.isNullOrEmpty() -> R.string.desk_no_text
        asKeys && text.length > 4096 -> R.string.desk_too_long
        !asKeys && (text.length > 262144 || text.toString().toByteArray().size > 262144) -> R.string.desk_clipboard_size
        else -> {
            if (asKeys) actions.text(text.toString()) else actions.sendClipboard(text.toString())
            return
        }
    }
    Toast.makeText(this, error, Toast.LENGTH_SHORT).show()
}
