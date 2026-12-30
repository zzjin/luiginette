// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's ARDProtocol FileTransfer and ARDFileTransfers.

package net.zzjin.luiginette.transfer

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.time.Clock
import java.time.Instant

/** The Mac's answer to [token]. [name] is the POSIX name it chose, not necessarily the one sent. */
data class Receipt(val token: Int, val success: Boolean, val name: String)

/** One Screen Sharing upload. A single writer encodes the messages in order, counting data bytes. */
class Upload(
    val token: Int,
    val name: String,
    val size: Long,
    private val clock: Clock = Clock.systemUTC(),
    val directory: String = "~/Downloads",
) {
    private var remaining = size

    init {
        require(size in 0L..MAX_SIZE)
        validateName(name)
    }

    /** Three complete 0x22 messages: destination, single-file totals and the file header. */
    fun begin(): ByteArray = opening(1, 0) + item(name, size, 0)

    internal fun opening(files: Int, folders: Int): ByteArray {
        val directory = this.directory.toByteArray()
        require(directory.size in 1..4096 && 0.toByte() !in directory)
        val destination = message(2, 11 + directory.size)
            .putLong(0).putShort(directory.size.toShort()).put(directory).put(0)
        // A document provider gives us the length, not the space allocated on disk.
        val summary = message(100, 52)
            .putInt(if (folders == 0) 1 else 0).putInt(0).putLong(size).putLong(size)
            .putLong(files.toLong()).putLong(0).putLong(folders.toLong()).putInt(0)
        return destination.array() + summary.array()
    }

    internal fun item(
        name: String,
        length: Long?,
        depth: Int,
        mode: Int? = null,
        modifiedAt: Instant? = null,
        createdAt: Instant? = null,
    ): ByteArray {
        val folder = length == null
        val wireName = name.replace(':', '/').toByteArray()
        val now = carbonDate()
        val created = createdAt?.let { carbonDate(it) } ?: now
        val modified = modifiedAt?.let { carbonDate(it) } ?: now
        val permissions: Short = when {
            mode != null -> ((if (folder) 0x4000 else 0x8000) or (mode and 0x0fff)).toShort()
            folder -> 0x41ed.toShort() // 040755.
            else -> 0x81a4.toShort() // 0100644.
        }
        return message(101, 105 + wireName.size).apply {
            put(if (folder) 2.toByte() else 1.toByte()).put(0).put(ByteArray(32))
            putLong(0).putLong(length ?: 0) // No resource fork.
            putLong(created)
            putLong(modified)
            putLong(now) // Attributes changed.
            putLong(now) // Accessed.
            putLong(0) // Never backed up.
            putShort(if (folder) 0x10 else 0).putShort(depth.toShort())
            putShort(permissions)
            putInt(0x7e).putShort(wireName.size.toShort()).putShort(0).put(wireName).put(0)
        }.array()
    }

    /** Sends only the first [count] bytes of a reusable read buffer, at most 64 KiB. */
    fun chunk(bytes: ByteArray, count: Int): ByteArray {
        require(count in 1..MAX_CHUNK && count <= bytes.size && count <= remaining)
        remaining -= count
        return message(102, 4 + count).putInt(count).put(bytes, 0, count).array()
    }

    /** Cancellation also sends an ordinary end. The Mac may keep and acknowledge a short file. */
    fun end(cancelled: Boolean): ByteArray {
        require(cancelled || remaining == 0L)
        return message(104, 4).putInt(0).array()
    }

    private fun message(command: Int, fields: Int): ByteBuffer = ByteBuffer.allocate(14 + fields)
        .put(0x22).put(0).putInt(8 + fields).putShort(1).putShort(command.toShort()).putInt(token)

    // Carbon UTCDateTime packs 48 bits of seconds since 1904 and 16 bits of fractional seconds.
    private fun carbonDate(instant: Instant = clock.instant()): Long {
        val seconds = instant.epochSecond + 2_082_844_800L
        if (seconds < 0) return 0
        return (seconds shl 16) or (instant.nano * 65_536L / 1_000_000_000L)
    }

    companion object {
        internal fun validateName(name: String) {
            require(name.length in 1..255 && name.isNotBlank() && name != "." && name != "..")
            require(name.none { it == '/' || it == '\\' || it.isISOControl() })
            require(Charsets.UTF_8.newEncoder().canEncode(name) && name.toByteArray().size <= 255)
        }

        const val MAX_SIZE = 1L shl 30
        const val MAX_CHUNK = 65_536
        const val MAX_BODY = 65_536 + 16_384 // Includes room for compressed pieces from a Mac.

        /**
         * Parses a complete payload after the type, pad and length. Other commands have no receipt.
         * A malformed reply throws [IllegalArgumentException] without consuming any other message.
         */
        fun received(body: ByteArray): Receipt? {
            require(body.size in 8..MAX_BODY)
            val fields = ByteBuffer.wrap(body)
            require(fields.short.toInt() == 1)
            val command = fields.short.toInt() and 0xffff
            val token = fields.int
            if (command == 300) {
                require(fields.remaining() == 8 && fields.double in 0.0..1.0)
                return null
            }
            if (command != 200) return null
            require(fields.remaining() >= 4)
            val success = fields.short.toInt() == 0
            val length = fields.short.toInt() and 0xffff
            // The count excludes the trailing NUL. Like the Swift reader, accept a bare counted name.
            require(length <= 4096)
            require(fields.remaining() == length || (fields.remaining() == length + 1 && body.last() == 0.toByte()))
            val wireName = try {
                body.decodeToString(fields.position(), fields.position() + length, throwOnInvalidSequence = true)
            } catch (error: CharacterCodingException) {
                throw IllegalArgumentException(error)
            }
            require('\u0000' !in wireName)
            val name = buildString {
                for (c in wireName) append(when (c) {
                    '/' -> ':'
                    ':' -> '/'
                    else -> c
                })
            }
            return Receipt(token, success, name)
        }
    }
}
