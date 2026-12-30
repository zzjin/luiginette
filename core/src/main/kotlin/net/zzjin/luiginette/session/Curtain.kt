// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's ARDProtocol Curtain and DisplayLayout flags.

package net.zzjin.luiginette.session

import java.nio.ByteBuffer
import java.text.BreakIterator
import java.util.Locale

/** Curtain mode: the Mac's own screen shows its lock screen while this session works on. */
object Curtain {
    const val MAX_NOTE_BYTES = 512

    /** DisplayLayout flag bits (see Swift `DisplayLayout.Flags`). */
    const val FLAG_ON_VIRTUAL_DISPLAY = 0x01
    const val FLAG_CURTAIN = 0x02
    const val FLAG_ON_CONSOLE = 0x04
    const val FLAG_LOCK_SCREEN = 0x08
    const val FLAG_LOGIN_WINDOW = 0x10

    enum class State {
        /** The Mac would not curtain now (Remote Management off, locked, login window…). */
        UNAVAILABLE,
        /** On the console; may be curtained. */
        AVAILABLE,
        /** The curtain is up: the session has left the console. */
        CURTAINED,
    }

    enum class UnavailableReason {
        NONE,
        REQUIRES_STANDARD,
        NOT_PERMITTED,
        REMOTE_SCREEN_LOCKED,
        REMOTE_MANAGEMENT_OFF,
        NOT_ON_CONSOLE,
    }

    /** Derives the curtain state from a layout's flags word, exactly like Swift `curtainState`. */
    fun state(flags: Int): State = when {
        flags and FLAG_CURTAIN == 0 -> State.UNAVAILABLE
        flags and FLAG_ON_VIRTUAL_DISPLAY != 0 -> State.CURTAINED
        else -> State.AVAILABLE
    }

    /** Explains why curtain mode is unavailable, mirroring Swift `curtainCapability`. */
    fun unavailableReason(flags: Int, readOnly: Boolean, highPerformance: Boolean): UnavailableReason =
        unavailableReason(
            flags = flags,
            serverReadOnly = readOnly,
            localObserveMode = false,
            highPerformance = highPerformance,
        )

    /**
     * Separates a server refusal (read-only session) from the viewer's own temporary observe
     * mode: only the former makes curtain mode not permitted.
     */
    fun unavailableReason(
        flags: Int,
        serverReadOnly: Boolean,
        localObserveMode: Boolean,
        highPerformance: Boolean,
    ): UnavailableReason = when {
        highPerformance -> UnavailableReason.REQUIRES_STANDARD
        serverReadOnly -> UnavailableReason.NOT_PERMITTED
        state(flags) != State.UNAVAILABLE -> UnavailableReason.NONE
        flags and (FLAG_LOCK_SCREEN or FLAG_LOGIN_WINDOW) != 0 -> UnavailableReason.REMOTE_SCREEN_LOCKED
        flags and FLAG_ON_CONSOLE != 0 && flags and FLAG_ON_VIRTUAL_DISPLAY == 0 -> UnavailableReason.REMOTE_MANAGEMENT_OFF
        else -> UnavailableReason.NOT_ON_CONSOLE
    }

    /**
     * SetSessionVisibility message: type 0x0c, pad, u16 visible (0 = raise, 1 = lower),
     * u16 note byte length, UTF-8 note without NUL. Lowering ignores the note.
     */
    fun message(curtained: Boolean, note: String = ""): ByteArray {
        val text = if (curtained) clampedNoteBytes(note) else byteArrayOf()
        return ByteBuffer.allocate(6 + text.size).apply {
            put(0x0c).put(0)
            putShort((if (curtained) 0 else 1).toShort())
            putShort(text.size.toShort())
            put(text)
        }.array()
    }

    /** Clamps the note to [MAX_NOTE_BYTES] UTF-8 bytes without splitting a grapheme cluster. */
    fun clampedNoteBytes(note: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val boundary = BreakIterator.getCharacterInstance(Locale.ROOT)
        boundary.setText(note)
        var start = 0
        var end = boundary.first()
        while (end != BreakIterator.DONE) {
            val cluster = note.substring(start, end).toByteArray(Charsets.UTF_8)
            if (out.size() + cluster.size > MAX_NOTE_BYTES) break
            out.write(cluster)
            start = end
            end = boundary.next()
        }
        return out.toByteArray()
    }
}

/** Viewer control mode sent to the Mac (`setMode`, ClientMessageType 0x0a). */
enum class ControlMode(val wire: Int) {
    OBSERVE(0),
    CONTROL(1),
    EXCLUSIVE(2);

    fun message(): ByteArray = ByteBuffer.allocate(4).apply {
        put(0x0a).put(0).putShort(wire.toShort())
    }.array()
}
