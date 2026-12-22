// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Pure-Kotlin plain-VNC (RFB) fallback session, adapted from Marionette's SwiftVNCClient/
// VNCBackend behaviour: VNC-auth or no-auth only, one outstanding update request, and the
// reference quality adaptation (256-colour hysteresis at 256/320 kbit/s). The Mac-account
// password is never reused here; the viewer always prompts for the VNC password.

package dev.luiginette.session

import dev.luiginette.display.CursorImage
import dev.luiginette.display.CursorState
import dev.luiginette.display.DesktopFrame
import dev.luiginette.vnc.VncEncodings
import dev.luiginette.vnc.VncFramebuffer
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Reference `VNCQuality` estimator: starts at 20 Mbit/s, 1 s window, 20% max weight. */
internal class VncQualityEstimator {
    var estimateBps: Long = 20_000_000
        private set
    var lowColour: Boolean = false
        private set

    fun measure(bytes: Long, elapsedMicros: Long) {
        if (bytes <= 0 || elapsedMicros <= 0) return
        val sample = bytes * 8 * 1_000_000 / elapsedMicros
        val weight = minOf(elapsedMicros, 200_000L)
        estimateBps = (estimateBps * (1_000_000 - weight) + sample * weight) / 1_000_000
        lowColour = when {
            lowColour -> estimateBps <= 320_000
            else -> estimateBps <= 256_000
        }
    }
}

private class CountingInputStream(stream: InputStream) : FilterInputStream(stream) {
    var count: Long = 0
        private set

    override fun read(): Int = super.read().also { if (it >= 0) count += 1 }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        super.read(buffer, offset, length).also { if (it > 0) count += it }
    override fun skip(n: Long): Long = super.skip(n).also { count += it }

    fun resetCount() {
        count = 0
    }
}

/**
 * One plain-VNC connection. [observer] is the same prompt/frame surface as the Apple
 * session; clipboard downloads arrive unsolicited (ServerCutText) and there is no
 * High Performance, curtain, touch or file transfer on this rung.
 */
class VncSession(
    private val observer: SessionObserver,
    private val observe: Boolean = false,
    private val initiallyAdaptive: Boolean = true,
) {
    private val mutableState = MutableStateFlow(
        SessionState(stage = Stage.CONNECTING, readOnly = true),
    )
    val state = mutableState.asStateFlow()

    private val started = AtomicBoolean()
    private val scope = CoroutineScope(Dispatchers.IO + Job())
    @Volatile private var socket: Socket? = null
    @Volatile private var stopping = false
    @Volatile private var inputReady = false
    @Volatile private var writer: DataOutputStream? = null
    private var framebuffer: VncFramebuffer? = null
    private var generation = 0L
    private var cursor = CursorState()
    private val estimator = VncQualityEstimator()
    @Volatile private var adaptive = initiallyAdaptive
    @Volatile private var colourSwitchPending = false

    suspend fun run(connection: Socket, address: () -> InetSocketAddress) = withContext(Dispatchers.IO) {
        check(started.compareAndSet(false, true))
        socket = connection
        try {
            connection.tcpNoDelay = true
            connection.connect(address(), 20_000)
            connection.soTimeout = 20_000
            val rawInput = connection.getInputStream()
            val counting = CountingInputStream(rawInput)
            val input = DataInputStream(counting.buffered(64 * 1024))
            val output = DataOutputStream(connection.getOutputStream().buffered(64 * 1024))
            writer = output
            handshake(input, output)
            streamLoop(input, output, counting)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            if (!stopping) {
                throw when (e) {
                    is SessionException -> e
                    is SocketTimeoutException -> SessionException(Failure.TIMEOUT)
                    is IOException -> SessionException(Failure.NETWORK)
                    else -> SessionException(Failure.PROTOCOL)
                }
            }
        } finally {
            stopping = true
            closeSocket()
            writer = null
        }
    }

    private fun phase(stage: Stage) = mutableState.update { it.copy(stage = stage) }

    private suspend fun handshake(input: DataInputStream, output: DataOutputStream) {
        val versionBytes = ByteArray(12).also { input.readFully(it) }
        val version = versionBytes.toString(Charsets.US_ASCII)
        val match = Regex("RFB (\\d{3})\\.(\\d{3})\n").matchEntire(version)
            ?: throw SessionException(Failure.NOT_APPLE)
        var major = match.groupValues[1].toInt()
        var minor = match.groupValues[2].toInt()
        if (major > 3 || (major == 3 && minor > 8)) {
            major = 3
            minor = 8
        }
        val reply = "RFB %03d.%03d\n".format(major, minor)
        output.write(reply.toByteArray(Charsets.US_ASCII))
        output.flush()
        phase(Stage.VERIFYING)

        val securityType: Int
        if (minor <= 6) {
            securityType = input.readInt()
            if (securityType == 0) {
                readReason(input)
                throw SessionException(Failure.REFUSED)
            }
        } else {
            val count = input.readUnsignedByte()
            if (count == 0) {
                readReason(input)
                throw SessionException(Failure.REFUSED)
            }
            val offered = ByteArray(count).also { input.readFully(it) }
            securityType = offered.firstOrNull { it.toInt() == 1 || it.toInt() == 2 }?.toInt()
                ?: throw SessionException(Failure.NO_SRP)
            output.write(securityType)
            output.flush()
        }
        when (securityType) {
            1 -> Unit // No authentication.
            2 -> vncAuth(input, output)
            else -> throw SessionException(Failure.NO_SRP)
        }
        if (minor >= 7) {
            val result = if (minor >= 8) input.readInt() else input.readInt()
            if (result != 0) {
                if (minor >= 8 && securityType == 2) readReasonQuietly(input)
                throw SessionException(Failure.AUTHENTICATION)
            }
        }
        phase(Stage.ENCRYPTING)
        output.write(1) // ClientInit: shared.
        output.flush()
        val width = input.readUnsignedShort()
        val height = input.readUnsignedShort()
        input.skipBytes(16) // server pixel format; ours is requested below
        val nameLength = input.readInt()
        require(nameLength in 0..(1 shl 20)) { "VNC desktop name too large" }
        input.skipBytes(nameLength)
        require(width in 1..MAX_DIMENSION && height in 1..MAX_DIMENSION) { "VNC desktop too large" }
        require(width * height <= MAX_PIXELS) { "VNC desktop too large" }
        framebuffer = VncFramebuffer(width, height)
        phase(Stage.PREPARING)
        sendPixelFormat(output, lowColour = false)
        sendEncodings(output)
        sendUpdateRequest(output, incremental = false)
    }

    private suspend fun vncAuth(input: DataInputStream, output: DataOutputStream) {
        val login = observer.login()
        try {
            val challenge = ByteArray(16).also { input.readFully(it) }
            val password = String(login.password).toByteArray(Charsets.ISO_8859_1)
            val keyBytes = ByteArray(8)
            val limit = minOf(8, password.size)
            for (i in 0 until limit) {
                var byte = password[i].toInt() and 0xff
                var reversed = 0
                repeat(8) {
                    reversed = (reversed shl 1) or (byte and 1)
                    byte = byte ushr 1
                }
                keyBytes[i] = reversed.toByte()
            }
            val cipher = Cipher.getInstance("DES/ECB/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "DES"))
            output.write(cipher.doFinal(challenge))
            output.flush()
        } finally {
            login.close()
        }
    }

    private fun readReason(input: DataInputStream) {
        val length = input.readInt()
        require(length in 0..(1 shl 20)) { "VNC refusal reason too large" }
        input.skipBytes(length)
        throw SessionException(Failure.REFUSED)
    }

    private fun readReasonQuietly(input: DataInputStream) {
        try {
            val length = input.readInt()
            if (length in 0..(1 shl 20)) input.skipBytes(length)
        } catch (_: Exception) {
            // The authentication failure already decides the outcome.
        }
    }

    private fun sendPixelFormat(output: DataOutputStream, lowColour: Boolean) {
        // type 0, pad 3, then the 16-byte pixel format.
        output.writeByte(0)
        output.write(ByteArray(3))
        if (lowColour) {
            output.write(byteArrayOf(8, 8, 0, 1))
            output.writeShort(7); output.writeShort(7); output.writeShort(3)
            output.write(byteArrayOf(5, 2, 0))
        } else {
            output.write(byteArrayOf(32, 24, 0, 1))
            output.writeShort(255); output.writeShort(255); output.writeShort(255)
            output.write(byteArrayOf(16, 8, 0))
        }
        output.write(ByteArray(3))
        output.flush()
        framebuffer?.let { if (lowColour) it.setPixelFormat8bpp() else it.setPixelFormat32bpp() }
    }

    private fun sendEncodings(output: DataOutputStream) {
        output.writeByte(2)
        output.write(ByteArray(1))
        output.writeShort(VncEncodings.requested.size)
        for (encoding in VncEncodings.requested) output.writeInt(encoding)
        output.flush()
    }

    private fun sendUpdateRequest(output: DataOutputStream, incremental: Boolean) {
        val fb = framebuffer ?: return
        output.writeByte(3)
        output.write(if (incremental) 1 else 0)
        output.writeShort(fb.width)
        output.writeShort(fb.height)
        output.flush()
    }

    private suspend fun streamLoop(input: DataInputStream, output: DataOutputStream, counting: CountingInputStream) {
        var firstFrame = true
        var becameLiveAt = 0L
        while (!stopping) {
            currentCoroutineContext().ensureActive()
            val updateStartNanos = System.nanoTime()
            counting.resetCount()
            val headerSeenAtCount = counting.count
            when (val type = input.readUnsignedByte()) {
                0 -> {
                    val resized = readFramebufferUpdate(input, output)
                    generation += 1
                    val fb = framebuffer!!
                    observer.frame(DesktopFrame(fb.width, fb.height, fb.pixels.copyOf(), generation))
                    if (firstFrame) {
                        firstFrame = false
                        becameLiveAt = System.nanoTime()
                        mutableState.update {
                            it.copy(stage = Stage.LIVE, generation = generation, readOnly = observe, adaptive = adaptive)
                        }
                        // A Mac behind plain VNC drops input for about two seconds after login.
                        scope.launch {
                            delay(INPUT_GRACE_MS)
                            inputReady = true
                            mutableState.update { s ->
                                s.copy(inputReady = !observe && !stopping)
                            }
                        }
                    }
                    if (adaptive) {
                        val elapsedMicros = (System.nanoTime() - updateStartNanos) / 1000
                        val bytes = counting.count - headerSeenAtCount
                        if (bytes > 0 && elapsedMicros > 0) {
                            estimator.measure(bytes, elapsedMicros)
                            if (estimator.lowColour != colourSwitchPending) {
                                colourSwitchPending = estimator.lowColour
                                sendPixelFormat(output, colourSwitchPending)
                                sendEncodings(output)
                                sendUpdateRequest(output, incremental = false)
                                continue
                            }
                        }
                    }
                    sendUpdateRequest(output, incremental = !resized)
                }
                2 -> Unit // Bell.
                3 -> readCutText(input)
                else -> throw SessionException(Failure.PROTOCOL)
            }
        }
    }

    /** Returns true when a resize was seen (the next request must be non-incremental). */
    private fun readFramebufferUpdate(input: DataInputStream, output: DataOutputStream): Boolean {
        input.readUnsignedByte() // pad
        val rectangles = input.readUnsignedShort()
        var resized = false
        var lastRectSeen = false
        repeat(rectangles) {
            if (lastRectSeen) return@repeat
            val x = input.readUnsignedShort()
            val y = input.readUnsignedShort()
            val w = input.readUnsignedShort()
            val h = input.readUnsignedShort()
            val encoding = input.readInt()
            when (encoding) {
                VncEncodings.LAST_RECT -> lastRectSeen = true
                VncEncodings.NEW_FB_SIZE -> {
                    require(w in 1..MAX_DIMENSION && h in 1..MAX_DIMENSION && w * h <= MAX_PIXELS) { "Bad resize" }
                    framebuffer?.resize(w, h)
                    resized = true
                }
                VncEncodings.POINTER_POS -> {
                    cursor = cursor.copy(x = x, y = y)
                    observer.cursor(cursor)
                }
                VncEncodings.RICH_CURSOR -> {
                    val pixelsAndMask = ByteArray(w * h * (framebuffer?.bpp ?: 4) + ((w + 7) / 8) * h).also {
                        input.readFully(it)
                    }
                    cursor = cursor.copy(image = richCursorImage(w, h, pixelsAndMask, framebuffer?.bpp ?: 4), x = x, y = y)
                    observer.cursor(cursor)
                }
                VncEncodings.X_CURSOR -> {
                    val colors = ByteArray(2 * (framebuffer?.bpp ?: 4)).also { input.readFully(it) }
                    val mask = ByteArray(((w + 7) / 8) * h).also { input.readFully(it) }
                    cursor = cursor.copy(image = xCursorImage(w, h, colors, mask, framebuffer?.bpp ?: 4), x = x, y = y)
                    observer.cursor(cursor)
                }
                else -> VncEncodings.decode(input, framebuffer!!, x, y, w, h, encoding)
            }
        }
        return resized
    }

    private fun richCursorImage(width: Int, height: Int, data: ByteArray, bpp: Int): CursorImage {
        val pixels = IntArray(width * height)
        val maskOffset = width * height * bpp
        for (row in 0 until height) {
            for (col in 0 until width) {
                val maskByte = data.getOrElse(maskOffset + row * ((width + 7) / 8) + col / 8) { 0 }.toInt() and 0xff
                val visible = maskByte and (0x80 shr (col % 8)) != 0
                val color = if (bpp == 4) {
                    val off = (row * width + col) * 4
                    val b = data.getOrElse(off) { 0 }.toInt() and 0xff
                    val g = data.getOrElse(off + 1) { 0 }.toInt() and 0xff
                    val r = data.getOrElse(off + 2) { 0 }.toInt() and 0xff
                    (0xff shl 24) or (r shl 16) or (g shl 8) or b
                } else {
                    val px = data.getOrElse((row * width + col)) { 0 }.toInt() and 0xff
                    val r = (px shr 5 and 7) * 255 / 7
                    val g = (px shr 2 and 7) * 255 / 7
                    val b = (px and 3) * 255 / 3
                    (0xff shl 24) or (r shl 16) or (g shl 8) or b
                }
                pixels[row * width + col] = if (visible) color else 0
            }
        }
        return CursorImage(width, height, 0, 0, pixels)
    }

    private fun xCursorImage(width: Int, height: Int, colors: ByteArray, mask: ByteArray, bpp: Int): CursorImage {
        fun argbAt(offset: Int): Int = if (bpp == 4) {
            val b = colors.getOrElse(offset) { 0 }.toInt() and 0xff
            val g = colors.getOrElse(offset + 1) { 0 }.toInt() and 0xff
            val r = colors.getOrElse(offset + 2) { 0 }.toInt() and 0xff
            (0xff shl 24) or (r shl 16) or (g shl 8) or b
        } else {
            val px = colors.getOrElse(offset) { 0 }.toInt() and 0xff
            val r = (px shr 5 and 7) * 255 / 7
            val g = (px shr 2 and 7) * 255 / 7
            val b = (px and 3) * 255 / 3
            (0xff shl 24) or (r shl 16) or (g shl 8) or b
        }
        val foreground = argbAt(0)
        val background = argbAt(bpp)
        val pixels = IntArray(width * height)
        for (row in 0 until height) {
            for (col in 0 until width) {
                val maskByte = mask.getOrElse(row * ((width + 7) / 8) + col / 8) { 0 }.toInt() and 0xff
                pixels[row * width + col] = if (maskByte and (0x80 shr (col % 8)) != 0) foreground else background
            }
        }
        return CursorImage(width, height, 0, 0, pixels)
    }

    private fun readCutText(input: DataInputStream) {
        input.skipBytes(3) // pad
        val length = input.readInt()
        require(length in 0..(8 shl 20)) { "Cut text too large" }
        val bytes = ByteArray(length).also { input.readFully(it) }
        val text = decodeCutText(bytes) ?: return
        if (!observe) observer.clipboard(text)
    }

    private fun decodeCutText(bytes: ByteArray): String? {
        // Try valid UTF-8 first, then Latin-1; strip trailing NULs, CRLF becomes LF.
        val raw = try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: Exception) {
            bytes.toString(Charsets.ISO_8859_1)
        }
        val cleaned = raw.trimEnd('\u0000').replace("\r\n", "\n")
        return cleaned.ifEmpty { null }
    }

    // MARK: Outgoing input (all best-effort once the session stopped)

    private fun write(bytes: ByteArray) {
        if (stopping) return
        val out = writer ?: return
        synchronized(out) {
            try {
                out.write(bytes)
                out.flush()
            } catch (_: IOException) {
                // The reader owns failure reporting.
            }
        }
    }

    fun pointer(x: Int, y: Int, mask: Int) {
        if (!inputReady) return
        val fb = framebuffer ?: return
        if (x !in 0 until fb.width || y !in 0 until fb.height) return
        write(ByteBuffer.allocate(6).apply {
            put(5).put(mask.toByte()).putShort(x.toShort()).putShort(y.toShort())
        }.array())
    }

    fun key(keysym: Int, down: Boolean) {
        if (!inputReady) return
        write(ByteBuffer.allocate(8).apply {
            put(4).put(if (down) 1 else 0).putShort(0).putInt(keysym)
        }.array())
    }

    fun text(value: String) {
        if (!inputReady) return
        for (char in value) {
            val symbol = when (char) {
                '\b' -> 0xff08
                '\t' -> 0xff09
                '\n', '\r' -> 0xff0d
                in ' '..'~' -> char.code
                in '\u00a0'..'\u00ff' -> char.code
                else -> if (char.code > 0xff) 0x01000000 or char.code else continue
            }
            key(symbol, true)
            key(symbol, false)
        }
    }

    fun sendClipboard(value: String) {
        if (!inputReady) return
        val bytes = value.toByteArray(Charsets.ISO_8859_1)
        val latin1 = value.all { it.code < 256 }
        val payload = if (latin1) bytes else value.toByteArray(Charsets.UTF_8)
        val message = ByteBuffer.allocate(8 + payload.size).apply {
            put(6).put(ByteArray(3)).putInt(payload.size).put(payload)
        }.array()
        write(message)
    }

    fun quality(useAdaptive: Boolean) {
        adaptive = useAdaptive
        mutableState.update { it.copy(adaptive = useAdaptive) }
        if (!useAdaptive && colourSwitchPending) {
            colourSwitchPending = false
            writer?.let { out ->
                synchronized(out) {
                    sendPixelFormat(out, lowColour = false)
                    sendEncodings(out)
                }
            }
        }
    }

    fun releaseInput() {
        // Keys held down cannot be tracked centrally here (each event writes directly);
        // send key-ups for the common modifiers and mouse-up at the last position is the
        // caller's pointer(0) responsibility, matching the Apple session's release shape.
        for (symbol in listOf(0xffe1, 0xffe2, 0xffe3, 0xffe4, 0xffe7, 0xffe8, 0xffeb, 0xffec)) {
            key(symbol, false)
        }
    }

    fun setVisible(value: Boolean) {
        if (!value) releaseInput()
        mutableState.update { it.copy(inputReady = value && inputReady) }
    }

    fun disconnect() {
        if (stopping) return
        stopping = true
        closeSocket()
    }

    private fun closeSocket() {
        try {
            socket?.close()
        } catch (_: IOException) {
            // Terminal.
        }
    }

    private companion object {
        const val MAX_DIMENSION = 32768
        const val MAX_PIXELS = 1 shl 26
        const val INPUT_GRACE_MS = 2600L
    }
}
