// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's ARDEngine and ARDProtocol client and server messages.

package net.zzjin.luiginette.display

import java.io.ByteArrayOutputStream
import java.io.DataInput
import java.io.DataOutputStream
import java.nio.ByteBuffer

/**
 * Full-quality Standard mode for one connection. One reader owns the decoder and closes it
 * after the last read. Pausing and resuming do not wait for a blocked read. Serialise writes
 * of the returned requests with those from [readMessage].
 */
class StandardDisplay(private val maxPixels: Int) : AutoCloseable {
    init {
        require(maxPixels > 0)
    }

    private val framebuffer = Framebuffer()
    private val cursors = CursorCache()
    private var serverSize: DesktopLayout? = null
    private var hasAppleLayout = false
    private var closed = false
    @Volatile private var paused = false
    private var cursorUpdatedWhilePaused = false

    @Volatile var layout: DesktopLayout? = null
        private set
    var cursor = CursorState()
        private set
    var secureInput = false
        private set
    var inputSourceId = ""
        private set

    /** MiscStatus codes include 2 (pasteboard changed), 5/6 (displays asleep/awake), 9 (control), 10 (observe only), 17 (user session changed). */
    var onStatus: (Int) -> Unit = {}
    var onCursor: (CursorState) -> Unit = {}
    var onTransfer: (ByteArray) -> Unit = {}
    var onResize: () -> Unit = {}
    /** Called after [layout] is replaced, including High Performance layouts that carry no Standard frame. */
    var onLayout: (DesktopLayout) -> Unit = {}
    var onQualityFallback: () -> Unit = {}
    var onMediaReply: (ByteArray) -> Unit = {}
    var onKeyboardSource: (inputSourceId: String, secureInput: Boolean) -> Unit = { _, _ -> }
    /** Diagnostic notices from server messages 0x15, 0x23, and 0x51. */
    var onNotice: (String) -> Unit = {}
    /** DragPasteboard body: (token, uncompressed length, compressed bytes). */
    var onDragPasteboard: (Int, Int, ByteArray) -> Unit = { _, _, _ -> }
    /** DropDestination: (token, folder path on the Mac). */
    var onDropDestination: (Int, String) -> Unit = { _, _ -> }
    @Volatile var highPerformance = false
    @Volatile private var adaptive = false
    /** Whether arming a High Performance layout requests pasteboard announcements. */
    var watchesPasteboard: Boolean = true
    /** Negotiate Adaptive (0x3f3) from the first SetEncodings. */
    var initialAdaptive: Boolean = false

    /** Changing codecs never resets the connection's zlib history. */
    fun quality(useAdaptive: Boolean): ByteArray {
        adaptive = useAdaptive
        return messages {
            encodings()
            layout?.let { current ->
                writeByte(3)
                writeByte(0)
                area(current)
            }
        }
    }

    /** Sends BGRX pixel format, incremental update arming, and optional auto-pasteboard for HP layouts. */
    fun armForHighPerformance(wantsClipboard: Boolean = true): ByteArray = messages {
        writeInt(0) // SetPixelFormat with three pad bytes.
        write(byteArrayOf(32, 24, 0, 1))
        repeat(3) { writeShort(255) }
        write(byteArrayOf(16, 8, 0, 0, 0, 0))
        write(arm(incremental = true))
        if (wantsClipboard) write(autoPasteboard(true))
    }

    /** Enables or disables MiscStatus 2 pasteboard-change announcements from the Mac. */
    fun autoPasteboard(enabled: Boolean): ByteArray =
        byteArrayOf(0x15, 0, 0, if (enabled) 1 else 2, 0, 0, 0, 0)

    /** Post-rekey configuration. The Mac sends its layout in response to SetEncodings. */
    fun setup(): ByteArray {
        if (initialAdaptive) adaptive = true
        return messages {
            writeInt(0) // SetPixelFormat with three pad bytes.
            write(byteArrayOf(32, 24, 0, 1))
            repeat(3) { writeShort(255) }
            write(byteArrayOf(16, 8, 0, 0, 0, 0))
            encodings()
            write(selectDisplay(null))
        }
    }

    /** Remember ServerInit too, for a server that sends pixels before its first layout. */
    fun setup(width: Int, height: Int): ByteArray {
        if (width in 1..65535 && height in 1..65535) serverSize = DesktopLayout.single(width, height)
        return setup()
    }

    /** Request a single display, or all of them. Only a subsequent layout confirms the change. */
    fun selectDisplay(id: Int?): ByteArray = messages {
        writeByte(0x0d)
        writeByte(if (id == null) 1 else 0)
        writeShort(0)
        writeInt(id ?: 0)
    }

    /** Use the dimensions from ServerInit if no layout arrives within the initial grace period. */
    @Synchronized
    fun assumeLayout(width: Int, height: Int): ByteArray {
        if (closed || layout != null) return byteArrayOf()
        require(width in 1..65535 && height in 1..65535)
        return applyLayout(DesktopLayout.single(width, height))
    }

    @Synchronized
    fun pause(): ByteArray {
        paused = true
        return arm()
    }

    @Synchronized
    fun resume(): ByteArray {
        paused = false
        if (cursorUpdatedWhilePaused) {
            cursorUpdatedWhilePaused = false
            onCursor(cursor)
        }
        return arm()
    }

    /**
     * Consume exactly one server message. [clipboard] receives CutText or PasteboardData with
     * the type already consumed and must read its bounded payload. Any failure ends the session:
     * the byte stream has no further framing and pixel updates may depend on earlier ones.
     */
    fun readMessage(
        input: DataInput,
        send: (ByteArray) -> Unit,
        frame: (DesktopFrame) -> Unit,
        clipboard: (type: Int, input: DataInput) -> Unit = { _, _ -> error("Unexpected clipboard message") },
    ) {
        check(!closed)
        when (val type = input.readUnsignedByte()) {
            0x00 -> update(input, send, frame)
            0x02 -> Unit // Bell.
            0x03, 0x1f -> clipboard(type, input)
            0x14 -> status(input)
            0x15 -> {
                // Accessibility is the exception: its fields are little-endian.
                val feature = java.lang.Integer.reverseBytes(input.readInt())
                val message = java.lang.Integer.reverseBytes(input.readInt())
                val replyTo = java.lang.Integer.reverseBytes(input.readInt())
                val length = input.readUnsignedByte() or (input.readUnsignedByte() shl 8)
                framebuffer.discard(input, length)
                onNotice("accessibility: feature=$feature message=$message replyTo=$replyTo bytes=$length")
            }
            0x1e -> {
                // DropDestination: 3 pad bytes, u32 token, u32 path length, UTF-8 path (no NUL).
                framebuffer.discard(input, 3)
                val token = input.readInt()
                val length = input.length(4096)
                val path = ByteArray(length).also { input.readFully(it) }.toString(Charsets.UTF_8)
                onDropDestination(token, path)
            }
            0x20 -> {
                // DragPasteboard: 3 pad bytes, u32 token, u32 uncompressed length,
                // u32 compressed length, then the sync-flushed archive bytes.
                framebuffer.discard(input, 3)
                val token = input.readInt()
                val uncompressed = input.length(100 shl 20)
                val compressedLength = input.length(100 shl 20)
                val compressed = ByteArray(compressedLength).also { input.readFully(it) }
                onDragPasteboard(token, uncompressed, compressed)
            }
            0x22 -> {
                input.readUnsignedByte()
                val length = input.length(81920)
                require(length >= 8)
                onTransfer(ByteArray(length).also { input.readFully(it) })
            }
            0x23 -> {
                input.readUnsignedByte()
                // UserRequest always has its fixed fields, even for a shorter stated length.
                val stated = maxOf(14, input.readUnsignedShort())
                val version = input.readUnsignedShort()
                val request = input.readInt()
                val first = input.readInt()
                val second = input.readInt()
                framebuffer.discard(input, stated - 14)
                onNotice("userRequest: version=$version request=$request first=$first second=$second extra=${stated - 14}")
            }
            0x51 -> {
                input.readUnsignedByte()
                val length = input.length(16 shl 20)
                if (length >= 18) {
                    val version = input.readUnsignedShort()
                    val senderToken = input.readInt()
                    val flags = input.readInt()
                    val inflatedLength = input.readInt()
                    val payloadLength = input.readInt()
                    val remaining = length - 18
                    val safeRead = minOf(payloadLength.coerceAtLeast(0), remaining)
                    framebuffer.discard(input, remaining)
                    onNotice("systemInfo: version=$version token=$senderToken flags=0x${flags.toString(16)} inflated=$inflatedLength payload=$safeRead")
                } else {
                    framebuffer.discard(input, length)
                    onNotice("systemInfo: short body bytes=$length")
                }
            }
            else -> throw IllegalArgumentException("Unknown server message type $type")
        }
    }

    private fun status(input: DataInput) {
        input.readUnsignedByte()
        val length = input.readUnsignedShort()
        if (length < 4) return framebuffer.discard(input, length)
        input.readUnsignedShort() // Version.
        val code = input.readUnsignedShort()
        framebuffer.discard(input, length - 4)
        if (code == 11 || code == 12) moveCursor(cursor.copy(visible = code == 12))
        onStatus(code)
    }

    private fun moveCursor(state: CursorState) {
        if (state == cursor) return
        cursor = state
        if (paused) cursorUpdatedWhilePaused = true else onCursor(state)
    }

    private fun update(input: DataInput, send: (ByteArray) -> Unit, frame: (DesktopFrame) -> Unit) {
        input.readUnsignedByte()
        val rectangles = input.readUnsignedShort()
        val budget = UpdateBudget()
        var refresh = false
        for (index in 0 until rectangles) {
            val x = input.readUnsignedShort()
            val y = input.readUnsignedShort()
            val width = input.readUnsignedShort()
            val height = input.readUnsignedShort()
            val bounds = Bounds(x, y, x + width, y + height)
            when (val encoding = input.readInt()) {
                LAST_RECT -> break
                RAW, ZLIB -> {
                    if (layout == null) {
                        val fallback = requireNotNull(serverSize) { "Pixels before display layout" }
                        val request = assumeLayout(fallback.width, fallback.height)
                        if (request.isNotEmpty()) send(request)
                    }
                    val bytes = width.toLong() * height * 4
                    require(bytes <= MAX_PIXEL_PAYLOAD)
                    val length = if (encoding == ZLIB) input.length(MAX_PIXEL_PAYLOAD) else null
                    budget.charge(maxOf(bytes.toInt(), length ?: 0))
                    framebuffer.read(input, bounds, length)
                }
                DESKTOP_SIZE -> if (!hasAppleLayout && width > 0 && height > 0) {
                    budget.layout(width, height)
                    send(applyLayout(DesktopLayout.single(width, height)))
                }
                DISPLAY_LAYOUT -> {
                    val payload = budget.payload(input)
                    val next = DesktopLayout.parse(payload) ?: continue
                    budget.layout(next.width, next.height)
                    hasAppleLayout = true
                    send(applyLayout(next))
                }
                CURSOR_POSITION -> moveCursor(cursor.copy(x = x, y = y))
                CURSOR_IMAGE -> {
                    val id = input.readInt()
                    val length = input.length(1 shl 20)
                    budget.charge(maxOf(length, minOf(width, 256) * minOf(height, 256) * 5))
                    val image = cursors.apply(id, bounds, ByteArray(length).also { input.readFully(it) })
                    if (image != null) moveCursor(cursor.copy(image = image))
                }
                KEYBOARD_SOURCE -> {
                    val payload = budget.payload(input)
                    if (payload.size >= 8) {
                        val fields = ByteBuffer.wrap(payload)
                        val nameLength = fields.getShort(6).toInt() and 0xffff
                        if (nameLength <= payload.size - 8) {
                            secureInput = fields.getInt(2) and 1 != 0
                            inputSourceId = String(payload, 8, nameLength, Charsets.UTF_8)
                            onKeyboardSource(inputSourceId, secureInput)
                        }
                    }
                }
                DISPLAY_INFO -> {
                    framebuffer.discard(input, 8)
                    framebuffer.discard(input, budget.charge(input.readUnsignedShort() * 28))
                }
                0x44e, 0x453, 0x456 -> framebuffer.discard(input, budget.charge(input.readUnsignedShort()))
                0x3f2 -> onMediaReply(ByteArray(budget.charge(input.readUnsignedShort())).also { input.readFully(it) })
                0x3f3 -> {
                    val length = input.length(MAX_PIXEL_PAYLOAD)
                    val decoded = width.toLong() * height * 4
                    require(decoded <= MAX_PIXEL_PAYLOAD)
                    budget.charge(maxOf(length, decoded.toInt()))
                    if (adaptive && !refresh) {
                        val body = ByteArray(length).also { input.readFully(it) }
                        try {
                            framebuffer.tiles(body, bounds)
                        } catch (_: IllegalArgumentException) {
                            refresh = true
                        }
                    } else {
                        framebuffer.discard(input, length)
                        // After switching to Full quality the Mac can still send Adaptive rectangles
                        // that were already in flight. Requesting the whole picture again here would
                        // keep the Mac producing more of them indefinitely; only a failed Adaptive
                        // decode (or one refused while Adaptive is still negotiated) needs a refresh.
                        if (adaptive) refresh = true
                    }
                }
                16 -> {
                    // Listed in High Performance only so the Mac has a picture codec to name;
                    // like Marionette's ARDEngine, step over any ZRLE rectangle without resetting
                    // the session's encodings back to Standard mode.
                    framebuffer.discard(input, budget.charge(input.length(MAX_PIXEL_PAYLOAD)))
                }
                REKEY -> throw IllegalArgumentException("Unexpected mid-session rekey")
                else -> throw IllegalArgumentException("Unknown rectangle encoding $encoding")
            }
        }
        if (refresh) {
            val current = requireNotNull(layout)
            if (adaptive) onQualityFallback()
            adaptive = false
            // Keep the existing picture and tile history; ask for a full non-incremental Raw/Zlib
            // frame so the Mac paints over it without flashing black or resetting layout state.
            send(messages {
                encodings()
                writeByte(3)
                writeByte(0)
                area(current)
            })
        } else if (!paused) {
            framebuffer.takeFrame()?.let(frame)
        }
    }

    @Synchronized
    private fun applyLayout(next: DesktopLayout): ByteArray {
        check(!closed)
        val pixels = next.width.toLong() * next.height
        if (pixels > minOf(maxPixels, 1 shl 26)) throw DisplayTooLargeException(next.width, next.height)
        if (layout != next) {
            onResize()
            framebuffer.resize(next)
        }
        layout = next
        onLayout(next)
        if (highPerformance) return armForHighPerformance(wantsClipboard = watchesPasteboard)
        // Even a repeated layout disarms automatic updates on the Mac.
        return arm()
    }

    private fun arm(incremental: Boolean = false): ByteArray {
        val current = layout ?: return byteArrayOf()
        val suspended = paused
        return messages {
            if (!suspended) {
                writeByte(3)
                writeByte(if (incremental) 1 else 0)
                area(current)
            }
            writeByte(9)
            writeByte(0)
            writeShort(1)
            writeInt(if (suspended) -1 else 0)
            area(current)
        }
    }

    private fun DataOutputStream.area(layout: DesktopLayout) {
        writeInt(0)
        writeShort(layout.width)
        writeShort(layout.height)
    }

    private fun DataOutputStream.encodings() {
        val list = intArrayOf(
            RAW, CURSOR_POSITION, DISPLAY_INFO, REKEY, CURSOR_IMAGE, DISPLAY_LAYOUT,
            0x453, KEYBOARD_SOURCE, DESKTOP_SIZE, LAST_RECT,
        ) + if (adaptive) intArrayOf(0x3f3, ZLIB) else intArrayOf(ZLIB)
        writeByte(2)
        writeByte(0)
        writeShort(list.size)
        list.forEach { writeInt(it) }
    }

    private fun messages(encode: DataOutputStream.() -> Unit): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).encode()
        return bytes.toByteArray()
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        framebuffer.close()
        cursors.clear()
        cursor = CursorState()
        layout = null
        serverSize = null
        highPerformance = false
        onStatus = {}
        onCursor = {}
        onTransfer = {}
        onResize = {}
        onQualityFallback = {}
        onMediaReply = {}
        onKeyboardSource = { _, _ -> }
        onNotice = {}
        onDragPasteboard = { _, _, _ -> }
        onDropDestination = { _, _ -> }
    }

    private companion object {
        const val MAX_PIXEL_PAYLOAD = 96 shl 20
        const val RAW = 0
        const val ZLIB = 6
        const val DESKTOP_SIZE = -223
        const val LAST_RECT = -224
        const val CURSOR_POSITION = 0x44c
        const val DISPLAY_INFO = 0x44d
        const val REKEY = 0x44f
        const val CURSOR_IMAGE = 0x450
        const val DISPLAY_LAYOUT = 0x451
        const val KEYBOARD_SOURCE = 0x455
    }
}

private fun DataInput.length(limit: Int): Int = readInt().also { require(it in 0..limit) { "Oversized server payload" } }

/** Bound aggregate work too: one open-ended update can claim up to 65,535 rectangles. */
private class UpdateBudget {
    private var remaining = 256 shl 20
    private var layouts = 0

    fun charge(bytes: Int): Int {
        require(bytes in 0..remaining) { "Oversized framebuffer update" }
        remaining -= bytes
        return bytes
    }

    fun payload(input: DataInput): ByteArray = ByteArray(charge(input.readUnsignedShort())).also { input.readFully(it) }

    fun layout(width: Int, height: Int) {
        require(++layouts <= 32)
        val bytes = width.toLong() * height * 4
        if (bytes > remaining) throw DisplayTooLargeException(width, height)
        charge(bytes.toInt())
    }
}
