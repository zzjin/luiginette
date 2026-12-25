// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette

import net.zzjin.luiginette.library.Computer
import net.zzjin.luiginette.ssh.SftpClient
import net.zzjin.luiginette.ssh.SshSession
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** File login is always to the desktop itself, never to an unused jump host. */
internal fun Computer.fileTarget(desktopAccount: String): Computer = if (tunnelServerIsComputer) {
    copy(tunnelHost = host, tunnelUsername = tunnelAccount.ifBlank { desktopAccount })
} else {
    copy(
        tunnelHost = host, tunnelPort = 22, tunnelUsername = account.ifBlank { desktopAccount },
        tunnelKeyName = null, tunnelPasswordCipher = null,
    )
}

/** Called on IO. Close the socket to interrupt a blocking connect when the user cancels. */
internal suspend fun connectSshSocket(target: Computer): Socket = suspendCancellableCoroutine { continuation ->
    val socket = target.network?.socketFactory?.createSocket() ?: Socket()
    continuation.invokeOnCancellation { socket.close() }
    try {
        val address = target.network?.getByName(target.tunnelServerHost) ?: InetAddress.getByName(target.tunnelServerHost)
        socket.connect(InetSocketAddress(address, target.tunnelPort), 30_000)
        socket.tcpNoDelay = true
        continuation.resume(socket)
    } catch (error: Exception) {
        socket.close()
        continuation.resumeWithException(error)
    }
}

/** Owns an independent file login, or borrows the tunnel and owns only its bulk connection. */
internal class SshFileAccess(private val target: Computer, private val ssh: SshSession, val independent: Boolean) {
    private val opening = Mutex()
    @Volatile private var dedicated: SshSession? = null
    private var client: SftpClient? = null
    @Volatile private var closed = false

    suspend fun sftp(): SftpClient = opening.withLock {
        if (closed) throw IOException("File session closed")
        client?.let { return it }
        if (!independent && ssh.canReplay && dedicated == null) {
            try {
                val socket = connectSshSocket(target)
                try {
                    dedicated = ssh.openDedicated(socket.getInputStream(), socket.getOutputStream())
                } finally {
                    if (dedicated == null) socket.close()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IOException) {
                // A second login is optional. Only fall back to the already verified tunnel.
            }
        }
        currentCoroutineContext().ensureActive()
        if (closed) throw IOException("File session closed")
        (dedicated ?: ssh).openSftp().also { client = it }
    }

    suspend fun close() = withContext(Dispatchers.IO) {
        closed = true
        if (independent) ssh.close()
        val bulk = dedicated
        bulk?.close()
        opening.withLock {
            if (bulk == null) dedicated?.close()
            dedicated = null
            client = null
        }
    }
}
