// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of ARDSessionCore's input path, X11Keysym and ClientMessages.

package net.zzjin.luiginette.session

import net.zzjin.luiginette.crypto.InputCipher
import java.nio.ByteBuffer
import java.text.Normalizer

internal sealed interface Event {
    data class Key(val symbol: Int, val down: Boolean) : Event
    data class Pointer(val x: Int, val y: Int, val mask: Int) : Event
    data class Scroll(
        val x: Int,
        val y: Int,
        val deltaX: Int,
        val deltaY: Int,
        val phase: Int = 0,
        val momentumPhase: Int = 0,
        val flags: Int = MacEvents.SCROLL_FLAG_CONTINUOUS,
    ) : Event
    class Touch(val target: Digitizer, val fingers: List<Finger>) : Event
    class Text(val value: String) : Event
    class Clipboard(val value: net.zzjin.luiginette.clipboard.ClipboardContent) : Event
    class Fetch(val token: Int) : Event
    data class Gesture(
        val kind: Int,
        val x: Int,
        val y: Int,
        val value: Double = 0.0,
        val phase: Long = 0,
        val mask: Long = 4,
    ) : Event
    /** Starts a viewer file drag: move, announce the files, press — in wire order. */
    class FileDrag(val names: List<String>, val token: Int, val x: Int, val y: Int) : Event
}

/** The same writer owns event timing, keys actually sent down, and the ciphertext chain. */
internal class MacEvents(private val cipher: InputCipher?, private val send: (ByteArray) -> Unit) {
    private val pressed = linkedSetOf<Int>()
    private var drag: Event.Pointer? = null
    private var lastMicros: Long? = null
    private var contacts: Event.Touch? = null

    private fun elapsed(): Int {
        val now = System.nanoTime() / 1000
        val previous = lastMicros
        lastMicros = now
        return if (previous == null) 0 else (now - previous).coerceIn(0, 0xffff_ffffL).toInt()
    }

    fun touch(event: Event.Touch) {
        val held = contacts
        if (held != null && held.target.screen != event.target.screen) {
            // A touch sequence moved to another display: let go on the previous touch screen.
            send(held.target.report(held.fingers, cancel = true))
            contacts = null
        }
        send(event.target.report(event.fingers))
        val down = event.fingers.filter { it.down }
        contacts = if (down.isEmpty()) null else Event.Touch(event.target, down)
    }

    fun release() {
        contacts?.let { send(it.target.report(it.fingers, cancel = true)) }
        contacts = null
        drag?.let { pointer(it.copy(mask = 0)) }
        pressed.toList().asReversed().forEach { key(it, false) }
    }

    fun key(symbol: Int, down: Boolean) {
        if (down) pressed.add(symbol) else pressed.remove(symbol)
        send(keyMessage(symbol, down))
    }

    private fun keyMessage(symbol: Int, down: Boolean): ByteArray = cipher?.key(symbol, down, elapsed())
        ?: ByteBuffer.allocate(8).put(4).put(if (down) 1 else 0).putShort(0).putInt(symbol).array()

    fun text(text: String, current: () -> Boolean) {
        // The Mac accepts surrogate pairs as two Unicode keysyms, but drops a non-BMP scalar.
        for (unit in Normalizer.normalize(text.replace("\r\n", "\n"), Normalizer.Form.NFC)) {
            if (!current()) return
            val symbol = when (unit.code) {
                8 -> 0xff08
                9 -> 0xff09
                10, 13 -> 0xff0d
                27 -> 0xff1b
                127 -> 0xffff
                in 32..126, in 160..255 -> unit.code
                in 256..65535 -> 0x01000000 or unit.code
                else -> continue
            }
            send(keyMessage(symbol, true))
            send(keyMessage(symbol, false))
        }
    }

    fun gesture(event: Event.Gesture) {
        val x = event.x.coerceIn(0, 0xffff)
        val y = event.y.coerceIn(0, 0xffff)
        val value = if (event.value.isFinite()) event.value else 0.0
        when (event.kind) {
            1, 2 -> ByteBuffer.allocate(16).apply {
                // gestureBegin / gestureEnd: seriesType in event.phase
                put(0x17).put(0).putShort(12).putShort(1).putShort(event.kind.toShort())
                putInt(event.phase.toInt()).putShort(x.toShort()).putShort(y.toShort())
            }.array()
            3, 5 -> ByteBuffer.allocate(36).apply {
                put(0x17).put(0).putShort(32).putShort(2).putShort(event.kind.toShort())
                putDouble(value).putShort(x.toShort()).putShort(y.toShort())
                putLong(event.phase).putLong(event.mask)
            }.array()
            4, 7 -> ByteBuffer.allocate(16).apply {
                put(0x17).put(0).putShort(12).putShort(1).putShort(event.kind.toShort())
                putShort(x.toShort()).putShort(y.toShort())
            }.array()
            6 -> ByteBuffer.allocate(52).apply {
                // gesturePageSwipe: motion in event.phase, swipeMask in event.mask, progress in value
                put(0x17).put(0).putShort(48).putShort(1).putShort(6)
                putInt(event.phase.toInt()).putInt(event.mask.toInt())
                putFloat(value.toFloat())
                repeat(5) { putFloat(0f) } // positionX/Y, velocityX/Y/Z
                putInt(0).putInt(0) // flags, flavor
                putShort(x.toShort()).putShort(y.toShort())
            }.array()
            8 -> ByteBuffer.allocate(36).apply {
                put(0x17).put(0).putShort(32).putShort(1).putShort(8)
                putFloat(value.toFloat()).putFloat(0f).putFloat(0f)
                putInt(0).putInt(event.phase.toInt()).putInt(event.mask.toInt())
                putShort(x.toShort()).putShort(y.toShort())
            }.array()
            else -> return
        }.also(send)
    }

    fun pointer(event: Event.Pointer) {
        val (x, y, mask) = event
        if (mask and 0x78 != 0) {
            val dx = ((mask ushr 5) and 1) - ((mask ushr 6) and 1)
            val dy = ((mask ushr 3) and 1) - ((mask ushr 4) and 1)
            send(scrollPacket(x, y, dx * 10, dy * 10, phase = 0, momentumPhase = 0, flags = 0))
            return
        }
        // Standard RFB puts the middle button before the right one. Revision 889 swaps them.
        val buttons = (mask and 1) or ((mask and 2) shl 1) or ((mask and 4) ushr 1)
        drag = event.takeIf { buttons != 0 }
        send(cipher?.pointer(x, y, buttons, elapsed()) ?: ByteBuffer.allocate(6).apply {
            put(5).put(buttons.toByte()).putShort(x.toShort()).putShort(y.toShort())
        }.array())
    }

    fun scroll(event: Event.Scroll) {
        send(scrollPacket(event.x, event.y, event.deltaX, event.deltaY, event.phase, event.momentumPhase, event.flags))
    }

    private fun scrollPacket(
        x: Int,
        y: Int,
        deltaX: Int,
        deltaY: Int,
        phase: Int,
        momentumPhase: Int,
        flags: Int,
    ): ByteArray = ByteBuffer.allocate(58).apply {
        val pointsPerLine = 10
        val axes = intArrayOf(deltaX, deltaY, 0)
        put(0x17).put(0).putShort(54).putShort(1).putShort(11)
        axes.forEach { putShort((it / pointsPerLine).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()) }
        axes.forEach { putInt(((it.toLong() * 65536L) / pointsPerLine).coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()) }
        axes.forEach { putInt(it) }
        putInt(phase)
        putInt(momentumPhase)
        putInt(0) // scroll count
        putInt(flags)
        putShort(x.coerceIn(0, 0xffff).toShort())
        putShort(y.coerceIn(0, 0xffff).toShort())
    }.array()

    companion object {
        const val SCROLL_FLAG_INSTANT_MOUSER = 1 shl 0
        const val SCROLL_FLAG_CONTINUOUS = 1 shl 1
        const val SCROLL_FLAG_DIRECTION_INVERTED = 1 shl 2
    }
}
