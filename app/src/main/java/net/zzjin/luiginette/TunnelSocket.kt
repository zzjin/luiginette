// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette

import net.zzjin.luiginette.ssh.SshChannel
import net.zzjin.luiginette.ssh.SshChannelInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.Socket
import java.net.SocketAddress
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A [Socket] backed by an SSH channel's streams, so the Apple session code runs unchanged
 * over the tunnel. Read timeouts and close events are forwarded to the owning [SshChannel]
 * when the streams came from one.
 */
internal class TunnelSocket(
    private val channelInput: InputStream,
    private val channelOutput: OutputStream,
    private val remote: InetAddress,
    private val remotePort: Int,
) : Socket() {
    private val closedFlag = AtomicBoolean(false)
    private val connectedFlag = AtomicBoolean(false)
    private val channel: SshChannel? = (channelInput as? SshChannelInputStream)?.channel
    @Volatile private var soTimeoutMs: Int = 0

    constructor(channel: SshChannel, remote: InetAddress, remotePort: Int) : this(
        channel.inputStream(),
        channel.outputStream(),
        remote,
        remotePort,
    )

    override fun connect(endpoint: SocketAddress?, timeout: Int) {
        connectedFlag.set(true)
    }

    /** No-ops: channel streams have no TCP options to set. */
    override fun setTcpNoDelay(on: Boolean) = Unit

    override fun setSoTimeout(timeout: Int) {
        require(timeout >= 0) { "timeout can't be negative" }
        soTimeoutMs = timeout
        channel?.readTimeoutMs = timeout
    }

    override fun getSoTimeout(): Int = soTimeoutMs

    override fun setKeepAlive(on: Boolean) = Unit

    override fun getInputStream(): InputStream = channelInput

    override fun getOutputStream(): OutputStream = channelOutput

    override fun getInetAddress(): InetAddress = remote

    override fun getLocalAddress(): InetAddress = InetAddress.getLoopbackAddress()

    override fun getPort(): Int = remotePort

    override fun getLocalPort(): Int = 0

    override fun isConnected(): Boolean = connectedFlag.get() && !closedFlag.get()

    override fun isClosed(): Boolean = closedFlag.get()

    override fun close() {
        if (closedFlag.compareAndSet(false, true)) {
            try {
                channelOutput.close()
            } catch (_: Exception) {
                // Terminal; the input side is owned by the channel reader.
            }
            channel?.let { owned ->
                try {
                    owned.close()
                } catch (_: Exception) {
                    // Best effort during teardown.
                }
            }
            try {
                channelInput.close()
            } catch (_: Exception) {
                // Best effort during teardown.
            }
            try {
                super.close()
            } catch (_: Exception) {
                // Best effort during teardown.
            }
        }
    }
}
