// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.media

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioOutputTest {
    @Test fun audioClockStartsAtZeroAndTracksUnsignedRtpWrap() {
        val clock = AudioClock()

        assertEquals(0L, clock.presentationTimeUs(0xffff_ff00L))
        assertEquals(10_666L, clock.presentationTimeUs(0x0000_0100L))
    }

    @Test fun invalidSubmissionIsRejectedBeforeTheAudioOwnerIsOpened() {
        val output = AudioOutput { error("invalid packets must not open audio") }
        output.start()
        try {
            assertFalse(output.submit(ByteArray(3), 0))
        } finally {
            output.close()
        }
    }

    @Test fun audioOwnerReceivesCopiedPacketsAndLifecycleCallsAreIdempotent() {
        val received = CountDownLatch(1)
        var device: FakeAudioDevice? = null
        val output = AudioOutput {
            FakeAudioDevice { received.countDown() }.also { device = it }
        }
        output.start()
        try {
            val source = ByteArray(4) { it.toByte() }
            assertTrue(output.submit(source, 0))
            source[0] = 99
            assertTrue(received.await(2, TimeUnit.SECONDS))
            assertEquals(0, device!!.firstByte)
            output.reset()
            output.reset()
            output.stop()
            output.stop()
        } finally {
            output.close()
            output.close()
        }
    }

    private class FakeAudioDevice(private val onPlay: () -> Unit) : AudioDevice {
        var firstByte = -1

        override fun play(packet: AacEldPacket, current: () -> Boolean) {
            if (current()) {
                firstByte = packet.accessUnit[0].toInt()
                onPlay()
            }
        }

        override fun close() = Unit
    }
}
