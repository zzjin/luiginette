// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's ScriptedMac for Standard sessions.

package net.zzjin.luiginette.session

import net.zzjin.luiginette.crypto.RecordLayer
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.OutputStream
import java.math.BigInteger
import java.net.Socket
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlin.experimental.xor

/** One loopback viewer. Only the record layer is shared with the client. */
class ScriptedMac(
    val badProof: Boolean = false,
    val allowEncryption: Boolean = true,
    val offerSelect: Boolean = false,
    val readOnly: Boolean = false,
    val touch: Boolean = false,
    val highPerformance: Boolean = false,
    val maxVirtualDisplays: Int = 2,
    val earlyPasteboard: Boolean = false,
) {
    private lateinit var input: DataInputStream
    private lateinit var output: OutputStream
    private lateinit var records: RecordLayer
    private val recordKey = ByteArray(16) { (0x80 + it).toByte() }

    /** One virtual display in a [sendLayout] with several screens, all density 1. */
    data class Screen(
        val id: Int,
        val left: Int,
        val top: Int,
        val width: Int,
        val height: Int,
        val main: Boolean = false,
        val flags: Int = if (main) 1 else 0,
    )

    /** The caller owns the socket. Stop at a refusal or the last clear rectangle, before setup. */
    fun handshake(socket: Socket) {
        require(socket.inetAddress.isLoopbackAddress)
        input = DataInputStream(socket.getInputStream().buffered())
        output = socket.getOutputStream()
        val version = "RFB 003.889\n".toByteArray()
        output.write(version)
        check(input.bytes(12).contentEquals(version))
        output.write(byteArrayOf(1, 36))
        check(input.readUnsignedByte() == 36)
        val wrapKey = login() ?: return

        check(input.readUnsignedByte() == 0xc1)
        output.write(serverInit())
        if (!allowEncryption) return
        if (offerSelect) selectConsole()
        readPrelude()
        if (earlyPasteboard) {
            // wayshare may answer the pasteboard request in clear, ahead of the rekey.
            output.write(byteArrayOf(3, 0, 0, 0, 0, 0, 0, 5) + "early".toByteArray())
            output.write(byteArrayOf(0x1f, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 4, 0, 0, 0, 0))
        }

        val iv = ByteArray(16) { (0x40 + it).toByte() }
        records = RecordLayer(recordKey, iv)
        val wrapped = aes(wrapKey, Cipher.ENCRYPT_MODE).doFinal(recordKey + iv)
        output.write(update(0x44f) {
            writeInt(1)
            write(wrapped)
        })
    }

    /** SASL has its own length inside the outer RFB length. */
    private fun readSasl(): DataInputStream {
        val length = input.readInt()
        check(length in 4..65_536 && input.readInt() == length - 4)
        return DataInputStream(input.bytes(length - 4).inputStream())
    }

    private fun login(): ByteArray? {
        val first = readSasl()
        val user = first.field().decodeToString()
        val identity = first.field().decodeToString()
        check(first.readUnsignedShort() == 0 && first.readUnsignedByte() == 0 && first.available() == 0)

        // Fixed test account and server exponent. Apple's SRP variant hashes the empty name.
        val salt = ByteArray(16) { it.toByte() }
        val rounds = 1000
        val spec = PBEKeySpec("test-only".toCharArray(), salt, rounds, 1024)
        val stretched = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512").generateSecret(spec).encoded
        val x = BigInteger(1, hash(salt + hash(byteArrayOf(0x3a) + stretched)))
        val g = BigInteger.valueOf(5)
        val verifier = g.modPow(x, modulus)
        val k = BigInteger(1, hash(modulus.pad() + g.pad()))
        val b = BigInteger(1, ByteArray(32) { (it + 1).toByte() })
        val server = (k * verifier + g.modPow(b, modulus)).mod(modulus).pad()
        output.write(sasl {
            writeByte(0)
            field(modulus.pad())
            field(byteArrayOf(5))
            writeByte(salt.size)
            write(salt)
            field(server)
            writeLong(rounds.toLong())
            field("mda=SHA-512,replay_detection,conf+int=ChaCha20-Poly1305,kdf=SALTED-SHA512-PBKDF2".toByteArray())
        })

        val answer = readSasl()
        val a = BigInteger(1, answer.field())
        check(a.signum() > 0 && a < modulus)
        val proof = answer.bytes(answer.readUnsignedByte())
        val options = answer.field().decodeToString().split(',')
        check(answer.readUnsignedByte() == 0 && answer.available() == 0)
        val client = a.pad()
        val u = BigInteger(1, hash(client + server))
        val shared = (a * verifier.modPow(u, modulus)).modPow(b, modulus)
        val key = hash(shared.pad())
        val mixed = hash(modulus.pad())
        val generatorHash = hash(g.pad())
        for (i in mixed.indices) mixed[i] = mixed[i] xor generatorHash[i]
        val expected = hash(mixed + hash(byteArrayOf()) + salt + client + server + key)
        val required = listOf("mda=SHA-512", "replay_detection", "kdf=SALTED-SHA512-PBKDF2")
        if (user != "dev" || identity != "dev" || !options.containsAll(required) || !MessageDigest.isEqual(proof, expected)) {
            output.write(byteArrayOf(0, 0, 0, 1))
            return null
        }

        val reply = hash(client + proof + key)
        if (badProof) reply[0] = reply[0] xor 1
        output.write(sasl {
            writeByte(reply.size)
            write(reply)
            writeByte(16)
            write(ByteArray(16) { 7 })
            writeShort(0)
            writeInt(0)
        } + ByteArray(4)) // The result word still says success when the server proof is wrong.
        if (badProof) return null
        return MessageDigest.getInstance("SHA-256").digest(key).copyOf(16)
    }

    private fun serverInit() = packet {
        writeShort(2)
        writeShort(1)
        write(byteArrayOf(32, 24, 0, 1, 0, -1, 0, -1, 0, -1, 16, 8, 0, 0, 0, 0))
        val name = packet {
            writeShort(0)
            val baseFlags = if (readOnly) 0x11 else 0x12
            val flags = (maxVirtualDisplays.coerceAtLeast(0) shl 5) or baseFlags
            writeInt(if (offerSelect) flags or 4 else flags)
            // Bits 0x10 (encrypted events) and 0x12 (SetEncryption) are in the third byte;
            // 0x1c (media offer) and 0x1d (display configuration) are in the fourth.
            writeShort(0xbffe)
            writeByte(if (allowEncryption) 0xe7 else 0xc7)
            writeByte(if (highPerformance) 0x2f else 0x23)
            writeByte(if (touch) 0xee else 0xec)
            write(ByteArray(11))
            writeBytes("Scripted Mac")
        }
        writeInt(name.size)
        write(name)
    }

    private fun selectConsole() {
        output.write(packet {
            writeShort(74)
            writeShort(1)
            writeInt(5) // Offer both asking the console user and a session of one's own.
            writeInt(0)
            write("Console".toByteArray().copyOf(64))
        })
        check(input.readUnsignedShort() == 72 && input.readUnsignedShort() == 1)
        check(input.readInt() == 0 && input.readUnsignedByte() == 0 && input.readUnsignedByte() == 0)
        input.bytes(64)
        output.write(byteArrayOf(0, 80, 0, 1) + ByteArray(78))
    }

    private fun readPrelude() {
        check(input.readUnsignedShort() == 0x2100 && input.readUnsignedShort() == 62)
        input.bytes(62)
        check(input.readUnsignedShort() == 0x0a00)
        val mode = input.readUnsignedShort()
        check(mode == 0 || (!readOnly && mode == 1))
        var type = input.readUnsignedShort()
        if (type == 0x1500) {
            check(input.readUnsignedShort() in 1..2 && input.readInt() == 0)
            type = input.readUnsignedShort()
        }
        check(type == 0x1200 && input.readUnsignedShort() == 1)
        check(input.readInt() == 0x00010001 && input.readInt() == 1)
        check(input.readInt() == 0x12000002 && input.readInt() == 0x00010000)
    }

    /** A 1× console display, heartbeat, then two opaque BGRX pixels: red and blue. */
    fun sendFrame() {
        val layout = layoutMessage(2, 1)
        val heartbeat = byteArrayOf(0x14, 0, 0, 4, 0, 1, 0, 4)
        val raw = update(0, 2, 1) { write(byteArrayOf(0, 0, -1, -1, -1, 0, 0, -1)) }
        val stream = layout + heartbeat + raw
        // Cut through both a rectangle header and a pixel; records are not message boundaries.
        for (start in stream.indices step 15) {
            output.write(records.seal(stream.copyOfRange(start, minOf(start + 15, stream.size))))
        }
    }

    /** A status heartbeat, as a Mac sends roughly every two seconds whatever else happens. */
    fun sendHeartbeat() {
        output.write(records.seal(byteArrayOf(0x14, 0, 0, 4, 0, 1, 0, 4)))
    }

    /** A MiscStatus message (for example 9 = control allowed, 10 = observe only). */
    fun sendStatus(code: Int) {
        output.write(records.seal(byteArrayOf(0x14, 0, 0, 4, 0, 1, 0, code.toByte())))
    }

    /** Replaces the desktop with one [width]-by-[height]-pixel screen (High Performance tests). */
    fun sendLayout(width: Int, height: Int, screenFlags: Int = 1, flags: Int = 5) {
        output.write(records.seal(layoutMessage(width, height, flags = flags, screenFlags = screenFlags)))
    }

    /** Replaces the desktop with a layout of several side-by-side virtual displays. */
    fun sendLayout(screens: List<Screen>, flags: Int = 5) {
        require(screens.isNotEmpty())
        output.write(records.seal(layoutMessage(screens, flags)))
    }

    /** Sends a two-screen physical console layout (non-main screen first, main screen second) plus a pixel. */
    fun sendDualPhysicalFrame(secondaryId: Int = 202, mainId: Int = 101) {
        val multiLayout = update(0x451) {
            writeShort(20 + 56 * 2)
            writeShort(1)
            repeat(2) { writeShort(4); writeShort(1) }
            writeInt(-1)
            writeInt(4) // onConsole
            writeShort(2)
            // First record: secondary screen at x = 0..2 (non-main, flags = 0)
            writeDouble(1.0)
            writeDouble(1.0)
            writeInt(secondaryId)
            repeat(2) { writeShort(0); writeShort(0); writeShort(1); writeShort(2) }
            writeInt(0)
            write(ByteArray(16))
            // Second record: main screen at x = 2..4 (main, flags = 1)
            writeDouble(1.0)
            writeDouble(1.0)
            writeInt(mainId)
            repeat(2) { writeShort(0); writeShort(2); writeShort(1); writeShort(4) }
            writeInt(1)
            write(ByteArray(16))
        }
        val raw = update(0, 4, 1) { write(ByteArray(16) { -1 }) }
        output.write(records.seal(multiLayout + raw))
    }

    /** One opaque BGRX pixel at the origin, so a layout change is presented. */
    fun sendRawPixel() {
        output.write(records.seal(update(0, 1, 1) { write(byteArrayOf(0, 0, -1, -1)) }))
    }

    /** A whole opaque black BGRX frame covering [width] by [height], so the first picture is complete. */
    fun sendRawFrame(width: Int, height: Int) {
        output.write(records.seal(update(0, width, height) { write(ByteArray(width * height * 4)) }))
    }

    /** A High Performance port announcement (0x3f2), as the Mac sends before the offer. */
    fun sendMediaPorts(audio: Int, video: Int, secondVideo: Int = 0) {
        val body = packet {
            writeShort(1) // Ports message.
            writeShort(0)
            writeInt(0) // Version and flags, stepped over.
            writeShort(audio)
            writeInt(0)
            writeShort(video)
            writeInt(0) // Video port flags: SDR.
            writeShort(secondVideo)
            writeInt(if (secondVideo != 0) 1 else 0) // Second leg present.
            write(ByteArray(10)) // Reserved tail, within the bounded body.
        }
        output.write(records.seal(update(0x3f2) {
            writeShort(body.size)
            write(body)
        }))
    }

    /** Reads the next complete media offer (0x1c) from the viewer. */
    fun readMediaOffer(): ByteArray = nextMessage(0x1c)

    /** The Mac rejects a media offer (0x3f2): kind 1/subCode 1 is held by another viewer. */
    fun sendMediaFailure(kind: Int = 1, subCode: Int = 1) {
        val body = packet {
            writeShort(3) // Failure.
            writeShort(0)
            writeInt(0)
            writeInt(kind)
            writeInt(subCode)
        }
        output.write(records.seal(update(0x3f2) {
            writeShort(body.size)
            write(body)
        }))
    }

    /** The Mac's answer to the media offer (0x3f2): one video leg unless [videoLegs] is 2. */
    fun sendMediaAnswer(videoLegs: Int = 1) {
        val body = packet {
            writeShort(2) // Answer.
            writeShort(0)
            writeInt(0)
            writeShort(0) // Audio stream length.
            writeShort(0) // First video stream length.
            writeShort(if (videoLegs >= 2) 1 else 0) // Second video stream length.
            writeInt(0)
            if (videoLegs >= 2) write(ByteArray(1)) // The second stream's body byte.
        }
        output.write(records.seal(update(0x3f2) {
            writeShort(body.size)
            write(body)
        }))
    }

    private fun layoutMessage(width: Int, height: Int, flags: Int = 4, screenFlags: Int = 1) = update(0x451) {
        writeShort(76)
        writeShort(1)
        repeat(2) { writeShort(width); writeShort(height) } // Desktop in points and pixels.
        writeInt(-1)
        writeInt(flags)
        writeShort(1)
        writeDouble(1.0)
        writeDouble(1.0)
        writeInt(77)
        // Bounds read as top, left (one int), then bottom, right (two shorts).
        repeat(2) { writeInt(0); writeShort(height); writeShort(width) }
        writeInt(screenFlags)
        write(ByteArray(16))
    }

    private fun layoutMessage(screens: List<Screen>, flags: Int): ByteArray {
        val width = screens.maxOf { it.left + it.width }
        val height = screens.maxOf { it.top + it.height }
        return update(0x451) {
            writeShort(20 + 56 * screens.size)
            writeShort(1)
            writeShort(width); writeShort(height) // Desktop in points.
            writeShort(width); writeShort(height) // Framebuffer in pixels.
            writeInt(-1)
            writeInt(flags)
            writeShort(screens.size)
            for (screen in screens) {
                writeDouble(1.0)
                writeDouble(1.0)
                writeInt(screen.id)
                repeat(2) {
                    writeShort(screen.top); writeShort(screen.left)
                    writeShort(screen.top + screen.height); writeShort(screen.left + screen.width)
                }
                writeInt(screen.flags)
                write(ByteArray(16))
            }
        }
    }

    private val events = ArrayDeque<ByteArray>()

    /** Token of the most recent 0x20 DragPasteboard message read while skipping input records. */
    var lastDragToken: Int = 0
        private set

    /** Sends a DropDestination (0x1e) naming the folder under a viewer's dropped drag. */
    fun sendDropDestination(token: Int, path: String) {
        val body = path.toByteArray(Charsets.UTF_8)
        output.write(records.seal(packet {
            writeByte(0x1e)
            write(ByteArray(3))
            writeInt(token)
            writeInt(body.size)
            write(body)
        }))
    }

    /** Sends a CursorPosition (0x44c) rectangle with the Mac's wire coordinates. */
    fun sendCursor(x: Int, y: Int) {
        output.write(records.seal(packet {
            writeInt(1) // FramebufferUpdate: type, pad, one rectangle.
            writeShort(x)
            writeShort(y)
            writeShort(0)
            writeShort(0)
            writeInt(0x44c)
        }))
    }

    /** Writes a sealed record cut short by one byte, so the peer sees a truncated record. */
    fun sendTruncatedRecord() {
        val record = records.seal(byteArrayOf(2))
        output.write(record, 0, record.size - 1)
        output.flush()
    }

    /** Skip setup records but advance the CBC chain; a text commit groups presses and releases. */
    fun readInput(): ByteArray {
        while (events.isEmpty()) {
            val size = input.readUnsignedShort()
            val record = byteArrayOf((size ushr 8).toByte(), size.toByte()) + input.bytes(size)
            val body = records.open(record)
            if (body.firstOrNull() != 0x10.toByte()) {
                if (body.isNotEmpty() && body[0].toInt() == 0x20 && body.size >= 8) {
                    lastDragToken = java.nio.ByteBuffer.wrap(body, 4, 4).int
                }
                continue
            }
            check(body.size % 18 == 0)
            for (index in body.indices step 18) {
                check(body[index].toInt() == 0x10 && body[index + 1].toInt() in listOf(0, 3))
                events.addLast(aes(recordKey, Cipher.DECRYPT_MODE).doFinal(body, index + 2, 16))
            }
        }
        return events.removeFirst()
    }

    fun nextMessage(type: Int): ByteArray {
        while (true) {
            val size = input.readUnsignedShort()
            var body = records.open(byteArrayOf((size ushr 8).toByte(), size.toByte()) + input.bytes(size))
            if (body.firstOrNull() != type.toByte()) continue
            if (type == 0x22) {
                var cursor = 0
                while (cursor < body.size) {
                    while (body.size - cursor < 6) {
                        val more = input.readUnsignedShort()
                        body += records.open(byteArrayOf((more ushr 8).toByte(), more.toByte()) + input.bytes(more))
                    }
                    check(body[cursor] == 0x22.toByte())
                    val total = 6 + java.nio.ByteBuffer.wrap(body, cursor + 2, 4).int
                    while (body.size < cursor + total) {
                        val more = input.readUnsignedShort()
                        body += records.open(byteArrayOf((more ushr 8).toByte(), more.toByte()) + input.bytes(more))
                    }
                    cursor += total
                }
            } else if (type == 0x1f) {
                while (body.size < 16) {
                    val more = input.readUnsignedShort()
                    body += records.open(byteArrayOf((more ushr 8).toByte(), more.toByte()) + input.bytes(more))
                }
                val total = 16 + java.nio.ByteBuffer.wrap(body, 12, 4).int
                while (body.size < total) {
                    val more = input.readUnsignedShort()
                    body += records.open(byteArrayOf((more ushr 8).toByte(), more.toByte()) + input.bytes(more))
                }
            }
            return body
        }
    }

    fun acknowledgeFile(token: Int) {
        output.write(records.seal(packet {
            writeShort(0x2200)
            writeInt(18)
            writeShort(1)
            writeShort(200)
            writeInt(token)
            writeShort(0)
            field("a.txt".toByteArray())
            writeByte(0)
        }))
    }

    fun sendDamagedRecord() {
        val record = records.seal(byteArrayOf(2))
        record[record.lastIndex] = record.last() xor 1
        output.write(record)
    }
}

private fun DataInputStream.bytes(count: Int) = ByteArray(count).also { readFully(it) }
private fun DataInputStream.field() = bytes(readUnsignedShort())
private fun DataOutputStream.field(value: ByteArray) {
    writeShort(value.size)
    write(value)
}

private fun packet(write: DataOutputStream.() -> Unit): ByteArray {
    val bytes = ByteArrayOutputStream()
    DataOutputStream(bytes).apply(write)
    return bytes.toByteArray()
}

private fun sasl(fields: DataOutputStream.() -> Unit) = packet {
    val body = packet(fields)
    writeInt(body.size + 4)
    writeInt(body.size)
    write(body)
}

private fun update(encoding: Int, width: Int = 0, height: Int = 0, body: DataOutputStream.() -> Unit) = packet {
    writeInt(1) // FramebufferUpdate, one rectangle at (0, 0).
    writeInt(0)
    writeShort(width)
    writeShort(height)
    writeInt(encoding)
    body()
}

private fun aes(key: ByteArray, mode: Int) = Cipher.getInstance("AES/ECB/NoPadding").apply {
    init(mode, SecretKeySpec(key, "AES"))
}

private fun hash(message: ByteArray) = MessageDigest.getInstance("SHA-512").digest(message)

private fun BigInteger.pad(): ByteArray {
    val bytes = toByteArray()
    return if (bytes.size > 512) bytes.copyOfRange(1, 513) else ByteArray(512 - bytes.size) + bytes
}

// RFC 5054 appendix A, 4096-bit group.
private val modulus = BigInteger(
    "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD129024E088A67CC74" +
        "020BBEA63B139B22514A08798E3404DDEF9519B3CD3A431B302B0A6DF25F1437" +
        "4FE1356D6D51C245E485B576625E7EC6F44C42E9A637ED6B0BFF5CB6F406B7ED" +
        "EE386BFB5A899FA5AE9F24117C4B1FE649286651ECE45B3DC2007CB8A163BF05" +
        "98DA48361C55D39A69163FA8FD24CF5F83655D23DCA3AD961C62F356208552BB" +
        "9ED529077096966D670C354E4ABC9804F1746C08CA18217C32905E462E36CE3B" +
        "E39E772C180E86039B2783A2EC07A28FB5C55DF06F4C52C9DE2BCBF695581718" +
        "3995497CEA956AE515D2261898FA051015728E5A8AAAC42DAD33170D04507A33" +
        "A85521ABDF1CBA64ECFB850458DBEF0A8AEA71575D060C7DB3970F85A6E1E4C7" +
        "ABF5AE8CDB0933D71E8C94E04A25619DCEE3D2261AD2EE6BF12FFA06D98A0864" +
        "D87602733EC86A64521F2B18177B200CBBE117577A615D6C770988C0BAD946E2" +
        "08E24FA074E5AB3143DB5BFCE0FD108E4B82D120A92108011A723C12A787E6D7" +
        "88719A10BDBA5B2699C327186AF4E23C1A946834B6150BDA2583E9CA2AD44CE8" +
        "DBBBC2DB04DE8EF92E8EFC141FBECAA6287C59474E6BC05D99B2964FA090C3A2" +
        "233BA186515BE7ED1F612970CEE2D7AFB81BDD762170481CD0069127D5B05AA9" +
        "93B4EA988D8FDDC186FFB7DC90A6C08F4DF435C934063199FFFFFFFFFFFFFFFF",
    16,
)
