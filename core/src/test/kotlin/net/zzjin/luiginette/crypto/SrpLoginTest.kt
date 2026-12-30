// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's ARDCryptoTests.SRPLoginTests.

package net.zzjin.luiginette.crypto

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

/** The independent Python transcript in SRPLoginTests.swift for the Mac's RFC 5054 group. */
class SrpLoginTest {
    private val modulus = srpModulus.toByteArray().drop(1).toByteArray()
    private val salt = ByteArray(32) { (it + 1).toByte() }
    private val options = "mda=SHA-512,replay_detection,conf+int=ChaCha20-Poly1305,kdf=SALTED-SHA512-PBKDF2"
    private val serverKey = Base64.getMimeDecoder().decode(
        """
        do2h+nHwH4wfUzSV+VnRhWpyjRe3M+RCgGQTzzWu1JAFF8eLKykouAN0TT/fh5fc/KMEGi6F73/D8pU1gYPH5Xfi
        ZMlBXnJWHaGOqBYOa9DHyIZ4t44dmWHixYRf9LrzCygl0KU+zhKimYCizProtj2koODAXtozTQ6HrZ9GV8UL2jme
        B4WusZmbzC2zqd5t1VrKK949ff9Y8EV2YItotxagSKznTA8Mdto9Fwiv9se0ge+zDJJuvMAydAPizOCcbTI9WjdF
        T9758MZunn6ACiLMF5CSuMklX+OmOPi/ozH61efljUgB45cequ4EjYqQQOVNqPfPVKgz9agXTfZoo+OBXFH0iDHI
        40cRxUTS/3vf1tGnDfqUxNOW2esccjhOqurai6qKZgDhCNMp2EumgdtotOMR1d4m1NlYzSno/0INqCK55UKzDYm+
        3zNkp2PZKiF/Xen6Yf+40rryug19LI67xQBGoWnslcG76qe/yYf5605LMfubQxTYHmW8lboivIuHVAXiUAZfPp3B
        PeoVRMdUuR6BqJjjn2O0NLPn/7W9XXrmkR7Q4KJL3HGvY/IvDH1aNV/t3z8G/YpRkV2LLq+MrPUJMKPTwsGkVFqR
        8EwXBdxUDhmP2uaD72+fz+o6vPV7obZygfy/f4McEV9TTTfOcvMgfGDNgira/h2RGLo=
        """,
    )
    private val clientKey = Base64.getMimeDecoder().decode(
        """
        EslpVogpfnI6BvoQKhv4H+EBJmDmki8PsB813sCM0KSrh2W69gVv6RErko4NnSZ14hE0HBGNHNEkMP1QaIZpeW98
        zjPwl6tokum4es1gPLeC0NjQ/6wVvrXDf8fcxcwuHUn7RAGsXuf/8Q2kxRB+hABeJIefycdKUdjMEplH9wLy9vvP
        9wM5d/MuYWJ9EKs5wwTvUoGXZu3QOluVcr5OQLEbg5z0bN0QxSWttg7OmJbWqTG/OwnWc+WmycDEeZIM1lSA2igD
        G6tuDDSHY64dHhT5TX5jqQJ/jR64saDN/FHoFSK2L9oKe77MbMa6/gLLwFrxOCqW+9+4BqzFeEG32mnP+U22W+kd
        ySxDSugNOVU5qRuW6pPQpyJrVNZdxZolsD+tshtXjec8+sCw5h3Wo/hHzMi9N7cmdDj5TtpPHY47Etvi5SHKduN3
        rlAW0FCW1l1Pj8yMo85qEeCaiM7T+0AtymbAmBVVnRgHpbyb7tSItRszl3c7zUetUTc83x43WIK5gATHnRt693lh
        +GyKKjJYeW0j8O9uHZUmn5S2PVn0ploWFXouD+KWii57qeBRbFkFTYYY/S7QIRcMRm+XUJCepg+wlcdvF8HX8rSB
        OHn0FnnJUxv11kQF3UQinoiCeuDFynqyFAjKClSGtSpnq81iFzNq0Oiz1CSG4IQg0J0=
        """,
    )
    private val clientProof = (
        "902cd640d87fd5ea58d9c740f9ceb098a9e89bafd262b764acae711f09da1776" +
            "f1f937d3a60fb5477375dcd5ba6054f8f7fb35effc2c33611cc059a08d2a01aa"
        ).hexToByteArray()
    private val serverProof = (
        "08453b2f3a8e39828cac0a1c863acdf2341c625dae5a72e0bf33343e44297c52" +
            "3f0111eb3d768da8272abf9ddededd8566b21e305cb88fae7229e5835677540e"
        ).hexToByteArray()

    private class TranscriptRandom : SecureRandom() {
        override fun nextBytes(bytes: ByteArray) {
            for (i in bytes.indices) bytes[i] = (3 + 7 * i).toByte()
        }
    }

    private fun login() = SrpLogin("dev", "password".toCharArray(), TranscriptRandom()).apply { start() }

    private fun frame(fields: ByteArray) = ByteBuffer.allocate(fields.size + 8)
        .putInt(fields.size + 4).putInt(fields.size).put(fields).array()

    private fun mpi(bytes: ByteArray) = ByteBuffer.allocate(2 + bytes.size)
        .putShort(bytes.size.toShort()).put(bytes).array()

    private fun challenge(
        n: ByteArray = modulus,
        g: ByteArray = byteArrayOf(5),
        b: ByteArray = serverKey,
        salt: ByteArray = this.salt,
        rounds: Long = 1_000,
        options: String = this.options,
    ) = frame(
        byteArrayOf(0) + mpi(n) + mpi(g) + salt.size.toByte() + salt + mpi(b) +
            ByteBuffer.allocate(8).putLong(rounds).array() + mpi(options.toByteArray()),
    )

    private fun response(proof: ByteArray) = "0000027f0000027b0200".hexToByteArray() + clientKey +
        byteArrayOf(64) + proof + mpi("mda=SHA-512,replay_detection,kdf=SALTED-SHA512-PBKDF2".toByteArray()) + 0

    private fun verdict(proof: ByteArray) = frame(
        byteArrayOf(proof.size.toByte()) + proof + byteArrayOf(16) + ByteArray(16) { 9 } + ByteArray(6),
    )

    @Test fun matchesTheIndependentTranscriptByteForByte() {
        val password = "password".toCharArray()
        val login = SrpLogin("dev", password, TranscriptRandom())
        password.fill(' ')
        assertArrayEquals("24000000110000000d00036465760003646576000000".hexToByteArray(), login.start())
        assertArrayEquals(response(clientProof), login.respond(challenge()))
        assertArrayEquals("1a355091882c0b273358c8902e24e11b".hexToByteArray(), login.verify(verdict(serverProof)))
        assertThrows(IllegalArgumentException::class.java) { login.verify(verdict(serverProof)) }
    }

    /** Python hashlib.pbkdf2_hmac over the UTF-8 bytes, using the same challenge and private key. */
    @Test fun thePasswordUsesUtf8IncludingSupplementaryCharacters() {
        val login = SrpLogin("dev", "pāss密碼🔑".toCharArray(), TranscriptRandom())
        login.start()
        val client = "19a43b322076cf1d7b0ac9966f2d1c04d33591c13521c0d0fea02cc7cf65f7dd" +
            "ff3d3527b7982d1b797351c27bc9b37bb1e83f1bb63e13ff6d8db02adf9f63ac"
        val server = "a0a3091e6bbffce15c75d370f7b33ddd755772d1d5cd7943874fa599843ee3ba" +
            "547a69686982af555963d477402fb4512dac5b5d26fbfa84b7a205e6b960903a"
        val message3 = login.respond(challenge(g = byteArrayOf(0, 5)))
        assertArrayEquals(response(client.hexToByteArray()), message3)
        val key = login.verify(verdict(server.hexToByteArray()))
        assertArrayEquals("fc40022f60dbb4bece681b898f3b6fad".hexToByteArray(), key)
    }

    @Test fun malformedOrForgedProofsEndTheLogin() {
        val valid = verdict(serverProof)
        val invalid = listOf(
            byteArrayOf(0, 0, 0, 1),
            verdict(serverProof.copyOf(63)),
            verdict(serverProof.copyOf().apply { this[40] = 0 }),
            valid.copyOf().apply { this[73] = 17 },
            valid + ByteArray(4),
        )
        for (message in invalid) {
            val login = login()
            login.respond(challenge())
            assertThrows(IllegalArgumentException::class.java) { login.verify(message) }
            assertThrows(IllegalArgumentException::class.java) { login.verify(valid) }
        }
    }

    @Test fun weakOrForeignParametersAreRefusedBeforeStretching() {
        val invalid = listOf(
            challenge(n = modulus.copyOf().apply { this[0] = 0 }), challenge(g = byteArrayOf(2)),
            challenge(b = ByteArray(512)), challenge(b = modulus), challenge(b = ByteArray(513)),
            challenge(salt = byteArrayOf()), challenge(rounds = 999), challenge(rounds = 20_000_001),
            challenge(rounds = Long.MIN_VALUE), challenge(rounds = (1L shl 32) + 1_000),
            challenge(options = "mda=SHA-512,replay_detection"),
            challenge(options = options.replace("SHA-512", "SHA-1")),
            challenge(options = options.replace("replay_detection", "other")),
        )
        for (message in invalid) {
            assertThrows(IllegalArgumentException::class.java) { login().respond(message) }
        }
    }

    @Test fun malformedLengthsAndSessionReuseAreRefused() {
        val valid = challenge()
        for (index in listOf(0, 4, 8, 9)) {
            val altered = valid.copyOf().apply { this[index] = 1 }
            assertThrows(IllegalArgumentException::class.java) { login().respond(altered) }
        }
        for (end in 8 until valid.size) {
            val truncated = frame(valid.copyOfRange(8, end))
            assertThrows(IllegalArgumentException::class.java) { login().respond(truncated) }
        }
    }

    @Test fun credentialLimitsCountUtf8Bytes() {
        assertThrows(IllegalArgumentException::class.java) { SrpLogin("é".repeat(128), charArrayOf()) }
        assertThrows(IllegalArgumentException::class.java) { SrpLogin("dev", "é".repeat(513).toCharArray()) }
        assertThrows(IllegalArgumentException::class.java) { SrpLogin("dev", charArrayOf('\uD800')) }
    }

    @Test fun proofMismatchIsNotFramingButBrokenFramesAre() {
        val checker = login()
        checker.respond(challenge())
        val tampered = serverProof.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        val mismatch = assertThrows(IllegalArgumentException::class.java) { checker.verify(verdict(tampered)) }
        assertFalse(mismatch is SrpFramingException)

        val valid = verdict(serverProof)
        val broken = listOf(
            valid.copyOf().apply { this[3] = 0 },
            valid.copyOf().apply { this[7] = 0 },
            valid.copyOfRange(0, valid.size - 1),
            frame(byteArrayOf(1)),
        )
        for (message in broken) {
            val fresh = login()
            fresh.respond(challenge())
            assertThrows(SrpFramingException::class.java) { fresh.verify(message) }
        }
    }

    @Test fun invalidDiffieHellmanParametersUseTheirOwnException() {
        val badLength = DataInputStream(
            ByteArrayInputStream(ByteBuffer.allocate(4).putShort(5.toShort()).putShort(63.toShort()).array()),
        )
        assertThrows(InvalidDhParametersException::class.java) {
            DiffieHellmanLogin.Challenge.parse(badLength)
        }
        val prime = ByteArray(64).also { it[0] = 0x7f.toByte(); it[63] = 0x01.toByte() }
        val server = ByteArray(64).also { it[63] = 0x02.toByte() }
        val challenges = listOf(
            DiffieHellmanLogin.Challenge(generator = 2, primeBytes = ByteArray(64), serverPublicBytes = server),
            DiffieHellmanLogin.Challenge(generator = 1, primeBytes = prime, serverPublicBytes = server),
            DiffieHellmanLogin.Challenge(generator = 2, primeBytes = prime, serverPublicBytes = ByteArray(64)),
        )
        for (challenge in challenges) {
            assertThrows(InvalidDhParametersException::class.java) {
                DiffieHellmanLogin.respond(challenge, "dev", "password".toCharArray())
            }
        }
        val valid = DiffieHellmanLogin.Challenge(generator = 2, primeBytes = prime, serverPublicBytes = server)
        assertThrows(IllegalArgumentException::class.java) {
            DiffieHellmanLogin.respond(valid, "", "password".toCharArray())
        }
    }
}
