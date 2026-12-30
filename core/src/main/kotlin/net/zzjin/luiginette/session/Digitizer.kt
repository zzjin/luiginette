// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's DigitizerReport and ClientMessage.hidReport.

package net.zzjin.luiginette.session

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The stable contact identifier is independent of MotionEvent's changing pointer indices. */
data class Finger(
    val id: Int,
    val x: Float,
    val y: Float,
    val down: Boolean,
    val inRange: Boolean = down,
    val cancelled: Boolean = false,
) {
    constructor(id: Int, x: Float, y: Float, down: Boolean) : this(id, x, y, down, down, false)
}

internal class Digitizer(val screen: Int, val width: Int, val height: Int) {
    /** Unlike other client messages, the header and the entire HID report are little-endian. */
    fun report(contacts: List<Finger>, cancel: Boolean = false): ByteArray {
        val fingers = contacts.filter { it.id in 0..4 }.distinctBy { it.id }.take(5)
        val data = ByteBuffer.allocate(78).order(ByteOrder.LITTLE_ENDIAN)
        data.put(0x26).put(0).putShort(74).putShort(1).putLong(0).putInt(screen).putShort(58)
        data.put(9).put(fingers.size.toByte()).put(5)
        for ((slot, finger) in fingers.withIndex()) {
            val slotCancel = cancel || finger.cancelled
            val touching = finger.down && !slotCancel
            val range = finger.inRange && !slotCancel
            val bits = (if (touching) 0x40 else 0) or (if (range) 0x80 else 0)
            data.put((bits or (finger.id and 0x1f)).toByte())
            data.putShort(scale(finger.x, width)).putShort(scale(finger.y, height))
            if (slotCancel) {
                // The seventh five-bit group beginning at byte 53 carries cancellation by slot.
                val bit = 53 * 8 + 30 + slot
                val index = 20 + bit / 8
                data.put(index, (data[index].toInt() or (1 shl (bit % 8))).toByte())
            }
        }
        return data.array()
    }

    private fun scale(pixel: Float, extent: Int): Short {
        if (!pixel.isFinite()) return 0
        val fraction = pixel.toDouble() / maxOf(extent - 1, 1)
        if (!fraction.isFinite()) return 0
        return (fraction.coerceIn(0.0, 1.0) * 65535).toInt().toShort()
    }
}
