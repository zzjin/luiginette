// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Live SSH/SFTP verification against a locally spawned sshd. Guarded by environment so the
// ordinary JVM suite stays hermetic: set LUIGINETTE_LIVE_SSH=1 with /usr/sbin/sshd and
// ssh-keygen on PATH (or in the usual locations) to run it.

package dev.luiginette.ssh

import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test

class SshLiveTest {
    @Test fun sshAndSftpAgainstLocalSshd() = runBlocking {
        assumeTrue(System.getenv("LUIGINETTE_LIVE_SSH") == "1")
        val sshd = listOf("/usr/sbin/sshd", "/usr/lib/openssh/sshd").firstOrNull { File(it).canExecute() }
        assumeTrue("sshd not found", sshd != null)
        val dir = Files.createTempDirectory("luiginette-ssh-test").toFile()
        try {
            runCmd(listOf("ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", File(dir, "id").absolutePath))
            runCmd(listOf("ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", File(dir, "hostkey").absolutePath))
            val authorized = File(dir, "authorized_keys")
            File(dir, "id.pub").copyTo(authorized)
            val probe = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
            val port = probe.localPort
            probe.close()
            val config = File(dir, "sshd_config").apply {
                writeText(
                    """
                    Port $port
                    ListenAddress 127.0.0.1
                    HostKey ${File(dir, "hostkey").absolutePath}
                    AuthorizedKeysFile ${authorized.absolutePath}
                    PubkeyAuthentication yes
                    PasswordAuthentication no
                    ChallengeResponseAuthentication no
                    UsePAM no
                    StrictModes no
                    PidFile ${File(dir, "sshd.pid").absolutePath}
                    Subsystem sftp internal-sftp
                    LogLevel ERROR
                    """.trimIndent() + "\n",
                )
            }
            val sshdLog = File(dir, "sshd.log")
            val sshdProcess = ProcessBuilder(sshd!!, "-D", "-e", "-f", config.absolutePath)
                .redirectErrorStream(true)
                .redirectOutput(sshdLog)
                .start()
            try {
                val user = System.getProperty("user.name")
                val key = SshKeys.parse(File(dir, "id").readText())
                val pubLine = File(dir, "id.pub").readText().trim().split(Regex("\\s+"))
                val pubBlob = java.util.Base64.getDecoder().decode(pubLine[1])
                check(key.publicBlob.contentEquals(pubBlob)) {
                    "parsed public blob differs from id.pub"
                }
                var fingerprint: String? = null
                val socket = Socket()
                socket.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), port), 10_000)
                val session = SshSession(
                    input = socket.getInputStream(),
                    output = socket.getOutputStream(),
                    username = user,
                    hostKeyVerifier = { hostKey ->
                        fingerprint = hostKey.fingerprint
                        true
                    },
                    passwordProvider = { null },
                    keyboardInteractive = { emptyList() },
                    privateKeys = listOf(key),
                )
                session.connect()
                check(fingerprint?.startsWith("SHA256:") == true) { "no host fingerprint captured" }
                // SFTP round trip.
                val sftpChannel = session.openSessionSubsystem("sftp")
                val sftp = SftpClient(sftpChannel)
                val home = sftp.realpath(".")
                check(home.startsWith("/")) { "bad realpath $home" }
                val uploadPath = "/tmp/luiginette-sftp-${System.nanoTime()}.txt"
                val payload = "across the wire".toByteArray(Charsets.UTF_8)
                sftp.upload(uploadPath, payload.inputStream(), payload.size.toLong())
                val downloaded = ByteArrayOutputStream()
                val count = sftp.download(uploadPath, downloaded)
                check(count == payload.size.toLong()) { "download size $count" }
                check(downloaded.toByteArray().contentEquals(payload)) { "download bytes differ" }
                val listing = sftp.list("/tmp")
                check(listing.any { it.name == uploadPath.substringAfterLast('/') }) { "uploaded file not listed" }
                sftp.remove(uploadPath)
                session.close()
                socket.close()
            } finally {
                sshdProcess.destroy()
                sshdProcess.waitFor()
                println("SSHD LOG:\n" + sshdLog.readText())
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun runCmd(command: List<String>) {
        val process = ProcessBuilder(command).redirectErrorStream(true).start()
        val output = process.inputStream.readBytes().toString(Charsets.UTF_8)
        val code = process.waitFor()
        check(code == 0) { "command $command failed ($code): $output" }
    }
}
