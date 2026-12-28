// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Android adaptation of Marionette's ARDSessionCore and ARDEngine session lifecycle.

package net.zzjin.luiginette.session

import net.zzjin.luiginette.clipboard.MacClipboard
import net.zzjin.luiginette.display.CursorState
import net.zzjin.luiginette.display.DesktopLayout
import net.zzjin.luiginette.display.DesktopScreen
import net.zzjin.luiginette.interaction.DisplayLimits
import net.zzjin.luiginette.media.MediaPicture
import net.zzjin.luiginette.clipboard.ClipboardContent
import net.zzjin.luiginette.media.MediaNegotiation
import net.zzjin.luiginette.media.MediaVideoCodec
import net.zzjin.luiginette.display.DesktopFrame
import net.zzjin.luiginette.transfer.Receipt
import java.io.InputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import net.zzjin.luiginette.display.DisplayTooLargeException
import net.zzjin.luiginette.display.StandardDisplay
import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** How long the offer waits for the Mac's layout before going out with what is known. */
private const val OFFER_WAIT_MS = 2_000L

/** An attempt has a single outstanding prompt at most. Neither passwords nor pixels are UI state. */
interface SessionObserver {
    suspend fun login(): Login
    suspend fun choose(choices: Set<Choice>): Choice
    /** Offers both choices and the console user's display name when known. */
    suspend fun choose(offer: SelectOffer): Choice = choose(offer.choices)
    /** How the computer's saved mode chooses the session's transport mode at connect. */
    fun modePreference(): ModePreference = ModePreference.STANDARD
    /** Borrowed pixels; copy synchronously before returning. */
    fun frame(frame: DesktopFrame)
    fun clipboard(text: String?) {}
    fun clipboardContent(content: ClipboardContent?) = clipboard(content?.text)
    /** Called when the Mac announces its pasteboard changed (MiscStatus 2). */
    fun remotePasteboardChanged() {}
    /** Called when the Mac moved the session off its virtual displays (e.g. user session change, status 17). */
    fun reassertHighPerformance() {}
    /** Called when the person at the Mac ended screen sharing (MiscStatus 1). */
    fun sessionEndedByUser() {}
    /** Diagnostic notice from server messages 0x15, 0x23, or 0x51. */
    fun notice(message: String) {}
    fun cursor(state: CursorState) {}
    fun qualityFallback() {}
    fun mediaState(state: HighPerformanceController.State) {}
    /** A drag of files on the Mac changed; an empty list means it ended. */
    fun remoteDrag(files: List<String>, previewPng: ByteArray?) {}
    fun mediaPicture(picture: net.zzjin.luiginette.media.MediaPicture) {}
    fun mediaSecondPicture(picture: net.zzjin.luiginette.media.MediaPicture) {}
    fun mediaDimensions(width: Int, height: Int) {}
    fun mediaSecondDimensions(width: Int, height: Int) {}
    fun mediaAudio(packet: net.zzjin.luiginette.media.AacEldPacket) {}
    fun mediaSurfaceReady(ready: Boolean) {}
}

/** How a connection chooses High Performance versus Standard, mirroring Swift `SessionOptions.ModePreference`. */
enum class ModePreference { AUTOMATIC, HIGH_PERFORMANCE, STANDARD }

enum class Stage { CONNECTING, VERIFYING, WAITING_PERMISSION, ENCRYPTING, PREPARING, STARTING_MEDIA, LIVE }

data class SessionState(
    val stage: Stage = Stage.CONNECTING,
    val readOnly: Boolean = true,
    val inputReady: Boolean = false,
    val generation: Long = 0,
    val adaptive: Boolean = false,
    val canUpload: Boolean = false,
    val canTouch: Boolean = false,
    val highPerformance: Boolean = false,
    val mediaState: HighPerformanceController.State = HighPerformanceController.State.IDLE,
    val canHighPerformance: Boolean = false,
    /** Maximum virtual displays reported by `ServerInit.flags >> 5`, clamped to protocol bounds. */
    val maxVirtualDisplays: Int = 0,
    val mediaLeft: Int = 0,
    val mediaTop: Int = 0,
    val secondMediaLeft: Int = 0,
    val secondMediaTop: Int = 0,
    val mediaWidth: Int = 0,
    val mediaHeight: Int = 0,
    val secondMediaWidth: Int = 0,
    val secondMediaHeight: Int = 0,
    val displays: List<Int> = emptyList(),
    val selected: Int? = null,
    /** Requested viewer mode; the Mac may still refuse input (status 9/10), reflected in [readOnly]. */
    val controlMode: ControlMode = ControlMode.CONTROL,
    /**
     * Whether this viewer may request control at all. False for a read-only computer configuration,
     * a server that only offers observation, or after the Mac refuses control (status 10). This is
     * independent of [readOnly], which is also true while [controlMode] is simply OBSERVE, so the
     * UI can keep the control selector available to switch back from observation.
     */
    val canControl: Boolean = true,
    /** Curtain state as the latest Mac layout reports it; null before the first layout. */
    val curtain: Curtain.State? = null,
    /** Why curtain mode is unavailable, mirroring Swift `curtainCapability`. */
    val curtainUnavailable: Curtain.UnavailableReason = Curtain.UnavailableReason.NOT_ON_CONSOLE,
    /** True while a secure text field has focus on the Mac (KeyboardSource flag bit 0). */
    val secureInput: Boolean = false,
    /** Latest input source identifier reported by the Mac (KeyboardSource 0x455). */
    val inputSourceId: String = "",
    /** True when the Mac reports its physical displays are asleep (status 5/6). */
    val remoteDisplaysAsleep: Boolean = false,
    /** Latest one-second High Performance figures for leg 0; null outside HP media. */
    val statistics: net.zzjin.luiginette.media.MediaStatistics? = null,
    /** Latest one-second High Performance figures for leg 1 (dual-display mode). */
    val secondStatistics: net.zzjin.luiginette.media.MediaStatistics? = null,
    /** Why the last High Performance negotiation failed, for the session details. */
    val mediaError: String? = null,
    /** Structured failure kind reported by the Mac's 0x3f2 reply, if any. */
    val mediaFailure: net.zzjin.luiginette.media.MediaFailure? = null,
    /** Local UDP bind error kind when HP sockets failed to bind, if any. */
    val mediaBindError: HighPerformanceController.BindError? = null,
) {
    val canCurtain: Boolean get() = curtain == Curtain.State.AVAILABLE || curtain == Curtain.State.CURTAINED
    val isCurtained: Boolean get() = curtain == Curtain.State.CURTAINED
}

data class Timing(
    val handshakeMs: Int = 20_000,
    val firstFrameMs: Int = 20_000,
    val silenceMs: Int = 15_000,
    val layoutGraceMs: Long = 1_500,
    // macOS drops input for about two seconds after login even if the picture is ready.
    val inputGraceMs: Long = 2_600,
    val displayChangeHoldMs: Long = 1_000,
    val pointerNudgeDelayMs: Long = 150,
    val closeMs: Long = 1_000,
)

private sealed interface Outgoing {
    class Message(val bytes: ByteArray) : Outgoing
    class Input(val event: Event, val epoch: Long) : Outgoing
    class File(val data: ByteArray, val sent: CompletableDeferred<Unit>) : Outgoing
    data object Release : Outgoing
    data object Stop : Outgoing
}

/**
 * One authenticated TCP stream. The reader owns display state, the writer owns key state. The short
 * monitor orders UI events against focus/permission/layout changes; no socket I/O takes the lock.
 */
class StandardSession(
    private val observer: SessionObserver,
    private val observe: Boolean = false,
    maxPixels: Int = 12_000_000,
    private val timing: Timing = Timing(),
    private val initialAdaptive: Boolean = false,
) {
    private val display = StandardDisplay(maxPixels)
    private val outgoing = Channel<Outgoing>(256, onUndeliveredElement = {
        if (it is Outgoing.File) it.sent.completeExceptionally(IOException())
    })
    private val files = FileSender { bytes ->
        if (!state.value.canUpload || state.value.readOnly || stopping) throw IOException()
        val sent = CompletableDeferred<Unit>()
        if (!outgoing.trySend(Outgoing.File(bytes, sent)).isSuccess) throw IOException()
        withTimeout(30_000) { sent.await() }
    }
    private val mutableState = MutableStateFlow(SessionState())
    val state = mutableState.asStateFlow()
    private val started = AtomicBoolean()
    private val failure = AtomicReference<Failure?>(null)
    private val clipboardRequests = java.util.concurrent.ConcurrentHashMap<Int, Job>()
    private val dropAnswer = AtomicReference<Pair<Int, CompletableDeferred<String>>?>()
    private var nextToken = 1
    @Volatile private var socket: Socket? = null
    @Volatile private var epoch = 0L
    @Volatile private var stopping = false
    @Volatile private var visible = true
    private var graceElapsed = false
    private var displayChangeHoldUntilNanos = 0L
    private val heldInput = ArrayDeque<Event>()
    private var pendingPointerMove: Event.Pointer? = null
    private var inFlightInputs = 0
    private var lastSubmittedButtons = 0
    private var restingPointer: Event.Pointer? = null
    private var restingMovedAtNanos = 0L
    private var pointerNudgeJob: Job? = null
    private var sessionScope: kotlinx.coroutines.CoroutineScope? = null
    private var layoutGeneration = 0L
    private var acceptsTouch = false
    @Volatile private var highPerformance: HighPerformanceController? = null
    @Volatile private var firstFrameTimer: Job? = null
    @Volatile private var loggedPictureSizeMismatch = false
    private var decodedLegs = 0
    @Volatile private var pendingOffer = false
    @Volatile private var hpLayoutSinceChange = false
    private var offerTimer: Job? = null
    private var hpLegs = 1
    private var hpTargetSizes: List<Pair<Int, Int>> = emptyList()
    private var reassertsWithoutVirtualLayout = 0
    private var lastHpLayout: DesktopLayout? = null
    @Volatile private var awaitingInitialHighPerformance = false
    @Volatile private var streamRestartedForStallNanos = 0L
    @Volatile private var resizing = false
    @Volatile private var serverObserveOnly = false
    private var adaptiveApplied = false

    /** Records that HP restarted after a stall so an imminent Mac close counts as logout/lost rather than ended. */
    fun markStreamRestartedForStall() {
        streamRestartedForStallNanos = System.nanoTime()
    }

    /** Call once. Both the network-bound socket and DNS lookup are supplied by the platform. */
    suspend fun run(connection: Socket, address: () -> InetSocketAddress) = withContext(Dispatchers.IO) {
        check(started.compareAndSet(false, true))
        socket = connection
        try {
            coroutineScope {
                sessionScope = this
                // A cancelled coroutine does not interrupt a blocking java.net read or write.
                val guard = launch(start = CoroutineStart.UNDISPATCHED) {
                    try { awaitCancellation() } finally { closeSocket() }
                }
                try {
                    if (stopping) return@coroutineScope
                    val (session, wire) = open(connection, address)
                    stream(connection, session, wire)
                } finally {
                    guard.cancel()
                }
            }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            val rawReason = failure.get() ?: when (e) {
                is SessionException -> e.reason
                is CancellationException -> throw e
                is SocketTimeoutException -> Failure.TIMEOUT
                is SecurityException -> Failure.LOCAL_PERMISSION
                is IOException -> Failure.NETWORK
                is DisplayTooLargeException -> Failure.DISPLAY_TOO_LARGE
                else -> Failure.PROTOCOL
            }
            val restarted = streamRestartedForStallNanos
            val reason = if (rawReason == Failure.NETWORK && restarted != 0L &&
                System.nanoTime() - restarted < 10_000_000_000L
            ) Failure.CONNECTION_LOST_AFTER_STALL else rawReason
            if (!stopping) throw SessionException(reason)
        } finally {
            stopping = true
            closeSocket()
            socket = null
            sessionScope = null
            pointerNudgeJob?.cancel()
            pointerNudgeJob = null
            synchronized(this@StandardSession) {
                heldInput.clear()
                pendingPointerMove = null
                inFlightInputs = 0
                lastSubmittedButtons = 0
                restingPointer = null
            }
            highPerformance?.close()
            highPerformance = null
            files.close()
            outgoing.cancel()
            clipboardRequests.values.forEach { it.cancel() }
            clipboardRequests.clear()
            display.close()
        }
    }

    private suspend fun open(connection: Socket, address: () -> InetSocketAddress): Pair<Established, DataInputStream> = coroutineScope {
        fun deadline() = launch {
            delay(timing.handshakeMs.toLong())
            abort(Failure.TIMEOUT)
        }
        var timer = deadline()
        try {
            connection.tcpNoDelay = true
            connection.soTimeout = timing.handshakeMs
            connection.connect(address(), timing.handshakeMs)
            val wire = DataInputStream(connection.getInputStream().buffered(64 * 1024))
            val handshake = Handshake(wire, connection.getOutputStream())
            val securityType = handshake.greetType()
            timer.cancel()
            observer.login().use { login ->
                timer = deadline()
                phase(Stage.VERIFYING)
                val wrap = handshake.authenticate(login, securityType)
                try {
                    val server = handshake.initialise()
                    if (server.flags and 4 != 0) {
                        var offer: SelectOffer? = Opening.selectOffer(wire)
                        while (offer != null) {
                            timer.cancel()
                            val current = offer
                            val answer = observer.choose(current)
                            require(answer in current.choices)
                            phase(Stage.WAITING_PERMISSION)
                            // The Mac waits indefinitely for an answer to an explicit sharing request.
                            if (answer == Choice.ASK) connection.soTimeout = 0 else timer = deadline()
                            val verdict = handshake.selectResult(answer, wrap, login)
                            connection.soTimeout = timing.handshakeMs
                            if (answer == Choice.ASK) timer = deadline()
                            offer = when (verdict) {
                                Handshake.SelectVerdict.Accepted -> null
                                is Handshake.SelectVerdict.Declined -> {
                                    // Match Swift: a declined request leaves the connection open with a fresh offer.
                                    verdict.offer ?: throw SessionException(Failure.DENIED)
                                }
                            }
                        }
                    }
                    phase(Stage.ENCRYPTING)
                    handshake.encrypt(server, wrap, observe) to wire
                } finally {
                    wrap.fill(0)
                }
            }
        } finally {
            timer.cancel()
        }
    }

    private suspend fun stream(connection: Socket, session: Established, wire: DataInputStream) = coroutineScope {
        val input = DataInputStream(SealedStream(wire, session.records))
        connection.soTimeout = timing.firstFrameMs
        val supportsHp = session.server.accepts(0x1c) && session.server.accepts(0x1d) &&
            session.server.maxVirtualDisplays >= 1
        val preference = observer.modePreference()
        if (preference == ModePreference.HIGH_PERFORMANCE && !supportsHp) {
            throw SessionException(Failure.HIGH_PERFORMANCE_UNAVAILABLE)
        }
        // Hold the Standard frame back until the initial High Performance attempt is live or
        // declined, so the connecting screen never flashes a Standard desktop first.
        awaitingInitialHighPerformance = supportsHp && preference != ModePreference.STANDARD
        serverObserveOnly = session.server.observeOnly
        val canControl = !observe && !serverObserveOnly
        mutableState.value = SessionState(
            Stage.PREPARING,
            session.readOnly,
            canUpload = session.server.accepts(0x22),
            canHighPerformance = supportsHp,
            maxVirtualDisplays = if (supportsHp) {
                minOf(session.server.maxVirtualDisplays, MediaNegotiation.MAX_DISPLAY_COUNT)
            } else 0,
            controlMode = if (session.readOnly) ControlMode.OBSERVE else ControlMode.CONTROL,
            canControl = canControl,
        )
        acceptsTouch = session.server.accepts(0x26)
        display.onTransfer = files::receive
        display.onKeyboardSource = { sourceId, secure ->
            mutableState.update { it.copy(inputSourceId = sourceId, secureInput = secure) }
        }
        display.onNotice = observer::notice
        display.onDragPasteboard = { _, uncompressed, compressed ->
            try {
                val offer = net.zzjin.luiginette.transfer.DragPasteboard.parse(uncompressed, compressed)
                observer.remoteDrag(offer.files, offer.previewPng)
            } catch (_: Exception) {
                // A malformed drag announcement must not end the session.
            }
        }
        display.onDropDestination = { token, path ->
            dropAnswer.get()?.let { (expected, deferred) ->
                if (token == expected) deferred.complete(path)
            }
        }
        display.onMediaReply = { body -> synchronized(this@StandardSession) {
            val controller = highPerformance
            if (controller != null) {
                try {
                    when (val outcome = controller.mediaReply(body)) {
                        HighPerformanceController.Outcome.WaitingForLayout -> {
                            pendingOffer = true
                            if (!sendPendingOffer(force = hpLayoutSinceChange)) {
                                offerTimer?.cancel()
                                offerTimer = launch {
                                    delay(OFFER_WAIT_MS)
                                    synchronized(this@StandardSession) {
                                        if (highPerformance === controller) tryOffer(force = true)
                                    }
                                }
                            }
                        }
                        HighPerformanceController.Outcome.OfferSent,
                        HighPerformanceController.Outcome.Ignored -> Unit
                        HighPerformanceController.Outcome.Started -> {
                            publishIfReady(controller)
                        }
                        is HighPerformanceController.Outcome.Failed ->
                            failHighPerformance(outcome.reason, outcome.failure, outcome.bindError)
                    }
                } catch (error: Exception) {
                    // Any malformed or refused media reply ends High Performance, never the
                    // whole session: the Standard picture keeps working.
                    val bindError = when (error) {
                        is java.net.BindException -> HighPerformanceController.BindError.PORT_IN_USE
                        is SecurityException -> HighPerformanceController.BindError.LOCAL_NETWORK_DENIED
                        else -> null
                    }
                    failHighPerformance(error.message ?: "Media negotiation failed", bindError = bindError)
                }
            }
        } }
        display.onCursor = observer::cursor
        display.onResize = {
            if (highPerformance == null) {
                resizing = true
                mutableState.update { it.copy(inputReady = false) }
            }
            if (state.value.stage == Stage.LIVE) releaseInput()
        }
        display.onLayout = ::layoutChanged
        display.onQualityFallback = {
            mutableState.update { it.copy(adaptive = false) }
            observer.qualityFallback()
        }
        display.onStatus = { status ->
            when (status) {
                1 -> {
                    observer.sessionEndedByUser()
                    throw SessionException(Failure.ENDED)
                }
                2 -> if (visible && !stopping) observer.remotePasteboardChanged()
                5 -> mutableState.update { it.copy(remoteDisplaysAsleep = true) }
                6 -> mutableState.update { it.copy(remoteDisplaysAsleep = false) }
                9 -> setControlAllowed(true)
                10 -> setControlAllowed(false)
                17 -> if (highPerformance != null && !stopping) observer.reassertHighPerformance()
            }
        }
        val writer = launch {
            try {
                val output = connection.getOutputStream().buffered(64 * 1024)
                val send: (ByteArray) -> Unit = { bytes -> session.records.write(output, bytes) }
                val events = MacEvents(session.input, send)
                fun dispatchInput(event: Event, itemEpoch: Long) {
                    if (itemEpoch != epoch || stopping) return
                    when (event) {
                        is Event.Key -> events.key(event.symbol, event.down)
                        is Event.Pointer -> events.pointer(event)
                        is Event.Scroll -> events.scroll(event)
                        is Event.Touch -> events.touch(event)
                        is Event.Gesture -> events.gesture(event)
                        is Event.Text -> events.text(event.value) { itemEpoch == epoch && !stopping }
                        is Event.Fetch -> {
                            val timeoutJob = launch(start = CoroutineStart.LAZY) {
                                delay(10_000)
                                if (clipboardRequests.remove(event.token) != null) observer.clipboardContent(null)
                            }
                            clipboardRequests[event.token] = timeoutJob
                            send(MacClipboard.fetch(event.token))
                            timeoutJob.start()
                        }
                        is Event.Clipboard -> {
                            val message = MacClipboard.send(event.value)
                            if (itemEpoch == epoch && !stopping) send(message)
                        }
                        is Event.FileDrag -> {
                            if (itemEpoch != epoch || stopping) return
                            events.pointer(Event.Pointer(event.x, event.y, 0))
                            send(net.zzjin.luiginette.transfer.DragPasteboard.filesMessage(event.token, event.names))
                            events.pointer(Event.Pointer(event.x, event.y, 1))
                        }
                    }
                }
                fun handleItem(item: Outgoing): Boolean {
                    when (item) {
                        is Outgoing.Message -> send(item.bytes)
                        is Outgoing.File -> {
                            if (stopping || state.value.readOnly) {
                                item.sent.completeExceptionally(IOException())
                            } else try {
                                send(item.data)
                                output.flush()
                                item.sent.complete(Unit)
                            } catch (error: Exception) {
                                item.sent.completeExceptionally(IOException())
                                throw error
                            }
                        }
                        is Outgoing.Input -> {
                            try {
                                dispatchInput(item.event, item.epoch)
                            } finally {
                                synchronized(this@StandardSession) {
                                    if (inFlightInputs > 0) inFlightInputs--
                                }
                            }
                        }
                        Outgoing.Release -> events.release()
                        Outgoing.Stop -> {
                            events.release()
                            output.flush()
                            return false
                        }
                    }
                    return true
                }
                loop@ for (first in outgoing) {
                    if (!handleItem(first)) break@loop
                    // Batch-drain immediately queued items so multi-key strokes and bursts share one socket flush.
                    while (true) {
                        val next = outgoing.tryReceive().getOrNull() ?: break
                        if (!handleItem(next)) break@loop
                    }
                    val coalesced = synchronized(this@StandardSession) {
                        if (stopping) null else pendingPointerMove.also { pendingPointerMove = null }
                    }
                    if (coalesced != null) events.pointer(coalesced)
                    output.flush()
                }
            } finally {
                clipboardRequests.values.forEach { it.cancel() }
                clipboardRequests.clear()
                closeSocket()
            }
        }
        armFirstFrameTimer()
        val fallback = launch {
            delay(timing.layoutGraceMs)
            request(display.assumeLayout(session.server.width, session.server.height))
        }
        val grace = launch {
            delay(timing.inputGraceMs)
            synchronized(this@StandardSession) {
                graceElapsed = true
                refreshInput()
                flushHeldInputLocked()
            }
        }
        try {
            request(display.setup(session.server.width, session.server.height))
            while (!connection.isClosed) {
                currentCoroutineContext().ensureActive()
                display.readMessage(input, ::request, { frame ->
                    if (!stopping) {
                        observer.frame(frame)
                        if (state.value.stage != Stage.LIVE) {
                            // A buffered Standard frame is hidden while the initial High Performance
                            // attempt is still starting; it must not disarm the first-visible-frame
                            // deadline until it is actually revealed.
                            if (!awaitingInitialHighPerformance) cancelFirstFrameTimer()
                            connection.soTimeout = timing.silenceMs
                        }
                        presented(frame.generation)
                    }
                }, { type, data ->
                    val matched = MacClipboard.receiveContent(type, data, clipboardRequests.keys.toSet())
                    if (matched != null) {
                        val (token, content) = matched
                        clipboardRequests.remove(token)?.cancel()
                        if (visible && !stopping) observer.clipboardContent(content)
                    }
                })
                // HP sends layouts without Standard pixel rectangles, in either order with ports.
                if (highPerformance != null) synchronized(this@StandardSession) {
                    val currentLayout = display.layout
                    if (currentLayout != null && currentLayout !== lastHpLayout) {
                        lastHpLayout = currentLayout
                        if (currentLayout.flags and 1 != 0) {
                            hpLayoutSinceChange = true
                            reassertsWithoutVirtualLayout = 0
                            if (pendingOffer || highPerformance?.state == HighPerformanceController.State.WAITING_PORTS) {
                                displayChangeHoldUntilNanos = System.nanoTime() + timing.displayChangeHoldMs * 1_000_000L
                                sessionScope?.launch {
                                    delay(timing.displayChangeHoldMs)
                                    synchronized(this@StandardSession) { flushHeldInputLocked() }
                                }
                            }
                        } else if (reassertsWithoutVirtualLayout < 1 && !stopping) {
                            reassertsWithoutVirtualLayout++
                            observer.reassertHighPerformance()
                        }
                    }
                    tryOffer(hpLayoutSinceChange)
                }
            }
            if (!stopping) throw SessionException(failure.get() ?: Failure.NETWORK)
        } finally {
            cancelFirstFrameTimer()
            fallback.cancel()
            grace.cancel()
            writer.cancel()
            closeSocket()
        }
    }

    @Synchronized private fun presented(generation: Long) {
        if (generation != layoutGeneration) {
            layoutGeneration = generation
            resizing = false
            val layout = requireNotNull(display.layout)
            val curtain = Curtain.state(layout.flags)
            mutableState.update { current ->
                val isVirtual = layout.flags and 1 != 0
                val ids = if (!isVirtual && layout.selection == null) layout.screens.map { screen -> screen.id } else current.displays
                val selected = if (!isVirtual) layout.selection else current.selected
                val touch = touchAllowed(layout, current.canControl)
                val unavailable = Curtain.unavailableReason(layout.flags, current.readOnly, current.highPerformance)
                current.copy(
                    stage = if (awaitingInitialHighPerformance) current.stage else Stage.LIVE,
                    generation = generation, displays = ids, selected = selected,
                    canTouch = touch, curtain = curtain, curtainUnavailable = unavailable,
                )
            }
        }
        if (!awaitingInitialHighPerformance) {
            if (state.value.stage != Stage.LIVE) mutableState.update { it.copy(stage = Stage.LIVE) }
            // The saved quality choice takes effect with the first usable Standard layout.
            applyInitialAdaptive()
        }
        refreshInput()
    }

    @Synchronized private fun applyInitialAdaptive() {
        if (initialAdaptive && !adaptiveApplied && !awaitingInitialHighPerformance) {
            adaptiveApplied = true
            mutableState.update { it.copy(adaptive = true) }
            request(display.quality(true))
        }
    }

    /** True once a display layout has arrived from the Mac (used for physical-display requests). */
    fun hasLayout(): Boolean = display.layout != null

    /** The first High Performance picture satisfies the first-frame deadline too. */
    private fun cancelFirstFrameTimer() {
        firstFrameTimer?.cancel()
        firstFrameTimer = null
    }

    /**
     * Arms the deadline for the first visible picture. If the initial High Performance attempt
     * reaches it without publishing a picture, the attempt fails through the normal High
     * Performance path (automatic mode falls back to Standard, explicit mode reports why)
     * instead of ending the whole connection with a generic timeout.
     */
    private fun armFirstFrameTimer() {
        val scope = sessionScope ?: return
        firstFrameTimer?.cancel()
        firstFrameTimer = scope.launch {
            delay(timing.firstFrameMs.toLong())
            var standardFallback = false
            val outcome = synchronized(this@StandardSession) {
                when {
                    stopping || state.value.stage == Stage.LIVE -> 0
                    awaitingInitialHighPerformance && highPerformance != null -> {
                        val automatic = observer.modePreference() == ModePreference.AUTOMATIC
                        observer.notice(
                            "High Performance produced no visible picture within ${timing.firstFrameMs} ms; " +
                                if (automatic) "falling back to Standard" else "failing High Performance",
                        )
                        failHighPerformance("High Performance produced no first picture in time")
                        standardFallback = automatic
                        1
                    }
                    else -> 2
                }
            }
            when {
                outcome == 2 -> abort(Failure.TIMEOUT)
                standardFallback && state.value.stage != Stage.LIVE -> armFirstFrameTimer()
            }
        }
    }

    /**
     * Abandons a pending initial High Performance attempt and lets the Standard stream become
     * visible. Used when automatic mode falls back, or when no pane measurement ever arrived.
     */
    @Synchronized fun showStandard() {
        if (!awaitingInitialHighPerformance) return
        awaitingInitialHighPerformance = false
        if (state.value.stage == Stage.STARTING_MEDIA) {
            mutableState.update { it.copy(stage = Stage.PREPARING) }
        }
        if (state.value.generation > 0) {
            mutableState.update { it.copy(stage = Stage.LIVE) }
            cancelFirstFrameTimer()
        }
        applyInitialAdaptive()
        refreshInput()
    }

    private fun phase(stage: Stage) = mutableState.update { it.copy(stage = stage) }

    /**
     * Keeps the derived touch capability current even when a layout is the last thing the
     * control stream delivers, as in High Performance where pictures travel over media legs
     * and never complete a Standard framebuffer.
     */
    @Synchronized private fun layoutChanged(layout: DesktopLayout) {
        if (stopping) return
        val current = state.value
        val touch = touchAllowed(layout, current.canControl)
        if (touch == current.canTouch) return
        mutableState.update { it.copy(canTouch = touch) }
    }

    /** Whether touch can be forwarded natively for [layout] when the viewer has control permission. */
    private fun touchAllowed(layout: DesktopLayout, canControl: Boolean): Boolean =
        canControl && acceptsTouch && layout.flags and Curtain.FLAG_ON_CONSOLE != 0

    /**
     * Applies the Mac's capability word (status 9/10). A computer configured read-only or a server
     * that only offers observation can never gain control. Switching into OBSERVE alone only makes
     * [SessionState.readOnly] true; it leaves [SessionState.canControl] available for switching back.
     */
    @Synchronized private fun setControlAllowed(allowed: Boolean) {
        val canControl = allowed && !observe && !serverObserveOnly
        val current = state.value
        val readOnly = !canControl || current.controlMode == ControlMode.OBSERVE
        if (canControl == current.canControl && readOnly == current.readOnly) return
        if (readOnly) releaseInput()
        val layout = display.layout
        val flags = layout?.flags ?: 0
        mutableState.update {
            it.copy(
                canControl = canControl,
                readOnly = readOnly,
                canTouch = layout != null && touchAllowed(layout, canControl),
                curtainUnavailable = Curtain.unavailableReason(flags, readOnly, it.highPerformance),
            )
        }
        refreshInput()
    }

    private fun refreshInput() = mutableState.update {
        it.copy(inputReady = visible && graceElapsed && it.stage == Stage.LIVE && !it.readOnly && !stopping && !resizing)
    }

    private fun request(message: ByteArray) {
        if (message.isNotEmpty()) enqueue(Outgoing.Message(message))
    }

    private fun enqueue(item: Outgoing) {
        if (!stopping && outgoing.trySend(item).isFailure) abort(Failure.OVERLOAD)
    }

    private fun isInputHeldLocked(): Boolean =
        !graceElapsed || System.nanoTime() < displayChangeHoldUntilNanos

    private fun flushHeldInputLocked() {
        if (stopping || !visible || state.value.readOnly || isInputHeldLocked()) return
        while (heldInput.isNotEmpty()) {
            val event = heldInput.removeFirst()
            if (event is Event.Pointer) lastSubmittedButtons = event.mask
            inFlightInputs++
            if (outgoing.trySend(Outgoing.Input(event, epoch)).isFailure) {
                inFlightInputs--
                abort(Failure.OVERLOAD)
                return
            }
        }
    }

    @Synchronized private fun submit(event: Event) {
        if (stopping) return
        val current = state.value
        if (current.inputReady) {
            if (isInputHeldLocked()) {
                if (heldInput.size < 256) heldInput.addLast(event)
                return
            }
            val pureMove = event is Event.Pointer && event.mask == 0 && lastSubmittedButtons == 0
            if (!pureMove) {
                restingPointer = null
                // A waiting coalesced move goes out ahead of presses, releases, keys, scrolls and gestures.
                val waitingMove = pendingPointerMove
                if (waitingMove != null) {
                    pendingPointerMove = null
                    inFlightInputs++
                    if (outgoing.trySend(Outgoing.Input(waitingMove, epoch)).isFailure) {
                        inFlightInputs--
                    }
                }
            }
            if (event is Event.Pointer) {
                lastSubmittedButtons = event.mask
            }
            if (pureMove && inFlightInputs >= COALESCE_IN_FLIGHT_LIMIT) {
                // Coalesce unpressed pointer moves while the writer is busy so stale moves never pile up ahead of keys.
                pendingPointerMove = event
                armPointerNudgeLocked(event)
                return
            }
            inFlightInputs++
            if (outgoing.trySend(Outgoing.Input(event, epoch)).isFailure) {
                inFlightInputs--
                if (event is Event.Pointer && event.mask == 0) {
                    pendingPointerMove = event
                } else {
                    abort(Failure.OVERLOAD)
                }
            } else if (pureMove) {
                armPointerNudgeLocked(event)
            }
        } else if (visible && current.stage == Stage.LIVE && !current.readOnly && isInputHeldLocked()) {
            // Match Swift: hold input made during login settling or display changes and replay it in order.
            if (heldInput.size < 256) heldInput.addLast(event)
        }
    }

    private fun computeNudgeTarget(last: Event.Pointer): Event.Pointer? {
        val layout = display.layout ?: return null
        val screen = layout.screens.firstOrNull {
            last.x in it.pixels.left until it.pixels.right && last.y in it.pixels.top until it.pixels.bottom
        }
        val step = maxOf(1, kotlin.math.round(screen?.density ?: 1.0).toInt())
        val left = screen?.pixels?.left ?: 0
        val right = screen?.pixels?.right ?: layout.width
        val top = screen?.pixels?.top ?: 0
        val bottom = screen?.pixels?.bottom ?: layout.height
        if (right - left > 2 && last.x in (left + 1) until (right - 1)) {
            when {
                last.x + step < right - 1 -> return Event.Pointer(last.x + step, last.y, 0)
                last.x - step > left -> return Event.Pointer(last.x - step, last.y, 0)
            }
        }
        if (bottom - top > 2 && last.y in (top + 1) until (bottom - 1)) {
            when {
                last.y + step < bottom - 1 -> return Event.Pointer(last.x, last.y + step, 0)
                last.y - step > top -> return Event.Pointer(last.x, last.y - step, 0)
            }
        }
        return null
    }

    /** Single reusable resting-pointer nudge worker, mirroring Swift ARDSessionCore.schedulePointerNudge. */
    private fun armPointerNudgeLocked(last: Event.Pointer) {
        val delayMs = timing.pointerNudgeDelayMs
        if (delayMs <= 0L) return
        val scope = sessionScope ?: return
        if (computeNudgeTarget(last) == null) {
            restingPointer = null
            return
        }
        restingPointer = last
        restingMovedAtNanos = System.nanoTime()
        if (pointerNudgeJob?.isActive == true) return
        val delayNanos = delayMs * 1_000_000L
        pointerNudgeJob = scope.launch {
            while (true) {
                val waitMs = synchronized(this@StandardSession) {
                    val rest = restingPointer
                    if (rest == null || stopping || !visible || state.value.readOnly) {
                        restingPointer = null
                        pointerNudgeJob = null
                        return@launch
                    }
                    val remainingNanos = (restingMovedAtNanos + delayNanos) - System.nanoTime()
                    when {
                        remainingNanos > 0L -> (remainingNanos + 999_999L) / 1_000_000L
                        pendingPointerMove != null || inFlightInputs >= COALESCE_IN_FLIGHT_LIMIT -> delayMs
                        else -> {
                            restingPointer = null
                            pointerNudgeJob = null
                            if (!isInputHeldLocked() && lastSubmittedButtons == 0) {
                                val nudge = computeNudgeTarget(rest)
                                if (nudge != null) {
                                    val capturedEpoch = epoch
                                    inFlightInputs++
                                    if (outgoing.trySend(Outgoing.Input(nudge, capturedEpoch)).isFailure) {
                                        inFlightInputs--
                                    } else {
                                        inFlightInputs++
                                        if (outgoing.trySend(Outgoing.Input(rest, capturedEpoch)).isFailure) {
                                            inFlightInputs--
                                        }
                                    }
                                }
                            }
                            return@launch
                        }
                    }
                }
                delay(waitMs.coerceAtLeast(1L))
            }
        }
    }

    fun quality(adaptive: Boolean) {
        if (state.value.stage != Stage.LIVE || stopping) return
        mutableState.update { it.copy(adaptive = adaptive) }
        request(display.quality(adaptive))
    }

    /**
     * Asks the Mac for observe/control/exclusive. Switching to observe first releases held
     * input, like the reference. A server that refused control keeps [SessionState.readOnly];
     * only a session with [SessionState.canControl] may leave observe for control/exclusive.
     */
    fun setControlMode(mode: ControlMode) {
        if (state.value.stage != Stage.LIVE || stopping) return
        if (mode != ControlMode.OBSERVE && !state.value.canControl) return
        if (mode == ControlMode.OBSERVE) releaseInput()
        request(mode.message())
        val flags = display.layout?.flags ?: 0
        mutableState.update {
            val readOnly = !it.canControl || mode == ControlMode.OBSERVE
            it.copy(
                controlMode = mode,
                readOnly = readOnly,
                curtainUnavailable = Curtain.unavailableReason(flags, readOnly, it.highPerformance),
            )
        }
        refreshInput()
    }

    /** Raises/lowers the Mac's curtain. The Mac never acknowledges; layouts report the result. */
    fun setCurtained(curtained: Boolean, note: String = "") {
        if (state.value.stage != Stage.LIVE || stopping) return
        request(Curtain.message(curtained, note))
    }

    /** Virtual-display sizing bounds derived from this session's negotiated server capabilities. */
    fun displayLimits(): DisplayLimits {
        val current = state.value
        val maxDisplays = if (current.canHighPerformance) current.maxVirtualDisplays else 0
        return DisplayLimits(maximumVirtualDisplays = maxDisplays)
    }

    fun selectDisplay(id: Int?) {
        val current = state.value
        if (current.stage != Stage.LIVE || current.highPerformance || stopping ||
            id == current.selected || id != null && id !in current.displays
        ) return
        releaseInput()
        request(display.selectDisplay(id))
    }

    /**
     * Returns virtual-display requests matching the Mac's physical screens (main first, left-to-right),
     * mirroring Swift `ARDEngine.requests(matching:limit:)`.
     */
    fun physicalDisplayRequests(limit: Int = 2, hdr: Boolean = false): List<MediaNegotiation.DisplayRequest> {
        val layout = display.layout ?: return emptyList()
        val serverMax = state.value.maxVirtualDisplays
            .let { if (it > 0) it else MediaNegotiation.MAX_DISPLAY_COUNT }
            .coerceIn(1, MediaNegotiation.MAX_DISPLAY_COUNT)
        val cap = limit.coerceIn(1, serverMax)
        val physical = layout.screens
            .filter { it.flags and 4 == 0 } // Skip another viewer's dynamic virtual displays.
            .sortedWith(compareByDescending<DesktopScreen> { it.main }.thenBy { it.points.left }.thenBy { it.points.top })
            .take(cap)
        return physical.map { screen ->
            val scale = if (screen.density >= 1.5 &&
                screen.points.width * 2 <= MediaNegotiation.MAX_PIXEL_WIDTH &&
                screen.points.height * 2 <= MediaNegotiation.MAX_PIXEL_HEIGHT
            ) 2 else 1
            MediaNegotiation.DisplayRequest(screen.points.width, screen.points.height, scale, hdr = hdr)
        }
    }

    /**
     * Starts control negotiation after Standard has produced a usable layout. [codec]/[hdr]
     * are the device-probed preference from the app layer; [legs] is 1 or 2.
     */
    @Synchronized fun startHighPerformance(
        windowWidth: Int,
        windowHeight: Int,
        scale: Int = 1,
        codec: net.zzjin.luiginette.media.MediaVideoCodec = net.zzjin.luiginette.media.MediaVideoCodec.H264,
        hdr: Boolean = false,
        legs: Int = 1,
        audio: Boolean = true,
        bandwidthProfile: Int = 7,
        dynamic: Boolean = true,
        explicitRequests: List<MediaNegotiation.DisplayRequest>? = null,
        opening: Boolean = false,
    ): Boolean {
        val initial = state.value.stage == Stage.PREPARING || state.value.stage == Stage.STARTING_MEDIA
        if ((state.value.stage != Stage.LIVE && !initial) || stopping || highPerformance != null) return false
        if (!awaitingInitialHighPerformance && initial) return false
        if (!state.value.canHighPerformance) return false
        val maxLegs = state.value.maxVirtualDisplays.coerceIn(1, MediaNegotiation.MAX_DISPLAY_COUNT)
        val requests = when {
            // The opening mode every Mac makes: fixed 1920 × 1080 pt @2x (3840 × 2160 px), SDR,
            // independent of the constrained profile's 16-point alignment.
            opening -> List(legs.coerceIn(1, maxLegs)) {
                MediaNegotiation.DisplayRequest(1920, 1080, scale = 2)
            }
            !explicitRequests.isNullOrEmpty() -> explicitRequests.take(maxLegs).map { req ->
                MediaNegotiation.fitRequest(req.copy(hdr = req.hdr && codec == MediaVideoCodec.HEVC), bandwidthProfile)
            }
            else -> {
                val legCount = legs.coerceIn(1, maxLegs)
                if (windowWidth <= 0 || windowHeight <= 0 || scale !in 1..2) return false
                val wanted = MediaNegotiation.fitRequest(
                    MediaNegotiation.DisplayRequest(windowWidth, windowHeight, scale, hdr = hdr && codec == MediaVideoCodec.HEVC),
                    bandwidthProfile,
                )
                List(legCount) { wanted }
            }
        }
        val legCount = requests.size
        hpLegs = legCount
        decodedLegs = 0
        hpTargetSizes = requests.map { it.width * it.scale to it.height * it.scale }
        val configuration = MediaNegotiation.setDisplayConfiguration(
            requests,
            dynamic = if (opening) false else dynamic,
        )
        displayChangeHoldUntilNanos = System.nanoTime() + timing.displayChangeHoldMs * 1_000_000L
        sessionScope?.launch {
            delay(timing.displayChangeHoldMs)
            synchronized(this@StandardSession) { flushHeldInputLocked() }
        }
        val controller = HighPerformanceController(
            send = ::request,
            remoteAddress = socket?.inetAddress,
            codec = codec,
            bandwidthProfile = bandwidthProfile,
            hdr = requests.any { it.hdr },
            legs = legCount,
            audio = audio,
            onPicture = { picture ->
                observer.mediaPicture(picture)
            },
            onSecondPicture = { picture ->
                observer.mediaSecondPicture(picture)
            },
            onLoss = {},
            onDimensions = { width, height ->
                mutableState.update { it.copy(mediaWidth = width, mediaHeight = height) }
                observer.mediaDimensions(width, height)
            },
            onSecondDimensions = { width, height ->
                mutableState.update { it.copy(secondMediaWidth = width, secondMediaHeight = height) }
                observer.mediaSecondDimensions(width, height)
            },
            onAudio = observer::mediaAudio,
            onLegStatistics = { leg, stats ->
                mutableState.update {
                    if (leg == 0) it.copy(statistics = stats) else it.copy(secondStatistics = stats)
                }
            },
        )
        highPerformance = controller
        display.highPerformance = true
        pendingOffer = false
        hpLayoutSinceChange = false
        loggedPictureSizeMismatch = false
        lastHpLayout = display.layout
        reassertsWithoutVirtualLayout = 0
        mutableState.update {
            it.copy(
                stage = if (initial) Stage.STARTING_MEDIA else it.stage,
                highPerformance = true,
                mediaState = HighPerformanceController.State.WAITING_PORTS,
                mediaError = null,
                mediaFailure = null,
                mediaBindError = null,
                mediaWidth = 0,
                mediaHeight = 0,
                secondMediaWidth = 0,
                secondMediaHeight = 0,
                statistics = null,
                secondStatistics = null,
                curtainUnavailable = Curtain.UnavailableReason.REQUIRES_STANDARD,
            )
        }
        controller.start(configuration)
        observer.mediaState(HighPerformanceController.State.WAITING_PORTS)
        return true
    }

    private fun tryOffer(force: Boolean) {
        try {
            sendPendingOffer(force || hpLayoutSinceChange)
        } catch (error: Exception) {
            val bindError = when (error) {
                is java.net.BindException -> HighPerformanceController.BindError.PORT_IN_USE
                is SecurityException -> HighPerformanceController.BindError.LOCAL_NETWORK_DENIED
                else -> null
            }
            failHighPerformance(error.message ?: "Media negotiation failed", bindError = bindError)
        }
    }

    /** After the grace period accept a substituted size, never a physical desktop. */
    private fun sendPendingOffer(force: Boolean): Boolean {
        val controller = highPerformance ?: return false
        if (!pendingOffer) return false
        val layout = display.layout ?: return false
        if (layout.flags and 1 == 0 || layout.screens.size != hpLegs) return false
        if (!force && !hpLayoutSinceChange && !layoutMatches(layout)) return false
        val screens = orderedScreens(layout)
        val sizes = screens.map { it.pixels.width to it.pixels.height }
        mutableState.update { it.copy(mediaLeft = screens.first().pixels.left, mediaTop = screens.first().pixels.top,
            secondMediaLeft = screens.getOrNull(1)?.pixels?.left ?: 0, secondMediaTop = screens.getOrNull(1)?.pixels?.top ?: 0) }
        if (!controller.sendOffer(sizes)) return false
        pendingOffer = false
        offerTimer?.cancel()
        offerTimer = null
        resizing = false
        refreshInput()
        mutableState.update { it.copy(mediaState = HighPerformanceController.State.OFFER_SENT) }
        return true
    }

    /** Whether the layout shows exactly [hpLegs] displays of the expected pixel sizes. */
    private fun layoutMatches(layout: DesktopLayout): Boolean {
        val sizes = orderedScreens(layout).map { it.pixels.width to it.pixels.height }
        if (sizes.size != hpLegs || hpTargetSizes.isEmpty()) return false
        return sizes.zip(hpTargetSizes).all { (made, wanted) ->
            kotlin.math.abs(made.first - wanted.first) <= 2 && kotlin.math.abs(made.second - wanted.second) <= 2
        }
    }

    /** Each display's pixel size, main first, as the Mac's layout reports it. */
    private fun orderedScreens(layout: DesktopLayout) = layout.screens
        .sortedWith(compareByDescending<DesktopScreen> { it.main }.thenBy { it.points.top }.thenBy { it.points.left })

    fun mediaAnswered() = highPerformance?.state == HighPerformanceController.State.STARTED

    /** True while an offer is out and the Mac has not answered it yet. */
    fun mediaOfferOutstanding(): Boolean =
        highPerformance?.state == HighPerformanceController.State.OFFER_SENT

    /** True while the Mac's layout/ports or its answer to the offer is still pending. */
    fun mediaNegotiationOutstanding(): Boolean =
        highPerformance?.state.let {
            it == HighPerformanceController.State.WAITING_PORTS ||
                it == HighPerformanceController.State.OFFER_SENT
        }

    fun offersHdr(leg: Int) = highPerformance?.ports?.hdr?.getOrNull(leg) == true

    @Synchronized fun decoded(leg: Int, picture: MediaPicture, width: Int = 0, height: Int = 0) {
        val controller = highPerformance ?: return
        val pipeline = if (leg == 0) controller.pipeline else controller.secondPipeline
        if (pipeline == null || stopping) return
        val current = state.value
        val expectedWidth = if (leg == 0) current.mediaWidth else current.secondMediaWidth
        val expectedHeight = if (leg == 0) current.mediaHeight else current.secondMediaHeight
        if (width > 0 && height > 0 && expectedWidth > 0 && expectedHeight > 0 &&
            (width != expectedWidth || height != expectedHeight) && !loggedPictureSizeMismatch
        ) {
            loggedPictureSizeMismatch = true
            observer.notice(
                "leg $leg decoded picture ${width}x${height} differs from layout " +
                    "${expectedWidth}x${expectedHeight}; publishing it anyway",
            )
        }
        pipeline.decoded(picture)
        decodedLegs = decodedLegs or (1 shl leg)
        publishIfReady(controller)
    }

    fun decoderLost(leg: Int) {
        val controller = highPerformance ?: return
        (if (leg == 0) controller.pipeline else controller.secondPipeline)?.decoderLost()
    }

    private fun publishIfReady(controller: HighPerformanceController) {
        if (controller.state != HighPerformanceController.State.STARTED || decodedLegs != (1 shl hpLegs) - 1 ||
            state.value.mediaState == HighPerformanceController.State.STARTED) return
        val initial = awaitingInitialHighPerformance
        cancelFirstFrameTimer()
        if (initial) awaitingInitialHighPerformance = false
        mutableState.update {
            it.copy(
                mediaState = HighPerformanceController.State.STARTED,
                stage = if (initial && it.stage != Stage.LIVE) Stage.LIVE else it.stage,
            )
        }
        refreshInput()
        observer.mediaState(HighPerformanceController.State.STARTED)
    }

    private fun failHighPerformance(
        reason: String,
        mediaFailure: net.zzjin.luiginette.media.MediaFailure? = null,
        bindError: HighPerformanceController.BindError? = null,
    ) {
        highPerformance?.close()
        highPerformance = null
        display.highPerformance = false
        resizing = false
        pendingOffer = false
        hpLayoutSinceChange = false
        lastHpLayout = null
        offerTimer?.cancel()
        offerTimer = null
        val flags = display.layout?.flags ?: 0
        mutableState.update {
            it.copy(
                highPerformance = false,
                mediaState = HighPerformanceController.State.FAILED,
                mediaError = reason,
                mediaFailure = mediaFailure,
                mediaBindError = bindError,
                statistics = null,
                secondStatistics = null,
                curtainUnavailable = Curtain.unavailableReason(flags, it.readOnly, highPerformance = false),
            )
        }
        refreshInput()
        observer.mediaState(HighPerformanceController.State.FAILED)
    }

    @Synchronized fun stopHighPerformance(restoreStandard: Boolean = true) {
        val restore = restoreStandard && (highPerformance != null || state.value.mediaState == HighPerformanceController.State.FAILED)
        highPerformance?.close()
        highPerformance = null
        display.highPerformance = false
        resizing = false
        pendingOffer = false
        hpLayoutSinceChange = false
        lastHpLayout = null
        offerTimer?.cancel()
        offerTimer = null
        if (restore && !stopping) request(display.quality(state.value.adaptive))
        observer.mediaSurfaceReady(false)
        val flags = display.layout?.flags ?: 0
        mutableState.update {
            it.copy(
                highPerformance = false,
                mediaState = HighPerformanceController.State.CLOSED,
                mediaFailure = null,
                mediaBindError = null,
                secondMediaWidth = 0,
                secondMediaHeight = 0,
                statistics = null,
                secondStatistics = null,
                curtainUnavailable = Curtain.unavailableReason(flags, it.readOnly, highPerformance = false),
            )
        }
        refreshInput()
        observer.mediaState(HighPerformanceController.State.CLOSED)
    }

    suspend fun upload(plan: net.zzjin.luiginette.transfer.UploadPlan, progress: (Long) -> Unit,
                       directory: String = "~/Downloads"): Receipt = withContext(Dispatchers.IO) {
        if (!state.value.inputReady || !state.value.canUpload || state.value.readOnly || stopping) throw IOException()
        files.send(plan, progress, directory)
    }

    suspend fun upload(
        name: String,
        size: Long,
        source: InputStream,
        progress: (Long) -> Unit,
        directory: String = "~/Downloads",
    ): Receipt =
        withContext(Dispatchers.IO) {
            if (!state.value.inputReady || !state.value.canUpload || state.value.readOnly || stopping) throw IOException()
            files.send(name, size, source, progress, directory)
        }

    /** Downloads the Mac file or folder at [path] into a staging tree under [stagingRoot]. */
    suspend fun download(path: String, stagingRoot: java.io.File, progress: (Double) -> Unit = {}): java.io.File =
        withContext(Dispatchers.IO) {
            if (!state.value.inputReady || !state.value.canUpload || state.value.readOnly || stopping) {
                throw IOException()
            }
            files.download(path, stagingRoot, progress)
        }

    /** Takes over a drag of files on the Mac: its button comes up and nothing is dropped. */
    fun takeRemoteDrag() {
        if (state.value.stage != Stage.LIVE || stopping) return
        request(net.zzjin.luiginette.transfer.DragPasteboard.endMessage())
    }

    /**
     * Drags this device's files (bare [names]) over the Mac display at pixel ([x], [y]) and
     * lets go there. Returns the Mac folder that accepted them, or null when nothing did.
     */
    suspend fun dragFilesIn(names: List<String>, x: Int, y: Int): String? {
        if (!state.value.inputReady || state.value.readOnly || stopping) return null
        val token = (2..Int.MAX_VALUE).random()
        val deferred = CompletableDeferred<String>()
        dropAnswer.set(token to deferred)
        submit(Event.FileDrag(names, token, x, y))
        val accepted = try {
            kotlinx.coroutines.withTimeoutOrNull(3_000) { deferred.await() }
        } catch (_: kotlinx.coroutines.CancellationException) {
            null
        } finally {
            dropAnswer.compareAndSet(token to deferred, null)
        }
        if (accepted == null) {
            // Nothing accepted the drop: tell the Mac the drag is over, then release the button.
            request(net.zzjin.luiginette.transfer.DragPasteboard.endMessage())
            releaseInput()
        }
        return accepted
    }

    @Synchronized fun touch(fingers: List<Finger>) {
        val layout = display.layout ?: return
        if (!state.value.canTouch || fingers.size !in 1..5 || layout.flags and Curtain.FLAG_ON_CONSOLE == 0) return
        // Desktop coordinates from the view are resolved to the Mac display under the first
        // finger, then scaled against that display's own pixel size, as Swift's TouchEvent does.
        val anchor = fingers.first()
        val screen = layout.screens.firstOrNull { screen ->
            anchor.x >= screen.pixels.left && anchor.x < screen.pixels.right &&
                anchor.y >= screen.pixels.top && anchor.y < screen.pixels.bottom
        } ?: layout.screens.singleOrNull() ?: return
        val contacts = fingers
            .sortedBy { it.id }
            .map { Finger(it.id, it.x - screen.pixels.left, it.y - screen.pixels.top, it.down) }
        submit(Event.Touch(Digitizer(screen.id, screen.pixels.width, screen.pixels.height), contacts))
    }

    fun key(keysym: Int, down: Boolean) = submit(Event.Key(keysym, down))
    fun pointer(x: Int, y: Int, mask: Int) {
        val layout = display.layout ?: return
        if (x in 0 until layout.width && y in 0 until layout.height) submit(Event.Pointer(x, y, mask))
    }

    /** Sends a smooth or discrete scroll wheel event with optional phase/momentum flags. */
    fun scroll(
        x: Int,
        y: Int,
        deltaX: Int,
        deltaY: Int,
        phase: Int = 0,
        momentumPhase: Int = 0,
        flags: Int = MacEvents.SCROLL_FLAG_CONTINUOUS,
    ) {
        val layout = display.layout ?: return
        if (x in 0 until layout.width && y in 0 until layout.height) {
            submit(Event.Scroll(x, y, deltaX, deltaY, phase, momentumPhase, flags))
        }
    }

    /** Sends an Apple event2 gesture in framebuffer coordinates. */
    fun gesture(kind: Int, x: Int, y: Int, value: Double = 0.0, phase: Long = 0, mask: Long = 4) {
        val layout = display.layout ?: return
        if (kind in 1..8 && x in 0 until layout.width && y in 0 until layout.height) {
            submit(Event.Gesture(kind, x, y, value, phase, mask))
        }
    }

    fun text(text: String) {
        if (text.length <= 4096) submit(Event.Text(text))
    }
    fun sendClipboard(text: String) = sendClipboard(ClipboardContent(text))
    fun sendClipboard(content: ClipboardContent) {
        if (MacClipboard.canSend(content)) submit(Event.Clipboard(content))
    }

    @Synchronized fun fetchClipboard() {
        if (!state.value.inputReady || stopping) return
        val token = nextToken++
        if (nextToken <= 0) nextToken = 1
        submit(Event.Fetch(token))
    }

    /** Losing focus invalidates queued input, then releases only keys/buttons already transmitted. */
    @Synchronized fun releaseInput() {
        epoch++
        restingPointer = null
        pointerNudgeJob?.cancel()
        pointerNudgeJob = null
        heldInput.clear()
        pendingPointerMove = null
        lastSubmittedButtons = 0
        clipboardRequests.values.forEach { it.cancel() }
        clipboardRequests.clear()
        enqueue(Outgoing.Release)
    }

    fun setVisible(value: Boolean) {
        synchronized(this) {
            if (visible == value || stopping) return
            visible = value
            if (!value) releaseInput()
            refreshInput()
            if (value) flushHeldInputLocked()
        }
        // Display callbacks may already hold the decoder's monitor when they invalidate input.
        request(if (value) display.resume() else display.pause())
    }

    /** Returns immediately. The caller bounds the drain time before cancelling the owning job. */
    @Synchronized fun disconnect() {
        if (stopping) return
        stopping = true
        epoch++
        restingPointer = null
        pointerNudgeJob?.cancel()
        pointerNudgeJob = null
        heldInput.clear()
        pendingPointerMove = null
        lastSubmittedButtons = 0
        refreshInput()
        if (state.value.stage != Stage.LIVE || outgoing.trySend(Outgoing.Stop).isFailure) closeSocket()
    }

    private fun abort(reason: Failure) {
        failure.compareAndSet(null, reason)
        closeSocket()
    }

    private fun closeSocket() {
        try { socket?.close() } catch (_: IOException) { /* The connection is terminal. */ }
    }

    private companion object {
        const val COALESCE_IN_FLIGHT_LIMIT = 4
    }
}
