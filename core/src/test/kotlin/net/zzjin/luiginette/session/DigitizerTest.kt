// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package net.zzjin.luiginette.session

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
}
