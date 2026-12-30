// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of ARDConnection, Handshake, SessionSelect and ClientMessages.

package net.zzjin.luiginette.session

import net.zzjin.luiginette.clipboard.MacClipboard
import net.zzjin.luiginette.crypto.InputCipher
import net.zzjin.luiginette.crypto.InvalidDhParametersException
import net.zzjin.luiginette.crypto.RecordLayer
import net.zzjin.luiginette.crypto.SrpFramingException
import net.zzjin.luiginette.crypto.SrpLogin
import net.zzjin.luiginette.crypto.credentials
import net.zzjin.luiginette.crypto.unwrapRekey
import java.io.DataInput
import java.io.OutputStream
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One attempt only. The session erases the password after the session-select exchange. */
class Login(val account: String, val password: CharArray) : AutoCloseable {
    override fun close() = password.fill('\u0000')
}

enum class Choice(val command: Int) { ASK(0), CONSOLE(1), OWN(2) }

enum class Failure {
    NOT_APPLE, REFUSED, NO_SRP, AUTHENTICATION, INVALID_PROOF, NO_ENCRYPTION, INTEGRITY,
    BAD_CREDENTIAL_LENGTH, NO_SELECTION, DENIED, ENDED, TIMEOUT, PROTOCOL, OVERLOAD, NETWORK, LOCAL_PERMISSION,
    DISPLAY_TOO_LARGE, CONNECTION_LOST_AFTER_STALL, HIGH_PERFORMANCE_UNAVAILABLE,
    HIGH_PERFORMANCE_BUSY, HIGH_PERFORMANCE_PORT_IN_USE,
}

class SessionException(val reason: Failure, val detail: String? = null) : Exception(detail ?: reason.name)

data class SelectOffer(val choices: Set<Choice>, val consoleUser: String = "")

internal class ServerInit(
    val width: Int,
    val height: Int,
    val flags: Int,
    private val bitmap: ByteArray,
    val serverScale: Int = 1,
) {
    val observeOnly: Boolean get() = (flags and 1) != 0
    val maxVirtualDisplays get() = flags ushr 5
    fun accepts(type: Int): Boolean {
        val index = type / 8
        return type >= 0 && index < bitmap.size &&
            (bitmap[index].toInt() and (0x80 ushr (type % 8)) != 0)
    }
}

internal class Established(val server: ServerInit, val records: RecordLayer, val input: InputCipher?, val readOnly: Boolean)

/** Encodings without a transport. All variable-length subfields are read inside their own bounds. */
internal object Opening {
    val version get() = "RFB 003.889\n".toByteArray(Charsets.US_ASCII)

    fun serverInit(input: DataInput): ServerInit {
        val width = input.readUnsignedShort()
        val height = input.readUnsignedShort()
        val format = input.takeBytes(16)
        require(format[0].toInt() in listOf(8, 16, 32))
        val size = input.readInt()
        if (size !in 22..4096) throw SessionException(Failure.NO_ENCRYPTION)
        if (size - 22 < 0) throw SessionException(Failure.NO_ENCRYPTION)
        val header = ByteBuffer.wrap(input.takeBytes(size))
        if (header.short.toInt() != 0) throw SessionException(Failure.NO_ENCRYPTION)
        val flags = header.int
        if (header.remaining() < 16) throw SessionException(Failure.NO_ENCRYPTION)
        val bitmap = ByteArray(16).also { header.get(it) }
        val server = ServerInit(width, height, flags, bitmap)
        if (!server.accepts(0x12)) throw SessionException(Failure.NO_ENCRYPTION)
        if (flags and 8 != 0) throw SessionException(Failure.DENIED)
        return server
    }

    fun choices(input: DataInput): Set<Choice> = selectOffer(input).choices

    fun selectOffer(input: DataInput): SelectOffer {
        val length = input.readUnsignedShort().also { require(it in 11..1024) }
        val body = ByteBuffer.wrap(input.takeBytes(length))
        return parseOfferBody(body)
    }

    internal fun parseOfferBody(body: ByteBuffer): SelectOffer {
        require(body.short.toInt() == 1)
        val commands = body.int
        val choices = Choice.entries.filterTo(mutableSetOf()) { commands and (1 shl it.command) != 0 }
            .ifEmpty { throw SessionException(Failure.NO_SELECTION) }
        if (body.remaining() >= 4) body.int // reserved
        val nameLength = minOf(64, body.remaining())
        val nameBytes = ByteArray(nameLength).also { if (nameLength > 0) body.get(it) }
        val nul = nameBytes.indexOf(0)
        val consoleUser = String(nameBytes, 0, if (nul >= 0) nul else nameBytes.size, Charsets.UTF_8)
        return SelectOffer(choices, consoleUser)
    }

    private fun encodeName(name: String): ByteArray {
        val out = ByteArray(64)
        var offset = 0
        var i = 0
        while (i < name.length) {
            val codePoint = name.codePointAt(i)
            val charCount = Character.charCount(codePoint)
            val bytes = String(Character.toChars(codePoint)).toByteArray(Charsets.UTF_8)
            if (offset + bytes.size >= 64) break // Always leave at least one trailing NUL byte.
            bytes.copyInto(out, offset)
            offset += bytes.size
            i += charCount
        }
        return out
    }

    fun answer(choice: Choice, sealed: ByteArray, viewerName: String = "Luiginette"): ByteArray {
        require(sealed.size == if (choice == Choice.OWN) 128 else 0)
        return ByteBuffer.allocate(74 + sealed.size).apply {
            putShort((72 + sealed.size).toShort())
            putShort(if (choice == Choice.OWN) 2 else 1)
            putInt(0).put(choice.command.toByte()).put(0)
            put(encodeName(viewerName)).put(sealed)
        }.array()
    }

    /** ViewerInfo, SetMode, pasteboard notifications, and both switches, in the Mac's order. */
    fun prelude(observe: Boolean, watchesPasteboard: Boolean = true): ByteArray =
        ByteBuffer.allocate(if (watchesPasteboard) 98 else 90).apply {
            put(0x21).put(0).putShort(62).putShort(1).putInt(2)
            for (part in intArrayOf(6, 1, 0, 26, 6, 2)) putInt(part)
            put(byteArrayOf(0xb0.toByte(), 0, 12, 3, 0x90.toByte(), 0, 0, 0, 0, 0, 0x40).copyOf(32))
            put(0x0a).put(0).putShort(if (observe) 0 else 1)
            if (watchesPasteboard) put(byteArrayOf(0x15, 0, 0, 1, 0, 0, 0, 0))
            put(byteArrayOf(0x12, 0, 0, 1, 0, 1, 0, 1, 0, 0, 0, 1))
            put(byteArrayOf(0x12, 0, 0, 2, 0, 1, 0, 0))
        }.array()

    /** The rekey is the last clear rectangle. Never scan for a marker inside an unknown body. */
    fun rekey(input: DataInput): ByteArray {
        for (attempt in 0 until 256) {
            val type = input.readUnsignedByte()
            when (type) {
                0 -> {
                    input.readUnsignedByte()
                    when (input.readUnsignedShort()) {
                        0 -> Unit // An empty update: keep waiting for the rekey rectangle.
                        1 -> {
                            input.takeBytes(8)
                            if (input.readInt() != 0x44f) throw SessionException(Failure.NO_ENCRYPTION)
                            return input.takeBytes(36)
                        }
                        else -> throw SessionException(Failure.NO_ENCRYPTION)
                    }
                }
                2 -> Unit // Bell
                0x14 -> {
                    input.readUnsignedByte()
                    input.takeBytes(input.readUnsignedShort())
                }
                // wayshare can answer the pasteboard request in clear, ahead of its rekey.
                3, 0x1f -> MacClipboard.receiveContent(type, input, emptySet())
                0x23 -> {
                    input.readUnsignedByte()
                    input.takeBytes(maxOf(14, input.readUnsignedShort()))
                }
                0x15 -> {
                    input.takeBytes(12)
                    input.takeBytes(java.lang.Short.reverseBytes(input.readShort()).toInt() and 0xffff)
                }
                0x51 -> {
                    input.readUnsignedByte()
                    input.takeBytes(input.readInt().also { require(it in 0..16_777_216) })
                }
                else -> throw SessionException(Failure.NO_ENCRYPTION)
            }
        }
        throw SessionException(Failure.NO_ENCRYPTION)
    }
}

internal fun DataInput.takeBytes(count: Int): ByteArray = ByteArray(count).also { readFully(it) }

/** One shared buffered input survives the boundary between clear and sealed records. */
internal class Handshake(private val input: DataInput, private val output: OutputStream) {
    fun greet() {
        greetType()
    }

    /** Negotiates security type: prefers SRP (36), falls back to Diffie-Hellman (30) only when SRP is absent. */
    fun greetType(allowDiffieHellman: Boolean = true): Int {
        if (!input.takeBytes(12).contentEquals(Opening.version)) throw SessionException(Failure.NOT_APPLE)
        output.write(Opening.version)
        val count = input.readUnsignedByte()
        if (count == 0) {
            val reason = runCatching {
                val reasonLength = input.readInt()
                if (reasonLength in 1..4096) String(input.takeBytes(reasonLength), Charsets.UTF_8) else null
            }.getOrNull()
            throw SessionException(Failure.REFUSED, reason)
        }
        val offered = input.takeBytes(count)
        return when {
            36.toByte() in offered -> 36
            allowDiffieHellman && net.zzjin.luiginette.crypto.DiffieHellmanLogin.SECURITY_TYPE.toByte() in offered ->
                net.zzjin.luiginette.crypto.DiffieHellmanLogin.SECURITY_TYPE
            else -> throw SessionException(Failure.NO_SRP)
        }
    }

    private fun sasl(): ByteArray {
        val length = input.readInt()
        if (length in 1..7) throw SessionException(Failure.AUTHENTICATION)
        require(length in 8..65536)
        return ByteBuffer.allocate(length + 4).putInt(length).array().also { input.readFully(it, 4, length) }
    }

    suspend fun authenticate(login: Login, securityType: Int = 36): ByteArray {
        if (securityType == net.zzjin.luiginette.crypto.DiffieHellmanLogin.SECURITY_TYPE) {
            output.write(securityType)
            val challenge = try {
                net.zzjin.luiginette.crypto.DiffieHellmanLogin.Challenge.parse(input)
            } catch (error: InvalidDhParametersException) {
                throw SessionException(Failure.PROTOCOL, error.message)
            }
            val response = try {
                withContext(Dispatchers.Default) {
                    net.zzjin.luiginette.crypto.DiffieHellmanLogin.respond(challenge, login.account, login.password)
                }
            } catch (error: InvalidDhParametersException) {
                throw SessionException(Failure.PROTOCOL, error.message)
            } catch (_: IllegalArgumentException) {
                throw SessionException(Failure.BAD_CREDENTIAL_LENGTH)
            }
            output.write(response.message)
            if (input.readInt() != 0) {
                response.close()
                throw SessionException(Failure.AUTHENTICATION)
            }
            return response.wrapKey
        }
        val srp = try {
            SrpLogin(login.account, login.password)
        } catch (_: IllegalArgumentException) {
            throw SessionException(Failure.BAD_CREDENTIAL_LENGTH)
        }
        return srp.use {
            // screensharingd interprets the first length differently if it reads the type alone.
            output.write(srp.start())
            val challenge = sasl()
            val response = try {
                withContext(Dispatchers.Default) { srp.respond(challenge) }
            } catch (error: IllegalArgumentException) {
                throw SessionException(Failure.PROTOCOL, error.message)
            }
            output.write(response)
            val verdict = sasl()
            val wrap = try {
                srp.verify(verdict)
            } catch (error: SrpFramingException) {
                throw SessionException(Failure.PROTOCOL, error.message)
            } catch (_: IllegalArgumentException) {
                throw SessionException(Failure.INVALID_PROOF)
            }
            if (input.readInt() != 0) {
                wrap.fill(0)
                throw SessionException(Failure.AUTHENTICATION)
            }
            wrap
        }
    }

    fun initialise(): ServerInit {
        output.write(0xc1)
        return Opening.serverInit(input)
    }

    sealed interface SelectVerdict {
        data object Accepted : SelectVerdict
        data class Declined(val offer: SelectOffer?) : SelectVerdict
    }

    fun selectResult(choice: Choice, wrap: ByteArray, login: Login): SelectVerdict {
        val sealed = if (choice == Choice.OWN) {
            try {
                credentials(wrap, login.account, login.password)
            } catch (_: IllegalArgumentException) {
                throw SessionException(Failure.BAD_CREDENTIAL_LENGTH)
            }
        } else byteArrayOf()
        output.write(Opening.answer(choice, sealed))
        val length = input.readUnsignedShort().also { require(it in 4..1024) }
        val verdict = ByteBuffer.wrap(input.takeBytes(length))
        verdict.short // version (1)
        val status = verdict.get().toInt() and 0xff
        if (verdict.hasRemaining()) verdict.get() // reserved
        if (status == 0) return SelectVerdict.Accepted
        val nextOffer = if (verdict.remaining() >= 13) {
            val offerLength = verdict.short.toInt() and 0xffff
            if (offerLength in 11..verdict.remaining()) {
                val slice = verdict.slice().apply { limit(offerLength) }
                runCatching { Opening.parseOfferBody(slice) }.getOrNull()
            } else null
        } else null
        return SelectVerdict.Declined(nextOffer)
    }

    fun select(choice: Choice, wrap: ByteArray, login: Login) {
        if (selectResult(choice, wrap, login) !is SelectVerdict.Accepted) {
            throw SessionException(Failure.DENIED)
        }
    }

    fun encrypt(
        server: ServerInit,
        wrap: ByteArray,
        observe: Boolean,
        watchesPasteboard: Boolean = true,
    ): Established {
        val readOnly = observe || server.observeOnly
        output.write(Opening.prelude(readOnly, watchesPasteboard))
        val (key, iv) = unwrapRekey(wrap, Opening.rekey(input))
        try {
            val cipher = if (server.accepts(0x10)) InputCipher(key) else null
            return Established(server, RecordLayer(key, iv), cipher, readOnly)
        } finally {
            key.fill(0)
            iv.fill(0)
        }
    }
}
