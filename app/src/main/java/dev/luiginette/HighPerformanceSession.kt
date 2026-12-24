// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import dev.luiginette.interaction.VirtualDisplaySizer
import dev.luiginette.library.Computer
import dev.luiginette.media.HevcCapability
import dev.luiginette.media.MediaNegotiation
import dev.luiginette.media.MediaVideoCodec
import dev.luiginette.session.HighPerformanceController.State
import dev.luiginette.session.StandardSession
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

    private fun wantsHdr(): Boolean =
        hdr && profile == 7 && codec == MediaVideoCodec.HEVC && HevcCapability.decodesHevc444TenBit()

    private fun fittedRequest(pane: Pane): MediaNegotiation.DisplayRequest? {
        val proposal = VirtualDisplaySizer.proposal(
            paneWidth = pane.width,
            paneHeight = pane.height,
            deviceScale = pane.deviceScale,
            limits = session.displayLimits(),
            prefersRetina = computer.prefersRetina,
        ) ?: return null
        return MediaNegotiation.fitRequest(proposal.request.copy(hdr = wantsHdr()), profile)
    }

    fun start(
        paneWidth: Double,
        paneHeight: Double,
        deviceScale: Double,
        matchRemoteDisplays: Boolean = false,
    ): Boolean {
        if (computer.tunnelEnabled || current != null || !session.state.value.canHighPerformance) return false
        val pane = Pane(paneWidth, paneHeight, deviceScale)
        if (!matchRemoteDisplays && VirtualDisplaySizer.proposal(
                paneWidth = pane.width,
                paneHeight = pane.height,
                deviceScale = pane.deviceScale,
                limits = session.displayLimits(),
                prefersRetina = computer.prefersRetina,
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
        val closeToApplied = currentApplied != null && VirtualDisplaySizer.isCloseEnough(
            wanted = nextFit,
            currentPixelWidth = currentApplied.width * currentApplied.scale,
            currentPixelHeight = currentApplied.height * currentApplied.scale,
            currentScale = currentApplied.scale,
            currentHdr = currentApplied.hdr,
        )
        val closeToActive = currentApplied != null &&
            state.mediaState == State.STARTED &&
            state.mediaWidth > 0 && state.mediaHeight > 0 &&
            VirtualDisplaySizer.isCloseEnough(
                wanted = nextFit,
                currentPixelWidth = state.mediaWidth,
                currentPixelHeight = state.mediaHeight,
                currentScale = currentApplied.scale,
                currentHdr = currentApplied.hdr,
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
            val awayAt = backgroundedAtNanos
            backgroundedAtNanos = null
            if (awayAt != null && System.nanoTime() - awayAt > RESUME_RESTART_NANOS) {
                reassert()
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

    private fun offer(pane: Pane, useOpening: Boolean): Boolean {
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
        if (isRestart) session.stopHighPerformance(restoreStandard = false)
        pending = null
        current = pane
        activeLegs = explicit.size
        val primary = MediaNegotiation.fitRequest(explicit.first(), profile)
        appliedRequest = primary
        val effectiveHdr = wantsHdr && !useOpening
        displays.forEach { it.begin(effectiveHdr) }
        val started = session.startHighPerformance(
            windowWidth = primary.width,
            windowHeight = primary.height,
            scale = primary.scale,
            codec = codec,
            hdr = effectiveHdr,
            legs = explicit.size,
            audio = computer.audioEnabled,
            bandwidthProfile = profile,
            dynamic = !useOpening,
            explicitRequests = explicit,
        )
        if (!started) {
            close()
            return false
        }
        watch = scope.launch {
            var badSeconds = 0
            var waiting = 0
            val waitLimit = if (useOpening) 12 else 8
            while (true) {
                delay(1_000)
                val state = session.state.value
                if (!state.highPerformance) break
                if (state.mediaState != State.STARTED) {
                    if (++waiting >= waitLimit) {
                        if (!triedOpening && !useOpening && !session.mediaAnswered()) {
                            triedOpening = true
                            offer(pane, useOpening = true)
                        } else {
                            recover(codecFailure = false, hdrFailure = false)
                        }
                        break
                    }
                } else {
                    val stats = state.statistics
                    badSeconds = if (stats != null && stats.packetLoss > 0.05 && stats.framesPerSecond < 1 &&
                        stats.bitrateBitsPerSecond > 0) badSeconds + 1 else 0
                    if (badSeconds >= 4) {
                        recover(codecFailure = false, hdrFailure = false)
                        break
                    }
                }
            }
        }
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
            else -> { stop(); return }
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

    private companion object {
        const val RESUME_RESTART_NANOS = 1_000_000_000L
        const val STALL_MEMORY_NANOS = 60_000_000_000L
    }
}
