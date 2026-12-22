// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of ARDConnection, Handshake, SessionSelect and ClientMessages.

package dev.luiginette.session

import dev.luiginette.crypto.InputCipher
import dev.luiginette.crypto.RecordLayer
import dev.luiginette.crypto.SrpLogin
import dev.luiginette.crypto.credentials
import dev.luiginette.crypto.unwrapRekey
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
    DISPLAY_TOO_LARGE,
}

class SessionException(val reason: Failure) : Exception(reason.name)

internal class ServerInit(val width: Int, val height: Int, val flags: Int, private val bitmap: ByteArray) {
    val observeOnly get() = flags and 3 != 2
    fun accepts(type: Int) = bitmap[type / 8].toInt() and (0x80 ushr (type % 8)) != 0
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
        val header = ByteBuffer.wrap(input.takeBytes(size))
        if (header.short.toInt() != 0) throw SessionException(Failure.NO_ENCRYPTION)
        val flags = header.int
        val bitmap = ByteArray(16).also { header.get(it) }
        val server = ServerInit(width, height, flags, bitmap)
        if (!server.accepts(0x12)) throw SessionException(Failure.NO_ENCRYPTION)
        if (flags and 8 != 0) throw SessionException(Failure.DENIED)
        return server
    }

    fun choices(input: DataInput): Set<Choice> {
        val length = input.readUnsignedShort().also { require(it in 11..1024) }
        val body = ByteBuffer.wrap(input.takeBytes(length))
        require(body.short.toInt() == 1)
        val commands = body.int
        return Choice.entries.filterTo(mutableSetOf()) { commands and (1 shl it.command) != 0 }
            .ifEmpty { throw SessionException(Failure.NO_SELECTION) }
    }

    fun answer(choice: Choice, sealed: ByteArray): ByteArray {
        require(sealed.size == if (choice == Choice.OWN) 128 else 0)
        return ByteBuffer.allocate(74 + sealed.size).apply {
            putShort((72 + sealed.size).toShort())
            putShort(if (choice == Choice.OWN) 2 else 1)
            putInt(0).put(choice.command.toByte()).put(0)
            put("Luiginette".toByteArray().copyOf(64)).put(sealed)
        }.array()
    }

    /** ViewerInfo, SetMode, pasteboard notifications, and both switches, in the Mac's order. */
    fun prelude(observe: Boolean): ByteArray = ByteBuffer.allocate(98).apply {
        put(0x21).put(0).putShort(62).putShort(1).putInt(2)
        for (part in intArrayOf(6, 1, 0, 26, 6, 2)) putInt(part)
        put(byteArrayOf(0xb0.toByte(), 0, 12, 3, 0x90.toByte(), 0, 0, 0, 0, 0, 0x40).copyOf(32))
        put(0x0a).put(0).putShort(if (observe) 0 else 1)
        put(byteArrayOf(0x15, 0, 0, 1, 0, 0, 0, 0))
        put(byteArrayOf(0x12, 0, 0, 1, 0, 1, 0, 1, 0, 0, 0, 1))
        put(byteArrayOf(0x12, 0, 0, 2, 0, 1, 0, 0))
    }.array()

    /** The rekey is the last clear rectangle. Never scan for a marker inside an unknown body. */
    fun rekey(input: DataInput): ByteArray {
        repeat(256) {
            when (input.readUnsignedByte()) {
                0 -> {
                    input.readUnsignedByte()
                    if (input.readUnsignedShort() != 1) throw SessionException(Failure.NO_ENCRYPTION)
                    input.takeBytes(8)
                    if (input.readInt() != 0x44f) throw SessionException(Failure.NO_ENCRYPTION)
                    return input.takeBytes(36)
                }
                2 -> Unit // Bell
                0x14 -> {
                    input.readUnsignedByte()
                    input.takeBytes(input.readUnsignedShort())
                }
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
                    input.takeBytes(input.readInt().also { require(it in 0..1_048_576) })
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
        if (!input.takeBytes(12).contentEquals(Opening.version)) throw SessionException(Failure.NOT_APPLE)
        output.write(Opening.version)
        val count = input.readUnsignedByte()
        if (count == 0) throw SessionException(Failure.REFUSED)
        if (36.toByte() !in input.takeBytes(count)) throw SessionException(Failure.NO_SRP)
    }

    private fun sasl(): ByteArray {
        val length = input.readInt()
        if (length == 1) throw SessionException(Failure.AUTHENTICATION)
        require(length in 4..65536)
        return ByteBuffer.allocate(length + 4).putInt(length).array().also { input.readFully(it, 4, length) }
    }

    suspend fun authenticate(login: Login): ByteArray {
        val srp = try {
            SrpLogin(login.account, login.password)
        } catch (_: IllegalArgumentException) {
            throw SessionException(Failure.BAD_CREDENTIAL_LENGTH)
        }
        return srp.use {
            // screensharingd interprets the first length differently if it reads the type alone.
            output.write(srp.start())
            val challenge = sasl()
            output.write(withContext(Dispatchers.Default) { srp.respond(challenge) })
            val verdict = sasl()
            val wrap = try {
                srp.verify(verdict)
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

    fun select(choice: Choice, wrap: ByteArray, login: Login) {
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
        require(verdict.short.toInt() == 1)
        if (verdict.get().toInt() != 0) throw SessionException(Failure.DENIED)
    }

    fun encrypt(server: ServerInit, wrap: ByteArray, observe: Boolean): Established {
        val readOnly = observe || server.observeOnly
        output.write(Opening.prelude(readOnly))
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
