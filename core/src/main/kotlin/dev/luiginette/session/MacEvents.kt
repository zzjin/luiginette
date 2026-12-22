// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of ARDSessionCore's input path, X11Keysym and ClientMessages.

package dev.luiginette.session

import dev.luiginette.crypto.InputCipher
import java.nio.ByteBuffer
import java.text.Normalizer

internal sealed interface Event {
    data class Key(val symbol: Int, val down: Boolean) : Event
    data class Pointer(val x: Int, val y: Int, val mask: Int) : Event
    class Touch(val target: Digitizer, val fingers: List<Finger>) : Event
    class Text(val value: String) : Event
    class Clipboard(val value: dev.luiginette.clipboard.ClipboardContent) : Event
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
            send(keyMessage(symbol, true) + keyMessage(symbol, false))
        }
    }

    fun gesture(event: Event.Gesture) {
        val x = event.x.coerceIn(0, 0xffff)
        val y = event.y.coerceIn(0, 0xffff)
        when (event.kind) {
            3, 5 -> ByteBuffer.allocate(36).apply {
                put(0x17).put(0).putShort(32).putShort(2).putShort(event.kind.toShort())
                putDouble(event.value).putShort(x.toShort()).putShort(y.toShort())
                putLong(event.phase).putLong(event.mask)
            }.array()
            4, 7 -> ByteBuffer.allocate(16).apply {
                put(0x17).put(0).putShort(12).putShort(1).putShort(event.kind.toShort())
                putShort(x.toShort()).putShort(y.toShort())
            }.array()
            8 -> ByteBuffer.allocate(36).apply {
                put(0x17).put(0).putShort(32).putShort(1).putShort(8)
                putFloat(event.value.toFloat()).putFloat(0f).putFloat(0f)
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
            send(scroll(x, y, dx, dy))
            return
        }
        // Standard RFB puts the middle button before the right one. Revision 889 swaps them.
        val buttons = (mask and 1) or ((mask and 2) shl 1) or ((mask and 4) ushr 1)
        drag = event.takeIf { buttons != 0 }
        send(cipher?.pointer(x, y, buttons, elapsed()) ?: ByteBuffer.allocate(6).apply {
            put(5).put(buttons.toByte()).putShort(x.toShort()).putShort(y.toShort())
        }.array())
    }

    private fun scroll(x: Int, y: Int, dx: Int, dy: Int): ByteArray = ByteBuffer.allocate(58).apply {
        put(0x17).put(0).putShort(54).putShort(1).putShort(11)
        val axes = intArrayOf(dx, dy, 0)
        axes.forEach { putShort(it.toShort()) }
        axes.forEach { putInt(it shl 16) }
        axes.forEach { putInt(it * 10) }
        putLong(0).putLong(0) // Discrete wheel ticks do not form a momentum gesture.
        putShort(x.toShort()).putShort(y.toShort())
    }.array()
}
