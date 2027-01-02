// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.desktop

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.ViewTreeObserver
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.password
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import net.zzjin.luiginette.AppAlertDialog
import net.zzjin.luiginette.AppTextField
import net.zzjin.luiginette.DestructiveCapsule
import net.zzjin.luiginette.KeyboardTab
import net.zzjin.luiginette.LuiginetteSessionTheme
import net.zzjin.luiginette.PrimaryCapsule
import net.zzjin.luiginette.QuietCapsule
import net.zzjin.luiginette.R

import net.zzjin.luiginette.interaction.Layout
import net.zzjin.luiginette.interaction.Point
import net.zzjin.luiginette.interaction.Viewport
import net.zzjin.luiginette.displayCutoutInsets
import net.zzjin.luiginette.overlaySafeInsets
import net.zzjin.luiginette.sessionTopBarInsets
import kotlinx.coroutines.delay
import kotlin.math.roundToInt
import android.view.WindowInsets as PlatformInsets

internal enum class Panel { None, More, Disconnect, Curtain, Password }

internal fun nativeTouchActive(relative: Boolean, canTouch: Boolean): Boolean = !relative && canTouch

internal fun curtainUnavailableString(reason: net.zzjin.luiginette.session.Curtain.UnavailableReason): Int? = when (reason) {
    net.zzjin.luiginette.session.Curtain.UnavailableReason.NONE -> null
    net.zzjin.luiginette.session.Curtain.UnavailableReason.REQUIRES_STANDARD -> R.string.curtain_unavailable_standard
    net.zzjin.luiginette.session.Curtain.UnavailableReason.NOT_PERMITTED -> R.string.curtain_unavailable_permitted
    net.zzjin.luiginette.session.Curtain.UnavailableReason.REMOTE_SCREEN_LOCKED -> R.string.curtain_unavailable_locked
    net.zzjin.luiginette.session.Curtain.UnavailableReason.REMOTE_MANAGEMENT_OFF -> R.string.curtain_unavailable_management
    net.zzjin.luiginette.session.Curtain.UnavailableReason.NOT_ON_CONSOLE -> R.string.curtain_unavailable_console
}

internal class Controls(
    initialFullScreen: Boolean = false,
    initialKeyboardTab: KeyboardTab = KeyboardTab.SYSTEM,
) {
    var panel by mutableStateOf(Panel.None)
    var collapsed by mutableStateOf(true)
    var keyboard by mutableStateOf(false)
    var keyboardTab by mutableStateOf(initialKeyboardTab)
    var relative by mutableStateOf(false)
    /** Set once the user picks an input mode (or one is restored), so the default stops applying. */
    var touchChosen by mutableStateOf(false)
    /** Restored from the reference's persisted full-screen choice; first sessions are not full screen. */
    var fullScreen by mutableStateOf(initialFullScreen)
    /** Transient visibility for the floating control strip handle; auto-hidden after inactivity when collapsed. */
    var stripVisible by mutableStateOf(true)
    /** Whether the compact session details card floats above the picture and session chrome. */
    var detailsFloating by mutableStateOf(false)

    companion object {
        // Never restore a pending confirmation, an IME composition or an input event.
        val saver = listSaver<Controls, Int>(
            save = { listOf(
                if (it.relative) 1 else 0,
                if (it.fullScreen) 1 else 0,
                it.keyboardTab.ordinal,
                if (it.detailsFloating) 1 else 0,
            ) },
            restore = { values ->
                val tab = KeyboardTab.entries[values.getOrElse(2) { 0 }.coerceIn(0, KeyboardTab.entries.lastIndex)]
                Controls(values.getOrElse(1) { 0 } != 0, tab).apply {
                    relative = values.getOrElse(0) { 0 } != 0
                    detailsFloating = values.getOrElse(3) { 0 } != 0
                }
            },
        )
    }

    fun back() {
        when {
            panel != Panel.None -> panel = Panel.None
            keyboard -> keyboard = false
            else -> panel = Panel.Disconnect
        }
    }
}

private fun Modifier.project(area: DisplayArea, view: () -> Viewport) = layout { measurable, constraints ->
    val current = view()
    val picture = measurable.measure(Constraints.fixed(current.width.roundToInt().coerceAtLeast(1), current.height.roundToInt().coerceAtLeast(1)))
    val origin = area.origin + current.origin
    layout(constraints.maxWidth, constraints.maxHeight) { picture.place(origin.x.roundToInt(), origin.y.roundToInt()) }
}

internal data class DesktopArea(val left: Int, val top: Int, val width: Int, val height: Int)

/**
 * The content rectangle for the available pane after reserving each side's inset (if any).
 * The remote picture always uses the whole window; only the IME reduces the visible height.
 */
internal fun desktopBounds(
    availableWidth: Int,
    availableHeight: Int,
    left: Int,
    top: Int,
    right: Int,
    bottom: Int,
): DesktopArea? {
    if (availableWidth <= 0 || availableHeight <= 0) return null
    val width = availableWidth - left - right
    val height = availableHeight - top - bottom
    if (width <= 0 || height <= 0) return null
    return DesktopArea(left, top, width, height)
}

/** The connection and frame mailbox outlive window changes. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Desktop(name: String, image: DesktopImage, readOnly: Boolean, inputReady: Boolean, actions: DesktopActions) {
    val controls = rememberSaveable(image, saver = Controls.saver) {
        Controls(actions.preferences.fullScreen, actions.preferences.keyboardTab)
    }
    val context = LocalContext.current
    val pasteMessage = actions.pasteMessage
    LaunchedEffect(pasteMessage) {
        if (pasteMessage != null) {
            Toast.makeText(context, pasteMessage, Toast.LENGTH_SHORT).show()
            actions.clearPasteMessage()
        }
    }
    var sftpUploadDir by remember { mutableStateOf<String?>(null) }
    // The system picker pauses the activity, temporarily removing the whole control strip.
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) actions.selectedDocument(uri)
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) actions.selectedDocuments(uris)
    }
    val sftpPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val dir = sftpUploadDir
        sftpUploadDir = null
        if (dir != null && uris.isNotEmpty()) actions.sftpUpload(uris, dir)
    }
    val uploadSftp: (String) -> Unit = { dir ->
        sftpUploadDir = dir
        sftpPicker.launch(arrayOf("*/*"))
    }
    key(image, actions) {
        val input = remember { DesktopInput(actions, image.viewport) }
        val controlStripChrome = remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
        val sessionToolbarChrome = remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
        val floatingDetailsChrome = remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
        val displayOriginInRoot = remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
        input.isPointerOverChrome = { point ->
            val origin = displayOriginInRoot.value
            val p = androidx.compose.ui.geometry.Offset(point.x + origin.x, point.y + origin.y)
            controlStripChrome.value?.contains(p) == true ||
                sessionToolbarChrome.value?.contains(p) == true ||
                floatingDetailsChrome.value?.contains(p) == true
        }
        val interactionEpoch = remember { mutableIntStateOf(0) }
        val lastInteractionMs = remember { longArrayOf(0L) }
        val noteInteraction: () -> Unit = {
            val now = android.os.SystemClock.uptimeMillis()
            val hidden = !controls.stripVisible
            if (hidden) controls.stripVisible = true
            if (hidden || now - lastInteractionMs[0] > 800L) {
                lastInteractionMs[0] = now
                interactionEpoch.intValue++
            }
        }
        val latestNoteInteraction = rememberUpdatedState(noteInteraction)
        val updateFullScreen: (Boolean) -> Unit = { fullScreen ->
            if (controls.fullScreen != fullScreen) {
                // The picture keeps its geometry across mode changes; only the system bars and the
                // session chrome change around it.
                controls.fullScreen = fullScreen
                actions.setFullScreen(fullScreen)
            }
        }
        LaunchedEffect(actions.preferences) {
            input.naturalScrolling = actions.preferences.naturalScrolling
            input.pointerSpeed = actions.preferences.pointerSpeed
            input.scrollSpeed = actions.preferences.scrollSpeed
            if (actions.preferences.relativeByDefault && !controls.relative && !controls.touchChosen) {
                controls.relative = true
            }
        }
        val size by image.size.collectAsState()
        val options by input.actions.options.collectAsState()
        val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
        val active = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
        val media = options.highPerformance && options.mediaWidth > 0 && options.mediaHeight > 0
        val enabled = active && !readOnly && inputReady && (media || size != IntSize.Zero)
        val hardwareKeyboard = input.hardwareKeyboard
        // A physical keyboard supersedes all touch input panels; the control strip only toggles
        // the local IME for special input while physical keys continue straight to the Mac.
        val systemKeyboard = enabled && controls.keyboard &&
            (hardwareKeyboard || controls.keyboardTab == KeyboardTab.SYSTEM)
        // With a hardware keyboard the IME stands alone; no on-screen modifier bar is needed.
        val auxiliaryKeyboard = systemKeyboard && !hardwareKeyboard
        val floatingKeyboard = enabled && controls.keyboard && !hardwareKeyboard &&
            controls.keyboardTab != KeyboardTab.SYSTEM
        val imeVisible = WindowInsets.isImeVisible || WindowInsets.ime.getBottom(LocalDensity.current) > 0
        var hadIme by remember { mutableStateOf(false) }
        LaunchedEffect(hardwareKeyboard) {
            // Connecting or disconnecting a physical keyboard closes any open panel or IME;
            // keyboardTab stays persisted as the last touch-only preference.
            controls.keyboard = false
            hadIme = false
        }
        LaunchedEffect(enabled, controls.keyboard, controls.keyboardTab, hardwareKeyboard, imeVisible) {
            val requestsIme = hardwareKeyboard || controls.keyboardTab == KeyboardTab.SYSTEM
            if (!enabled || !controls.keyboard || !requestsIme) {
                if (!controls.keyboard || !enabled) controls.keyboard = false
                hadIme = false
            } else {
                if (hadIme && !imeVisible) controls.keyboard = false
                hadIme = controls.keyboard && imeVisible
            }
        }
        LaunchedEffect(interactionEpoch.intValue, controls.panel, controls.collapsed) {
            controls.stripVisible = true
            if (!controls.collapsed || controls.panel != Panel.None) return@LaunchedEffect
            // Match Swift: only the collapsed control-strip handle auto-fades after inactivity.
            delay(4000)
            controls.stripVisible = false
        }
        BackHandler {
            if (controls.panel == Panel.None && !controls.keyboard && controls.fullScreen) {
                updateFullScreen(false)
            } else controls.back()
        }
        LuiginetteSessionTheme {
            var windowSize by remember { mutableStateOf(IntSize.Zero) }
            Box(
                Modifier.fillMaxSize().background(Color.Black).onSizeChanged { windowSize = it }
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val isScroll = event.type == androidx.compose.ui.input.pointer.PointerEventType.Scroll
                                val mouseMoveOnly = !isScroll && event.changes.isNotEmpty() && event.changes.all {
                                    it.type == androidx.compose.ui.input.pointer.PointerType.Mouse &&
                                        !(!it.previousPressed && it.pressed) &&
                                        !(it.previousPressed && !it.pressed)
                                }
                                if (!mouseMoveOnly) latestNoteInteraction.value()
                            }
                        }
                    },
            ) {
                Column(
                    Modifier.fillMaxSize().then(
                        // With a physical keyboard the local IME is an auxiliary window owned by
                        // the IME itself. Reserving its inset here would shrink the picture, reveal
                        // black letterbox bars and animate the control strip; let the IME overlay.
                        if (hardwareKeyboard) Modifier else Modifier.imePadding(),
                    ),
                ) {
                    var available by remember { mutableStateOf(IntSize.Zero) }
                    Box(Modifier.weight(1f).fillMaxSize().onSizeChanged { available = it }) {
                        val density = LocalDensity.current
                        val direction = LocalLayoutDirection.current
                        // The remote picture always fills the window edge-to-edge; full screen only
                        // toggles the system bars and chrome overlaid on top of it.
                        val area = desktopBounds(available.width, available.height, 0, 0, 0, 0)
                        // `windowSize` is captured outside `.imePadding()`, so the keyboard-free
                        // height stays the baseline for Fit scale. The soft keyboard only reduces
                        // `availableHeight`; the viewport pans/reveals inside that visible area
                        // instead of shrinking the whole desktop.
                        val fullArea = desktopBounds(windowSize.width, windowSize.height, 0, 0, 0, 0)
                        val frameSize = if (media)
                            IntSize(options.mediaWidth, options.mediaHeight) else size
                        // The Mac display size is untouched and Fit keeps the remote frame's actual
                        // aspect ratio.
                        val fullHeight = (fullArea?.height ?: area?.height ?: 0).coerceAtLeast(area?.height ?: 0)
                        val layout = if (area != null && frameSize != IntSize.Zero)
                            Layout(area.width, fullHeight, area.height, frameSize.width, frameSize.height) else null
                        if (active) {
                            val main = if (layout != null && area != null) DisplayArea(
                                Point(area.left.toFloat(), area.top.toFloat()), layout,
                                if (media) options.mediaLeft else 0, if (media) options.mediaTop else 0,
                            ) else null
                            val second = if (media && main != null && options.secondMediaWidth > 0 && options.secondMediaHeight > 0) {
                                // Keep the inset display clear of the camera but independent of
                                // system-bar visibility so full screen toggling never moves/scales it.
                                val secondInsets = displayCutoutInsets()
                                val secondLeft = secondInsets.getLeft(density, direction)
                                val secondTop = secondInsets.getTop(density)
                                val secondRight = secondInsets.getRight(density, direction)
                                val secondBottom = secondInsets.getBottom(density)
                                val pad = with(density) { 8.dp.toPx() }
                                val usableWidth = (available.width - secondLeft - secondRight).coerceAtLeast(1)
                                val usableHeight = (available.height - secondTop - secondBottom).coerceAtLeast(1)
                                val scale = minOf((usableWidth - pad * 2) * 0.38f / options.secondMediaWidth,
                                    (usableHeight - pad * 2f) / options.secondMediaHeight).coerceAtLeast(0f)
                                val w = (options.secondMediaWidth * scale).roundToInt().coerceAtLeast(1)
                                val h = (options.secondMediaHeight * scale).roundToInt().coerceAtLeast(1)
                                DisplayArea(Point(
                                    available.width - secondRight - pad - w,
                                    secondTop + pad,
                                ),
                                    Layout(w, h, h, options.secondMediaWidth, options.secondMediaHeight),
                                    options.secondMediaLeft, options.secondMediaTop)
                            } else null
                            if (media) {
                                val projection = main?.let {
                                    Modifier.project(it) { input.renderViewport ?: Viewport(it.layout) }
                                }
                                HighPerformanceSurface(
                                    actions,
                                    frameSize,
                                    projection ?: Modifier.fillMaxSize(),
                                    hdr = actions.hdrEnabled(),
                                )
                                if (second != null) HighPerformanceSurface(actions,
                                    IntSize(options.secondMediaWidth, options.secondMediaHeight),
                                    Modifier.project(second) { Viewport(second.layout) }, second = true)
                            } else {
                                DisplaySurface(image, input.renderFrame, Modifier.fillMaxSize())
                            }
                            RemoteDisplay(name, image, input, layout, controls, enabled, options.canTouch, main, second) { displayOriginInRoot.value = it }
                            SessionTopScrim(
                                visible = !controls.fullScreen,
                                modifier = Modifier.align(Alignment.TopCenter),
                            )
                            if (enabled && input.composingText.isNotEmpty()) {
                                ComposingPreEditOverlay(input.composingText, input.cursor?.point, available)
                            }
                            // High Performance always negotiates the device's real display
                            // resolution. The IME only changes the local visible/panned area,
                            // never the Mac display request.
                            val deviceScale = density.density.toDouble().takeIf { it > 0.0 } ?: 1.0
                            val displaySize = deviceDisplaySize(LocalContext.current)
                            val negotiated = displaySize.takeIf { it.width > 0 && it.height > 0 } ?: windowSize
                            val pointsW = negotiated.width.toDouble() / deviceScale
                            val pointsH = negotiated.height.toDouble() / deviceScale
                            val configuration = LocalConfiguration.current
                            LaunchedEffect(media, configuration.orientation, pointsW, pointsH) {
                                if (media && pointsW > 0 && pointsH > 0) {
                                    delay(350)
                                    actions.resizeHighPerformance(pointsW, pointsH, deviceScale)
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
                                readOnly -> R.string.desk_read_only
                                !enabled -> R.string.desk_waiting
                                options.remoteDisplaysAsleep -> R.string.desk_displays_asleep
                                options.secureInput -> R.string.desk_secure_input
                                else -> null
                            }
                            val statusTopPadding by animateDpAsState(
                                targetValue = if (controls.fullScreen) 8.dp else SessionStatusToolbarClearance,
                                animationSpec = sessionTween(),
                                label = "session-status-top-padding",
                            )
                            if (status != null) {
                                Box(Modifier.fillMaxSize().windowInsetsPadding(overlaySafeInsets())) {
                                    Surface(
                                        Modifier.align(Alignment.TopCenter)
                                            .padding(start = 8.dp, end = 8.dp, top = statusTopPadding, bottom = 8.dp)
                                            .testTag("session-status")
                                            .semantics { liveRegion = LiveRegionMode.Polite },
                                        shape = CircleShape,
                                        color = Chrome,
                                        contentColor = Color.White,
                                        border = Rim,
                                    ) {
                                        Text(stringResource(status), Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                                    }
                                }
                            }
                            SessionTransferOverlay(
                                actions = actions,
                                onOpen = {
                                    controls.keyboard = false
                                    controls.panel = Panel.More
                                },
                                modifier = Modifier.fillMaxSize().windowInsetsPadding(overlaySafeInsets())
                                    .padding(top = statusTopPadding + if (status != null) 46.dp else 0.dp),
                            )
                            ControlStrip(
                                controls,
                                input,
                                actions,
                                readOnly,
                                enabled,
                                canTouch = options.canTouch,
                                name = name,
                                size = size,
                                pickFolder = { folderPicker.launch(null) },
                                pickFile = { picker.launch(arrayOf("*/*")) },
                                onSftpUpload = uploadSftp,
                                onFullScreen = updateFullScreen,
                                onChromeBounds = { controlStripChrome.value = it },
                            )
                        }
                    }
                    AnimatedContent(
                        targetState = auxiliaryKeyboard,
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.BottomStart,
                        transitionSpec = {
                            (fadeIn(animationSpec = sessionTween()) +
                                slideInVertically(animationSpec = sessionTween()) { it / 2 }) togetherWith
                                (fadeOut(animationSpec = sessionTween()) +
                                    slideOutVertically(animationSpec = sessionTween()) { it / 2 }) using
                                SizeTransform(clip = true) { _, _ -> sessionTween() }
                        },
                        label = "system-keyboard-panel",
                    ) { visible ->
                        if (visible) {
                            SystemKeyboardPanel(input) { controls.keyboard = false }
                        } else {
                            Box(Modifier.fillMaxWidth())
                        }
                    }
                }
                if (active && floatingKeyboard) {
                    val screenHeight = LocalConfiguration.current.screenHeightDp.dp
                    val heightLimit = if (controls.keyboardTab == KeyboardTab.SHORTCUTS) {
                        (screenHeight * 0.45f).coerceAtLeast(150.dp)
                    } else {
                        (screenHeight * 0.58f).coerceAtLeast(190.dp)
                    }
                    FloatingKeyboardOverlay(
                        tab = controls.keyboardTab,
                        input = input,
                        actions = actions,
                        onClose = { controls.keyboard = false },
                        heightLimit = heightLimit,
                        position = actions.preferences.keyboardPosition(controls.keyboardTab),
                        onPositionChange = { next ->
                            actions.setFloatingKeyboardPosition(controls.keyboardTab, next)
                        },
                        stripExpanded = !controls.collapsed,
                        stripVisible = controls.stripVisible,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                if (active) {
                    SessionToolbar(
                        visible = !controls.fullScreen,
                        onClose = { controls.panel = Panel.Disconnect },
                        onEnterFullScreen = { updateFullScreen(true) },
                        onChromeBounds = { sessionToolbarChrome.value = it },
                    )
                }
                if (active && controls.detailsFloating) {
                    FloatingDetailsOverlay(
                        name = name,
                        size = size,
                        actions = actions,
                        options = options,
                        position = actions.preferences.detailsPosition,
                        onPositionChange = { next -> actions.setFloatingDetailsPosition(next) },
                        onClose = { controls.detailsFloating = false },
                        modifier = Modifier.fillMaxSize(),
                        onChromeBounds = { floatingDetailsChrome.value = it },
                    )
                }
                if (active) SessionDialogs(name, controls, actions)
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** Translucent top band that keeps the overlaid status bar and quick toolbar readable on the picture. */
@Composable
private fun SessionTopScrim(visible: Boolean, modifier: Modifier = Modifier) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn(animationSpec = sessionTween()),
        exit = fadeOut(animationSpec = sessionTween()),
    ) {
        val density = LocalDensity.current
        val topInset = sessionTopBarInsets().getTop(density)
        val height = with(density) { topInset.toDp() + SessionStatusToolbarClearance + 16.dp }
        Box(
            Modifier.fillMaxWidth()
                .height(height)
                .background(
                    Brush.verticalGradient(
                        0f to Color.Black.copy(alpha = 0.55f),
                        0.55f to Color.Black.copy(alpha = 0.28f),
                        1f to Color.Transparent,
                    ),
                )
                .testTag("session-top-scrim"),
        )
    }
}

/**
 * Session chrome for system bars, shared by the connecting and live session screens so bars do
 * not change style or visibility at the live transition. The remote picture keeps its size.
 */
@Suppress("DEPRECATION")
@Composable
internal fun SessionBars(fullScreen: Boolean) {
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(view, lifecycle, fullScreen) {
        val window = view.context.findActivity()?.window
        val controller: WindowInsetsController? = window?.insetsController ?: view.windowInsetsController
        val previous = controller?.systemBarsBehavior
        val appearance = controller?.systemBarsAppearance ?: 0
        val flags = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        fun hide() {
            if (controller == null) return
            // WindowInsetsController drives the system's native hide animation and transient
            // edge-swipe reveal; FLAG_FULLSCREEN would snap the bars without the overlay motion.
            controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(PlatformInsets.Type.systemBars())
        }
        fun show() {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
            if (controller == null) return
            controller.show(PlatformInsets.Type.systemBars())
            if (previous != null) controller.systemBarsBehavior = previous
        }
        controller?.setSystemBarsAppearance(0, flags)
        if (fullScreen) hide()
        // The More sheet and file-login dialog are separate windows. Dismissing them,
        // returning from a system picker or resuming from the background can hand the
        // system bars back even though full screen is still selected, so re-assert
        // immersion whenever this window regains focus or resumes.
        val focusListener = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
            if (focused && fullScreen) hide()
        }
        view.viewTreeObserver.addOnWindowFocusChangeListener(focusListener)
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && fullScreen) hide()
        }
        lifecycle.addObserver(observer)
        onDispose {
            view.viewTreeObserver.removeOnWindowFocusChangeListener(focusListener)
            lifecycle.removeObserver(observer)
            controller?.setSystemBarsAppearance(appearance, flags)
            if (fullScreen) show() else window?.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        }
    }
}

@Composable
private fun ComposingPreEditOverlay(text: String, cursorPoint: Point?, bounds: IntSize) {
    val density = LocalDensity.current
    val marginPx = with(density) { 12.dp.roundToPx() }
    val verticalGapPx = with(density) { 28.dp.roundToPx() }
    var pillSize by remember { mutableStateOf(IntSize.Zero) }
    Box(Modifier.fillMaxSize().windowInsetsPadding(overlaySafeInsets())) {
        val modifier = if (cursorPoint != null && bounds.width > 0 && bounds.height > 0) {
            val maxX = (bounds.width - pillSize.width - marginPx).coerceAtLeast(marginPx)
            val maxY = (bounds.height - pillSize.height - marginPx).coerceAtLeast(marginPx)
            val x = cursorPoint.x.roundToInt().coerceIn(marginPx, maxX)
            val preferredY = cursorPoint.y.roundToInt() - pillSize.height - verticalGapPx / 2
            val y = (if (preferredY >= marginPx) preferredY else cursorPoint.y.roundToInt() + verticalGapPx)
                .coerceIn(marginPx, maxY)
            Modifier.onSizeChanged { pillSize = it }
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints)
                    layout(placeable.width, placeable.height) { placeable.place(x, y) }
                }
        } else {
            Modifier.align(Alignment.BottomCenter).padding(bottom = 64.dp)
        }
        Surface(
            modifier = modifier.testTag("ime-composing-preview"),
            shape = MaterialTheme.shapes.small,
            color = Chrome,
            contentColor = Color.White,
            border = Rim,
        ) {
            Text(
                text = text,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodyMedium.copy(textDecoration = TextDecoration.Underline),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun RemoteDisplay(
    name: String, image: DesktopImage, input: DesktopInput, layout: Layout?, controls: Controls, enabled: Boolean,
    canTouch: Boolean, main: DisplayArea?, second: DisplayArea?,
    onRootPosition: (androidx.compose.ui.geometry.Offset) -> Unit = {},
) {
    LaunchedEffect(image, input) { image.remoteCursor.collect { input.remoteCursor(it) } }
    val label = stringResource(R.string.desk_display, name)
    val click = stringResource(R.string.desk_click)
    val rightClick = stringResource(R.string.desk_right_click)
    val interactive = enabled && controls.panel == Panel.None
    AndroidView(
        factory = { InputView(it, input) },
        modifier = Modifier.fillMaxSize().testTag("remote-display")
            .onGloballyPositioned { onRootPosition(it.positionInRoot()) }
            .semantics {
            contentDescription = label
            if (interactive) customActions = listOf(false to click, true to rightClick).map { (right, title) ->
                CustomAccessibilityAction(title) {
                    input.current?.clickCursor(right)
                    input.publish()
                    true
                }
            }
        },
        update = { it.update(
            layout,
            controls.relative,
            interactive,
            controls.keyboard && (input.hardwareKeyboard || controls.keyboardTab == KeyboardTab.SYSTEM),
            nativeTouchActive(controls.relative, canTouch),
            main,
            second,
        ) },
    )
    Canvas(Modifier.fillMaxSize()) {
        val cursor = input.cursor ?: return@Canvas
        val shape = cursor.update.state.image
        val bitmap = cursor.update.bitmap
        if (shape != null && bitmap != null) {
            // Keep the Mac's natural point size at every viewport zoom: bitmap pixels divide by
            // shape.scale so 1x/2x Retina cursors draw at the same physical dp size.
            val shapeScale = (shape.scale.takeIf { it.isFinite() && it > 0f } ?: 1f)
            val factor = density / shapeScale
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
private fun SessionDialogs(name: String, controls: Controls, actions: DesktopActions) {
    val context = LocalContext.current
    val close = { controls.panel = Panel.None }
    val dragFiles = actions.remoteDragFiles
    if (dragFiles != null) {
        val preview = actions.remoteDragPreview
        val bitmap = remember(preview) {
            preview?.let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) }
        }
        AppAlertDialog(
            onDismissRequest = { actions.dismissRemoteDrag() },
            title = stringResource(R.string.drag_offer_title),
            immersive = controls.fullScreen,
            content = {
                if (bitmap != null) {
                    androidx.compose.foundation.Image(bitmap.asImageBitmap(), null,
                        Modifier.fillMaxWidth().aspectRatio(16f / 9f).testTag("remote-drag-preview"))
                }
                dragFiles.forEach { Text(it.substringAfterLast('/')) }
            },
            actions = {
                QuietCapsule(
                    onClick = { actions.dismissRemoteDrag() },
                    modifier = Modifier.testTag("cancel-remote-drag"),
                ) { Text(stringResource(R.string.drag_cancel), style = MaterialTheme.typography.labelLarge) }
                PrimaryCapsule(
                    onClick = { actions.downloadRemoteDrag() },
                    modifier = Modifier.testTag("take-remote-drag"),
                ) { Text(stringResource(R.string.drag_save_here), style = MaterialTheme.typography.labelLarge) }
            },
        )
    }
    when (controls.panel) {
        Panel.Disconnect -> AppAlertDialog(
            onDismissRequest = close,
            title = stringResource(R.string.desk_confirm, name),
            immersive = controls.fullScreen,
            actions = {
                QuietCapsule(onClick = close, modifier = Modifier.testTag("cancel-disconnect")) {
                    Text(stringResource(R.string.desk_cancel), style = MaterialTheme.typography.labelLarge)
                }
                DestructiveCapsule(
                    onClick = { close(); actions.disconnect() },
                    modifier = Modifier.testTag("confirm-disconnect"),
                ) { Text(stringResource(R.string.desk_disconnect), style = MaterialTheme.typography.labelLarge) }
            },
        )
        Panel.Curtain -> {
            val defaultNote = stringResource(R.string.curtain_note)
            var note by remember { mutableStateOf(defaultNote) }
            AppAlertDialog(
                onDismissRequest = close,
                title = stringResource(R.string.curtain_mode),
                immersive = controls.fullScreen,
                content = {
                    Text(stringResource(R.string.curtain_dialog_description))
                    Text(
                        stringResource(R.string.curtain_dialog_requirement),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    net.zzjin.luiginette.AppTextField(
                        note, { note = it },
                        stringResource(R.string.curtain_note_label),
                        Modifier.fillMaxWidth().testTag("curtain-note-field"),
                        singleLine = false, maxLines = 4,
                    )
                },
                actions = {
                    QuietCapsule(onClick = close, modifier = Modifier.testTag("cancel-curtain")) {
                        Text(stringResource(R.string.desk_cancel), style = MaterialTheme.typography.labelLarge)
                    }
                    PrimaryCapsule(
                        onClick = {
                            close()
                            actions.setCurtained(true, note.trim())
                            Toast.makeText(context, R.string.curtain_raised_toast, Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.testTag("confirm-curtain"),
                    ) { Text(stringResource(R.string.curtain_raise), style = MaterialTheme.typography.labelLarge) }
                },
            )
        }
        Panel.Password -> TypePasswordDialog(actions, controls.fullScreen, close)
        else -> Unit
    }
}

@Composable
internal fun TypePasswordDialog(actions: DesktopActions, immersive: Boolean, onClose: () -> Unit) {
    var secret by remember { mutableStateOf("") }
    var sendReturn by remember { mutableStateOf(false) }
    val submit = {
        val value = secret
        actions.typePassword(value, sendReturn)
        secret = ""
        onClose()
    }
    AppAlertDialog(
        onDismissRequest = onClose,
        title = stringResource(R.string.type_password_title),
        immersive = immersive,
        content = {
            AppTextField(
                secret,
                { secret = it },
                stringResource(R.string.type_password_hint),
                Modifier.fillMaxWidth().testTag("type-password-field").semantics { password() },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { submit() }),
            )
            Row(
                Modifier.fillMaxWidth().heightIn(min = 44.dp).testTag("type-password-return")
                    .toggleable(value = sendReturn, role = Role.Checkbox) { sendReturn = it },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Checkbox(checked = sendReturn, onCheckedChange = null)
                Text(stringResource(R.string.type_password_send_return))
            }
        },
        actions = {
            QuietCapsule(onClick = onClose, modifier = Modifier.testTag("cancel-type-password")) {
                Text(stringResource(R.string.desk_cancel), style = MaterialTheme.typography.labelLarge)
            }
            PrimaryCapsule(
                onClick = submit,
                modifier = Modifier.testTag("confirm-type-password"),
            ) { Text(stringResource(R.string.type_password_confirm), style = MaterialTheme.typography.labelLarge) }
        },
    )
}
