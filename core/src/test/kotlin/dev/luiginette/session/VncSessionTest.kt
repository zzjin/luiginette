// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package dev.luiginette.session

import dev.luiginette.display.DesktopFrame
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VncSessionTest {
    private class Collector : SessionObserver {
        val frames = CopyOnWriteArrayList<DesktopFrame>()
        val clips = CopyOnWriteArrayList<String>()
        val live = CountDownLatch(1)

        override suspend fun login(): Login = Login("whoever", "vnc-pass".toCharArray())
        override suspend fun choose(choices: Set<Choice>): Choice = Choice.OWN
        override fun frame(frame: DesktopFrame) {
            frames += frame
            live.countDown()
        }

        override fun clipboard(text: String?) {
            if (text != null) clips += text
        }
    }

    @Test fun plainVncDeliversFramesAndClipboard() {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { listener ->
            listener.soTimeout = 10_000
            val collector = Collector()
            val session = VncSession(collector, observe = false)
            val scope = CoroutineScope(Dispatchers.IO)
            var clientError: Throwable? = null
            val job = scope.launch {
                try {
                    Socket().use { socket ->
                        session.run(socket) { InetSocketAddress(InetAddress.getLoopbackAddress(), listener.localPort) }
                    }
                } catch (error: Throwable) {
                    clientError = error
                    error.printStackTrace()
                }
            }
            listener.accept().use { socket ->
                val input = DataInputStream(socket.getInputStream())
                val output = DataOutputStream(socket.getOutputStream())
                output.write("RFB 003.008\n".toByteArray(Charsets.US_ASCII))
                output.flush()
                val version = ByteArray(12).also { input.readFully(it) }
                assertEquals("RFB 003.008\n", version.toString(Charsets.US_ASCII))
                output.writeByte(1)
                output.writeByte(2) // VncAuth only
                output.flush()
                val choice = input.readUnsignedByte()
                assertEquals(2, choice)
                // VNC auth challenge of zeros; any 16-byte answer is accepted by the script.
                output.write(ByteArray(16))
                output.flush()
                val answer = ByteArray(16).also { input.readFully(it) }
                assertEquals(16, answer.size)
                output.writeInt(0) // SecurityResult OK
                output.flush()
                val shared = input.readUnsignedByte()
                assertEquals(1, shared)
                output.writeShort(4) // width
                output.writeShort(2) // height
                output.write(ByteArray(16)) // server pixel format
                output.writeInt(4)
                output.write("test".toByteArray(Charsets.US_ASCII))
                output.flush()
                // ClientInit done by client earlier; now read SetPixelFormat + SetEncodings + UpdateRequest.
                val pixelFormatType = input.readUnsignedByte()
                assertEquals(0, pixelFormatType)
                input.skipBytes(19)
                val encType = input.readUnsignedByte()
                assertEquals(2, encType)
                input.skipBytes(1)
                val nEnc = input.readUnsignedShort()
                repeat(nEnc) { input.readInt() }
                val updType = input.readUnsignedByte()
                assertEquals(3, updType)
                input.readUnsignedByte()
                input.readUnsignedShort(); input.readUnsignedShort()
                // One Raw rect, 4x2 solid red (BGRX).
                output.writeByte(0); output.writeByte(0); output.writeShort(1)
                output.writeShort(0); output.writeShort(0); output.writeShort(4); output.writeShort(2)
                output.writeInt(0)
                repeat(8) {
                    output.write(byteArrayOf(0, 0, 0xff.toByte(), 0))
                }
                // CutText "hi"
                output.writeByte(3); output.write(ByteArray(3)); output.writeInt(2); output.write("hi".toByteArray())
                output.flush()

                assertTrue(collector.live.await(5, TimeUnit.SECONDS))
                val frame = collector.frames.first()
                assertEquals(4, frame.width)
                assertEquals(2, frame.height)
                assertEquals(0xffff0000.toInt(), frame.pixels[0])
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
                while (collector.clips.isEmpty() && System.nanoTime() < deadline) Thread.sleep(20)
                assertEquals(listOf("hi"), collector.clips.toList())
                session.disconnect()
            }
            var waited = 0L
            while (!job.isCompleted && waited < 5_000) {
                Thread.sleep(20)
                waited += 20
            }
            assertEquals(null, clientError)
        }
    }
}
