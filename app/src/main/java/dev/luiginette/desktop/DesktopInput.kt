// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette.desktop

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.view.Surface
import android.hardware.input.InputManager
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.luiginette.interaction.Auxiliary
import dev.luiginette.interaction.Keyboard
import dev.luiginette.interaction.Latch
import dev.luiginette.interaction.Layout
import dev.luiginette.interaction.Pixel
import dev.luiginette.interaction.Point
import dev.luiginette.interaction.PointerInput
import dev.luiginette.interaction.Thresholds
import dev.luiginette.interaction.Viewport
import dev.luiginette.interaction.Zoom
import dev.luiginette.session.Finger
import dev.luiginette.session.SessionState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Input and session intents for the current connection. Masks use RFB button order. */
interface DesktopActions {
    val options: StateFlow<SessionState>
    val preferences: dev.luiginette.SessionPreferences
        get() = dev.luiginette.SessionPreferences()
    fun touch(fingers: List<Finger>)
    fun quality(adaptive: Boolean)
    fun startHighPerformance(width: Int, height: Int, scale: Int = 1): Boolean
    fun resizeHighPerformance(width: Int, height: Int, scale: Int) {}
    fun stopHighPerformance()
    /** Whether this computer's saved settings ask for automatic High Performance at connect. */
    fun shouldAutoHighPerformance(): Boolean = false
    fun setControlMode(mode: dev.luiginette.session.ControlMode) {}
    fun setCurtained(curtained: Boolean, note: String = "") {}
    fun performShortcut(id: String) {}
    fun setAudioMuted(muted: Boolean) {}
    fun hpScale(): Int = 1
    fun audioEnabled(): Boolean = true
    fun isAudioMuted(): Boolean = false
    /** Files being dragged on the Mac right now, or null. */
    val remoteDragFiles: List<String>? get() = null
    val remoteDragPreview: ByteArray? get() = null
    /** Local file names waiting for a drop position on the desktop, or null. */
    val dragPendingNames: List<String>? get() = null
    val completedDownloads: List<java.io.File> get() = emptyList()
    val downloadProgress: Double? get() = null
    val transferQueue: dev.luiginette.transfer.TransferQueue? get() = null
    fun takeRemoteDrag() {}
    fun downloadRemoteDrag() {}
    fun dismissRemoteDrag() {}
    fun fetchMacFile(path: String) {}
    fun cancelDownload() {}
    fun cancelTransfer(id: String) {}
    fun clearCompletedTransfers() {}
    fun deleteDownload(file: java.io.File) {}
    fun refreshDownloads() {}
    fun beginDragMode(names: List<String>) {}
    fun dropDragAt(x: Int, y: Int) {}
    /** SSH tunnel state for the in-session file browser (null path = not opened yet). */
    val sftpPath: String? get() = null
    val sftpEntries: List<dev.luiginette.ssh.SftpEntry> get() = emptyList()
    val sftpBusy: Boolean get() = false
    val fileLoginBusy: Boolean get() = false
    val fileLoginError: String? get() = null
    val canSignOutFiles: Boolean get() = false
    fun sshAvailable(): Boolean = false
    fun signInFiles() {}
    fun signOutFiles() {}
    fun sftpOpen(path: String) {}
    fun sftpParent() {}
    fun sftpDownload(remotePath: String) {}
    fun sftpUpload(uri: Uri, remoteDirectory: String) {}
    fun sftpUpload(uris: List<Uri>, remoteDirectory: String) {
        uris.forEach { sftpUpload(it, remoteDirectory) }
    }
    fun attachVideoSurface(surface: Surface, width: Int, height: Int)
    fun detachVideoSurface(surface: Surface)
    fun attachSecondVideoSurface(surface: Surface, width: Int, height: Int) {}
    fun detachSecondVideoSurface(surface: Surface) {}
    fun hdrEnabled(): Boolean = true
    fun setHdrEnabled(enabled: Boolean) {}
    fun selectDisplay(id: Int?)
    fun selectedDocument(uri: Uri)
    fun key(keysym: Int, down: Boolean)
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
    fun sendClipboard(text: dev.luiginette.clipboard.ClipboardContent) = sendClipboard(text.text)
    fun fetchClipboard()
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

/** Main-thread bridge; drawing alone reads [viewport] on a worker. */
internal class DesktopInput(val actions: DesktopActions, val viewport: MutableStateFlow<Viewport?>) {
    var cursor by mutableStateOf<CursorOverlay?>(null)
        private set
    var modifiers by mutableStateOf<Map<Auxiliary, Latch>>(emptyMap())
    var zoom by mutableStateOf(Zoom.Fit)
        private set
    private var held = 0
    private var position: Pixel? = null
    private var remote = CursorUpdate()
    val keyboard = Keyboard(actions::key, actions::text)
    var pointer: PointerInput? = null
        private set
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

    var writable = false
        private set
    /** When set, the next touch-down is offered here first (file-drag drop positioning). */
    var dragTap: ((Point) -> Boolean)? = null
    var naturalScrolling = false
    var pointerSpeed = 1f

    fun configure(layout: Layout?, thresholds: Thresholds, relative: Boolean, enabled: Boolean,
                  main: DisplayArea?, second: DisplayArea?) {
        val remoteAreasChanged = !main.sameRemoteDisplayAs(primary) || !second.sameRemoteDisplayAs(secondary)
        if (remoteAreasChanged) {
            reset()
            primary = main
            secondary = second
            onInset = false
            position = null
            pointer = null
            inset = second?.let {
                PointerInput(Viewport(it.layout), thresholds, ::point).apply {
                    onScroll = ::scroll
                    onMagnify = ::magnify
                }
            }
        } else {
            primary = main
            secondary = second
        }
        if (layout == null) {
            reset()
            pointer = null
            writable = false
            cursor = null
            return
        }
        val initial = viewport.value?.resized(layout)
        val input = pointer ?: PointerInput(initial ?: Viewport(layout), thresholds, ::point)
            .apply {
                onScroll = ::scroll
                onMagnify = ::magnify
            }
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
        input.configure(layout, relative, enabled)
        input.naturalScrolling = naturalScrolling
        input.pointerSpeed = pointerSpeed
        inset?.let {
            it.configure(second?.layout ?: it.view.layout, relative, enabled)
            it.naturalScrolling = naturalScrolling
            it.pointerSpeed = pointerSpeed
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

    fun publish() {
        val p = pointer ?: return
        viewport.value = p.view
        zoom = p.view.zoom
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

    private fun magnify(x: Int, y: Int, delta: Double, phase: Long) {
        actions.gesture(3, x + (area?.left ?: 0), y + (area?.top ?: 0), value = delta, phase = phase)
    }

    fun reset() {
        pointer?.cancel()
        inset?.cancel()
        if (writable) actions.releaseInput()
        keyboard.reset()
        modifiers = emptyMap()
    }
}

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
    private var previousTick = 0L
    private var nativeTouch = false
    private val fingers = mutableMapOf<Int, Int>()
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
        requestFocus()
    }

    override fun onDetachedFromWindow() {
        devices.unregisterInputDeviceListener(this)
        cancelInput()
        super.onDetachedFromWindow()
    }

    override fun onInputDeviceAdded(deviceId: Int) = Unit
    override fun onInputDeviceChanged(deviceId: Int) = Unit
    override fun onInputDeviceRemoved(deviceId: Int) {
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
                // Reclaim focus when sibling Compose buttons (e.g. KeyRow modifiers) take View focus,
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

    private fun cancelInput(discardEditor: Boolean = true) {
        removeCallbacks(tick)
        fingers.clear()
        first = -1
        second = -1
        if (discardEditor) editor?.invalidate()
        input.reset()
    }

    override fun onCheckIsTextEditor() = showing

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        editor?.invalidate()
        if (!showing) return null
        return RemoteEditor(this, outAttrs, input).also { editor = it }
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
        if (action == MotionEvent.ACTION_DOWN) fingers.clear()
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            if (input.pixel(at(changed)) != null) {
                val slot = (0..4).firstOrNull { it !in fingers.values } ?: return
                fingers[event.getPointerId(changed)] = slot
            }
        }
        val lifting = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP
        val contacts = fingers.mapNotNull { (id, slot) ->
            val index = event.findPointerIndex(id)
            if (index < 0) return@mapNotNull null
            val pixel = input.pixel(at(index), clip = true) ?: return@mapNotNull null
            Finger(slot, pixel.x, pixel.y, !(lifting && index == changed))
        }
        if (contacts.isNotEmpty()) input.actions.touch(contacts)
        if (lifting) fingers.remove(event.getPointerId(changed))
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (input.pointer == null) return false
        if (event.actionMasked == MotionEvent.ACTION_CANCEL || event.flags and MotionEvent.FLAG_CANCELED != 0) {
            cancelInput(discardEditor = false)
            return true
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN) requestFocus()
        if (event.isFromSource(InputDevice.SOURCE_MOUSE)) return mouse(event)
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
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
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                first = event.getPointerId(0)
                second = -1
                p.begin(at(0), time)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                val index = event.findPointerIndex(first)
                if (event.pointerCount != 2 || index < 0) cancelInput(discardEditor = false) else {
                    second = event.getPointerId(event.actionIndex)
                    p.pair(at(index), at(event.actionIndex), time)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val a = event.findPointerIndex(first)
                val b = event.findPointerIndex(second)
                if (a >= 0 && b >= 0) p.movePair(at(a), at(b))
                else if (a >= 0) {
                    val dragging = p.dragging
                    p.move(at(a), time)
                    if (!dragging && p.dragging) {
                        previousTick = drawingTime
                        removeCallbacks(tick)
                        postOnAnimation(tick)
                    }
                }
            }
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                p.end(time)
                first = -1
                second = -1
            }
        }
        input.publish()
        return true
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean =
        if (event.isFromSource(InputDevice.SOURCE_MOUSE)) mouse(event) else super.onGenericMotionEvent(event)

    override fun onHoverEvent(event: MotionEvent): Boolean =
        if (event.isFromSource(InputDevice.SOURCE_MOUSE)) mouse(event) else super.onHoverEvent(event)

    private fun mouse(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_HOVER_EXIT) return true
        var mask = 0
        if (event.isButtonPressed(MotionEvent.BUTTON_PRIMARY)) mask = mask or 1
        if (event.isButtonPressed(MotionEvent.BUTTON_TERTIARY)) mask = mask or 2
        if (event.isButtonPressed(MotionEvent.BUTTON_SECONDARY)) mask = mask or 4
        val at = Point(event.x, event.y)
        input.select(at)
        input.current?.mouse(input.local(at), mask,
            event.getAxisValue(MotionEvent.AXIS_HSCROLL), event.getAxisValue(MotionEvent.AXIS_VSCROLL))
        input.publish()
        return true
    }
}
