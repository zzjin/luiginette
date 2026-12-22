// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Android adaptation of Marionette's ARDSessionCore and ARDEngine session lifecycle.

package dev.luiginette.session

import dev.luiginette.clipboard.MacClipboard
import dev.luiginette.display.CursorState
import dev.luiginette.display.DesktopLayout
import dev.luiginette.display.DesktopScreen
import dev.luiginette.media.MediaPicture
import dev.luiginette.clipboard.ClipboardContent
import dev.luiginette.media.MediaNegotiation
import dev.luiginette.media.MediaVideoCodec
import dev.luiginette.display.DesktopFrame
import dev.luiginette.transfer.Receipt
import java.io.InputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import dev.luiginette.display.DisplayTooLargeException
import dev.luiginette.display.StandardDisplay
import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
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
    /** Borrowed pixels; copy synchronously before returning. */
    fun frame(frame: DesktopFrame)
    fun clipboard(text: String?) {}
    fun clipboardContent(content: ClipboardContent?) = clipboard(content?.text)
    fun cursor(state: CursorState) {}
    fun qualityFallback() {}
    fun mediaState(state: HighPerformanceController.State) {}
    /** A drag of files on the Mac changed; an empty list means it ended. */
    fun remoteDrag(files: List<String>, previewPng: ByteArray?) {}
    fun mediaPicture(picture: dev.luiginette.media.MediaPicture) {}
    fun mediaSecondPicture(picture: dev.luiginette.media.MediaPicture) {}
    fun mediaDimensions(width: Int, height: Int) {}
    fun mediaSecondDimensions(width: Int, height: Int) {}
    fun mediaAudio(packet: dev.luiginette.media.AacEldPacket) {}
    fun mediaSurfaceReady(ready: Boolean) {}
}

enum class Stage { CONNECTING, VERIFYING, WAITING_PERMISSION, ENCRYPTING, PREPARING, LIVE }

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
    /** Curtain state as the latest Mac layout reports it; null before the first layout. */
    val curtain: Curtain.State? = null,
    /** Latest one-second High Performance figures; null outside HP media. */
    val statistics: dev.luiginette.media.MediaStatistics? = null,
    /** Why the last High Performance negotiation failed, for the session details. */
    val mediaError: String? = null,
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
    private val clipboardRequest = AtomicInteger(0)
    private val dropAnswer = AtomicReference<Pair<Int, CompletableDeferred<String>>?>()
    private var nextToken = 1
    @Volatile private var socket: Socket? = null
    @Volatile private var epoch = 0L
    @Volatile private var stopping = false
    @Volatile private var visible = true
    private var graceElapsed = false
    private var layoutGeneration = 0L
    private var acceptsTouch = false
    @Volatile private var highPerformance: HighPerformanceController? = null
    private var decodedLegs = 0
    private var pendingOffer = false
    private var offerTimer: Job? = null
    private var hpLegs = 1
    private var hpTargetSizes: List<Pair<Int, Int>> = emptyList()
    @Volatile private var resizing = false
    @Volatile private var serverObserveOnly = false
    private var adaptiveApplied = false

    /** Call once. Both the network-bound socket and DNS lookup are supplied by the platform. */
    suspend fun run(connection: Socket, address: () -> InetSocketAddress) = withContext(Dispatchers.IO) {
        check(started.compareAndSet(false, true))
        socket = connection
        try {
            coroutineScope {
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
            val reason = failure.get() ?: when (e) {
                is SessionException -> e.reason
                is CancellationException -> throw e
                is SocketTimeoutException -> Failure.TIMEOUT
                is SecurityException -> Failure.LOCAL_PERMISSION
                is IOException -> Failure.NETWORK
                is DisplayTooLargeException -> Failure.DISPLAY_TOO_LARGE
                else -> Failure.PROTOCOL
            }
            if (!stopping) throw SessionException(reason)
        } finally {
            stopping = true
            closeSocket()
            socket = null
            highPerformance?.close()
            highPerformance = null
            files.close()
            outgoing.cancel()
            clipboardRequest.set(0)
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
            handshake.greet()
            timer.cancel()
            observer.login().use { login ->
                timer = deadline()
                phase(Stage.VERIFYING)
                val wrap = handshake.authenticate(login)
                try {
                    val server = handshake.initialise()
                    if (server.flags and 4 != 0) {
                        val offered = Opening.choices(wire)
                        timer.cancel()
                        val answer = observer.choose(offered)
                        require(answer in offered)
                        phase(Stage.WAITING_PERMISSION)
                        // The Mac waits indefinitely for an answer to an explicit sharing request.
                        if (answer == Choice.ASK) connection.soTimeout = 0 else timer = deadline()
                        handshake.select(answer, wrap, login)
                        connection.soTimeout = timing.handshakeMs
                        if (answer == Choice.ASK) timer = deadline()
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
        mutableState.value = SessionState(
            Stage.PREPARING,
            session.readOnly,
            canUpload = session.server.accepts(0x22),
            canHighPerformance = session.server.accepts(0x1c) && session.server.accepts(0x1d),
        )
        acceptsTouch = session.server.accepts(0x26)
        serverObserveOnly = session.server.observeOnly
        display.onTransfer = files::receive
        display.onDragPasteboard = { _, uncompressed, compressed ->
            try {
                val offer = dev.luiginette.transfer.DragPasteboard.parse(uncompressed, compressed)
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
                            if (!sendPendingOffer(force = false)) {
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
                        is HighPerformanceController.Outcome.Failed -> failHighPerformance(outcome.reason)
                    }
                } catch (error: Exception) {
                    // Any malformed or refused media reply ends High Performance, never the
                    // whole session: the Standard picture keeps working.
                    failHighPerformance(error.message ?: "Media negotiation failed")
                }
            }
        } }
        display.onCursor = observer::cursor
        display.onResize = {
            resizing = true
            mutableState.update { it.copy(inputReady = false) }
            if (state.value.stage == Stage.LIVE) releaseInput()
        }
        display.onQualityFallback = {
            mutableState.update { it.copy(adaptive = false) }
            observer.qualityFallback()
        }
        display.onStatus = { status ->
            when (status) {
                1 -> throw SessionException(Failure.ENDED)
                9 -> changeControl(observe || session.server.observeOnly)
                10 -> changeControl(true)
            }
        }
        var clipboardTimer: Job? = null
        val writer = launch {
            try {
                val output = connection.getOutputStream()
                val send: (ByteArray) -> Unit = { bytes -> session.records.write(output, bytes) }
                val events = MacEvents(session.input, send)
                for (item in outgoing) {
                    when (item) {
                        is Outgoing.Message -> send(item.bytes)
                        is Outgoing.File -> {
                            if (stopping || state.value.readOnly) {
                                item.sent.completeExceptionally(IOException())
                            } else try {
                                send(item.data)
                                item.sent.complete(Unit)
                            } catch (error: Exception) {
                                item.sent.completeExceptionally(IOException())
                                throw error
                            }
                        }
                        is Outgoing.Input -> {
                            if (item.epoch != epoch || stopping) continue
                            when (val event = item.event) {
                                is Event.Key -> events.key(event.symbol, event.down)
                                is Event.Pointer -> events.pointer(event)
                                is Event.Touch -> events.touch(event)
                                is Event.Gesture -> events.gesture(event)
                                is Event.Text -> events.text(event.value) { item.epoch == epoch && !stopping }
                                is Event.Fetch -> {
                                    send(MacClipboard.fetch(event.token))
                                    clipboardTimer?.cancel()
                                    clipboardTimer = launch {
                                        delay(10_000)
                                        if (clipboardRequest.compareAndSet(event.token, 0)) observer.clipboardContent(null)
                                    }
                                }
                                is Event.Clipboard -> {
                                    val message = MacClipboard.send(event.value)
                                    if (item.epoch == epoch && !stopping) send(message)
                                }
                                is Event.FileDrag -> {
                                    if (item.epoch != epoch || stopping) continue
                                    events.pointer(Event.Pointer(event.x, event.y, 0))
                                    send(dev.luiginette.transfer.DragPasteboard.filesMessage(event.token, event.names))
                                    events.pointer(Event.Pointer(event.x, event.y, 1))
                                }
                            }
                        }
                        Outgoing.Release -> events.release()
                        Outgoing.Stop -> {
                            events.release()
                            break
                        }
                    }
                }
            } finally {
                clipboardTimer?.cancel()
                closeSocket()
            }
        }
        val firstFrame = launch {
            delay(timing.firstFrameMs.toLong())
            abort(Failure.TIMEOUT)
        }
        val fallback = launch {
            delay(timing.layoutGraceMs)
            request(display.assumeLayout(session.server.width, session.server.height))
        }
        val grace = launch {
            delay(timing.inputGraceMs)
            synchronized(this@StandardSession) {
                graceElapsed = true
                refreshInput()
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
                            firstFrame.cancel()
                            connection.soTimeout = timing.silenceMs
                        }
                        presented(frame.generation)
                    }
                }, { type, data ->
                    val expected = clipboardRequest.get().takeIf { it != 0 }
                    val text = MacClipboard.receiveContent(type, data, expected)
                    if (text != null && expected != null && clipboardRequest.compareAndSet(expected, 0)) {
                        if (visible && !stopping) observer.clipboardContent(text)
                    }
                })
                // HP sends layouts without Standard pixel rectangles, in either order with ports.
                if (highPerformance != null) synchronized(this@StandardSession) { tryOffer(false) }
            }
            if (!stopping) throw SessionException(failure.get() ?: Failure.NETWORK)
        } finally {
            firstFrame.cancel()
            fallback.cancel()
            grace.cancel()
            writer.cancel()
            closeSocket()
        }
    }

    @Synchronized private fun presented(generation: Long) {
        if (generation != layoutGeneration || state.value.stage != Stage.LIVE) {
            layoutGeneration = generation
            resizing = false
            val layout = requireNotNull(display.layout)
            val curtain = Curtain.state(layout.flags)
            mutableState.update {
                val ids = if (layout.selection == null) layout.screens.map { screen -> screen.id } else it.displays
                val touch = acceptsTouch && layout.flags and 4 != 0 && layout.screens.size == 1
                it.copy(stage = Stage.LIVE, generation = generation, displays = ids, selected = layout.selection,
                    canTouch = touch, curtain = curtain)
            }
            // The saved quality choice takes effect with the first usable layout.
            if (initialAdaptive && !adaptiveApplied) {
                adaptiveApplied = true
                mutableState.update { it.copy(adaptive = true) }
                request(display.quality(true))
            }
            refreshInput()
        }
    }

    private fun phase(stage: Stage) = mutableState.update { it.copy(stage = stage) }

    @Synchronized private fun changeControl(readOnly: Boolean) {
        if (readOnly != state.value.readOnly) {
            releaseInput()
            mutableState.update { it.copy(readOnly = readOnly) }
            refreshInput()
        }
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

    @Synchronized private fun submit(event: Event) {
        if (state.value.inputReady && !stopping) enqueue(Outgoing.Input(event, epoch))
    }

    fun quality(adaptive: Boolean) {
        if (state.value.stage != Stage.LIVE || stopping) return
        mutableState.update { it.copy(adaptive = adaptive) }
        request(display.quality(adaptive))
    }

    /**
     * Asks the Mac for observe/control/exclusive. Switching to observe first releases held
     * input, like the reference. A server that refused control keeps [SessionState.readOnly].
     */
    fun setControlMode(mode: ControlMode) {
        if (state.value.stage != Stage.LIVE || stopping) return
        if (mode == ControlMode.OBSERVE) releaseInput()
        request(mode.message())
        mutableState.update {
            it.copy(controlMode = mode, readOnly = mode == ControlMode.OBSERVE || serverObserveOnly)
        }
        refreshInput()
    }

    /** Raises/lowers the Mac's curtain. The Mac never acknowledges; layouts report the result. */
    fun setCurtained(curtained: Boolean, note: String = "") {
        if (state.value.stage != Stage.LIVE || stopping) return
        request(Curtain.message(curtained, note))
    }

    fun selectDisplay(id: Int?) {
        val current = state.value
        if (current.stage != Stage.LIVE || stopping || id == current.selected || id != null && id !in current.displays) return
        releaseInput()
        request(display.selectDisplay(id))
    }

    /**
     * Starts control negotiation after Standard has produced a usable layout. [codec]/[hdr]
     * are the device-probed preference from the app layer; [legs] is 1 or 2.
     */
    @Synchronized fun startHighPerformance(
        windowWidth: Int,
        windowHeight: Int,
        scale: Int = 1,
        codec: dev.luiginette.media.MediaVideoCodec = dev.luiginette.media.MediaVideoCodec.H264,
        hdr: Boolean = false,
        legs: Int = 1,
        audio: Boolean = true,
        bandwidthProfile: Int = 7,
    ): Boolean {
        if (state.value.stage != Stage.LIVE || stopping || highPerformance != null) return false
        val legCount = legs.coerceIn(1, 2)
        hpLegs = legCount
        if (!state.value.canHighPerformance || windowWidth <= 0 || windowHeight <= 0 || scale !in 1..2) return false
        decodedLegs = 0
        val wanted = MediaNegotiation.fitRequest(
            MediaNegotiation.DisplayRequest(windowWidth, windowHeight, scale, hdr = hdr && codec == MediaVideoCodec.HEVC),
            bandwidthProfile,
        )
        val requests = List(legCount) { wanted }
        hpTargetSizes = requests.map { it.width * it.scale to it.height * it.scale }
        val configuration = MediaNegotiation.setDisplayConfiguration(requests, dynamic = true)
        val controller = HighPerformanceController(
            send = ::request,
            remoteAddress = socket?.inetAddress,
            codec = codec,
            bandwidthProfile = bandwidthProfile,
            hdr = wanted.hdr,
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
            onStatistics = { stats ->
                mutableState.update { it.copy(statistics = stats) }
            },
        )
        highPerformance = controller
        pendingOffer = false
        mutableState.update {
            it.copy(highPerformance = true, mediaState = HighPerformanceController.State.WAITING_PORTS, mediaError = null,
                mediaWidth = 0, mediaHeight = 0, secondMediaWidth = 0, secondMediaHeight = 0, statistics = null)
        }
        controller.start(configuration)
        observer.mediaState(HighPerformanceController.State.WAITING_PORTS)
        return true
    }

    private fun tryOffer(force: Boolean) {
        try {
            sendPendingOffer(force)
        } catch (error: Exception) {
            failHighPerformance(error.message ?: "Media negotiation failed")
        }
    }

    /** After the grace period accept a substituted size, never a physical desktop. */
    private fun sendPendingOffer(force: Boolean): Boolean {
        val controller = highPerformance ?: return false
        if (!pendingOffer) return false
        val layout = display.layout ?: return false
        if (layout.flags and 1 == 0 || layout.screens.size != hpLegs) return false
        if (!force && !layoutMatches(layout)) return false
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

    fun offersHdr(leg: Int) = highPerformance?.ports?.hdr?.getOrNull(leg) == true

    @Synchronized fun decoded(leg: Int, picture: MediaPicture) {
        val controller = highPerformance ?: return
        val pipeline = if (leg == 0) controller.pipeline else controller.secondPipeline
        if (pipeline == null || stopping) return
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
        mutableState.update { it.copy(mediaState = HighPerformanceController.State.STARTED) }
        observer.mediaState(HighPerformanceController.State.STARTED)
    }

    private fun failHighPerformance(reason: String) {
        highPerformance?.close()
        highPerformance = null
        pendingOffer = false
        offerTimer?.cancel()
        offerTimer = null
        mutableState.update {
            it.copy(
                highPerformance = false,
                mediaState = HighPerformanceController.State.FAILED,
                mediaError = reason,
            )
        }
        observer.mediaState(HighPerformanceController.State.FAILED)
    }

    @Synchronized fun stopHighPerformance(restoreStandard: Boolean = true) {
        val restore = restoreStandard && (highPerformance != null || state.value.mediaState == HighPerformanceController.State.FAILED)
        highPerformance?.close()
        highPerformance = null
        pendingOffer = false
        offerTimer?.cancel()
        offerTimer = null
        if (restore && !stopping) request(display.quality(state.value.adaptive))
        observer.mediaSurfaceReady(false)
        mutableState.update {
            it.copy(highPerformance = false, mediaState = HighPerformanceController.State.CLOSED,
                secondMediaWidth = 0, secondMediaHeight = 0, statistics = null)
        }
        observer.mediaState(HighPerformanceController.State.CLOSED)
    }

    suspend fun upload(plan: dev.luiginette.transfer.UploadPlan, progress: (Long) -> Unit,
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
            if (!state.value.inputReady || !state.value.canUpload || stopping) throw IOException()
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
        request(dev.luiginette.transfer.DragPasteboard.endMessage())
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
            request(dev.luiginette.transfer.DragPasteboard.endMessage())
            releaseInput()
        }
        return accepted
    }

    @Synchronized fun touch(fingers: List<Finger>) {
        val layout = display.layout ?: return
        val screen = layout.screens.singleOrNull() ?: return
        if (!state.value.canTouch || fingers.size !in 1..5 || layout.flags and 4 == 0) return
        submit(Event.Touch(Digitizer(screen.id, layout.width, layout.height), fingers.toList()))
    }

    fun key(keysym: Int, down: Boolean) = submit(Event.Key(keysym, down))
    fun pointer(x: Int, y: Int, mask: Int) {
        val layout = display.layout ?: return
        if (x in 0 until layout.width && y in 0 until layout.height) submit(Event.Pointer(x, y, mask))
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
        if (clipboardRequest.compareAndSet(0, token)) submit(Event.Fetch(token))
    }

    /** Losing focus invalidates queued input, then releases only keys/buttons already transmitted. */
    @Synchronized fun releaseInput() {
        epoch++
        clipboardRequest.set(0)
        enqueue(Outgoing.Release)
    }

    fun setVisible(value: Boolean) {
        synchronized(this) {
            if (visible == value || stopping) return
            visible = value
            if (!value) releaseInput()
            refreshInput()
        }
        // Display callbacks may already hold the decoder's monitor when they invalidate input.
        request(if (value) display.resume() else display.pause())
    }

    /** Returns immediately. The caller bounds the drain time before cancelling the owning job. */
    @Synchronized fun disconnect() {
        if (stopping) return
        stopping = true
        epoch++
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
}
