// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's DigitizerReport and ClientMessage.hidReport.

package net.zzjin.luiginette.session

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The stable contact identifier is independent of MotionEvent's changing pointer indices. */
data class Finger(val id: Int, val x: Float, val y: Float, val down: Boolean)

internal class Digitizer(val screen: Int, val width: Int, val height: Int) {
    /** Unlike other client messages, the header and the entire HID report are little-endian. */
    fun report(contacts: List<Finger>, cancel: Boolean = false): ByteArray {
        require(contacts.size in 1..5 && contacts.distinctBy { it.id }.size == contacts.size)
        val data = ByteBuffer.allocate(78).order(ByteOrder.LITTLE_ENDIAN)
        data.put(0x26).put(0).putShort(74).putShort(1).putLong(0).putInt(screen).putShort(58)
        data.put(9).put(contacts.size.toByte()).put(5)
        for ((slot, finger) in contacts.withIndex()) {
            require(finger.id in 0..4)
            val bits = if (finger.down && !cancel) 0xc0 else 0
            data.put((bits or finger.id).toByte())
            data.putShort(scale(finger.x, width)).putShort(scale(finger.y, height))
            if (cancel) {
                // The seventh five-bit group beginning at byte 53 carries cancellation by slot.
                val bit = 53 * 8 + 30 + slot
                val index = 20 + bit / 8
                data.put(index, (data[index].toInt() or (1 shl (bit % 8))).toByte())
            }
        }
        return data.array()
    }

    private fun scale(pixel: Float, extent: Int): Short =
        ((pixel.toDouble() / maxOf(extent - 1, 1)).coerceIn(0.0, 1.0) * 65535).toInt().toShort()
}
