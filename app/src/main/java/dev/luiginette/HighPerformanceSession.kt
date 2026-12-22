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
    val displays = List(2) { MediaPlayback(scope, session, it) { recover(codecFailure = true) } }
    private var current: Size? = null
    private var pending: Size? = null
    private var watch: Job? = null
    private var codec = MediaVideoCodec.H264
    private var profile = 7
    var hdr = computer.hdrEnabled
        set(value) {
            if (field == value) return
            field = value
            current?.let { reconfigure(pending ?: it) }
        }

    fun start(width: Int, height: Int, scale: Int): Boolean {
        if (computer.tunnelEnabled || current != null || !session.state.value.canHighPerformance) return false
        val connectivity = app.getSystemService(ConnectivityManager::class.java)
        val caps = connectivity?.getNetworkCapabilities(computer.network ?: connectivity.activeNetwork)
        profile = if (caps != null && (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR))) 5 else 7
        codec = if (HevcCapability.decodesHevc444()) MediaVideoCodec.HEVC else MediaVideoCodec.H264
        return offer(Size(width, height, scale))
    }

    fun resize(width: Int, height: Int, scale: Int) {
        val size = Size(width, height, scale)
        if (current != null && size != (pending ?: current)) reconfigure(size)
    }

    private fun reconfigure(size: Size) {
        if (session.state.value.mediaState == State.STARTED) offer(size) else pending = size
    }

    fun ready() {
        if (session.state.value.mediaState == State.STARTED) pending?.let { offer(it) }
    }

    private fun offer(size: Size): Boolean {
        watch?.cancel()
        if (current != null) session.stopHighPerformance(restoreStandard = false)
        pending = null
        current = size
        val wantsHdr = hdr && profile == 7 && codec == MediaVideoCodec.HEVC && HevcCapability.decodesHevc444TenBit()
        displays.forEach { it.begin(wantsHdr) }
        if (!session.startHighPerformance(size.width, size.height, size.scale, codec, wantsHdr,
                if (computer.secondaryDisplay) 2 else 1, computer.audioEnabled, profile)) {
            close()
            return false
        }
        watch = scope.launch {
            var badSeconds = 0
            var waiting = 0
            while (true) {
                delay(1_000)
                val state = session.state.value
                if (!state.highPerformance) break
                if (state.mediaState != State.STARTED) {
                    if (++waiting >= 12) {
                        recover(codecFailure = false)
                        break
                    }
                } else {
                    val stats = state.statistics
                    badSeconds = if (stats != null && stats.packetLoss > 0.05 && stats.framesPerSecond < 1 &&
                        stats.bitrateBitsPerSecond > 0) badSeconds + 1 else 0
                    if (badSeconds >= 4) {
                        recover(codecFailure = false)
                        break
                    }
                }
            }
        }
        return true
    }

    private fun recover(codecFailure: Boolean) {
        val size = current ?: return
        if (!session.mediaAnswered()) {
            stop()
            return
        }
        when {
            codecFailure && codec == MediaVideoCodec.HEVC -> codec = MediaVideoCodec.H264
            profile == 7 -> profile = 5
            codec == MediaVideoCodec.HEVC -> codec = MediaVideoCodec.H264
            else -> { stop(); return }
        }
        if (!offer(pending ?: size)) fallback()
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
        displays.forEach { it.stop() }
    }
}
