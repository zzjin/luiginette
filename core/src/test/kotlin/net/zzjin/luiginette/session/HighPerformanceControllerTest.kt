// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package net.zzjin.luiginette.session

import net.zzjin.luiginette.media.MediaNegotiation
import net.zzjin.luiginette.media.MediaVideoCodec
import net.zzjin.luiginette.media.SrtpSession
import net.zzjin.luiginette.session.HighPerformanceController.Outcome
import net.zzjin.luiginette.session.HighPerformanceController.State
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class HighPerformanceControllerTest {
    private val config = MediaNegotiation.setDisplayConfiguration(800, 600)
    private val sizes = listOf(800 to 600)
    private val answer = ByteBuffer.allocate(18).putShort(2).array()
    private fun ports(audio: Int, video: Int, second: Int = 0) = ByteBuffer.allocate(36)
        .putShort(1).putShort(1).putInt(0).putShort(audio.toShort()).putInt(1)
        .putShort(video.toShort()).putInt(3).putShort(second.toShort()).putInt(if (second == 0) 0 else 1).array()

    @Test fun sendsOneOfferAndRepeatsEncodingsOnlyOnAnswer() {
        val sent = mutableListOf<ByteArray>()
        HighPerformanceController({ sent += it }, MediaVideoCodec.HEVC, hdr = true, legs = 2).use { hp ->
            hp.start(config)
            assertFalse(hp.sendOffer(sizes))
            val announcement = ports(5900, 5901, 5902)
            assertEquals(Outcome.WaitingForLayout, hp.mediaReply(announcement))
            assertFalse(hp.sendOffer(sizes))
            assertTrue(hp.sendOffer(sizes + (900 to 700)))
            assertEquals(Outcome.Ignored, hp.mediaReply(announcement))
            assertFalse(hp.sendOffer(sizes + sizes))
            val offer = MediaNegotiation.parseOffer(sent.last())
            assertEquals(listOf(true, false), offer.videos.map { it.offersHdr })
            val twoLegs = answer.copyOf(19).also { it[13] = 1 }
            assertEquals(Outcome.Started, hp.mediaReply(twoLegs))
            assertEquals(Outcome.Ignored, hp.mediaReply(twoLegs))
            assertEquals(listOf(0x1d, 2, 0x1c, 2), sent.map { it.first().toInt() })
            assertArrayEquals(sent[1], sent[3])
            assertEquals(0x3f2, ByteBuffer.wrap(sent[1]).getInt(4))
        }
    }

    @Test fun rejectsPrivilegedDuplicateAndMissingPortsAndWrongAnswerLegCount() {
        for (body in listOf(ports(5900, 5901, 80), ports(5900, 5901, 5900), ports(5900, 5901))) {
            HighPerformanceController({}, legs = 2).use { hp ->
                hp.start(config)
                assertTrue(hp.mediaReply(body) is Outcome.Failed)
            }
        }
        HighPerformanceController({}, legs = 2).use { hp ->
            hp.start(config)
            hp.mediaReply(ports(5900, 5901, 5902))
            assertTrue(hp.sendOffer(sizes + sizes))
            assertTrue(hp.mediaReply(answer) is Outcome.Failed)
        }
    }

    @Test fun occupiedPortPreventsAnOffer() {
        DatagramSocket().use { occupied ->
            val sent = mutableListOf<ByteArray>()
            HighPerformanceController({ sent += it }, remoteAddress = InetAddress.getLoopbackAddress()).use { hp ->
                hp.start(config)
                hp.mediaReply(ports(1024, occupied.localPort))
                assertThrows(Exception::class.java) { hp.sendOffer(sizes) }
                assertEquals(State.FAILED, hp.state)
                assertEquals(2, sent.size)
                assertEquals(null, hp.pipeline)
            }
        }
    }

    @Test fun reconfigureReusesSessionIdAndAcceptsDynamicLayoutOrResentPorts() {
        val sent = mutableListOf<ByteArray>()
        val config2 = MediaNegotiation.setDisplayConfiguration(1000, 700)
        val newSizes = listOf(1000 to 700)
        HighPerformanceController({ sent += it }, MediaVideoCodec.HEVC, hdr = true).use { hp ->
            hp.start(config)
            assertEquals(Outcome.WaitingForLayout, hp.mediaReply(ports(5900, 5901)))
            assertTrue(hp.sendOffer(sizes))
            val firstId = MediaNegotiation.parseOffer(sent.last()).sessionId
            assertEquals(Outcome.Started, hp.mediaReply(answer))

            hp.reconfigure(config2, MediaVideoCodec.HEVC)
            assertEquals(State.WAITING_RECONFIGURE_LAYOUT, hp.state)
            assertEquals(0x1d, sent.last().first().toInt())
            // A Mac may re-announce ports during the dynamic display change.
            assertEquals(Outcome.WaitingForLayout, hp.mediaReply(ports(5910, 5911)))
            assertEquals(5911, hp.ports?.video)
            assertTrue(hp.sendOffer(newSizes))
            val second = MediaNegotiation.parseOffer(sent.last())
            assertEquals(firstId, second.sessionId)
            assertEquals(1000, second.video.width)
            assertEquals(700, second.video.height)
            assertEquals(Outcome.Started, hp.mediaReply(answer))
            assertEquals(State.STARTED, hp.state)
        }
    }

    @Test fun hdrByLegOverrideSelectsHdrIndependentlyPerLeg() {
        val sent = mutableListOf<ByteArray>()
        HighPerformanceController(
            { sent += it }, MediaVideoCodec.HEVC, hdr = false, legs = 2,
            hdrByLegOverride = listOf(true, false),
        ).use { hp ->
            hp.start(config)
            hp.mediaReply(ports(5900, 5901, 5902))
            assertTrue(hp.sendOffer(sizes + (800 to 600)))
            val offer = MediaNegotiation.parseOffer(sent.last())
            assertEquals(listOf(true, false), offer.videos.map { it.offersHdr })
        }
    }

    @Test fun firstPictureCanArriveAsSoonAsTheMacReadsTheOffer() {
        val loopback = InetAddress.getLoopbackAddress()
        val received = CountDownLatch(1)
        val port = DatagramSocket().use { it.localPort }
        HighPerformanceController(send = { message ->
            if (message.first().toInt() == 0x1c) {
                val offer = MediaNegotiation.parseOffer(message)
                assertEquals(5, offer.bandwidthProfile)
                val sender = SrtpSession(SrtpSession.Direction.OUTBOUND, offer.video.keys.serverToViewer.bytes)
                val units = listOf(byteArrayOf(0x67, 0x42, 0, 31), byteArrayOf(0x68, 1, 2), byteArrayOf(0x65, 1, 2))
                DatagramSocket().use { socket ->
                    units.forEachIndexed { index, unit ->
                        val header = if (index == units.lastIndex) 0x80fb else 0x807b
                        val rtp = ByteBuffer.allocate(12 + unit.size).putShort(header.toShort())
                            .putShort((index + 1).toShort()).putInt(100).putInt(5).put(unit).array()
                        val bytes = sender.protect(rtp)
                        socket.send(DatagramPacket(bytes, bytes.size, loopback, port))
                    }
                }
            }
        }, remoteAddress = loopback, audio = false, onPicture = { received.countDown() }, bandwidthProfile = 5).use { hp ->
            hp.start(config)
            hp.mediaReply(ports(1024, port))
            assertTrue(hp.sendOffer(sizes))
            assertTrue(received.await(2, TimeUnit.SECONDS))
            assertEquals(State.OFFER_SENT, hp.state)
            assertEquals(Outcome.Started, hp.mediaReply(answer))
        }
    }
}
