// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin/JVM adaptation of Marionette's bounded MediaReply parser.

package net.zzjin.luiginette.media

/** The failure kinds named by Apple's media-stream answer. */
sealed class MediaFailure {
    data object HeldByAnotherViewer : MediaFailure()
    data object NoConfiguration : MediaFailure()
    data class Other(val kind: Long, val subCode: Long) : MediaFailure()
}

/** A server body carried by an Apple `0x3f2` media-stream rectangle. */
sealed class MediaReply {
    data class Ports(
        val audio: Int,
        val video: Int,
        val secondVideo: Int?,
        val hdr: List<Boolean>,
    ) : MediaReply() {
        /** Each announced leg uses the same UDP port at both ends. */
        internal fun validate(legs: Int) {
            val announced = listOfNotNull(audio, video, secondVideo)
            require(announced.all { it in 1024..65535 } && announced.distinct().size == announced.size) {
                "Mac announced unusable media ports"
            }
            require(announced.size > legs) { "Mac announced too few video ports for $legs displays" }
        }
    }

    data class Answer(val videoLegs: Int) : MediaReply()
    data class Failure(val failure: MediaFailure) : MediaReply()
    data class Unknown(val type: Int) : MediaReply()

    companion object {
        const val MAX_BODY = 1 shl 20

        /** Parses the body after the rectangle's `u16` length has been consumed. */
        fun parse(body: ByteArray): MediaReply {
            require(body.size in 8..MAX_BODY) { "Media-stream reply is outside its bounds" }
            val reader = Reader(body)
            val type = reader.u16()
            reader.skip(6) // version and flags
            return when (type) {
                1 -> parsePorts(reader, body.size)
                2 -> parseAnswer(reader, body.size)
                3 -> parseFailure(reader, body.size)
                else -> Unknown(type)
            }
        }

        private fun parsePorts(reader: Reader, size: Int): MediaReply {
            require(reader.remaining >= 28) { "Media-stream port message of $size bytes is truncated" }
            val audio = reader.u16()
            reader.skip(4)
            val video = reader.u16()
            val videoFlags = reader.u32()
            val second = reader.u16()
            val secondFlags = reader.u32()
            // The fixed fields occupy 18 bytes after the eight-byte header. Later macOS releases
            // append reserved bytes; like Swift, leave them in the bounded body and do not require
            // a particular reserved length.
            val hasSecond = secondFlags and 1L != 0L
            val hdr = buildList {
                add(videoFlags and 2L != 0L)
                if (hasSecond) add(secondFlags and 2L != 0L)
            }
            return Ports(audio, video, if (hasSecond) second else null, hdr)
        }

        private fun parseAnswer(reader: Reader, size: Int): MediaReply {
            require(reader.remaining >= 10) { "Media-stream answer of $size bytes is truncated" }
            val audioLength = reader.u16()
            val videoLength = reader.u16()
            val secondLength = reader.u16()
            reader.skip(4)
            require(reader.remaining.toLong() >= audioLength + videoLength + secondLength) {
                "Media-stream answer lengths do not describe its $size-byte body"
            }
            return Answer(if (secondLength == 0) 1 else 2)
        }

        private fun parseFailure(reader: Reader, size: Int): MediaReply {
            require(reader.remaining >= 8) { "Media-stream error of $size bytes is truncated" }
            val kind = reader.u32()
            val subCode = reader.u32()
            val failure = when {
                kind == 1L && subCode == 1L -> MediaFailure.HeldByAnotherViewer
                kind == 2L -> MediaFailure.NoConfiguration
                else -> MediaFailure.Other(kind, subCode)
            }
            return Failure(failure)
        }
    }

    private class Reader(private val bytes: ByteArray) {
        private var offset = 0
        val remaining get() = bytes.size - offset
        fun u16(): Int = ((u8() shl 8) or u8())
        fun u32(): Long = (u16().toLong() shl 16) or u16().toLong()
        fun u8(): Int {
            require(offset < bytes.size) { "Truncated media-stream reply" }
            return bytes[offset++].toInt() and 0xff
        }
        fun skip(count: Int) {
            require(count in 0..remaining) { "Truncated media-stream reply" }
            offset += count
        }
    }
}
