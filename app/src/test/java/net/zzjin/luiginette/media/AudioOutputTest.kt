// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.media

import java.util.concurrent.CopyOnWriteArrayList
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

    @Test fun audioClockJumpUsesSignedWrapDistance() {
        val clock = AudioClock()
        assertEquals(0L, clock.presentationTimeUs(0xffff_ff00L))
        val expected = 0x0000_00e0L
        // Normal 32-bit wrap to the next packet.
        assertFalse(clock.jumped(expected))
        // A small negative jitter (-480 samples) is not a one-second discontinuity.
        assertFalse(clock.jumped(0xffff_ff00L))
        // Forward and backward jumps of at least one second are discontinuities.
        assertTrue(clock.jumped((expected + AacEldPacket.SAMPLE_RATE.toLong()) and 0xffff_ffffL))
        assertTrue(clock.jumped((expected - AacEldPacket.SAMPLE_RATE.toLong()) and 0xffff_ffffL))
        // Half-range distance (Int.MIN_VALUE wrapped) is still a jump, without abs overflow.
        assertTrue(clock.jumped((expected + 0x8000_0000L) and 0xffff_ffffL))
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

    @Test fun playoutCushionPadsSilenceAdaptsAndStaysFrameAligned() {
        val cushion = PlayoutCushion()
        assertEquals(6, cushion.targetPackets)

        val lead = cushion.admit(0L)
        assertEquals(6, lead)
        assertEquals(6 * PlayoutCushion.PCM_PACKET_BYTES, cushion.queuedBytes)
        assertEquals(8, cushion.targetPackets)
        assertEquals(0, cushion.underruns)

        val data = ByteArray(PlayoutCushion.PCM_PACKET_BYTES * 2) { 0x5a }
        assertEquals(data.size, cushion.append(data))

        val all = ByteArray(cushion.queuedBytes)
        assertEquals(all.size, cushion.copyOut(all, all.size))
        val leadInBytes = 6 * PlayoutCushion.PCM_PACKET_BYTES
        assertTrue(all.take(leadInBytes).all { it == 0.toByte() })
        assertTrue(all.drop(leadInBytes).all { it == 0x5a.toByte() })
        assertEquals(0, cushion.queuedBytes % PlayoutCushion.SAMPLE_FRAME_BYTES)

        val leadOnUnderrun = cushion.onUnderrun()
        assertEquals(8, leadOnUnderrun)
        assertEquals(10, cushion.targetPackets)
        assertEquals(1, cushion.underruns)
        assertEquals(0, cushion.queuedBytes % PlayoutCushion.SAMPLE_FRAME_BYTES)

        repeat(20) { cushion.onUnderrun() }
        assertEquals(PlayoutCushion.MAX_TARGET_PACKETS, cushion.targetPackets)
        assertEquals(0, cushion.queuedBytes % PlayoutCushion.SAMPLE_FRAME_BYTES)
    }

    @Test fun playoutCushionShrinksAfterCalmWindows() {
        val cushion = PlayoutCushion()
        cushion.admit(0L)
        assertEquals(8, cushion.targetPackets)

        cushion.noteStableFrames(499)
        assertEquals(8, cushion.targetPackets)
        cushion.noteStableFrames(1)
        assertEquals(7, cushion.targetPackets)
        cushion.noteStableFrames(500)
        assertEquals(6, cushion.targetPackets)
        cushion.noteStableFrames(500)
        assertEquals(6, cushion.targetPackets)
    }

    @Test fun playoutCushionDropsWholeOldestPacketsOnBacklog() {
        val cushion = PlayoutCushion()
        cushion.admit(0L)
        val packet = PlayoutCushion.PCM_PACKET_BYTES
        val packets = 20
        val data = ByteArray(packet * packets)
        for (i in 0 until packets) {
            java.util.Arrays.fill(data, i * packet, (i + 1) * packet, (i + 1).toByte())
        }
        cushion.append(data)
        assertEquals(26 * packet, cushion.queuedBytes)

        val dropped = cushion.enforceBacklog()
        assertEquals(18, dropped)
        assertEquals(18, cushion.droppedPackets)
        assertEquals(8 * packet, cushion.queuedBytes)
        assertEquals(0, cushion.queuedBytes % PlayoutCushion.SAMPLE_FRAME_BYTES)

        val kept = ByteArray(cushion.queuedBytes)
        cushion.copyOut(kept, kept.size)
        // Oldest 18 packets (6 silence + 12 data packets) were dropped; newest 8 data packets remain.
        for (i in 0 until 8) {
            val expected = (12 + i + 1).toByte()
            assertEquals(expected, kept[i * packet])
            assertEquals(expected, kept[(i + 1) * packet - 1])
        }
    }

    @Test fun playoutCushionConsumeKeepsStereoFrameAlignment() {
        val cushion = PlayoutCushion()
        cushion.admit(0L)
        val before = cushion.queuedBytes
        cushion.consume(3)
        assertEquals(before, cushion.queuedBytes)
        cushion.consume(4)
        assertEquals(before - 4, cushion.queuedBytes)
        assertEquals(0, cushion.queuedBytes % PlayoutCushion.SAMPLE_FRAME_BYTES)
    }

    @Test fun muteAndFlushForNewStreamKeepPlaybackEnabled() {
        val device = RecordingDevice()
        var opens = 0
        val output = AudioOutput {
            opens++
            device
        }
        output.start()
        try {
            assertTrue(output.submit(ByteArray(4), 0))
            assertTrue(device.played.await(2, TimeUnit.SECONDS))

            output.setMuted(true)
            assertTrue(output.muted)
            assertTrue(waitUntil { device.muted == true })

            output.flushForNewStream()
            assertTrue(device.flushed.await(2, TimeUnit.SECONDS))
            assertEquals(0, device.closes)
            assertEquals(1, opens)
            // Still enabled after flushing for a new stream, and the same device is reused.
            assertTrue(output.submit(ByteArray(4), 480))

            output.setMuted(false)
            assertFalse(output.muted)
            assertTrue(waitUntil { device.muted == false })
            assertEquals(0, device.closes)
        } finally {
            output.close()
        }
    }

    @Test fun audioOutputQueueDropsOldestQueuedFrameWhenFull() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val done = CountDownLatch(1)
        val played = CopyOnWriteArrayList<Long>()
        val output = AudioOutput {
            object : AudioDevice {
                override fun play(packet: AacEldPacket, current: () -> Boolean) {
                    if (played.isEmpty()) {
                        entered.countDown()
                        release.await(2, TimeUnit.SECONDS)
                    }
                    played.add(packet.timestamp)
                    if (played.size >= 25) done.countDown()
                }

                override fun close() = Unit
            }
        }
        output.start()
        try {
            assertTrue(output.submit(ByteArray(4), 0))
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            // First frame is blocked in play; these 24 fill the bounded queue.
            for (i in 1..24) assertTrue(output.submit(ByteArray(4), i * 480L))
            // The 25th queued frame evicts the oldest queued frame (timestamp 480).
            assertTrue(output.submit(ByteArray(4), 25 * 480L))
            release.countDown()
            assertTrue(done.await(2, TimeUnit.SECONDS))
            assertEquals(25, played.size)
            assertFalse(played.contains(480L))
            assertTrue(played.contains(25 * 480L))
        } finally {
            release.countDown()
            output.close()
        }
    }

    @Test fun transientPlaybackFailuresAreToleratedUntilTheThreshold() {
        val played = CountDownLatch(1)
        val failed = CountDownLatch(1)
        var attempts = 0
        val output = AudioOutput {
            object : AudioDevice {
                override fun play(packet: AacEldPacket, current: () -> Boolean) {
                    if (attempts++ < 3) error("corrupt packet")
                    played.countDown()
                }

                override fun close() = Unit
            }
        }
        output.onFailure = { failed.countDown() }
        output.start()
        try {
            for (i in 0 until 4) assertTrue(output.submit(ByteArray(4), i * 480L))
            assertTrue(played.await(2, TimeUnit.SECONDS))
            assertFalse(failed.await(200, TimeUnit.MILLISECONDS))
            assertEquals(4, attempts)
        } finally {
            output.close()
        }
    }

    @Test fun repeatedPlaybackFailuresStopOutput() {
        val failed = CountDownLatch(1)
        var attempts = 0
        val output = AudioOutput {
            object : AudioDevice {
                override fun play(packet: AacEldPacket, current: () -> Boolean) {
                    attempts++
                    error("device failed")
                }

                override fun close() = Unit
            }
        }
        output.onFailure = { failed.countDown() }
        output.start()
        try {
            for (i in 0 until 8) assertTrue(output.submit(ByteArray(4), i * 480L))
            assertTrue(failed.await(2, TimeUnit.SECONDS))
            assertEquals(8, attempts)
        } finally {
            output.close()
        }
    }

    @Test fun openingFailureStopsImmediately() {
        val failed = CountDownLatch(1)
        val output = AudioOutput { error("no audio route") }
        output.onFailure = { failed.countDown() }
        output.start()
        try {
            assertTrue(output.submit(ByteArray(4), 0))
            assertTrue(failed.await(2, TimeUnit.SECONDS))
        } finally {
            output.close()
        }
    }

    private fun waitUntil(timeoutMs: Long = 2_000, condition: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline) {
            if (condition()) return true
            Thread.sleep(5)
        }
        return condition()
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

    private class RecordingDevice : AudioDevice {
        val played = CountDownLatch(1)
        val flushed = CountDownLatch(1)
        @Volatile var muted: Boolean? = null
        @Volatile var closes = 0

        override fun play(packet: AacEldPacket, current: () -> Boolean) {
            played.countDown()
        }

        override fun setMuted(muted: Boolean) {
            this.muted = muted
        }

        override fun flushStream() {
            flushed.countDown()
        }

        override fun close() {
            closes++
        }
    }
}
