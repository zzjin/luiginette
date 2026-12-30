// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of ARDConnection and ARDOutbound's record boundaries.

package net.zzjin.luiginette.session

import net.zzjin.luiginette.crypto.RecordLayer
import java.io.DataInput
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream

/** The peer closed between records. Still an [EOFException], distinct from a cut-off record. */
internal class CleanRecordEofException : EOFException("Clean EOF at record boundary")

/** Records and RFB messages have unrelated boundaries, including within a single length field. */
internal class SealedStream(private val wire: DataInput, private val records: RecordLayer) : InputStream() {
    private var body = byteArrayOf()
    private var offset = 0

    private fun refill() {
        while (offset == body.size) {
            val first = try {
                wire.readUnsignedByte()
            } catch (_: EOFException) {
                throw CleanRecordEofException()
            }
            val length = (first shl 8) or wire.readUnsignedByte()
            if (length !in 32..65520 || length % 16 != 0) throw SessionException(Failure.INTEGRITY)
            val record = ByteArray(length + 2)
            record[0] = first.toByte()
            record[1] = length.toByte()
            wire.readFully(record, 2, length)
            body = try {
                records.open(record)
            } catch (_: IllegalArgumentException) {
                throw SessionException(Failure.INTEGRITY)
            }
            offset = 0
        }
    }

    override fun read(): Int {
        refill()
        return body[offset++].toInt() and 255
    }

    override fun read(buffer: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        refill()
        val count = minOf(body.size - offset, len)
        body.copyInto(buffer, off, offset, offset + count)
        offset += count
        return count
    }
}

/** Called only by the writer, which must never resume a chain after a partial write. */
internal fun RecordLayer.write(output: OutputStream, message: ByteArray) {
    val limit = 65_520 - 22
    if (message.size <= limit) {
        if (message.isNotEmpty()) output.write(seal(message))
        return
    }
    for (start in message.indices step limit) {
        output.write(seal(message.copyOfRange(start, minOf(start + limit, message.size))))
    }
}
