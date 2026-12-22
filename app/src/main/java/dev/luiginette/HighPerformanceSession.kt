// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import dev.luiginette.library.Computer
import dev.luiginette.media.HevcCapability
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
    private data class Size(val width: Int, val height: Int, val scale: Int)
    val displays = List(2) {
        MediaPlayback(scope, session, it) { hdrFailure ->
            recover(codecFailure = true, hdrFailure = hdrFailure)
        }
    }
    private var current: Size? = null
    private var pending: Size? = null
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

    fun start(width: Int, height: Int, scale: Int, matchRemoteDisplays: Boolean = false): Boolean {
        if (computer.tunnelEnabled || current != null || !session.state.value.canHighPerformance) return false
        usePhysicalDisplays = matchRemoteDisplays
        triedOpening = false
        val connectivity = app.getSystemService(ConnectivityManager::class.java)
        val caps = connectivity?.getNetworkCapabilities(computer.network ?: connectivity.activeNetwork)
        profile = if (caps != null && (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR))) 5 else 7
        codec = if (HevcCapability.decodesHevc444()) MediaVideoCodec.HEVC else MediaVideoCodec.H264
        return offer(Size(width, height, scale), useOpening = false)
    }

    fun resize(width: Int, height: Int, scale: Int) {
        if (usePhysicalDisplays) return
        val size = Size(width, height, scale)
        if (current != null && size != (pending ?: current)) reconfigure(size)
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
        val size = current ?: return
        val state = session.state.value
        if (!state.highPerformance || state.mediaState != State.STARTED) return
        offer(pending ?: size, useOpening = false)
    }

    private fun reconfigure(size: Size) {
        if (session.state.value.mediaState == State.STARTED) offer(size, useOpening = false) else pending = size
    }

    fun ready() {
        if (session.state.value.mediaState == State.STARTED) pending?.let { offer(it, useOpening = false) }
    }

    private fun offer(size: Size, useOpening: Boolean): Boolean {
        watch?.cancel()
        if (current != null) session.stopHighPerformance(restoreStandard = false)
        pending = null
        current = size
        val wantsHdr = hdr && profile == 7 && codec == MediaVideoCodec.HEVC && HevcCapability.decodesHevc444TenBit()
        displays.forEach { it.begin(wantsHdr) }
        val legLimit = if (computer.secondaryDisplay) 2 else 1
        val explicit = when {
            useOpening -> listOf(
                dev.luiginette.media.MediaNegotiation.DisplayRequest(1920, 1080, 2, hdr = false),
            )
            usePhysicalDisplays -> session.physicalDisplayRequests(legLimit, hdr = wantsHdr).ifEmpty { null }
            else -> null
        }
        val started = session.startHighPerformance(
            windowWidth = size.width,
            windowHeight = size.height,
            scale = size.scale,
            codec = codec,
            hdr = wantsHdr,
            legs = legLimit,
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
                            offer(size, useOpening = true)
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
        val size = current ?: return
        if (!session.mediaAnswered()) {
            stop()
            return
        }
        val now = System.nanoTime()
        if (!codecFailure && !hdrFailure && (lastStallRestartNanos == 0L || now - lastStallRestartNanos >= STALL_MEMORY_NANOS)) {
            // Match Swift: restart the stream once on the same connection before stepping down.
            lastStallRestartNanos = now
            session.markStreamRestartedForStall()
            if (!offer(pending ?: size, useOpening = false)) fallback()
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
        if (!offer(pending ?: size, useOpening = false)) fallback()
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
        backgroundedAtNanos = null
        displays.forEach { it.stop() }
    }

    private companion object {
        const val RESUME_RESTART_NANOS = 1_000_000_000L
        const val STALL_MEMORY_NANOS = 60_000_000_000L
    }
}
