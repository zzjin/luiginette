// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import net.zzjin.luiginette.desktop.deviceSupportsHdrDisplay
import net.zzjin.luiginette.interaction.DisplayZoom
import net.zzjin.luiginette.interaction.VirtualDisplaySizer
import net.zzjin.luiginette.library.Computer
import net.zzjin.luiginette.media.HevcCapability
import net.zzjin.luiginette.media.MediaNegotiation
import net.zzjin.luiginette.media.MediaStatistics
import net.zzjin.luiginette.media.MediaVideoCodec
import net.zzjin.luiginette.session.HighPerformanceController.State
import net.zzjin.luiginette.session.StandardSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Runs on Main. One offer at a time; never issue a second one over an unanswered offer. */
internal class HighPerformanceSession(
    private val app: Application,
    private val scope: CoroutineScope,
    private val computer: Computer,
    private val session: StandardSession,
    private val displaySupportsHdr: () -> Boolean = { deviceSupportsHdrDisplay(app) },
    private val fallback: () -> Unit,
) {
    internal data class Pane(val width: Double, val height: Double, val deviceScale: Double)

    val displays = List(2) {
        MediaPlayback(scope, session, it) { hdrFailure ->
            recover(codecFailure = true, hdrFailure = hdrFailure)
        }
    }
    private var current: Pane? = null
    private var pending: Pane? = null
    private var appliedRequest: MediaNegotiation.DisplayRequest? = null
    private var activeLegs = 1
    private var watch: Job? = null
    private var codec = MediaVideoCodec.H264
    private var profile = 7
    private var triedOpening = false
    private var backgroundedAtNanos: Long? = null
    private var lastStallRestartNanos: Long = 0L
    private var usePhysicalDisplays = false
    private var hdrValue = computer.hdrEnabled
    var hdr: Boolean
        get() = hdrValue
        set(value) {
            if (hdrValue == value) return
            hdrValue = value
            current?.let { reconfigure(pending ?: it) }
        }
    var displayZoom: DisplayZoom = DisplayZoom.STANDARD
        set(value) {
            if (field == value) return
            field = value
            current?.let { reconfigure(pending ?: it) }
        }
    /**
     * Whether the next reconnect should stay in Standard: the last failure was a lossy path with
     * no profile left to step down to, or every codec/profile choice failed on this device.
     * A silent path stall or a background return reconnects in the configured mode instead.
     */
    var failedDueToLoss: Boolean = false
        private set

    private fun wantsHdr(): Boolean =
        hdr && profile == 7 && codec == MediaVideoCodec.HEVC &&
            HevcCapability.decodesHevc444TenBit() && displaySupportsHdr()

    private fun fittedRequest(pane: Pane): MediaNegotiation.DisplayRequest? {
        val proposal = VirtualDisplaySizer.proposal(
            paneWidth = pane.width,
            paneHeight = pane.height,
            deviceScale = pane.deviceScale,
            limits = session.displayLimits(),
            prefersRetina = computer.prefersRetina,
            zoom = displayZoom,
        ) ?: return null
        return MediaNegotiation.fitRequest(proposal.request.copy(hdr = wantsHdr()), profile)
    }

    fun start(
        paneWidth: Double,
        paneHeight: Double,
        deviceScale: Double,
        matchRemoteDisplays: Boolean = false,
    ): Boolean {
        failedDueToLoss = false
        if (computer.tunnelEnabled || current != null || !session.state.value.canHighPerformance) return false
        val pane = Pane(paneWidth, paneHeight, deviceScale)
        if (!matchRemoteDisplays && VirtualDisplaySizer.proposal(
                paneWidth = pane.width,
                paneHeight = pane.height,
                deviceScale = pane.deviceScale,
                limits = session.displayLimits(),
                prefersRetina = computer.prefersRetina,
                zoom = displayZoom,
            ) == null
        ) return false
        usePhysicalDisplays = matchRemoteDisplays
        triedOpening = false
        activeLegs = 1
        val connectivity = app.getSystemService(ConnectivityManager::class.java)
        val caps = connectivity?.getNetworkCapabilities(computer.network ?: connectivity.activeNetwork)
        profile = if (caps != null && (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR))) 5 else 7
        codec = if (HevcCapability.decodesHevc444()) MediaVideoCodec.HEVC else MediaVideoCodec.H264
        return offer(pane, useOpening = false)
    }

    fun resize(paneWidth: Double, paneHeight: Double, deviceScale: Double) {
        if (usePhysicalDisplays || current == null) return
        val pane = Pane(paneWidth, paneHeight, deviceScale)
        val nextFit = fittedRequest(pane) ?: return
        val currentApplied = appliedRequest
        val state = session.state.value
        val outstanding = session.mediaNegotiationOutstanding()
        val closeToApplied = currentApplied != null && VirtualDisplaySizer.isCloseEnough(
            wanted = nextFit,
            currentPixelWidth = currentApplied.width * currentApplied.scale,
            currentPixelHeight = currentApplied.height * currentApplied.scale,
            currentScale = currentApplied.scale,
            currentHdr = currentApplied.hdr,
        )
        val closeToActive = !outstanding &&
            currentApplied != null &&
            state.mediaState == State.STARTED &&
            state.mediaWidth > 0 && state.mediaHeight > 0 &&
            nextFit.scale == currentApplied.scale &&
            nextFit.hdr == currentApplied.hdr &&
            VirtualDisplaySizer.isPixelSizeCloseEnough(
                wantedPixelWidth = nextFit.width * nextFit.scale,
                wantedPixelHeight = nextFit.height * nextFit.scale,
                currentPixelWidth = state.mediaWidth,
                currentPixelHeight = state.mediaHeight,
            )
        if (closeToApplied || closeToActive) {
            // Returning to the in-flight or active display's size cancels any queued follow-up.
            pending = null
            return
        }
        reconfigure(pane)
    }

    fun setVisible(visible: Boolean) {
        if (current == null) return
        if (!visible) {
            backgroundedAtNanos = System.nanoTime()
        } else {
            val awayAt = backgroundedAtNanos ?: return
            backgroundedAtNanos = null
            val away = System.nanoTime() - awayAt
            if (away > RESUME_RESTART_NANOS) {
                reassert()
            } else if (session.state.value.mediaState == State.STARTED) {
                // A short background pause loses reference pictures; ask every leg for a keyframe.
                for (leg in 0 until activeLegs) session.decoderLost(leg)
            }
        }
    }

    /** Asks for the session's virtual displays again (e.g. after user switch or >1 s in background). */
    fun reassert() {
        val pane = current ?: return
        val state = session.state.value
        if (!state.highPerformance || state.mediaState != State.STARTED) return
        offer(pending ?: pane, useOpening = false)
    }

    private fun reconfigure(pane: Pane) {
        if (session.state.value.mediaState == State.STARTED) offer(pane, useOpening = false) else pending = pane
    }

    fun ready() {
        if (session.state.value.mediaState == State.STARTED) pending?.let { offer(it, useOpening = false) }
    }

    /** Copies the last presented frame of the primary display for the library thumbnail. */
    fun snapshot(width: Int, height: Int, onResult: (Bitmap?) -> Unit) {
        displays[0].snapshot(width, height, onResult = onResult)
    }

    private fun offer(pane: Pane, useOpening: Boolean, force: Boolean = false): Boolean {
        // Swift never issues a second display change/offer while one is starting: a change made
        // meanwhile waits for the answer, then supersedes the display it was made for.
        if (!force && !useOpening && current != null && session.mediaNegotiationOutstanding()) {
            pending = pane
            return true
        }
        watch?.cancel()
        val isRestart = current != null
        val maxDisplays = session.displayLimits().maximumVirtualDisplays.coerceAtLeast(1)
        val legLimit = minOf(if (computer.secondaryDisplay) 2 else 1, maxDisplays)
        val wantsHdr = wantsHdr()
        val explicit: List<MediaNegotiation.DisplayRequest> = when {
            useOpening -> List(activeLegs.coerceIn(1, legLimit)) {
                MediaNegotiation.DisplayRequest(1920, 1080, scale = 2, hdr = false)
            }
            usePhysicalDisplays -> session.physicalDisplayRequests(legLimit, hdr = wantsHdr).ifEmpty {
                // Match Marionette ARDEngine.physicalLayoutArrived(nil): 1440 × 900 pt @2x fallback.
                listOf(MediaNegotiation.DisplayRequest(1440, 900, scale = 2, hdr = wantsHdr))
            }
            else -> {
                val fitted = fittedRequest(pane) ?: run {
                    close()
                    return false
                }
                List(legLimit) { fitted }
            }
        }
        pending = null
        current = pane
        activeLegs = explicit.size
        // Fit first so a same-connection reconfigure sends the same modes a fresh start would.
        val fitted = explicit.map { request ->
            MediaNegotiation.fitRequest(
                request.copy(hdr = request.hdr && codec == MediaVideoCodec.HEVC),
                profile,
            )
        }
        val primary = fitted.first()
        appliedRequest = primary
        val effectiveHdr = wantsHdr && !useOpening
        displays.forEach { it.begin(effectiveHdr) }
        // A restart on a live connection keeps the media session id, like Swift's renewed offer:
        // starting a second media session on the same connection while the first is still held is
        // what a Mac reports as HeldByAnotherViewer.
        val reconfigured = isRestart &&
            session.reconfigureHighPerformance(fitted, codec, dynamic = !useOpening)
        val started = reconfigured || run {
            if (isRestart) session.stopHighPerformance(restoreStandard = false)
            session.startHighPerformance(
                windowWidth = primary.width,
                windowHeight = primary.height,
                scale = primary.scale,
                codec = codec,
                hdr = effectiveHdr,
                legs = explicit.size,
                audio = computer.audioEnabled,
                bandwidthProfile = profile,
                dynamic = !useOpening,
                explicitRequests = fitted,
                opening = useOpening,
            )
        }
        if (!started) {
            close()
            return false
        }
        val watchStarted = System.nanoTime()
        var offerSentAt = 0L
        watch = scope.launch {
            var answeredAt = 0L
            val lossWindows = List(2) { LossWindow() }
            while (true) {
                delay(250)
                val state = session.state.value
                if (!state.highPerformance) break
                val now = System.nanoTime()
                if (session.mediaAnswered() && pending != null) {
                    // Swift sends the superseding display change once the latest offer is answered.
                    val next = pending ?: pane
                    pending = null
                    if (!offer(next, useOpening = false)) fallback()
                    return@launch
                }
                val legStats: List<MediaStatistics?> =
                    if (activeLegs >= 2) listOf(state.statistics, state.secondStatistics) else listOf(state.statistics)
                if (state.mediaState != State.STARTED) {
                    if (session.mediaAnswered() && answeredAt == 0L) answeredAt = now
                    if (answeredAt != 0L && now - answeredAt >= MEDIA_ARRIVAL_LIMIT_NANOS) {
                        val blocked = legStats.any { stats ->
                            val lastHeard = stats?.lastAuthenticPacketNanos
                            lastHeard == null || lastHeard <= answeredAt
                        }
                        if (blocked) {
                            // Swift startupFailure: nothing arrived after the answer; media is blocked.
                            stop()
                            return@launch
                        }
                    }
                    for (stats in legStats) {
                        val streamStarted = stats?.streamStartedAtNanos ?: continue
                        val expected = stats.totalExpectedPackets
                        val received = stats.totalReceivedPackets
                        val lost = (expected - received).coerceAtLeast(0)
                        val starved = expected > 0 && lost * 10 >= expected
                        if (now - streamStarted >= MEDIA_START_TIMEOUT_NANOS &&
                            stats.keyframes == 0 &&
                            (stats.spoiledPictures >= 3L || starved)
                        ) {
                            if (stepDown()) {
                                if (!offer(pane, useOpening = false)) fallback()
                            } else {
                                failedDueToLoss = true
                                stop()
                            }
                            return@launch
                        }
                    }
                    if (!session.mediaAnswered()) {
                        if (session.mediaOfferOutstanding()) {
                            // Swift offerTimeout: a Mac answers an offer within a third of a second;
                            // never send a second offer over an unanswered one.
                            if (offerSentAt == 0L) offerSentAt = now
                            if (now - offerSentAt >= OFFER_TIMEOUT_NANOS) {
                                stop()
                                return@launch
                            }
                        } else {
                            offerSentAt = 0L
                            // Swift firstDisplayConfigurationTimeout / displayChangeTimeout:
                            // after the first configuration goes unanswered, try the opening size.
                            val limit = if (useOpening) DISPLAY_CHANGE_TIMEOUT_NANOS else FIRST_DISPLAY_CONFIGURATION_TIMEOUT_NANOS
                            if (now - watchStarted >= limit) {
                                if (!triedOpening && !useOpening) {
                                    triedOpening = true
                                    if (!offer(pane, useOpening = true, force = true)) fallback()
                                } else {
                                    stop()
                                }
                                return@launch
                            }
                        }
                    }
                } else {
                    val activeStats = legStats.filterNotNull()
                    if (activeStats.isEmpty()) continue
                    var lossyStall = false
                    val stalled = activeStats.any { stats ->
                        val lastHeard = maxOf(stats.lastAuthenticPacketNanos ?: watchStarted, watchStarted)
                        val waiting = stats.waitingForRestartSinceNanos
                        val silent = now - lastHeard >= MEDIA_SILENCE_NANOS
                        val unrepaired = waiting != null &&
                            now - maxOf(waiting, watchStarted) >= MEDIA_REPAIR_NANOS
                        if (unrepaired && !silent) lossyStall = true
                        silent || unrepaired
                    }
                    if (stalled) {
                        // Swift checkMediaHealth: the first stall restarts the stream on the same
                        // connection; another within the memory window ends this attempt. A silent
                        // path is retried in the same mode; a lossy one demotes on reconnect.
                        if (lastStallRestartNanos == 0L || now - lastStallRestartNanos >= STALL_MEMORY_NANOS) {
                            lastStallRestartNanos = now
                            session.markStreamRestartedForStall()
                            if (!offer(pane, useOpening = false)) fallback()
                        } else {
                            if (lossyStall) failedDueToLoss = true
                            stop()
                        }
                        return@launch
                    }
                    var lossyLeg = false
                    for ((index, stats) in legStats.withIndex()) {
                        if (stats == null) continue
                        val window = lossWindows[index]
                        if (window.startNanos == 0L) {
                            window.startNanos = now
                            window.expected = stats.totalExpectedPackets
                            window.received = stats.totalReceivedPackets
                            continue
                        }
                        if (now - window.startNanos < LOSS_WINDOW_NANOS) continue
                        val previousExpected = window.expected
                        val deltaExpected = stats.totalExpectedPackets - previousExpected
                        val deltaReceived = stats.totalReceivedPackets - window.received
                        val grew = deltaExpected >= LOSS_WINDOW_PACKETS &&
                            (deltaReceived > 0L || deltaExpected > 0L) &&
                            stats.totalExpectedPackets > previousExpected
                        window.startNanos = now
                        window.expected = stats.totalExpectedPackets
                        window.received = stats.totalReceivedPackets
                        val lost = (deltaExpected - deltaReceived).coerceAtLeast(0L)
                        window.lossyCount = if (grew && lost * 5L >= deltaExpected) {
                            window.lossyCount + 1
                        } else {
                            0
                        }
                        if (window.lossyCount >= 2) lossyLeg = true
                    }
                    if (lossyLeg) {
                        lossWindows.forEach { it.lossyCount = 0 }
                        if (stepDown()) {
                            if (!offer(pane, useOpening = false)) fallback()
                        } else {
                            failedDueToLoss = true
                            stop()
                        }
                        return@launch
                    }
                }
            }
        }
        return true
    }

    /** Swift ARDEngine.stepDown(): full profile to constrained, giving up HDR with it. */
    private fun stepDown(): Boolean {
        if (profile != 7) return false
        profile = 5
        hdrValue = false
        return true
    }

    private fun recover(codecFailure: Boolean, hdrFailure: Boolean) {
        val pane = current ?: return
        if (!session.mediaAnswered()) {
            stop()
            return
        }
        val now = System.nanoTime()
        if (!codecFailure && !hdrFailure && (lastStallRestartNanos == 0L || now - lastStallRestartNanos >= STALL_MEMORY_NANOS)) {
            // Match Swift: restart the stream once on the same connection before stepping down.
            lastStallRestartNanos = now
            session.markStreamRestartedForStall()
            if (!offer(pending ?: pane, useOpening = false)) fallback()
            return
        }
        when {
            // Match Swift giveUpHDR(): a 10-bit decode failure keeps HEVC in SDR rather than dropping to H.264.
            hdrFailure && hdrValue -> hdrValue = false
            codecFailure && codec == MediaVideoCodec.HEVC -> codec = MediaVideoCodec.H264
            profile == 7 -> profile = 5
            codec == MediaVideoCodec.HEVC -> codec = MediaVideoCodec.H264
            else -> {
                // Every codec/profile combination failed on this device: keep the next attempt
                // in Standard rather than reconnecting into the same failure.
                failedDueToLoss = true
                stop()
                return
            }
        }
        if (!offer(pending ?: pane, useOpening = false)) fallback()
    }

    fun stop() {
        if (current == null) return
        session.stopHighPerformance()
        close()
        fallback()
    }

    fun close() {
        watch?.cancel()
        current = null
        pending = null
        appliedRequest = null
        activeLegs = 1
        backgroundedAtNanos = null
        displays.forEach { it.stop() }
    }

    private class LossWindow(
        var startNanos: Long = 0L,
        var expected: Long = 0L,
        var received: Long = 0L,
        var lossyCount: Int = 0,
    )

    internal companion object {
        /** Whether HDR can be offered: the decoder and the physical display must both support it. */
        internal fun canUseHdr(context: Context): Boolean =
            HevcCapability.decodesHevc444TenBit() && deviceSupportsHdrDisplay(context)

        const val RESUME_RESTART_NANOS = 1_000_000_000L
        const val FIRST_DISPLAY_CONFIGURATION_TIMEOUT_NANOS = 8_000_000_000L
        const val DISPLAY_CHANGE_TIMEOUT_NANOS = 15_000_000_000L
        const val OFFER_TIMEOUT_NANOS = 10_000_000_000L
        const val MEDIA_ARRIVAL_LIMIT_NANOS = 3_000_000_000L
        const val MEDIA_START_TIMEOUT_NANOS = 6_000_000_000L
        const val MEDIA_SILENCE_NANOS = 8_000_000_000L
        const val MEDIA_REPAIR_NANOS = 15_000_000_000L
        const val LOSS_WINDOW_NANOS = 5_000_000_000L
        const val LOSS_WINDOW_PACKETS = 200L
        const val STALL_MEMORY_NANOS = 60_000_000_000L
    }
}
