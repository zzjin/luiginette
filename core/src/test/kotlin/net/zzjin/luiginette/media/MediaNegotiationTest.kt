// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation tests for Marionette's ARDProtocol media negotiation.

package net.zzjin.luiginette.media

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaNegotiationTest {
    @Test fun offerProtobufsMatchSwiftCapturedOfferTests() {
        // Digests of the two captured blobs in ARDProtocolTests/CapturedOfferTests.swift.
        fun digest(blob: ByteArray) = java.security.MessageDigest.getInstance("SHA-256")
            .digest(blob).joinToString("") { "%02x".format(it) }
        val key = MediaKey(ByteArray(46))
        val video = MediaVideo(3023179925L, MediaLegKeys(key, key), 1600, 1000, MediaVideoCodec.HEVC, 4)
        assertEquals("99b2d22996f92d3e672a0926869959e7e60b8be4442b1f385b7178ac54d01a7b",
            digest(MediaNegotiation.audioBlob(3606155525L)))
        assertEquals("70d7818f10259b632347533ebbbf65277b30488c686093717269e0a25762da29",
            digest(MediaNegotiation.videoBlob(video)))
    }

    @Test fun constrainedModeFitsPointsBeforeAndAfterClampingAndDisablesHdr() {
        for ((request, expected) in listOf(
            MediaNegotiation.DisplayRequest(1440, 900, 2, true) to (2880 to 1792),
            MediaNegotiation.DisplayRequest(8192, 8192, 2) to (3840 to 2144),
            MediaNegotiation.DisplayRequest(800, 600, 2) to (1600 to 1184),
            MediaNegotiation.DisplayRequest(1, 1) to (192 to 192),
        )) {
            val fitted = MediaNegotiation.fitRequest(request, 5)
            val config = MediaNegotiation.setDisplayConfiguration(listOf(fitted))
            val offer = MediaNegotiation.parseOffer(MediaNegotiation.offer(
                request.width, request.height, request.scale, MediaVideoCodec.HEVC, true, 2, 5,
            ))
            assertEquals(5, offer.bandwidthProfile)
            assertFalse(fitted.hdr)
            assertEquals(expected, fitted.width * fitted.scale to fitted.height * fitted.scale)
            assertEquals(expected, u32(config, 168).toInt() to u32(config, 172).toInt())
            assertTrue(offer.videos.all { !it.offersHdr && (it.width to it.height) == expected })
        }
    }

    @Test fun anOfferRoundTripsItsBoundedFields() {
        val message = MediaNegotiation.offer(1440, 900, 2)
        val parsed = MediaNegotiation.parseOffer(message)

        assertEquals(0x1c, message[0].toInt() and 0xff)
        assertEquals(message.size - 4, u16(message, 2))
        assertEquals(3, u16(message, 4))
        assertEquals(0x5, parsed.flags)
        assertEquals(1, parsed.videos.size)
        assertEquals(MediaVideoCodec.H264, parsed.video.codec)
        assertEquals(1, parsed.video.tilesPerFrame)
        assertFalse(parsed.video.offersHdr)
        assertEquals(2880, parsed.video.width)
        assertEquals(1800, parsed.video.height)
        assertEquals(46, parsed.video.keys.viewerToServer.bytes.size)
        assertEquals(46, parsed.audioKeys.serverToViewer.bytes.size)
    }

    @Test fun smallRetinaRequestsUseTheSamePixelsAtOneX() {
        val message = MediaNegotiation.offer(402, 874, 2)
        val parsed = MediaNegotiation.parseOffer(message)

        assertEquals(804, parsed.video.width)
        assertEquals(1748, parsed.video.height)
    }

    @Test fun displayConfigurationHasTheAppleDescriptorAndFittingRules() {
        val message = MediaNegotiation.setDisplayConfiguration(1440, 900, 2, dynamic = true)
        assertEquals(0x1d, message[0].toInt() and 0xff)
        assertEquals(message.size - 4, u16(message, 2))
        assertEquals(1, u16(message, 4))
        assertEquals(1, u16(message, 6))
        assertEquals(1, u32(message, 12 + 0x7a)) // dynamic descriptor flag
        assertEquals(3840, u32(message, 12 + 0x8a))
        assertEquals(2160, u32(message, 12 + 0x8e))
        assertEquals(5, u16(message, 12 + 0x9a))

        // HDR requests are encoded in the mode list (isHDR word per mode).
        val hdr = MediaNegotiation.setDisplayConfiguration(
            listOf(MediaNegotiation.DisplayRequest(1000, 700, scale = 1, hdr = true)),
        )
        assertEquals(1, u32(hdr, 12 + 0x9c + 24)) // first mode isHDR word
    }

    @Test fun twoDisplaysAndHevcHdrOffersRoundTrip() {
        val message = MediaNegotiation.offer(1440, 900, 2, codec = MediaVideoCodec.HEVC, hdr = true, legs = 2)
        val parsed = MediaNegotiation.parseOffer(message)
        assertEquals(2, parsed.videos.size)
        assertEquals(MediaVideoCodec.HEVC, parsed.video.codec)
        assertTrue(parsed.video.offersHdr)
        assertTrue(parsed.flags and 0x2 != 0)
        val config = MediaNegotiation.setDisplayConfiguration(
            listOf(
                MediaNegotiation.DisplayRequest(800, 600),
                MediaNegotiation.DisplayRequest(800, 600),
            ),
        )
        assertEquals(2, u16(config, 6))
        assertThrows(IllegalArgumentException::class.java) {
            MediaNegotiation.setDisplayConfiguration(
                listOf(
                    MediaNegotiation.DisplayRequest(800, 600),
                    MediaNegotiation.DisplayRequest(800, 600),
                    MediaNegotiation.DisplayRequest(800, 600),
                ),
            )
        }
    }

    @Test fun malformedOfferLengthsAreRejectedBeforePlistParsing() {
        val message = MediaNegotiation.offer(800, 600, 1)
        val malformed = message.copyOf().also { it[3] = (it[3].toInt() + 1).toByte() }
        assertThrows(IllegalArgumentException::class.java) { MediaNegotiation.parseOffer(malformed) }
    }

    @Test fun offerReusesSessionIdAndEncodesPerLegHdrAndNonZeroSsrcs() {
        val session = java.util.UUID.randomUUID()
        val message = MediaNegotiation.offerPixels(
            listOf(1600 to 1000, 1280 to 800),
            MediaVideoCodec.HEVC,
            listOf(true, false),
            sessionId = session,
        )
        val parsed = MediaNegotiation.parseOffer(message)
        assertEquals(session, parsed.sessionId)
        assertEquals(listOf(true, false), parsed.videos.map { it.offersHdr })
        assertTrue(parsed.audioSsrc != 0L)
        assertTrue(parsed.videos.all { it.ssrc != 0L })
        val single = MediaNegotiation.offer(
            800, 600, 1, MediaVideoCodec.HEVC, false, 1, 7, session,
        )
        assertEquals(session, MediaNegotiation.parseOffer(single).sessionId)
    }

    private fun u16(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xff) shl 8) or (bytes[offset + 1].toInt() and 0xff)

    private fun u32(bytes: ByteArray, offset: Int): Long =
        (u16(bytes, offset).toLong() shl 16) or u16(bytes, offset + 2).toLong()
}

class RtpPacketTest {
    @Test fun parsesAppleControlExtensionAndFlags() {
        val packet = bytes(
            "90 64 00 01 00 00 00 01 00 00 00 02 " +
                "93 01 00 01 00 fa 00 07 aa",
        )
        val parsed = RtpPacket.parse(packet)

        assertEquals(100, parsed.payloadType)
        assertEquals(1, parsed.sequence)
        assertEquals(1L, parsed.timestamp)
        assertEquals(2L, parsed.ssrc)
        assertEquals(250, parsed.mediaControl?.framePacketCount)
        assertEquals(7, parsed.mediaControl?.frameSequence)
        assertArrayEquals(byteArrayOf(0xaa.toByte()), parsed.payload)
    }

    @Test fun readsTimestampBeforeFrameWordsAndStripsPadding() {
        val packet = bytes(
            "b0 64 00 01 00 00 00 01 00 00 00 02 " +
                "93 03 00 02 78 56 34 12 00 fa 00 07 aa 00 00 03",
        )
        val parsed = RtpPacket.parse(packet)

        assertEquals(0x12345678L, parsed.mediaControl?.longTermReferenceTimestamp)
        assertEquals(250, parsed.mediaControl?.framePacketCount)
        assertFalse(parsed.wantsAcknowledgement)
        assertArrayEquals(byteArrayOf(0xaa.toByte()), parsed.payload)
    }

    @Test fun rejectsMalformedRtpBeforeIndexing() {
        assertThrows(IllegalArgumentException::class.java) { RtpPacket.parse(ByteArray(5)) }
        assertThrows(IllegalArgumentException::class.java) {
            RtpPacket.parse(byteArrayOf(0x40) + ByteArray(11))
        }
        assertThrows(IllegalArgumentException::class.java) {
            RtpPacket.parse(bytes("90 64 00 01 00 00 00 01 00 00 00 02 93 01 00 ff 00"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            RtpPacket.parse(bytes("a0 64 00 01 00 00 00 01 00 00 00 02 01 09"))
        }
    }

    @Test fun skipsUnknownRtpHeaderExtensions() {
        val parsed = RtpPacket.parse(bytes("90 64 00 01 00 00 00 01 00 00 00 02 be de 00 01 aa bb cc dd cc"))
        assertEquals(null, parsed.mediaControl)
        assertArrayEquals(byteArrayOf(0xcc.toByte()), parsed.payload)
    }

    @Test fun truncatedAppleExtensionKeepsPayloadAndDropsMediaControl() {
        val parsed = RtpPacket.parse(bytes(
            "90 64 00 01 00 00 00 01 00 00 00 02 " +
                "93 03 00 01 78 56 34 12 aa",
        ))
        assertEquals(null, parsed.mediaControl)
        assertFalse(parsed.wantsAcknowledgement)
        assertFalse(parsed.isRefresh)
        assertArrayEquals(byteArrayOf(0xaa.toByte()), parsed.payload)
    }

    private fun bytes(value: String): ByteArray = value.split(Regex("\\s+")).map { it.toInt(16).toByte() }.toByteArray()
}

class MediaReplyTest {
    @Test fun parsesPortsAndHdrFlags() {
        val body = bytes(
            "00 01 00 01 00 00 00 00 " +
                "17 0c 00 00 00 01 17 0d 00 00 00 03 17 0e 00 00 00 03 " +
                "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00",
        )
        val parsed = MediaReply.parse(body) as MediaReply.Ports
        assertEquals(5900, parsed.audio)
        assertEquals(5901, parsed.video)
        assertEquals(5902, parsed.secondVideo)
        assertEquals(listOf(true, true), parsed.hdr)
    }

    @Test fun parsesAnswerFailureAndUnknownMessages() {
        val answer = bytes("00 02 00 01 00 00 00 00 00 03 00 02 00 00 00 00 00 00 00 00 00 00 00")
        assertEquals(1, (MediaReply.parse(answer) as MediaReply.Answer).videoLegs)

        val failure = bytes("00 03 00 01 00 00 00 00 00 00 00 01 00 00 00 01")
        assertTrue((MediaReply.parse(failure) as MediaReply.Failure).failure is MediaFailure.HeldByAnotherViewer)

        val unknown = bytes("00 63 00 01 00 00 00 00")
        assertEquals(99, (MediaReply.parse(unknown) as MediaReply.Unknown).type)
    }

    @Test fun rejectsOversizedOrTruncatedMediaReplies() {
        assertThrows(IllegalArgumentException::class.java) { MediaReply.parse(ByteArray(7)) }
        assertThrows(IllegalArgumentException::class.java) {
            MediaReply.parse(bytes("00 01 00 01 00 00 00 00 17 0c"))
        }
    }

    private fun bytes(value: String): ByteArray = value.split(Regex("\\s+")).map { it.toInt(16).toByte() }.toByteArray()
}
