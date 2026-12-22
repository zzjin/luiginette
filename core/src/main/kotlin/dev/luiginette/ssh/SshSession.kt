// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// A small pure-Kotlin SSH-2 client: curve25519/ecdh key exchange, aes256-gcm (preferred) or
// aes128-gcm / aes256-ctr+hmac-sha2-256-etm ciphers, password/publickey/keyboard-interactive
// auth, host-key verification, and channels for the VNC tunnel and SFTP. It exists so the
// Android client needs no native SSH library; algorithm choices mirror the reference's
// libssh2 offer list (curve25519-sha256 first, GCM ciphers, no compression).

package dev.luiginette.ssh

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.security.spec.RSAPublicKeySpec
import java.util.Base64
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class SshException(message: String) : IOException(message)

data class SshHostKey(val algorithm: String, val blob: ByteArray, val fingerprint: String) {
    override fun equals(other: Any?): Boolean =
        other is SshHostKey && algorithm == other.algorithm && blob.contentEquals(other.blob)

    override fun hashCode(): Int = 31 * algorithm.hashCode() + blob.contentHashCode()

    companion object {
        fun fingerprintOf(blob: ByteArray): String =
            "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(blob))
    }
}

data class SshPrompt(val text: String, val echo: Boolean)

/** A usable private key: signs auth blobs and produces its public-key blob. */
class SshPrivateKey(
    val algorithm: String,
    val publicBlob: ByteArray,
    /** The signature algorithm name sent in publickey packets (may differ from the key type). */
    val signatureAlgorithm: String = algorithm,
    private val signer: (ByteArray) -> ByteArray,
) {
    fun sign(data: ByteArray): ByteArray = signer(data)

    companion object {
        fun ed25519(seed32: ByteArray): SshPrivateKey {
            val public = Ed25519.publicKey(seed32)
            val blob = SshWire.concatenate(SshWire.string("ssh-ed25519".toByteArray()), SshWire.string(public))
            return SshPrivateKey("ssh-ed25519", blob) { data ->
                SshWire.concatenate(
                    SshWire.string("ssh-ed25519".toByteArray()),
                    SshWire.string(Ed25519.sign(seed32, data)),
                )
            }
        }

        fun rsa(privateKey: java.security.PrivateKey, public: RSAPublicKey): SshPrivateKey {
            val blob = SshWire.concatenate(
                SshWire.string("ssh-rsa".toByteArray()),
                SshWire.mpint(public.publicExponent),
                SshWire.mpint(public.modulus),
            )
            return SshPrivateKey("ssh-rsa", blob, "rsa-sha2-256") { data ->
                val signature = Signature.getInstance("SHA256withRSA")
                signature.initSign(privateKey)
                signature.update(data)
                SshWire.concatenate(
                    SshWire.string("rsa-sha2-256".toByteArray()),
                    SshWire.string(signature.sign()),
                )
            }
        }

        fun ecdsa(privateKey: java.security.PrivateKey, public: ECPublicKey, curve: String): SshPrivateKey {
            val algo = "ecdsa-sha2-$curve"
            val q = encodeEcPoint(public)
            val blob = SshWire.concatenate(
                SshWire.string(algo.toByteArray()),
                SshWire.string(curve.toByteArray()),
                SshWire.string(q),
            )
            return SshPrivateKey(algo, blob) { data ->
                val signature = Signature.getInstance("SHA256withECDSA")
                signature.initSign(privateKey)
                signature.update(data)
                val (r, s) = derToRaw(signature.sign())
                SshWire.concatenate(
                    SshWire.string(algo.toByteArray()),
                    SshWire.string(SshWire.concatenate(SshWire.mpint(r), SshWire.mpint(s))),
                )
            }
        }

        internal fun encodeEcPoint(public: ECPublicKey): ByteArray {
            val size = (public.params.curve.field.fieldSize + 7) / 8
            fun fixed(value: BigInteger): ByteArray {
                val bytes = value.toByteArray()
                val src = if (bytes.size > size) bytes.copyOfRange(bytes.size - size, bytes.size) else bytes
                return ByteArray(size).also { src.copyInto(it, size - src.size) }
            }
            return byteArrayOf(4) + fixed(public.w.affineX) + fixed(public.w.affineY)
        }

        private fun derToRaw(der: ByteArray): Pair<BigInteger, BigInteger> {
            var offset = 0
            require(der[offset++].toInt() == 0x30) { "Bad ECDSA signature" }
            offset++ // length (short form only for P-256 signatures)
            require(der[offset++].toInt() == 0x02) { "Bad ECDSA signature" }
            val rLength = der[offset++].toInt() and 0xff
            val r = BigInteger(der.copyOfRange(offset, offset + rLength))
            offset += rLength
            require(der[offset++].toInt() == 0x02) { "Bad ECDSA signature" }
            val sLength = der[offset++].toInt() and 0xff
            val s = BigInteger(der.copyOfRange(offset, offset + sLength))
            return r to s
        }
    }
}

class SshSession(
    private val input: InputStream,
    private val output: OutputStream,
    private val username: String,
    private val hostKeyVerifier: suspend (SshHostKey) -> Boolean,
    private val passwordProvider: suspend () -> CharArray?,
    private val keyboardInteractive: suspend (List<SshPrompt>) -> List<String>,
    private val privateKeys: List<SshPrivateKey> = emptyList(),
    private val random: SecureRandom = SecureRandom(),
) : AutoCloseable {
    private val reader = DataInputStream(input)
    private val writer = DataOutputStream(output)
    private val sendLock = Any()
    private val randomBytes = random

    private var clientVersion = "SSH-2.0-Luiginette_1.0"
    private var serverVersion = ""
    private var sessionId: ByteArray = byteArrayOf()
    private var sendCipher: Cipher? = null
    private var recvCipher: Cipher? = null
    private var sendMacKey: ByteArray? = null
    private var recvMacKey: ByteArray? = null
    private var sendSeq = 0
    private var recvSeq = 0
    private var gcmSendSeq = 0L
    private var gcmRecvSeq = 0L
    private var sendIv: ByteArray? = null
    private var recvIv: ByteArray? = null
    private var cipherName = ""
    private var blockSize = 8
    private var authenticated = false

    private val channels = HashMap<Int, SshChannel>()
    private val channelsLock = Any()
    private var nextLocalId = 1
    @Volatile private var readerThread: Thread? = null
    @Volatile private var closed = false
    private var authResult: java.util.concurrent.CompletableFuture<Boolean>? = null
    private var serviceResult: java.util.concurrent.CompletableFuture<Boolean>? = null
    private var keyboardInteractiveNext: java.util.concurrent.CompletableFuture<List<SshPrompt>>? = null

    suspend fun connect() {
        // Version exchange: lines are CRLF-terminated; pre-version lines are skipped.
        writer.write("$clientVersion\r\n".toByteArray(Charsets.US_ASCII))
        writer.flush()
        serverVersion = readVersionLine()
        val clientKexInit = buildKexInit()
        writeUnencrypted(clientKexInit)
        val serverKexInit = readUnencryptedPacket() ?: throw SshException("EOF during key exchange")
        if (serverKexInit[0].toInt() != 20) throw SshException("Expected KEXINIT")
        val clientNameList = parseNameLists(clientKexInit)
        val serverNameList = parseNameLists(serverKexInit)
        val kex = pickFirst(clientNameList[0], serverNameList[0], listOf("curve25519-sha256", "ecdh-sha2-nistp256"))
            ?: throw SshException("No shared key-exchange method")
        val hostKeyAlgo = pickFirst(
            clientNameList[1], serverNameList[1],
            listOf("ssh-ed25519", "ecdsa-sha2-nistp256", "rsa-sha2-256", "rsa-sha2-512", "ssh-rsa"),
        ) ?: throw SshException("No shared host-key algorithm")
        val cipher = pickFirst(
            clientNameList[2], serverNameList[2],
            listOf("aes256-gcm@openssh.com", "aes128-gcm@openssh.com", "aes256-ctr"),
        ) ?: throw SshException("No shared cipher")
        cipherName = cipher

        val exchangeHash: ByteArray
        val sharedSecret: BigInteger
        val hostKeyBlob: ByteArray
        val hostSignature: ByteArray
        when (kex) {
            "curve25519-sha256" -> {
                val ephemeral = ByteArray(32).also { randomBytes.nextBytes(it) }
                val ourPublic = X25519.scalarmult(ephemeral, ByteArray(32).also { b -> b[0] = 9 })
                val request = SshWire.concatenate(byteArrayOf(30), SshWire.string(ourPublic))
                writeUnencrypted(request)
                val reply = readUnencryptedPacket() ?: throw SshException("EOF in key exchange")
                require(reply[0].toInt() == 31) { "Expected KEXDH_REPLY" }
                val cursor = Cursor(reply, 1)
                hostKeyBlob = cursor.string()
                val serverPublic = cursor.string()
                hostSignature = cursor.string()
                val shared = X25519.scalarmult(ephemeral, serverPublic)
                // RFC 8731 encodes the curve25519 shared secret as an mpint read big-endian
                // from the 32-byte u-coordinate string (this is what OpenSSH signs over).
                sharedSecret = BigInteger(1, shared)
                exchangeHash = hashExchange(clientKexInit, serverKexInit, hostKeyBlob, ourPublic, serverPublic, sharedSecret)
            }
            else -> { // ecdh-sha2-nistp256
                val keyGen = KeyPairGenerator.getInstance("EC")
                keyGen.initialize(ECGenParameterSpec("secp256r1"), randomBytes)
                val ours = keyGen.generateKeyPair()
                val ourPublic = SshPrivateKey.encodeEcPoint(ours.public as ECPublicKey)
                val request = SshWire.concatenate(byteArrayOf(30), SshWire.string(ourPublic))
                writeUnencrypted(request)
                val reply = readUnencryptedPacket() ?: throw SshException("EOF in key exchange")
                require(reply[0].toInt() == 31) { "Expected KEXDH_REPLY" }
                val cursor = Cursor(reply, 1)
                hostKeyBlob = cursor.string()
                val serverPublicBytes = cursor.string()
                hostSignature = cursor.string()
                val serverPublic = ecPublicFromPoint(serverPublicBytes)
                val agreement = KeyAgreement.getInstance("ECDH")
                agreement.init(ours.private)
                agreement.doPhase(serverPublic, true)
                sharedSecret = BigInteger(1, agreement.generateSecret())
                exchangeHash = hashExchange(clientKexInit, serverKexInit, hostKeyBlob, ourPublic, serverPublicBytes, sharedSecret)
            }
        }
        sessionId = exchangeHash

        val hostKey = SshHostKey(hostKeyAlgo, hostKeyBlob, SshHostKey.fingerprintOf(hostKeyBlob))
        if (!hostKeyVerifier(hostKey)) throw SshException("Host key rejected")
        if (!verifyHostSignature(hostKeyAlgo, hostKeyBlob, hostSignature, exchangeHash)) {
            throw SshException("Host signature verification failed")
        }

        deriveKeys(sharedSecret, exchangeHash, cipher)
        writeUnencrypted(byteArrayOf(21)) // NEWKEYS
        val serverNewKeys = readUnencryptedPacket() ?: throw SshException("EOF awaiting NEWKEYS")
        require(serverNewKeys[0].toInt() == 21) { "Expected NEWKEYS" }
        startReaderThread()
        authenticate()
    }

    private fun readVersionLine(): String {
        while (true) {
            val line = readAsciiLine() ?: throw SshException("EOF reading server version")
            if (line.startsWith("SSH-")) return line
            // Pre-version lines (banners) are skipped per RFC 4253 section 4.2.
        }
    }

    private fun readAsciiLine(): String? {
        val out = ByteArrayOutputStream()
        while (true) {
            val b = reader.read()
            if (b < 0) return null
            if (b == '\n'.code) {
                val bytes = out.toByteArray()
                val trimmed = if (bytes.isNotEmpty() && bytes.last().toInt() == '\r'.code) bytes.copyOf(bytes.size - 1) else bytes
                return trimmed.toString(Charsets.US_ASCII)
            }
            out.write(b)
            if (out.size() > 1024) throw SshException("Oversized version line")
        }
    }

    private fun buildKexInit(): ByteArray {
        val cookie = ByteArray(16).also { randomBytes.nextBytes(it) }
        fun nameList(names: List<String>): ByteArray {
            val joined = names.joinToString(",").toByteArray(Charsets.US_ASCII)
            return SshWire.string(joined)
        }
        val out = ByteArrayOutputStream()
        out.write(20)
        out.write(cookie)
        out.write(nameList(listOf("curve25519-sha256", "ecdh-sha2-nistp256")))
        out.write(nameList(listOf("ssh-ed25519", "ecdsa-sha2-nistp256", "rsa-sha2-256", "rsa-sha2-512")))
        out.write(nameList(listOf("aes256-gcm@openssh.com", "aes128-gcm@openssh.com", "aes256-ctr")))
        out.write(nameList(listOf("aes256-gcm@openssh.com", "aes128-gcm@openssh.com", "aes256-ctr")))
        out.write(nameList(listOf("hmac-sha2-256-etm@openssh.com")))
        out.write(nameList(listOf("hmac-sha2-256-etm@openssh.com")))
        out.write(nameList(listOf("none")))
        out.write(nameList(listOf("none")))
        out.write(SshWire.string(byteArrayOf()))
        out.write(SshWire.string(byteArrayOf()))
        out.write(0) // kex_follows = false
        out.write(SshWire.u32(0)) // reserved
        return out.toByteArray()
    }

    private fun parseNameLists(kexInit: ByteArray): List<List<String>> {
        val cursor = Cursor(kexInit, 17) // type + cookie
        return List(10) {
            val raw = cursor.string().toString(Charsets.US_ASCII)
            if (raw.isEmpty()) emptyList() else raw.split(",")
        }
    }

    private fun pickFirst(ours: List<String>, theirs: List<String>, preference: List<String>): String? =
        preference.firstOrNull { it in theirs && it in ours }

    private fun hashExchange(
        clientInit: ByteArray,
        serverInit: ByteArray,
        hostKeyBlob: ByteArray,
        ourPublic: ByteArray,
        serverPublic: ByteArray,
        shared: BigInteger,
    ): ByteArray {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        digest.update(SshWire.string(clientVersion.toByteArray(Charsets.US_ASCII)))
        digest.update(SshWire.string(serverVersion.toByteArray(Charsets.US_ASCII)))
        digest.update(SshWire.string(clientInit))
        digest.update(SshWire.string(serverInit))
        digest.update(SshWire.string(hostKeyBlob))
        digest.update(SshWire.string(ourPublic))
        digest.update(SshWire.string(serverPublic))
        digest.update(SshWire.mpint(shared))
        return digest.digest()
    }

    private fun deriveKeys(shared: BigInteger, hash: ByteArray, cipher: String) {
        fun derive(letter: Byte, length: Int): ByteArray {
            val out = ByteArrayOutputStream()
            var previous: ByteArray? = null
            while (out.size() < length) {
                val digest = java.security.MessageDigest.getInstance("SHA-256")
                digest.update(SshWire.mpint(shared))
                digest.update(hash)
                if (previous != null) digest.update(previous)
                digest.update(letter)
                digest.update(sessionId)
                previous = digest.digest()
                out.write(previous)
            }
            return out.toByteArray().copyOf(length)
        }
        val (keyLength, ivLength) = when (cipher) {
            "aes256-gcm@openssh.com" -> 32 to 12
            "aes128-gcm@openssh.com" -> 16 to 12
            else -> 32 to 16 // aes256-ctr
        }
        val c2sKey = derive('C'.code.toByte(), keyLength)
        val s2cKey = derive('D'.code.toByte(), keyLength)
        val c2sIv = derive('A'.code.toByte(), ivLength)
        val s2cIv = derive('B'.code.toByte(), ivLength)
        if (cipherName.endsWith("ctr")) {
            sendMacKey = derive('E'.code.toByte(), 32)
            recvMacKey = derive('F'.code.toByte(), 32)
            blockSize = 16
        } else {
            blockSize = 16
        }
        sendIv = c2sIv
        recvIv = s2cIv
        sendKeyBytes = c2sKey
        recvKeyBytes = s2cKey
        if (cipher.endsWith("ctr")) {
            sendCipher = newCipher(cipher, c2sKey, c2sIv, true)
            recvCipher = newCipher(cipher, s2cKey, s2cIv, false)
        }
    }

    private fun newCipher(algo: String, key: ByteArray, iv: ByteArray, encrypt: Boolean): Cipher {
        val cipher = Cipher.getInstance(
            if (algo.endsWith("ctr")) "AES/CTR/NoPadding" else "AES/GCM/NoPadding",
        )
        val mode = if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE
        if (algo.endsWith("ctr")) {
            cipher.init(mode, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        } else {
            cipher.init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        }
        return cipher
    }

    private fun verifyHostSignature(algo: String, blob: ByteArray, signatureBlob: ByteArray, hash: ByteArray): Boolean {
        return try {
            val sigCursor = Cursor(signatureBlob, 0)
            sigCursor.string() // algorithm name inside the signature blob
            val signature = sigCursor.string()
            val keyCursor = Cursor(blob, 0)
            keyCursor.string() // algorithm
            when (algo) {
                "ssh-ed25519" -> {
                    val public = keyCursor.string()
                    Ed25519.verify(public, hash, signature)
                }
                "ecdsa-sha2-nistp256" -> {
                    keyCursor.string() // curve name
                    val q = keyCursor.string()
                    val public = ecPublicFromPoint(q)
                    val sigCursor2 = Cursor(signature, 0)
                    val r = sigCursor2.mpint()
                    val s = sigCursor2.mpint()
                    val der = derSignature(r, s)
                    val verifier = Signature.getInstance("SHA256withECDSA")
                    verifier.initVerify(public)
                    verifier.update(hash)
                    verifier.verify(der)
                }
                "rsa-sha2-256", "rsa-sha2-512", "ssh-rsa" -> {
                    val e = keyCursor.mpint()
                    val n = keyCursor.mpint()
                    val public = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(n, e)) as RSAPublicKey
                    val verifier = Signature.getInstance(if (algo == "rsa-sha2-512") "SHA512withRSA" else "SHA256withRSA")
                    verifier.initVerify(public)
                    verifier.update(hash)
                    verifier.verify(signature)
                }
                else -> false
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun derSignature(r: BigInteger, s: BigInteger): ByteArray {
        fun integer(value: BigInteger): ByteArray {
            val bytes = value.toByteArray()
            return byteArrayOf(0x02, bytes.size.toByte()) + bytes
        }
        val body = integer(r) + integer(s)
        return byteArrayOf(0x30, body.size.toByte()) + body
    }

    private fun ecPublicFromPoint(q: ByteArray): ECPublicKey {
        require(q.size == 65 && q[0].toInt() == 4) { "Bad EC point" }
        val params = java.security.AlgorithmParameters.getInstance("EC")
        params.init(ECGenParameterSpec("secp256r1"))
        val spec = params.getParameterSpec(java.security.spec.ECParameterSpec::class.java)
        val x = BigInteger(1, q.copyOfRange(1, 33))
        val y = BigInteger(1, q.copyOfRange(33, 65))
        return KeyFactory.getInstance("EC").generatePublic(
            ECPublicKeySpec(ECPoint(x, y), spec),
        ) as ECPublicKey
    }

    // MARK: Packet layer

    private fun padPayload(payload: ByteArray, encrypted: Boolean): ByteArray {
        // Encrypted packets: packet_length (excluding its own field) must itself be a
        // multiple of the cipher block size — OpenSSH rejects anything else ("padding
        // error: need <len> block <n> mod <len%n>"). Plain packets align including the
        // length field to 8, as pre-auth traffic does.
        var padding = if (encrypted) {
            val afterLength = payload.size + 1
            var pad = blockSize - (afterLength % blockSize)
            if (pad < 4) pad += blockSize
            pad
        } else {
            val minTotal = payload.size + 1 + 4
            var pad = 8 - (minTotal % 8)
            if (pad < 4) pad += 8
            pad
        }
        val padBytes = ByteArray(padding).also { randomBytes.nextBytes(it) }
        val lengthField = ByteArray(4).also { out ->
            val total = 1 + payload.size + padding
            out[0] = (total ushr 24).toByte(); out[1] = (total ushr 16).toByte()
            out[2] = (total ushr 8).toByte(); out[3] = total.toByte()
        }
        return lengthField + byteArrayOf(padding.toByte()) + payload + padBytes
    }

    private fun writeUnencrypted(payload: ByteArray) {
        synchronized(sendLock) {
            writer.write(padPayload(payload, encrypted = false))
            writer.flush()
            sendSeq++
        }
    }

    private fun readUnencryptedPacket(): ByteArray? {
        val length = reader.readInt()
        if (length < 1 || length > 35_000) throw SshException("Bad packet length $length")
        val body = ByteArray(length).also { reader.readFully(it) }
        val paddingLength = body[0].toInt() and 0xff
        recvSeq++
        return body.copyOfRange(1, body.size - paddingLength)
    }

    private fun writePacket(payload: ByteArray) {
        synchronized(sendLock) {
            val cipher = sendCipher
            if (cipherName.isEmpty()) {
                writer.write(padPayload(payload, encrypted = false))
            } else if (cipherName.endsWith("ctr")) {
                val framed = padPayload(payload, encrypted = true)
                val lengthBytes = framed.copyOf(4)
                val ciphertext = checkNotNull(cipher).update(framed.copyOfRange(4, framed.size))
                val mac = Mac.getInstance("HmacSHA256")
                mac.init(SecretKeySpec(sendMacKey!!, "HmacSHA256"))
                mac.update(SshWire.u32(sendSeq.toLong()))
                mac.update(lengthBytes)
                val tag = mac.doFinal(ciphertext)
                writer.write(lengthBytes)
                writer.write(ciphertext)
                writer.write(tag)
            } else {
                // GCM: length in clear (the AAD), rest encrypted, 16-byte tag appended.
                val framed = padPayload(payload, encrypted = true)
                val lengthBytes = framed.copyOf(4)
                val body = framed.copyOfRange(4, framed.size)
                val baseIv = sendIv!!
                var nonce = baseIv.copyOf()
                val seqBytes = ByteArray(8).also { out ->
                    val seq = gcmSendSeq++
                    out[0] = (seq ushr 56).toByte(); out[1] = (seq ushr 48).toByte()
                    out[2] = (seq ushr 40).toByte(); out[3] = (seq ushr 32).toByte()
                    out[4] = (seq ushr 24).toByte(); out[5] = (seq ushr 16).toByte()
                    out[6] = (seq ushr 8).toByte(); out[7] = seq.toByte()
                }
                // OpenSSH hands the IV to OpenSSL's EVP_CTRL_GCM_IV_GEN, which treats the last
                // eight bytes as a 64-bit big-endian invocation counter and increments it:
                // the nonce is IV plus the packet count, not IV XOR it (they differ on carry).
                nonce = invocationNonce(nonce, seqBytes)
                val gcm = Cipher.getInstance("AES/GCM/NoPadding")
                gcm.init(Cipher.ENCRYPT_MODE, SecretKeySpec(
                    deriveSendKeyPlaceholder(), "AES",
                ), GCMParameterSpec(128, nonce))
                gcm.updateAAD(lengthBytes)
                val ciphertext = gcm.doFinal(body)
                writer.write(lengthBytes)
                writer.write(ciphertext)
            }
            writer.flush()
            sendSeq++
        }
    }

    // The GCM send key is kept by the cipher created in deriveKeys; recreate per packet from it.
    private var sendKeyBytes: ByteArray? = null
    private var recvKeyBytes: ByteArray? = null
    private fun deriveSendKeyPlaceholder(): ByteArray = checkNotNull(sendKeyBytes)

    private fun readPacket(): ByteArray? {
        if (cipherName.isEmpty()) return readUnencryptedPacket()
        val cipher = recvCipher
        val lengthBytes = ByteArray(4).also { reader.readFully(it) }
        val length = ByteBuffer.wrap(lengthBytes).int
        if (length < 1 || length > 35_000) throw SshException("Bad packet length $length")
        if (cipherName.endsWith("ctr")) {
            val ciphertext = ByteArray(length).also { reader.readFully(it) }
            val tag = ByteArray(32).also { reader.readFully(it) }
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(recvMacKey!!, "HmacSHA256"))
            mac.update(SshWire.u32(recvSeq.toLong()))
            mac.update(lengthBytes)
            val expected = mac.doFinal(ciphertext)
            if (!MessageDigest.isEqual(expected, tag)) throw SshException("MAC mismatch")
            val plain = checkNotNull(cipher).update(ciphertext)
            recvSeq++
            val paddingLength = plain[0].toInt() and 0xff
            return plain.copyOfRange(1, plain.size - paddingLength)
        }
        val encrypted = ByteArray(length + 16).also { reader.readFully(it) }
        val baseIv = recvIv!!
        var nonce = baseIv.copyOf()
        val seqBytes = ByteArray(8).also { out ->
            val seq = gcmRecvSeq++
            out[0] = (seq ushr 56).toByte(); out[1] = (seq ushr 48).toByte()
            out[2] = (seq ushr 40).toByte(); out[3] = (seq ushr 32).toByte()
            out[4] = (seq ushr 24).toByte(); out[5] = (seq ushr 16).toByte()
            out[6] = (seq ushr 8).toByte(); out[7] = seq.toByte()
        }
        // OpenSSH hands the IV to OpenSSL's EVP_CTRL_GCM_IV_GEN, which treats the last
                // eight bytes as a 64-bit big-endian invocation counter and increments it:
                // the nonce is IV plus the packet count, not IV XOR it (they differ on carry).
                nonce = invocationNonce(nonce, seqBytes)
        val gcm = Cipher.getInstance("AES/GCM/NoPadding")
        gcm.init(Cipher.DECRYPT_MODE, SecretKeySpec(checkNotNull(recvKeyBytes), "AES"), GCMParameterSpec(128, nonce))
        gcm.updateAAD(lengthBytes)
        val plain = try {
            gcm.doFinal(encrypted)
        } catch (e: Exception) {
            throw SshException("GCM authentication failed")
        }
        recvSeq++
        val paddingLength = plain[0].toInt() and 0xff
        return plain.copyOfRange(1, plain.size - paddingLength)
    }

    private fun startReaderThread() {
        readerThread = Thread({
            try {
                while (!closed) {
                    val packet = readPacket() ?: break
                    dispatch(packet)
                }
            } catch (error: Exception) {
                // Closing or a dead socket ends the reader; channels see EOF via close().
            } finally {
                synchronized(channelsLock) {
                    channels.values.forEach { it.markClosed() }
                }
                authResult?.complete(false)
                serviceResult?.complete(false)
            }
        }, "Luiginette-SshReader").also {
            it.isDaemon = true
            it.start()
        }
    }

    private fun dispatch(packet: ByteArray) {
        if (packet.isEmpty()) return
        val cursor = Cursor(packet, 0)
        when (packet[0].toInt() and 0xff) {
            1 -> Unit // disconnect
            51 -> { // auth failure: string methods-partial, boolean partial success
                try {
                    cursor.u8() // packet type
                    val methods = cursor.string().toString(Charsets.US_ASCII)
                    lastFailureMethods = if (methods.isEmpty()) emptyList() else methods.split(",")
                } catch (_: Exception) {
                    lastFailureMethods = emptyList()
                }
                lastAuthWasFailure = true
                authResult?.complete(false)
                publicKeyQueryResult?.complete(false)
            }
            6 -> serviceResult?.complete(true) // SERVICE_ACCEPT
            52 -> authResult?.complete(true) // USERAUTH_SUCCESS
            60 -> {
                val query = publicKeyQueryResult
                if (query != null && !query.isDone) {
                    query.complete(true)
                    publicKeyQueryResult = null
                } else {
                    handleInfo(cursor)
                }
            }
            90, 91, 92, 93, 94, 95, 96, 97, 98, 99, 100 -> handleChannel(cursor)
            else -> Unit
        }
    }

    private fun channelByRemoteId(id: Int): SshChannel? = synchronized(channelsLock) {
        channels.values.firstOrNull { it.remoteId == id }
    }

    private fun handleInfo(cursor: Cursor) {
        // Two different messages share type 60 in different phases; auth uses the
        // keyboard-interactive prompt form (name/instruction/prompts), which is the only
        // type-60 this client solicits after the service request.
        try {
            cursor.u8() // packet type
            cursor.string() // name
            cursor.string() // instruction
            val lang = cursor.string()
            lang // language tag, unused beyond parsing
            val count = cursor.u32()
            val prompts = List(count.toInt()) {
                val text = cursor.string().toString(Charsets.UTF_8)
                val echo = cursor.u8() != 0
                SshPrompt(text, echo)
            }
            keyboardInteractiveNext?.complete(prompts)
        } catch (_: Exception) {
            // Not a keyboard-interactive info request; ignore.
        }
    }

    private fun handleChannel(cursor: Cursor) {
        when (cursor.u8()) {
            90 -> { // channel open for a type we did not request (e.g. forwarded); reject.
                val sender = cursor.u32()
                val reply = SshWire.concatenate(
                    byteArrayOf(92),
                    SshWire.u32(sender.toLong()),
                    SshWire.u32(3), // connect failed: unknown channel type
                    SshWire.string("unsupported".toByteArray()),
                    SshWire.string(byteArrayOf()),
                )
                writePacket(reply)
            }
            91 -> { // open confirmation
                val recipient = cursor.u32() // our local id
                val sender = cursor.u32()
                val window = cursor.u32()
                val maxPacket = cursor.u32()
                channelByLocalId(recipient)?.confirmOpen(sender, window, maxPacket)
            }
            93 -> { // WINDOW_ADJUST
                val local = cursor.u32().toInt()
                val added = cursor.u32().toInt()
                channelByLocalId(local)?.addWindow(added)
            }
            94 -> { // DATA
                val recipient = cursor.u32().toInt()
                val data = cursor.string()
                channelByLocalId(recipient)?.deliver(data)
            }
            95 -> { // EXTENDED_DATA: drop
                cursor.u32(); cursor.u32(); cursor.string()
            }
            96 -> { // EOF
                channelByLocalId(cursor.u32().toInt())?.markEof()
            }
            97 -> { // CLOSE
                val local = cursor.u32().toInt()
                channelByLocalId(local)?.markClosed()
            }
            98 -> { // REQUEST from the server: reply failure (we never solicit these)
                val recipient = cursor.u32()
                writePacket(SshWire.concatenate(byteArrayOf(100), SshWire.u32(recipient.toLong())))
            }
            92 -> { // open failure
                val local = cursor.u32().toInt()
                channelByLocalId(local)?.markClosed()
            }
            99 -> { // CHANNEL_SUCCESS (channel request)
                val local = cursor.u32().toInt()
                channelByLocalId(local)?.requestResult?.complete(true)
            }
            100 -> { // CHANNEL_FAILURE (channel request)
                val local = cursor.u32().toInt()
                channelByLocalId(local)?.requestResult?.complete(false)
            }
        }
    }

    private fun channelByLocalId(id: Int): SshChannel? = synchronized(channelsLock) { channels[id] }

    // MARK: Authentication

    private suspend fun authenticate() {
        // (suspend because password/keyboard-interactive providers may prompt the user)
        // Service request for ssh-userauth.
        val serviceFuture = java.util.concurrent.CompletableFuture<Boolean>()
        serviceResult = serviceFuture
        writePacket(SshWire.concatenate(byteArrayOf(5), SshWire.string("ssh-userauth".toByteArray())))
        val accepted = try {
            serviceFuture.get(15, TimeUnit.SECONDS)
        } catch (_: Exception) {
            false
        }
        if (!accepted) throw SshException("Server refused the ssh-userauth service")

        // None auth probe: success is rare, failure lists the offered methods.
        val methods = noneAuth()
        if (authenticated) return

        if ("publickey" in methods) {
            for (key in privateKeys) {
                if (tryPublicKey(key)) {
                    authenticated = true
                    return
                }
            }
        }
        if ("password" in methods) {
            repeat(3) {
                val password = passwordProvider() ?: return@repeat
                if (tryPassword(password)) {
                    authenticated = true
                    return
                }
            }
        }
        if ("keyboard-interactive" in methods) {
            if (tryKeyboardInteractive()) {
                authenticated = true
                return
            }
        }
        throw SshException("Authentication failed")
    }

    private fun nextAuthResult(): java.util.concurrent.CompletableFuture<Boolean> {
        val future = java.util.concurrent.CompletableFuture<Boolean>()
        authResult = future
        return future
    }

    private fun awaitAuth(future: java.util.concurrent.CompletableFuture<Boolean>): Boolean = try {
        future.get(15, TimeUnit.SECONDS)
    } catch (_: Exception) {
        false
    }

    private fun noneAuth(): List<String> {
        val future = nextAuthResult()
        writePacket(userAuthRequest("none") { })
        // A 52 success completes the future too; failure carries no method list in our
        // dispatch, so track methods from a dedicated capture below.
        val ok = awaitAuth(future)
        if (ok) {
            authenticated = true
            return emptyList()
        }
        // Methods were captured during dispatch via lastFailureMethods.
        return lastFailureMethods
    }

    @Volatile private var lastFailureMethods: List<String> = emptyList()

    private fun tryPassword(password: CharArray): Boolean {
        val future = nextAuthResult()
        writePacket(userAuthRequest("password") { out ->
            out.write(0)
            out.write(SshWire.string(String(password).toByteArray(Charsets.UTF_8)))
        })
        password.fill('\u0000')
        return awaitAuth(future)
    }

    private fun publicKeyRequest(key: SshPrivateKey, hasSignature: Boolean, signature: ByteArray? = null): ByteArray =
        userAuthRequest("publickey") { out ->
            // RFC 4252 publickey packets carry the signature algorithm name between the
            // has-signature flag and the key blob (OpenSSH rejects packets without it).
            out.write(if (hasSignature) 1 else 0)
            out.write(SshWire.string(key.signatureAlgorithm.toByteArray(Charsets.UTF_8)))
            out.write(SshWire.string(key.publicBlob))
            if (signature != null) out.write(SshWire.string(signature))
        }

    private fun tryPublicKey(key: SshPrivateKey): Boolean {
        // Query first (hasSignature = false).
        val queryFuture = java.util.concurrent.CompletableFuture<Boolean>()
        publicKeyQueryResult = queryFuture
        writePacket(publicKeyRequest(key, hasSignature = false))
        val accepted = try {
            queryFuture.get(15, TimeUnit.SECONDS)
        } catch (error: Exception) {
            false
        }
        if (!accepted) return false
        // Signed request; the signed data is the session id followed by the request packet
        // as the server reconstructs it for verification (has-signature flag set, no
        // signature field), per OpenSSH's userauth_pubkey reconstruction.
        val dataToSign = SshWire.concatenate(
            SshWire.string(sessionId),
            publicKeyRequest(key, hasSignature = true),
        )
        val signature = key.sign(dataToSign)
        val future = nextAuthResult()
        writePacket(publicKeyRequest(key, hasSignature = true, signature = signature))
        val ok = awaitAuth(future)
        return ok
    }

    @Volatile private var publicKeyQueryResult: java.util.concurrent.CompletableFuture<Boolean>? = null

    private suspend fun tryKeyboardInteractive(): Boolean {
        val startFuture = java.util.concurrent.CompletableFuture<List<SshPrompt>>()
        keyboardInteractiveNext = startFuture
        writePacket(userAuthRequest("keyboard-interactive") { out ->
            out.write(SshWire.string(byteArrayOf()))
            out.write(SshWire.string(byteArrayOf()))
        })
        var prompts = try {
            startFuture.get(15, TimeUnit.SECONDS)
        } catch (_: Exception) {
            return false
        }
        while (true) {
            val answers = keyboardInteractive(prompts)
            val replyFuture = nextAuthResult()
            val nextPrompts = java.util.concurrent.CompletableFuture<List<SshPrompt>>()
            keyboardInteractiveNext = nextPrompts
            val out = ByteArrayOutputStream()
            out.write(SshWire.u32(answers.size.toLong()))
            for (answer in answers) out.write(SshWire.string(answer.toByteArray(Charsets.UTF_8)))
            writePacket(byteArrayOf(61) + out.toByteArray())
            // Either success/failure arrives, or another prompt round (type 60).
            val done = awaitAuth(replyFuture)
            if (done) return true
            if (lastAuthWasFailure) return false
            prompts = try {
                nextPrompts.get(1, TimeUnit.SECONDS)
            } catch (_: Exception) {
                return false
            }
        }
    }

    @Volatile private var lastAuthWasFailure = false

    private fun userAuthRequest(method: String, extra: (ByteArrayOutputStream) -> Unit): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(50)
        out.write(SshWire.string(username.toByteArray(Charsets.UTF_8)))
        out.write(SshWire.string("ssh-connection".toByteArray(Charsets.UTF_8)))
        out.write(SshWire.string(method.toByteArray(Charsets.UTF_8)))
        extra(out)
        return out.toByteArray()
    }

    // MARK: Channels

    suspend fun openDirectTcpip(host: String, port: Int): SshChannel {
        val channel = newChannel()
        val payload = SshWire.concatenate(
            byteArrayOf(90),
            SshWire.string("direct-tcpip".toByteArray()),
            SshWire.u32(channel.localId.toLong()),
            SshWire.u32(512 * 1024),
            SshWire.u32(32 * 1024),
            SshWire.string(host.toByteArray(Charsets.UTF_8)),
            SshWire.u32(port.toLong()),
            SshWire.string("127.0.0.1".toByteArray()),
            SshWire.u32(0),
        )
        writePacket(payload)
        if (!channel.awaitOpen()) throw SshException("Server refused the direct-tcpip channel")
        return channel
    }

    suspend fun openSessionSubsystem(subsystem: String): SshChannel {
        val channel = newChannel()
        val payload = SshWire.concatenate(
            byteArrayOf(90),
            SshWire.string("session".toByteArray()),
            SshWire.u32(channel.localId.toLong()),
            SshWire.u32(512 * 1024),
            SshWire.u32(32 * 1024),
        )
        writePacket(payload)
        if (!channel.awaitOpen()) throw SshException("Server refused the session channel")
        val request = SshWire.concatenate(
            byteArrayOf(98),
            SshWire.u32(channel.remoteId.toLong()),
            SshWire.string("subsystem".toByteArray()),
            byteArrayOf(1),
            SshWire.string(subsystem.toByteArray(Charsets.UTF_8)),
        )
        writePacket(request)
        if (!channel.awaitRequest()) throw SshException("Server refused the $subsystem subsystem")
        return channel
    }

    private fun newChannel(): SshChannel {
        val channel = SshChannel(this, nextLocalId++)
        synchronized(channelsLock) { channels[channel.localId] = channel }
        return channel
    }

    internal fun sendChannelPacket(payload: ByteArray) = writePacket(payload)

    internal fun sendWindowAdjust(localId: Int, added: Int) {
        val remote = channelByLocalId(localId)?.remoteId ?: return
        writePacket(
            SshWire.concatenate(byteArrayOf(93), SshWire.u32(remote.toLong()), SshWire.u32(added.toLong())),
        )
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            writePacket(
                ByteArrayOutputStream().apply {
                    write(1)
                    write(SshWire.u32(11))
                    write(SshWire.string("bye".toByteArray()))
                    write(SshWire.string(byteArrayOf()))
                }.toByteArray(),
            )
        } catch (_: Exception) {
            // Best effort disconnect.
        }
        synchronized(channelsLock) { channels.values.forEach { it.markClosed() } }
        try {
            input.close()
        } catch (_: Exception) {
            // Terminal.
        }
        try {
            output.close()
        } catch (_: Exception) {
            // Terminal.
        }
    }

    /** IV with its trailing 64-bit counter field increased by [seqBytes] (big-endian add). */
    private fun invocationNonce(iv: ByteArray, seqBytes: ByteArray): ByteArray {
        val out = iv.copyOf()
        var carry = 0
        for (i in 11 downTo 4) {
            val sum = (out[i].toInt() and 0xff) + (seqBytes[i - 4].toInt() and 0xff) + carry
            out[i] = sum.toByte()
            carry = sum ushr 8
        }
        return out
    }

    private class Cursor(private val bytes: ByteArray, start: Int) {
        var position: Int = start
            private set
        var lastRecipient: Int = 0
            private set

        fun u8(): Int = bytes[position++].toInt() and 0xff

        fun u32(): Int {
            val value = ((bytes[position].toInt() and 0xff) shl 24) or
                ((bytes[position + 1].toInt() and 0xff) shl 16) or
                ((bytes[position + 2].toInt() and 0xff) shl 8) or
                (bytes[position + 3].toInt() and 0xff)
            position += 4
            lastRecipient = value
            return value
        }

        fun string(): ByteArray {
            val length = u32()
            require(length >= 0 && position + length <= bytes.size) { "SSH string outside bounds" }
            val result = bytes.copyOfRange(position, position + length)
            position += length
            return result
        }

        fun mpint(): BigInteger {
            val bytes = string()
            return if (bytes.isEmpty()) BigInteger.ZERO else BigInteger(bytes)
        }
    }

}

/** One SSH channel: inbound queue, outbound window accounting, EOF/close state. */
class SshChannel internal constructor(
    private val session: SshSession,
    val localId: Int,
) {
    @Volatile var remoteId: Int = -1
        private set
    private val openFuture = java.util.concurrent.CompletableFuture<Boolean>()
    val requestResult = java.util.concurrent.CompletableFuture<Boolean>()
    private val queue = ArrayBlockingQueue<ByteArray>(64)
    @Volatile private var eof = false
    @Volatile private var closedChannel = false
    @Volatile private var peerWindow = 0
    @Volatile private var peerMaxPacket = 32 * 1024
    private val windowLock = Object()
    private var consumedSinceAdjust = 0

    fun confirmOpen(remoteId: Int, window: Int, maxPacket: Int) {
        this.remoteId = remoteId
        peerWindow = window
        peerMaxPacket = maxPacket
        openFuture.complete(true)
    }

    fun awaitOpen(): Boolean = try {
        openFuture.get(15, TimeUnit.SECONDS)
    } catch (_: Exception) {
        false
    }

    fun awaitRequest(): Boolean = try {
        requestResult.get(15, TimeUnit.SECONDS)
    } catch (_: Exception) {
        false
    }

    fun deliver(data: ByteArray) {
        if (!queue.offer(data)) {
            // Bounded queue full: block briefly rather than drop; the reader thread stalls
            // this channel only (other channels wait behind it, matching simple clients).
            try {
                queue.offer(data, 5, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    fun markEof() {
        eof = true
    }

    fun markClosed() {
        closedChannel = true
        eof = true
        openFuture.complete(false)
        requestResult.complete(false)
    }

    fun addWindow(added: Int) {
        synchronized(windowLock) {
            peerWindow += added
            windowLock.notifyAll()
        }
    }

    fun readChunk(max: Int): ByteArray? {
        val first = try {
            queue.poll(200, TimeUnit.MILLISECONDS) ?: if (eof || closedChannel) return null else return ByteArray(0)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return null
        }
        consumedSinceAdjust += first.size
        if (consumedSinceAdjust >= 64 * 1024) {
            session.sendWindowAdjust(localId, consumedSinceAdjust)
            consumedSinceAdjust = 0
        }
        return first
    }

    fun writeData(data: ByteArray, offset: Int, length: Int) {
        var pos = offset
        var remaining = length
        while (remaining > 0) {
            val chunk = synchronized(windowLock) {
                while (peerWindow <= 0 && !closedChannel) {
                    try {
                        windowLock.wait(1000)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return
                    }
                }
                if (closedChannel) return
                val allowed = minOf(peerWindow, peerMaxPacket, remaining)
                peerWindow -= allowed
                allowed
            }
            val payload = SshWire.concatenate(
                byteArrayOf(94),
                SshWire.u32(remoteId.toLong()),
                SshWire.string(data.copyOfRange(pos, pos + chunk)),
            )
            session.sendChannelPacket(payload)
            pos += chunk
            remaining -= chunk
        }
    }

    fun inputStream(): InputStream = object : InputStream() {
        private var current: ByteArray? = null
        private var currentPos = 0

        override fun read(): Int {
            val single = ByteArray(1)
            return if (read(single, 0, 1) < 0) -1 else single[0].toInt() and 0xff
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            while (true) {
                val chunk = current
                if (chunk != null && currentPos < chunk.size) {
                    val count = minOf(length, chunk.size - currentPos)
                    chunk.copyInto(buffer, offset, currentPos, currentPos + count)
                    currentPos += count
                    return count
                }
                current = null
                currentPos = 0
                val next = readChunk(length)
                if (next == null) return -1
                if (next.isEmpty()) continue
                current = next
            }
        }

        override fun close() {
            // Channel lifetime is owned by the session.
        }
    }

    fun outputStream(): OutputStream = object : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            writeData(buffer, offset, length)
        }

        override fun close() {
            sendEofAndClose()
        }
    }

    fun sendEofAndClose() {
        if (remoteId < 0) return
        session.sendChannelPacket(
            SshWire.concatenate(byteArrayOf(96), SshWire.u32(remoteId.toLong())),
        )
        session.sendChannelPacket(
            SshWire.concatenate(byteArrayOf(97), SshWire.u32(remoteId.toLong())),
        )
        closedChannel = true
    }

    val isClosed: Boolean get() = closedChannel
}
