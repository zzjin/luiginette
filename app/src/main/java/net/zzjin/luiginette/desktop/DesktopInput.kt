// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.desktop

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.view.Surface
import android.hardware.input.InputManager
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PointerIcon
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.PathInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import net.zzjin.luiginette.interaction.Auxiliary
import net.zzjin.luiginette.interaction.Keyboard
import net.zzjin.luiginette.interaction.KeyEvent as RemoteKeyEvent
import net.zzjin.luiginette.interaction.Latch
import net.zzjin.luiginette.interaction.Layout
import net.zzjin.luiginette.interaction.Pixel
import net.zzjin.luiginette.interaction.Point
import net.zzjin.luiginette.interaction.PointerInput
import net.zzjin.luiginette.interaction.Thresholds
import net.zzjin.luiginette.interaction.Viewport
import net.zzjin.luiginette.interaction.Zoom
import net.zzjin.luiginette.session.Finger
import net.zzjin.luiginette.session.SessionState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Input and session intents for the current connection. Masks use RFB button order. */
interface DesktopActions {
    val options: StateFlow<SessionState>
    val preferences: net.zzjin.luiginette.SessionPreferences
        get() = net.zzjin.luiginette.SessionPreferences()
    fun touch(fingers: List<Finger>)
    fun quality(adaptive: Boolean)
    fun resizeHighPerformance(width: Double, height: Double, deviceScale: Double) {}
    fun setControlMode(mode: net.zzjin.luiginette.session.ControlMode) {}
    fun setCurtained(curtained: Boolean, note: String = "") {}
    fun performShortcut(id: String) {}
    fun setAudioMuted(muted: Boolean) {}
    fun setKeyboardTab(tab: net.zzjin.luiginette.KeyboardTab) {}
    fun setFloatingKeyboardPosition(
        tab: net.zzjin.luiginette.KeyboardTab,
        position: net.zzjin.luiginette.FloatingKeyboardPosition,
    ) {}
    fun setFloatingDetailsPosition(position: net.zzjin.luiginette.FloatingKeyboardPosition) {}
    fun setFullScreen(fullScreen: Boolean) {}
    fun audioEnabled(): Boolean = true
    fun isAudioMuted(): Boolean = false
    /** Files being dragged on the Mac right now, or null. */
    val remoteDragFiles: List<String>? get() = null
    val remoteDragPreview: ByteArray? get() = null
    /** Local file names waiting for a drop position on the desktop, or null. */
    val dragPendingNames: List<String>? get() = null
    val downloadProgress: Double? get() = null
    val transferQueue: net.zzjin.luiginette.transfer.TransferQueue? get() = null
    fun takeRemoteDrag() {}
    fun downloadRemoteDrag() {}
    fun dismissRemoteDrag() {}
    fun fetchMacFile(path: String) {}
    fun cancelDownload() {}
    fun cancelTransfer(id: String) {}
    fun clearCompletedTransfers() {}
    fun beginDragMode(names: List<String>) {}
    fun dropDragAt(x: Int, y: Int) {}
    /** SSH tunnel state for the in-session file browser (null path = not opened yet). */
    val sftpPath: String? get() = null
    val sftpEntries: List<net.zzjin.luiginette.ssh.SftpEntry> get() = emptyList()
    val sftpBusy: Boolean get() = false
    val fileLoginBusy: Boolean get() = false
    val fileLoginError: String? get() = null
    val canSignOutFiles: Boolean get() = false
    fun sshAvailable(): Boolean = false
    fun signInFiles() {}
    fun signOutFiles() {}
    fun sftpOpen(path: String) {}
    fun sftpParent() {}
    fun sftpReload() {}
    fun sftpDownload(remotePath: String) {}
    fun sftpUpload(uri: Uri, remoteDirectory: String) {}
    fun sftpUpload(uris: List<Uri>, remoteDirectory: String) {
        uris.forEach { sftpUpload(it, remoteDirectory) }
    }
    fun attachVideoSurface(surface: Surface, width: Int, height: Int)
    fun detachVideoSurface(surface: Surface)
    fun attachSecondVideoSurface(surface: Surface, width: Int, height: Int) {}
    fun detachSecondVideoSurface(surface: Surface) {}
    fun canUseHdr(): Boolean = true
    fun hdrEnabled(): Boolean = true
    fun setHdrEnabled(enabled: Boolean) {}
    fun isFitToDeviceDisplay(): Boolean = true
    fun displayZoom(): net.zzjin.luiginette.interaction.DisplayZoom = preferences.displayZoom
    fun setDisplayZoom(zoom: net.zzjin.luiginette.interaction.DisplayZoom) {}
    fun selectDisplay(id: Int?)
    fun selectedDocument(uri: Uri)
    fun selectedDocuments(uris: List<Uri>) {
        uris.forEach(::selectedDocument)
    }
    fun key(keysym: Int, down: Boolean)
    fun keyEvent(event: RemoteKeyEvent) = key(event.symbol, event.down)
    fun pointer(x: Int, y: Int, mask: Int)
    fun scroll(
        x: Int,
        y: Int,
        deltaX: Int,
        deltaY: Int,
        phase: Int = 0,
        momentumPhase: Int = 0,
        flags: Int = 1 shl 1, // Continuous scroll (MacEvents.SCROLL_FLAG_CONTINUOUS)
    ) {}
    fun gesture(kind: Int, x: Int, y: Int, value: Double = 0.0, phase: Long = 0, mask: Long = 4) {}
    fun text(text: String)
    fun sendClipboard(text: String)
    fun sendClipboard(text: net.zzjin.luiginette.clipboard.ClipboardContent) = sendClipboard(text.text)
    fun fetchClipboard()
    fun pasteClipboard() {}
    /** Transient paste feedback; the UI shows it with the activity context. */
    val pasteMessage: Int? get() = null
    fun clearPasteMessage() {}
    /** Local clipboard changed since it was last sent; explicit mode shows the paste dot. */
    val clipboardUnsent: Boolean get() = false
    fun typePassword(secret: String, sendReturn: Boolean = false) {}
    val canTypeLoginPassword: Boolean get() = false
    fun typeLoginPassword(sendReturn: Boolean = false) {}
    fun disconnect()
    fun releaseInput()
}

internal data class DisplayArea(val origin: Point, val layout: Layout, val left: Int, val top: Int) {
    fun contains(at: Point) = (at - origin).let { it.x >= 0 && it.y >= 0 && it.x < layout.width && it.y < layout.availableHeight }
    fun global(pixel: Pixel) = Pixel(pixel.x + left, pixel.y + top)
    fun local(pixel: Pixel) = Pixel(pixel.x - left, pixel.y - top)
    fun sameRemoteDisplay(other: DisplayArea?): Boolean = other != null &&
        left == other.left && top == other.top &&
        layout.frameWidth == other.layout.frameWidth &&
        layout.frameHeight == other.layout.frameHeight
}

private fun DisplayArea?.sameRemoteDisplayAs(other: DisplayArea?): Boolean =
    if (this == null) other == null else sameRemoteDisplay(other)

internal data class CursorOverlay(val point: Point, val scale: Float, val update: CursorUpdate)

/** Matching safe-area bounds and viewport for one rendered frame. */
internal data class DisplayFrame(val area: DisplayArea, val viewport: Viewport)

/** Keep zoomed content at its old physical screen point across safe-area/inset changes. */
private fun anchoredViewport(
    oldViewport: Viewport?,
    oldArea: DisplayArea?,
    main: DisplayArea?,
    layout: Layout,
    remoteAreasChanged: Boolean,
): Viewport? {
    if (remoteAreasChanged || oldViewport == null || oldArea == null || main == null) return null
    if (layout.frameWidth != oldArea.layout.frameWidth || layout.frameHeight != oldArea.layout.frameHeight) return null
    // Fit still centres because Viewport places content smaller than the pane in its centre.
    val oldCentre = oldArea.origin + Point(oldArea.layout.width / 2f, oldArea.layout.availableHeight / 2f)
    return oldViewport.resized(layout, oldArea.layout.centre, oldCentre - main.origin)
}

/** Main-thread input bridge; high-performance layout reads snapshot state and standard drawing reads [renderFrame]. */
internal class DesktopInput(val actions: DesktopActions, val viewport: MutableStateFlow<Viewport?>) {
    var cursor by mutableStateOf<CursorOverlay?>(null)
        private set
    var composingText by mutableStateOf("")
    /** A physical keyboard is attached; typing already arrives through [InputView]. */
    var hardwareKeyboard by mutableStateOf(false)
        private set
    /** A physical mouse or touchpad is attached; it drives an absolute pointer over the remote display. */
    var hardwarePointer by mutableStateOf(false)
        private set
    /** A physical mouse (excluding touchpads) is attached; takes icon precedence over touchpads. */
    var hardwareMouse by mutableStateOf(false)
        private set
    /** A stylus is attached; tip touches map to an absolute primary-button pointer. */
    var stylus by mutableStateOf(false)
        private set
    /** Device IDs of `SOURCE_MOUSE` peripherals that have actually delivered a pointer event. */
    internal val activeMouseDeviceIds = mutableSetOf<Int>()
    /** True once a stylus hover or touch event has been observed on a built-in digitizer. */
    internal var stylusUsed = false
        private set

    internal fun recordStylusUsed(): Boolean {
        if (stylusUsed) return false
        stylusUsed = true
        return true
    }
    var modifiers by mutableStateOf<Map<Auxiliary, Latch>>(emptyMap())
    var zoom by mutableStateOf(Zoom.Fit)
        private set
    private var held = 0
    private var position: Pixel? = null
    private var remote = CursorUpdate()
    val keyboard = Keyboard(actions::key, actions::text, actions::keyEvent)
    var pointer: PointerInput? = null
        private set
    /** Snapshot state read during layout so projection sees the viewport configured in the same frame. */
    var renderViewport by mutableStateOf<Viewport?>(null)
        private set
    /** Atomic area + viewport pair for the full-window standard renderer. */
    val renderFrame = MutableStateFlow<DisplayFrame?>(null)
    private var primary: DisplayArea? = null
    private var secondary: DisplayArea? = null
    private var inset: PointerInput? = null
    private var onInset = false
    val current get() = if (onInset) inset else pointer
    private val area get() = if (onInset) secondary else primary

    fun select(at: Point) {
        if (held == 0) onInset = secondary?.contains(at) == true
    }

    fun local(at: Point) = area?.let { at - it.origin } ?: at
    fun pixel(at: Point, clip: Boolean = false): Pixel? {
        val view = current?.view ?: return null
        if (!clip && !view.contains(local(at))) return null
        val pixel = view.pixel(local(at))
        return area?.global(pixel) ?: pixel
    }

    /** True when [at] lies inside the rendered primary or secondary remote display (excluding letterbox). */
    fun containsDesktop(at: Point): Boolean {
        val secondArea = secondary
        if (secondArea != null && secondArea.contains(at)) {
            return inset?.view?.contains(at - secondArea.origin) == true
        }
        val mainArea = primary ?: return false
        return pointer?.view?.contains(at - mainArea.origin) == true
    }

    var writable = false
        private set
    /** When set, the next touch-down is offered here first (file-drag drop positioning). */
    var dragTap: ((Point) -> Boolean)? = null
    /** Compose UI chrome overlay regions (view-local coords) where the system pointer must stay visible. */
    var isPointerOverChrome: (Point) -> Boolean = { false }
    var naturalScrolling = actions.preferences.naturalScrolling
    var pointerSpeed = actions.preferences.pointerSpeed
    var scrollSpeed = 1f
    var remoteScale = 1f
    /** Touching the remote picture zooms the local viewport by default; dedicated trackpad surfaces forward pinch/rotate. */
    var forwardsPinchRotate = false
        set(value) {
            field = value
            pointer?.forwardsPinchRotate = value
            inset?.forwardsPinchRotate = value
        }
    private var zoomAnimator: ValueAnimator? = null
    private var zoomAnimating = false

    /** Change a local zoom mode; returning to Fit animates the stored viewport back to centre. */
    fun zoomTo(mode: Zoom, animate: Boolean) {
        val p = pointer ?: return
        cancelZoomAnimation()
        val before = p.view
        p.zoom(mode)
        val target = p.view
        val alreadyThere = before.scale == target.scale && before.origin == target.origin &&
            before.zoom == target.zoom
        if (!animate || mode != Zoom.Fit || before.layout != target.layout || alreadyThere) {
            publish()
            return
        }
        zoom = mode
        zoomAnimating = true
        p.adoptViewport(before)
        render(before)
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = SessionMotionMillis.toLong()
            interpolator = PathInterpolator(0.4f, 0f, 0.2f, 1f)
            addUpdateListener { animation ->
                val fraction = animation.animatedValue as Float
                p.adoptViewport(before.interpolatedTo(target, fraction))
                publish()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (zoomAnimator === animation) {
                        zoomAnimator = null
                        zoomAnimating = false
                        p.adoptViewport(target)
                        publish()
                    }
                }
            })
        }
        zoomAnimator = animator
        animator.start()
    }

    fun cancelZoomAnimation() {
        val animator = zoomAnimator ?: return
        zoomAnimator = null
        zoomAnimating = false
        animator.cancel()
        zoom = pointer?.view?.zoom ?: zoom
    }

    fun configure(layout: Layout?, thresholds: Thresholds, relative: Boolean, enabled: Boolean,
                  main: DisplayArea?, second: DisplayArea?) {
        val oldArea = primary
        val oldViewport = viewport.value
        val remoteAreasChanged = !main.sameRemoteDisplayAs(primary) || !second.sameRemoteDisplayAs(secondary)
        if (remoteAreasChanged) {
            reset()
            primary = main
            secondary = second
            onInset = false
            position = null
            pointer = null
            inset = second?.let {
                wire(PointerInput(Viewport(it.layout), thresholds, ::point))
            }
        } else {
            primary = main
            secondary = second
        }
        if (layout == null) {
            reset()
            pointer = null
            renderViewport = null
            renderFrame.value = null
            writable = false
            cursor = null
            return
        }
        val anchored = anchoredViewport(oldViewport, oldArea, main, layout, remoteAreasChanged)
        val initial = anchored ?: oldViewport?.resized(layout)
        val input = pointer ?: wire(PointerInput(initial ?: Viewport(layout), thresholds, ::point))
            .also { created ->
                position = position?.takeIf(created::remoteCursor)
                pointer = created
            }
        val previous = input.view.layout
        val remoteFrameChanged = previous.frameWidth != layout.frameWidth || previous.frameHeight != layout.frameHeight
        if (writable != enabled || relative != input.trackpad || remoteFrameChanged) {
            reset()
        } else if (layout != previous) {
            // Local pane resizes (such as the soft keyboard or IME candidate bar opening) must not
            // bump the session input epoch or discard committed text and latched modifiers.
            pointer?.cancel()
            inset?.cancel()
        }
        writable = enabled
        input.configure(layout, relative, enabled, anchored)
        input.naturalScrolling = naturalScrolling
        input.pointerSpeed = pointerSpeed
        input.pointerAcceleration = true
        input.scrollSpeed = scrollSpeed
        input.remoteScale = remoteScale
        input.forwardsPinchRotate = forwardsPinchRotate
        inset?.let {
            it.configure(second?.layout ?: it.view.layout, relative, enabled)
            it.naturalScrolling = naturalScrolling
            it.pointerSpeed = pointerSpeed
            it.pointerAcceleration = true
            it.scrollSpeed = scrollSpeed
            it.remoteScale = remoteScale
            it.forwardsPinchRotate = forwardsPinchRotate
        }
        if (remoteFrameChanged) {
            position = position?.takeIf(input::remoteCursor)
        }
        publish()
    }

    /** Keep the last position across a temporary loss of layout, including before the first frame. */
    fun remoteCursor(update: CursorUpdate) {
        if (remote.moves != update.moves) {
            val x = update.state.x
            val y = update.state.y
            if (x != null && y != null) {
                val global = Pixel(x.toFloat(), y.toFloat())
                val second = secondary?.local(global)?.takeIf { inset?.view?.layout?.clamp(it) == it }
                val pixel = second ?: primary?.local(global) ?: global
                val target = if (second != null) inset else pointer
                if (held == 0 && target?.remoteCursor(pixel) != false) {
                    onInset = second != null
                    position = pixel
                }
            } else position = null
        }
        remote = update
        current?.let(::publishCursor)
    }

    private fun publishCursor(input: PointerInput) {
        cursor = if (remote.state.visible && (position != null || writable && input.trackpad)) {
            CursorOverlay(input.view.project(input.cursor) + (area?.origin ?: Point(0f, 0f)), input.view.scale, remote)
        } else null
    }

    private fun render(view: Viewport) {
        viewport.value = view
        renderViewport = view
        renderFrame.value = primary?.let { DisplayFrame(it, view) }
    }

    fun publish() {
        val p = pointer ?: return
        render(p.view)
        if (!zoomAnimating) zoom = p.view.zoom
        current?.let(::publishCursor)
        if (modifiers.any { (key, value) -> keyboard.state(key) != value }) refreshModifiers()
    }

    fun modifier(key: Auxiliary) {
        if (!writable) return
        keyboard.tap(key)
        refreshModifiers()
    }

    private fun refreshModifiers() {
        modifiers = Auxiliary.entries.associateWith { keyboard.state(it) }
    }

    private fun point(x: Int, y: Int, mask: Int) {
        actions.pointer(x + (area?.left ?: 0), y + (area?.top ?: 0), mask)
        position = current?.cursor
        if (held != 0 && mask == 0) keyboard.consumeOnce()
        held = mask
    }

    private fun scroll(x: Int, y: Int, deltaX: Int, deltaY: Int, phase: Int, momentumPhase: Int, flags: Int) {
        actions.scroll(x + (area?.left ?: 0), y + (area?.top ?: 0), deltaX, deltaY, phase, momentumPhase, flags)
    }

    private fun wire(input: PointerInput) = input.apply {
        onScroll = ::scroll
        onMagnify = { x, y, delta, phase ->
            actions.gesture(3, x + (area?.left ?: 0), y + (area?.top ?: 0), delta, phase)
        }
        onRotate = { x, y, degrees, phase ->
            actions.gesture(5, x + (area?.left ?: 0), y + (area?.top ?: 0), degrees, phase)
        }
        onEdgePush = edge@{ dir ->
            if (primary == null || secondary == null || held != 0) return@edge false
            when {
                !onInset && dir > 0 -> {
                    onInset = true
                    publish()
                    true
                }
                onInset && dir < 0 -> {
                    onInset = false
                    publish()
                    true
                }
                else -> false
            }
        }
        onSmartMagnify = ::smartMagnify
        onLookUp = ::lookUp
        onShortcut = actions::performShortcut
    }

    private fun smartMagnify(x: Int, y: Int) {
        actions.gesture(4, x + (area?.left ?: 0), y + (area?.top ?: 0))
    }

    private fun lookUp(x: Int, y: Int) {
        actions.gesture(7, x + (area?.left ?: 0), y + (area?.top ?: 0))
    }

    fun reset() {
        cancelZoomAnimation()
        pointer?.cancel()
        inset?.cancel()
        if (writable) actions.releaseInput()
        keyboard.reset()
        composingText = ""
        modifiers = emptyMap()
    }

    /** Tracks keyboards, pointers and pens that arrive through Android's [InputManager]. */
    fun updateExternalDevices(
        keyboardAttached: Boolean,
        stylusAttached: Boolean,
        pointerAttached: Boolean = false,
        mouseAttached: Boolean = false,
    ) {
        hardwareKeyboard = keyboardAttached
        stylus = stylusAttached
        hardwarePointer = pointerAttached || mouseAttached
        hardwareMouse = mouseAttached
    }
}

/**
 * A physical keyboard (Bluetooth, USB or built-in), never Android's virtual keyboard or internal
 * button/touch controllers that also advertise SOURCE_KEYBOARD with a non-alphabetic type.
 */
internal fun isHardwareKeyboardDevice(sources: Int, virtual: Boolean, keyboardType: Int): Boolean =
    !virtual && keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC &&
        (sources and InputDevice.SOURCE_KEYBOARD) == InputDevice.SOURCE_KEYBOARD

/**
 * A physical mouse (Bluetooth, USB or wireless receiver). Android's TouchpadInputMapper reports
 * `SOURCE_MOUSE or SOURCE_TOUCHPAD` for external touchpads, so any device carrying
 * `SOURCE_TOUCHPAD` is classified as a touchpad rather than a mouse.
 */
internal fun isHardwareMouseDevice(sources: Int, virtual: Boolean): Boolean =
    !virtual &&
        (sources and InputDevice.SOURCE_TOUCHPAD) != InputDevice.SOURCE_TOUCHPAD &&
        ((sources and InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE ||
            (sources and InputDevice.SOURCE_MOUSE_RELATIVE) == InputDevice.SOURCE_MOUSE_RELATIVE)

/** An external or keyboard-dock touchpad (`SOURCE_TOUCHPAD`, with or without `SOURCE_MOUSE`). */
internal fun isHardwareTouchpadDevice(sources: Int, virtual: Boolean): Boolean =
    !virtual && (sources and InputDevice.SOURCE_TOUCHPAD) == InputDevice.SOURCE_TOUCHPAD

/** Active and Bluetooth styluses both report a stylus source. */
internal fun isStylusDevice(sources: Int): Boolean =
    (sources and InputDevice.SOURCE_STYLUS) == InputDevice.SOURCE_STYLUS ||
        (sources and InputDevice.SOURCE_BLUETOOTH_STYLUS) == InputDevice.SOURCE_BLUETOOTH_STYLUS

/**
 * Dedicated or Bluetooth styluses, excluding built-in touchscreen digitizers that permanently
 * advertise `SOURCE_TOUCHSCREEN | SOURCE_STYLUS` even when no stylus is near the screen.
 */
internal fun isDedicatedStylusDevice(sources: Int, external: Boolean): Boolean =
    (sources and InputDevice.SOURCE_BLUETOOTH_STYLUS) == InputDevice.SOURCE_BLUETOOTH_STYLUS ||
        (isStylusDevice(sources) &&
            (external || (sources and InputDevice.SOURCE_TOUCHSCREEN) != InputDevice.SOURCE_TOUCHSCREEN))

/** A transparent editor receives Android's stable pointer IDs, physical devices and IME commits. */
// Compose is the sole constructor and exposes both primary and secondary clicks as semantic actions.
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
internal class InputView(context: Context, private val input: DesktopInput) : View(context), InputManager.InputDeviceListener {
    private val devices = context.getSystemService(InputManager::class.java)!!
    private val ime = context.getSystemService(InputMethodManager::class.java)!!
    private val thresholds = Thresholds(
        resources.displayMetrics.density, ViewConfiguration.get(context).scaledTouchSlop.toFloat(),
        ViewConfiguration.getLongPressTimeout().toLong(), ViewConfiguration.getDoubleTapTimeout().toLong(),
    )
    private var editor: RemoteEditor? = null
    private var showing = false
    private var first = -1
    private var second = -1
    private var third = -1
    private var triple = false
    private var ignoring = false
    private var previousTick = 0L
    private var nativeTouch = false
    private val fingers = mutableMapOf<Int, Int>()
    private var pendingTarget: PointerInput? = null
    private enum class PointerGesture { None, Scroll, Pinch, Ignored }
    private var pointerGesture = PointerGesture.None
    private var pointerGestureAnchor = Point(0f, 0f)
    private var pointerGestureLast = Point(0f, 0f)
    private var pointerPinchSpan: Float? = null
    private var pointerPinchAnchor: Pixel? = null
    private var pointerPinchPhase = 0L
    private var implicitPrimary = false
    private var stylusDown = false
    private var lastTouchReport: List<Finger>? = null
    private var momentumTarget: PointerInput? = null
    private val tick = object : Runnable {
        override fun run() {
            val pointer = input.current ?: return
            if (!pointer.dragging) return
            pointer.advanceDrag(drawingTime - previousTick)
            previousTick = drawingTime
            input.publish()
            postOnAnimation(this)
        }
    }
    private val pendingTick = object : Runnable {
        override fun run() {
            val pointer = pendingTarget ?: return
            val deadline = pointer.pendingDeadline ?: return
            val now = SystemClock.uptimeMillis()
            if (now < deadline) {
                postDelayed(this, deadline - now)
                return
            }
            pointer.advance(now)
            input.publish()
            syncPending(pointer)
        }
    }
    private val momentumTick = object : Runnable {
        override fun run() {
            val pointer = momentumTarget ?: return
            val running = pointer.advanceMomentum(SystemClock.uptimeMillis())
            input.publish()
            if (running && pointer.momentumActive) {
                postOnAnimation(this)
            } else {
                momentumTarget = null
            }
        }
    }

    private fun startMomentum(pointer: PointerInput) {
        if (!pointer.momentumActive) return
        momentumTarget = pointer
        removeCallbacks(momentumTick)
        postOnAnimation(momentumTick)
    }

    private fun stopMomentumTick() {
        removeCallbacks(momentumTick)
        momentumTarget = null
    }

    init {
        isFocusableInTouchMode = true
        isSaveEnabled = false
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        importantForContentCapture = IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun update(layout: Layout?, relative: Boolean, enabled: Boolean, keyboard: Boolean, native: Boolean,
               main: DisplayArea?, second: DisplayArea?) {
        val old = input.writable
        if (nativeTouch != native || !enabled || layout != input.pointer?.view?.layout) {
            if (fingers.isNotEmpty() || nativeTouch != native) cancelInput(discardEditor = false)
            nativeTouch = native
        }
        input.configure(layout, thresholds, relative, enabled, main, second)
        val show = keyboard && input.writable
        if (show != showing || old != input.writable) {
            if (showing && !show && input.writable) input.reset()
            showing = show
            editor?.invalidate()
            post {
                if (!isAttachedToWindow) return@post
                if (showing) {
                    requestFocus()
                    ime.restartInput(this)
                    ime.showSoftInput(this, 0)
                } else {
                    ime.hideSoftInputFromWindow(windowToken, 0)
                    ime.restartInput(this)
                }
            }
        } else if (showing && (!hasFocus() || editor?.isValid == false)) {
            post {
                if (isAttachedToWindow && showing) {
                    requestFocus()
                    if (editor?.isValid == false) ime.restartInput(this)
                }
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        devices.registerInputDeviceListener(this, null)
        refreshDevices()
        requestFocus()
    }

    override fun onDetachedFromWindow() {
        devices.unregisterInputDeviceListener(this)
        cancelInput()
        super.onDetachedFromWindow()
    }

    private fun refreshDevices() {
        var keyboard = false
        var pen = input.stylusUsed
        var touchpad = false
        val liveMouseIds = mutableSetOf<Int>()
        for (id in devices.inputDeviceIds) {
            val device = devices.getInputDevice(id) ?: continue
            val sources = device.sources
            if (isHardwareKeyboardDevice(sources, device.isVirtual, device.keyboardType)) keyboard = true
            if (isDedicatedStylusDevice(sources, device.isExternal)) pen = true
            if (isHardwareTouchpadDevice(sources, device.isVirtual)) touchpad = true
            if (isHardwareMouseDevice(sources, device.isVirtual)) liveMouseIds += id
        }
        // Only promote SOURCE_MOUSE-only peripherals after they deliver an actual pointer event,
        // avoiding false positives from dormant BLE accessories (such as smart styluses or
        // cross-device HID bridges) that expose a generic mouse descriptor while idle.
        input.activeMouseDeviceIds.retainAll(liveMouseIds)
        val mouse = input.activeMouseDeviceIds.isNotEmpty()
        input.updateExternalDevices(keyboard, pen, touchpad, mouse)
    }

    private fun noteHardwarePointerEvent(event: MotionEvent) {
        val deviceId = event.deviceId
        if (deviceId <= 0 || deviceId in input.activeMouseDeviceIds) return
        val device = devices.getInputDevice(deviceId) ?: return
        if (!isHardwareMouseDevice(device.sources, device.isVirtual)) return
        input.activeMouseDeviceIds += deviceId
        refreshDevices()
    }

    private fun noteStylusEvent() {
        if (input.recordStylusUsed()) refreshDevices()
    }

    override fun onInputDeviceAdded(deviceId: Int) = refreshDevices()
    override fun onInputDeviceChanged(deviceId: Int) = refreshDevices()
    override fun onInputDeviceRemoved(deviceId: Int) {
        refreshDevices()
        cancelInput()
        if (showing && hasWindowFocus()) ime.restartInput(this)
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) cancelInput()
        else if (showing) {
            requestFocus()
            ime.restartInput(this)
        }
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        if (!gainFocus) {
            if (showing && hasWindowFocus() && isAttachedToWindow) {
                // Reclaim focus when sibling Compose buttons (e.g. keyboard modifiers) take View focus,
                // without invalidating the active InputConnection or releasing latched modifiers.
                post {
                    if (showing && isAttachedToWindow && hasWindowFocus() && !hasFocus()) {
                        requestFocus()
                    }
                }
            } else {
                cancelInput()
            }
        }
    }

    private fun resetPointers() {
        first = -1
        second = -1
        third = -1
        triple = false
        ignoring = false
    }

    private fun cancelInput(discardEditor: Boolean = true) {
        removeCallbacks(tick)
        removeCallbacks(pendingTick)
        stopMomentumTick()
        pendingTarget = null
        fingers.clear()
        lastTouchReport = null
        resetPointers()
        pointerGesture = PointerGesture.None
        pointerPinchSpan = null
        pointerPinchAnchor = null
        pointerPinchPhase = 0L
        implicitPrimary = false
        stylusDown = false
        if (discardEditor) editor?.invalidate()
        input.reset()
    }

    private fun syncPending(pointer: PointerInput) {
        removeCallbacks(pendingTick)
        val deadline = pointer.pendingDeadline
        if (deadline == null) {
            if (pendingTarget === pointer) pendingTarget = null
            return
        }
        pendingTarget = pointer
        postDelayed(pendingTick, (deadline - SystemClock.uptimeMillis()).coerceAtLeast(0))
    }

    override fun onCheckIsTextEditor() = showing

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        editor?.invalidate()
        if (!showing) return null
        return RemoteEditor(this, outAttrs, input, ime).also { editor = it }
    }

    override fun onResolvePointerIcon(event: MotionEvent, pointerIndex: Int): PointerIcon? {
        // Hide the OS pointer over the active remote picture so it does not double-draw over the
        // Mac's cursor, while keeping it visible over letterbox bars and Android UI chrome.
        if (isHardwarePointerEvent(event)) noteHardwarePointerEvent(event)
        if (input.writable && isHardwarePointerEvent(event) && pointerIndex in 0 until event.pointerCount) {
            val point = Point(event.getX(pointerIndex), event.getY(pointerIndex))
            if (!input.isPointerOverChrome(point) && input.containsDesktop(point)) {
                return PointerIcon.getSystemIcon(context, PointerIcon.TYPE_NULL)
            }
        }
        return super.onResolvePointerIcon(event, pointerIndex)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (input.writable && hasWindowFocus() && input.keyboard.handle(event)) {
            input.publish()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    /** Keep stable slot identifiers even when Android renumbers the remaining pointer indices. */
    private fun digitizer(event: MotionEvent) {
        val action = event.actionMasked
        val changed = event.actionIndex
        fun at(index: Int) = Point(event.getX(index), event.getY(index))
        if (action == MotionEvent.ACTION_DOWN) {
            fingers.clear()
            lastTouchReport = null
        }
        val changedId = event.getPointerId(changed)
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            val slot = (0..4).firstOrNull { it !in fingers.values } ?: return
            fingers[changedId] = slot
        }
        val lifting = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP
        reportFingers(event, if (lifting) changedId else null)
        if (lifting) fingers.remove(changedId)
    }

    private fun reportFingers(event: MotionEvent, liftingId: Int?) {
        fun at(index: Int) = Point(event.getX(index), event.getY(index))
        val contacts = fingers.mapNotNull { (id, slot) ->
            val index = event.findPointerIndex(id)
            if (index < 0) return@mapNotNull null
            val pixel = input.pixel(at(index), clip = true) ?: return@mapNotNull null
            Finger(slot, pixel.x, pixel.y, id != liftingId)
        }
        if (contacts.isNotEmpty()) {
            if (contacts != lastTouchReport) {
                input.actions.touch(contacts)
                lastTouchReport = contacts
            }
        } else {
            lastTouchReport = null
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (input.pointer == null) return false
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_CANCEL || event.flags and MotionEvent.FLAG_CANCELED != 0) {
            cancelInput(discardEditor = false)
            return true
        }
        if (action == MotionEvent.ACTION_DOWN) {
            stopMomentumTick()
            requestFocus()
        }
        if (isHardwarePointerEvent(event)) {
            noteHardwarePointerEvent(event)
            return pointerTouch(event)
        }
        if (isStylusEvent(event)) {
            noteStylusEvent()
            return stylus(event)
        }
        if (stylusDown) return true
        if (action == MotionEvent.ACTION_DOWN) {
            val down = Point(event.x, event.y)
            input.select(down)
            if (input.dragTap?.invoke(down) == true) return true
        }
        val p = input.current ?: return false
        if (nativeTouch && input.writable && event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)) {
            digitizer(event)
            return true
        }
        fun at(index: Int) = input.local(Point(event.getX(index), event.getY(index)))
        val time = event.eventTime
        p.advance(time)
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                resetPointers()
                first = event.getPointerId(0)
                p.begin(at(0), time)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                val id = event.getPointerId(event.actionIndex)
                if (ignoring || triple) {
                    // Ignore extra fingers until all current fingers lift.
                } else if (event.pointerCount == 2 && first >= 0) {
                    val a = event.findPointerIndex(first)
                    if (a < 0) {
                        ignoring = true
                    } else {
                        second = id
                        p.pair(at(a), at(event.actionIndex), time)
                    }
                } else if (event.pointerCount == 3 && first >= 0 && second >= 0) {
                    val a = event.findPointerIndex(first)
                    val b = event.findPointerIndex(second)
                    if (a >= 0 && b >= 0 && p.thirdDown(at(a), at(b), at(event.actionIndex), time)) {
                        third = id
                        triple = true
                    }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (ignoring) {
                    // Wait for every finger to lift after a completed gesture.
                } else if (triple) {
                    val a = event.findPointerIndex(first)
                    val b = event.findPointerIndex(second)
                    val c = event.findPointerIndex(third)
                    if (a >= 0 && b >= 0 && c >= 0) p.moveTriple(at(a), at(b), at(c))
                } else if (first >= 0 && second >= 0) {
                    val a = event.findPointerIndex(first)
                    val b = event.findPointerIndex(second)
                    if (a >= 0 && b >= 0) p.movePair(at(a), at(b), time)
                } else {
                    val a = event.findPointerIndex(first)
                    if (a >= 0) {
                        val dragging = p.dragging
                        p.move(at(a), time)
                        if (!dragging && p.dragging) {
                            previousTick = drawingTime
                            removeCallbacks(tick)
                            postOnAnimation(tick)
                        }
                    }
                }
            }
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                val id = event.getPointerId(event.actionIndex)
                val last = action == MotionEvent.ACTION_UP
                when {
                    triple -> {
                        if (id == first || id == second || id == third) {
                            p.endTriple(time)
                            triple = false
                            if (last) resetPointers() else ignoring = true
                        }
                    }
                    ignoring -> if (last) resetPointers()
                    id == first || id == second -> {
                        p.end(time)
                        if (last) resetPointers() else {
                            first = -1
                            second = -1
                            ignoring = true
                        }
                    }
                    else -> if (last) resetPointers()
                }
            }
        }
        if (p.momentumActive) startMomentum(p)
        input.publish()
        syncPending(p)
        return true
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (isHardwarePointerEvent(event)) {
            noteHardwarePointerEvent(event)
            if (pointerGesture != PointerGesture.None) return true
            return mouse(event)
        }
        if (isStylusEvent(event)) {
            noteStylusEvent()
            return mouse(event)
        }
        return super.onGenericMotionEvent(event)
    }

    override fun onHoverEvent(event: MotionEvent): Boolean = when {
        isHardwarePointerEvent(event) -> {
            noteHardwarePointerEvent(event)
            mouse(event)
        }
        isStylusEvent(event) -> {
            noteStylusEvent()
            mouse(event)
        }
        else -> super.onHoverEvent(event)
    }

    private fun isHardwarePointerEvent(event: MotionEvent): Boolean {
        if (event.isFromSource(InputDevice.SOURCE_MOUSE)) return true
        for (index in 0 until event.pointerCount) {
            if (event.getToolType(index) == MotionEvent.TOOL_TYPE_MOUSE) return true
        }
        return false
    }

    private fun startPointerGesture(classification: Int, anchor: Point): PointerGesture = when (classification) {
        MotionEvent.CLASSIFICATION_TWO_FINGER_SWIPE -> {
            pointerGestureAnchor = anchor
            pointerGestureLast = anchor
            input.select(anchor)
            input.current?.pointerScrollBegin(input.local(anchor))
            input.publish()
            PointerGesture.Scroll
        }
        MotionEvent.CLASSIFICATION_PINCH -> {
            pointerGestureAnchor = anchor
            pointerPinchSpan = null
            pointerPinchAnchor = null
            pointerPinchPhase = 0L
            input.select(anchor)
            PointerGesture.Pinch
        }
        MotionEvent.CLASSIFICATION_NONE -> PointerGesture.None
        else -> PointerGesture.Ignored
    }

    private fun pointerTouch(event: MotionEvent): Boolean {
        val action = event.actionMasked
        val classification = event.classification
        if (action == MotionEvent.ACTION_DOWN) {
            implicitPrimary = false
            val down = Point(event.x, event.y)
            pointerGesture = startPointerGesture(classification, down)
            if (pointerGesture != PointerGesture.None) return true
            input.select(down)
            if (input.dragTap?.invoke(down) == true) {
                pointerGesture = PointerGesture.Ignored
                return true
            }
            return mouse(event)
        }

        if (pointerGesture == PointerGesture.None && classification != MotionEvent.CLASSIFICATION_NONE) {
            val at = Point(event.x, event.y)
            if (implicitPrimary) {
                implicitPrimary = false
                input.current?.mouse(input.local(at), 0)
            }
            pointerGesture = startPointerGesture(classification, at)
        }

        return when (pointerGesture) {
            PointerGesture.Scroll -> {
                when (action) {
                    MotionEvent.ACTION_MOVE -> {
                        val delta = touchpadScrollDelta(event)
                        input.current?.pointerScrollMove(delta, input.local(pointerGestureAnchor))
                        input.publish()
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        val pointer = input.current
                        pointer?.pointerScrollEnd(cancelled = action == MotionEvent.ACTION_CANCEL)
                        if (pointer?.momentumActive == true) startMomentum(pointer)
                        pointerGesture = PointerGesture.None
                        input.publish()
                    }
                }
                true
            }
            PointerGesture.Pinch -> {
                when (action) {
                    MotionEvent.ACTION_POINTER_DOWN -> {
                        if (event.pointerCount >= 2) {
                            val a = Point(event.getX(0), event.getY(0))
                            val b = Point(event.getX(1), event.getY(1))
                            pointerGestureAnchor = (a + b) * 0.5f
                            pointerPinchSpan = (a - b).length
                        }
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val factor = touchpadPinchFactor(event)
                        if (factor != null) {
                            val pointer = input.current
                            if (pointer?.trackpad == true && input.writable) {
                                val anchor = pointerPinchAnchor ?: input.pixel(pointerGestureAnchor, clip = true)
                                    ?.also { pointerPinchAnchor = it }
                                if (anchor != null) {
                                    val phase = if (pointerPinchPhase == 0L) 1L else 2L
                                    pointerPinchPhase = phase
                                    input.actions.gesture(
                                        3, anchor.x.toInt(), anchor.y.toInt(),
                                        (factor - 1f).toDouble(), phase,
                                    )
                                    input.publish()
                                }
                            } else {
                                pointer?.pointerMagnify(factor, input.local(pointerGestureAnchor))
                                input.publish()
                            }
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        val pointer = input.current
                        if (pointerPinchPhase != 0L) {
                            pointerPinchAnchor?.let { anchor ->
                                input.actions.gesture(
                                    3, anchor.x.toInt(), anchor.y.toInt(), 0.0,
                                    if (action == MotionEvent.ACTION_CANCEL) 8L else 4L,
                                )
                            }
                        } else {
                            pointer?.pointerMagnifyEnd()
                        }
                        pointerGesture = PointerGesture.None
                        pointerPinchSpan = null
                        pointerPinchAnchor = null
                        pointerPinchPhase = 0L
                        input.publish()
                    }
                }
                true
            }
            PointerGesture.Ignored -> {
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    pointerGesture = PointerGesture.None
                }
                true
            }
            PointerGesture.None -> mouse(event)
        }
    }

    /**
     * Reads Android 14+ touchpad scroll distance across batched samples; falls back to fake-finger
     * displacement when the scroll axes are absent. Returns finger-direction view-pixel delta.
     */
    private fun touchpadScrollDelta(event: MotionEvent): Point {
        var scrollX = 0f
        var scrollY = 0f
        for (h in 0 until event.historySize) {
            scrollX += event.getHistoricalAxisValue(MotionEvent.AXIS_GESTURE_SCROLL_X_DISTANCE, 0, h)
            scrollY += event.getHistoricalAxisValue(MotionEvent.AXIS_GESTURE_SCROLL_Y_DISTANCE, 0, h)
        }
        scrollX += event.getAxisValue(MotionEvent.AXIS_GESTURE_SCROLL_X_DISTANCE, 0)
        scrollY += event.getAxisValue(MotionEvent.AXIS_GESTURE_SCROLL_Y_DISTANCE, 0)
        val current = Point(event.x, event.y)
        val fallback = current - pointerGestureLast
        pointerGestureLast = current
        return if (scrollX != 0f || scrollY != 0f) Point(-scrollX, -scrollY) else fallback
    }

    /** Reads Android 14+ touchpad pinch scale across batched samples; falls back to two-finger span. */
    private fun touchpadPinchFactor(event: MotionEvent): Float? {
        var factor = 1f
        var sawAxis = false
        for (h in 0 until event.historySize) {
            val sample = event.getHistoricalAxisValue(MotionEvent.AXIS_GESTURE_PINCH_SCALE_FACTOR, 0, h)
            if (sample.isFinite() && sample > 0f) {
                factor *= sample
                sawAxis = true
            }
        }
        val current = event.getAxisValue(MotionEvent.AXIS_GESTURE_PINCH_SCALE_FACTOR, 0)
        if (current.isFinite() && current > 0f) {
            factor *= current
            sawAxis = true
        }
        if (sawAxis) {
            if (event.pointerCount >= 2) {
                val a = Point(event.getX(0), event.getY(0))
                val b = Point(event.getX(1), event.getY(1))
                pointerPinchSpan = (a - b).length
            }
            return factor
        }
        if (event.pointerCount >= 2) {
            val a = Point(event.getX(0), event.getY(0))
            val b = Point(event.getX(1), event.getY(1))
            val span = (a - b).length
            val previous = pointerPinchSpan
            pointerPinchSpan = span
            if (previous != null && previous > 1f && span > 0f) return span / previous
        }
        return null
    }

    private fun isStylusEvent(event: MotionEvent): Boolean {
        for (index in 0 until event.pointerCount) {
            val tool = event.getToolType(index)
            if (tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER) return true
        }
        return false
    }

    /** A pen is an absolute pointer whose tip holds the primary button, as in Marionette's Pencil path. */
    private fun stylus(event: MotionEvent): Boolean {
        val action = event.actionMasked
        val index = (0 until event.pointerCount).firstOrNull {
            val tool = event.getToolType(it)
            tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER
        } ?: event.actionIndex
        val lifting = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP
        if (lifting && event.actionIndex != index) return true
        val at = Point(event.getX(index), event.getY(index))
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) stylusDown = true
        if (action == MotionEvent.ACTION_CANCEL) {
            stylusDown = false
            input.current?.mouse(input.local(at), 0)
            input.publish()
            return true
        }
        if (lifting) stylusDown = false
        if (action == MotionEvent.ACTION_DOWN) {
            requestFocus()
            input.select(at)
        }
        input.current?.mouse(input.local(at), if (lifting) 0 else 1)
        input.publish()
        return true
    }

    private fun mouse(event: MotionEvent): Boolean {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_HOVER_EXIT) {
            input.current?.mouseHoverExit()
            return true
        }
        var mask = 0
        if (event.isButtonPressed(MotionEvent.BUTTON_PRIMARY)) mask = mask or 1
        if (event.isButtonPressed(MotionEvent.BUTTON_TERTIARY)) mask = mask or 2
        if (event.isButtonPressed(MotionEvent.BUTTON_SECONDARY)) mask = mask or 4
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                if (mask == 0) {
                    implicitPrimary = true
                    mask = 1
                } else {
                    implicitPrimary = false
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (mask == 0 && implicitPrimary) mask = 1
                else if (mask != 0) implicitPrimary = false
            }
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL,
            MotionEvent.ACTION_BUTTON_RELEASE,
            MotionEvent.ACTION_HOVER_ENTER,
            MotionEvent.ACTION_HOVER_MOVE -> {
                implicitPrimary = false
            }
            MotionEvent.ACTION_BUTTON_PRESS -> {
                implicitPrimary = false
                if (mask == 0) {
                    mask = when (event.actionButton) {
                        MotionEvent.BUTTON_PRIMARY -> 1
                        MotionEvent.BUTTON_TERTIARY -> 2
                        MotionEvent.BUTTON_SECONDARY -> 4
                        else -> 0
                    }
                }
            }
        }
        val at = Point(event.x, event.y)
        input.select(at)
        val horizontal = if (action == MotionEvent.ACTION_SCROLL) event.getAxisValue(MotionEvent.AXIS_HSCROLL) else 0f
        val vertical = if (action == MotionEvent.ACTION_SCROLL) event.getAxisValue(MotionEvent.AXIS_VSCROLL) else 0f
        input.current?.mouse(input.local(at), mask, horizontal, vertical)
        input.publish()
        return true
    }
}
