// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package net.zzjin.luiginette.session

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class DigitizerTest {
    @Test fun macTouchUsesLittleEndianCoordinatesAndIncludesTheLiftedFinger() {
        val touch = Digitizer(0x1020304, 101, 101)
        val report = touch.report(listOf(Finger(4, 50f, 100f, true), Finger(0, 0f, 0f, false)))
        assertEquals(78, report.size)
        assertArrayEquals(byteArrayOf(0x26, 0, 74, 0, 1, 0), report.copyOf(6))
        assertArrayEquals(byteArrayOf(4, 3, 2, 1, 58, 0, 9, 2, 5, 0xc4.toByte(), -1, 127, -1, -1), report.copyOfRange(14, 28))
        assertArrayEquals(ByteArray(50), report.copyOfRange(28, 78))
    }

    @Test fun losingFocusCancelsOnlyTheContactsThatAreStillDown() {
        val packets = mutableListOf<ByteArray>()
        val writer = MacEvents(null) { packets += it }
        writer.touch(Event.Touch(Digitizer(1, 101, 101), listOf(Finger(4, 1f, 2f, true), Finger(0, 0f, 0f, false))))
        writer.release()
        writer.release()
        assertEquals(2, packets.size)
        assertEquals(1, packets.last()[21].toInt())
        assertEquals(4, packets.last()[23].toInt())
        assertEquals(64, packets.last()[76].toInt())
    }

    @Test fun changingDisplayCancelsTheFingersStillDownOnTheOldOne() {
        val packets = mutableListOf<ByteArray>()
        val writer = MacEvents(null) { packets += it }
        writer.touch(Event.Touch(Digitizer(77, 400, 300), listOf(Finger(0, 10f, 20f, true))))
        writer.touch(Event.Touch(Digitizer(78, 400, 300), listOf(Finger(0, 30f, 40f, true))))
        assertEquals(3, packets.size)
        val old = ByteBuffer.wrap(packets[1]).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(77, old.getInt(14))
        assertEquals(0, packets[1][23].toInt() and 0xc0)
        assertEquals(0x40, packets[1][76].toInt() and 0xff)
        val next = ByteBuffer.wrap(packets[2]).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(78, next.getInt(14))
        assertEquals(0xc0, packets[2][23].toInt() and 0xff)
    }

    @Test fun nonFiniteCoordinatesScaleToZero() {
        val touch = Digitizer(1, 101, 101)
        val report = touch.report(
            listOf(
                Finger(1, Float.POSITIVE_INFINITY, Float.NaN, true),
                Finger(2, Float.NEGATIVE_INFINITY, -1e30f, false),
            ),
        )
        val fields = ByteBuffer.wrap(report).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0xc1, report[23].toInt() and 0xff)
        assertEquals(0, fields.getShort(24).toInt() and 0xffff)
        assertEquals(0, fields.getShort(26).toInt() and 0xffff)
        assertEquals(0x02, report[28].toInt() and 0xff)
        assertEquals(0, fields.getShort(29).toInt() and 0xffff)
        assertEquals(0, fields.getShort(31).toInt() and 0xffff)
    }

    @Test fun eachContactCarriesItsOwnRangeAndCancelBits() {
        val touch = Digitizer(1, 101, 101)
        val report = touch.report(
            listOf(
                Finger(1, 50f, 100f, down = false, inRange = true),
                Finger(2, 50f, 100f, down = true, inRange = false),
                Finger(3, 50f, 100f, down = true, inRange = true, cancelled = true),
                Finger(4, 50f, 100f, down = false, inRange = false),
            ),
        )
        assertEquals(4, report[21].toInt())
        assertEquals(0x81, report[23].toInt() and 0xff) // in range, not touching
        assertEquals(0x42, report[28].toInt() and 0xff) // touching, not in range
        assertEquals(0x03, report[33].toInt() and 0xff) // cancelled clears both bits
        assertEquals(0x04, report[38].toInt() and 0xff) // lifted and out of range
        // Slot 2's cancel bit: 53 * 8 + 30 + 2 = 456 -> data byte 20 + 57, bit 0.
        assertEquals(1, report[77].toInt() and 1)
        assertEquals(0, report[76].toInt() and 0xff)
    }

    @Test fun emptyAndExtraContactsAreBoundedToFiveSlots() {
        val touch = Digitizer(1, 101, 101)
        val empty = touch.report(emptyList())
        assertEquals(78, empty.size)
        assertEquals(0, empty[21].toInt())
        val overflow = touch.report(
            listOf(
                Finger(0, 0f, 0f, true),
                Finger(1, 1f, 1f, true),
                Finger(2, 2f, 2f, true),
                Finger(3, 3f, 3f, true),
                Finger(4, 4f, 4f, true),
                Finger(5, 5f, 5f, true), // out of range
                Finger(6, 6f, 6f, true), // out of range
                Finger(2, 9f, 9f, true), // duplicate id
                Finger(-1, 7f, 7f, true), // out of range
            ),
        )
        assertEquals(5, overflow[21].toInt())
        assertEquals(listOf(0, 1, 2, 3, 4), (0 until 5).map { overflow[23 + it * 5].toInt() and 0x1f })
    }
}
