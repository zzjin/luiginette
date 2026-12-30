// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// OpenSSH and PEM private-key parsing, generation, and public-key formatting backed by
// ConnectBot sshlib (cbssh) and the platform JCA providers.

package net.zzjin.luiginette.ssh

import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.spec.ECGenParameterSpec
import java.security.spec.RSAKeyGenParameterSpec
import java.util.Base64
import org.connectbot.sshlib.AuthPublicKey
import org.connectbot.sshlib.SshSigning

/** The kinds of SSH key that can be made and imported, mirroring the reference's SSHKeyType. */
enum class SshKeyType(
    val title: String,
    val sizes: List<Int>,
    val defaultSize: Int,
) {
    ED25519("Ed25519", listOf(256), 256),
    ECDSA("ECDSA", listOf(256, 384, 521), 256),
    RSA("RSA", listOf(1024, 2048, 3072, 4096), 3072),
}

/** A kind of key and its size in bits; an invalid size falls back to the type's default. */
class SshKeyAlgorithm private constructor(val type: SshKeyType, val bits: Int) {
    constructor(type: SshKeyType, bits: Int? = null) : this(
        type,
        bits?.takeIf { it in type.sizes } ?: type.defaultSize,
    )

    val sshName: String
        get() = when (type) {
            SshKeyType.ED25519 -> "ssh-ed25519"
            SshKeyType.ECDSA -> "ecdsa-sha2-$curveName"
            SshKeyType.RSA -> "ssh-rsa"
        }

    val curveName: String
        get() = "nistp$bits"

    val title: String
        get() = when (type) {
            SshKeyType.ED25519 -> type.title
            SshKeyType.ECDSA, SshKeyType.RSA -> "${type.title} ${sizeTitle(bits)}"
        }

    fun sizeTitle(bits: Int): String = if (type == SshKeyType.ECDSA) "P-$bits" else bits.toString()

    /** RSA below 2048 bits can be broken with enough computing power. */
    val isRecommended: Boolean
        get() = type != SshKeyType.RSA || bits >= 2048

    override fun equals(other: Any?): Boolean =
        other is SshKeyAlgorithm && type == other.type && bits == other.bits

    override fun hashCode(): Int = 31 * type.hashCode() + bits

    override fun toString(): String = title

    companion object {
        val Ed25519 = SshKeyAlgorithm(SshKeyType.ED25519)
    }
}

/** What a private key file reveals without its passphrase, mirroring the reference's SSHPrivateKeyFile. */
data class SshPublicKeyInfo(
    val algorithm: String,
    val publicBlob: ByteArray,
    val fingerprint: String,
    val typeName: String,
    val isEncrypted: Boolean,
    val cipherName: String? = null,
    val comment: String = "",
) {
    override fun equals(other: Any?): Boolean =
        other is SshPublicKeyInfo &&
            algorithm == other.algorithm &&
            publicBlob.contentEquals(other.publicBlob) &&
            fingerprint == other.fingerprint &&
            typeName == other.typeName &&
            isEncrypted == other.isEncrypted &&
            cipherName == other.cipherName &&
            comment == other.comment

    override fun hashCode(): Int {
        var result = algorithm.hashCode()
        result = 31 * result + publicBlob.contentHashCode()
        result = 31 * result + fingerprint.hashCode()
        result = 31 * result + typeName.hashCode()
        result = 31 * result + isEncrypted.hashCode()
        result = 31 * result + (cipherName?.hashCode() ?: 0)
        result = 31 * result + comment.hashCode()
        return result
    }
}

/** A parsed or generated private key, ready for public-key authentication through cbssh. */
class SshPrivateKey internal constructor(
    val algorithm: String,
    val publicBlob: ByteArray,
    val signatureAlgorithm: String,
    private val keyPair: KeyPair,
    /** The private key file text (OpenSSH or PEM). */
    val text: String = "",
    /** The comment stored with an unencrypted OpenSSH key, or empty. */
    val comment: String = "",
    /** Whether the key file is passphrase-protected. */
    val isEncrypted: Boolean = false,
) {
    val fingerprint: String get() = SshKeys.fingerprint(publicBlob)

    val typeName: String get() = SshKeys.typeName(algorithm, publicBlob)

    /** The line to add to `~/.ssh/authorized_keys`, using [name] when there is no comment. */
    fun authorizedKeysLine(name: String = ""): String =
        SshKeys.authorizedKeysLine(publicBlob, comment.ifBlank { name })

    internal fun authKey(): AuthPublicKey = AuthPublicKey(signatureAlgorithm, publicBlob)

    internal fun sign(algorithmName: String, data: ByteArray): ByteArray =
        SshSigning.signWithKeyPair(algorithmName, keyPair, data)
}

object SshKeys {
    class UnsupportedKey(message: String) : Exception(message)

    /** The key is passphrase-protected: parse again with the passphrase. */
    class EncryptedKey(val cipherName: String) : Exception("Passphrase required ($cipherName)")

    /** The passphrase did not decrypt the key. */
    class WrongPassphrase : Exception("Wrong passphrase")

    private const val OPENSSH_LABEL = "OPENSSH PRIVATE KEY"
    private val OPENSSH_MAGIC = "openssh-key-v1\u0000".toByteArray(Charsets.US_ASCII)
    private val SUPPORTED_OPENSSH_CIPHERS = setOf(
        "aes128-ctr",
        "aes192-ctr",
        "aes256-ctr",
        "aes128-cbc",
        "aes192-cbc",
        "aes256-cbc",
        "aes128-gcm@openssh.com",
        "aes256-gcm@openssh.com",
        "chacha20-poly1305@openssh.com",
    )

    fun parse(text: String, passphrase: CharArray? = null): SshPrivateKey {
        val block = extractKeyBlock(text) ?: throw UnsupportedKey("Not a recognized private key")
        val label = block.substringAfter("-----BEGIN ").substringBefore("-----")
        if (label == "DSA PRIVATE KEY") throw UnsupportedKey("Unsupported key type DSA")
        if (label !in setOf(OPENSSH_LABEL, "RSA PRIVATE KEY", "EC PRIVATE KEY", "PRIVATE KEY", "ENCRYPTED PRIVATE KEY")) {
            throw UnsupportedKey("Not a recognized private key")
        }
        val openSshHeader = if (label == OPENSSH_LABEL) parseOpenSshHeader(block) else null
        if (openSshHeader != null) validateOpenSshHeader(openSshHeader)
        val encryptedAs = if (openSshHeader != null) openSshHeader.encryptionName() else encryptionKind(block)
        val pass = passphrase?.let { String(it) }
        if (encryptedAs != null && pass == null) throw EncryptedKey(encryptedAs)
        val keyPair = try {
            org.connectbot.sshlib.SshKeys.ensureEd25519Support()
            org.connectbot.sshlib.SshKeys.decodePemPrivateKey(block.trim(), pass)
        } catch (error: Exception) {
            if (isUnsupportedAlgorithmFailure(error)) {
                throw UnsupportedKey(error.message ?: "Unsupported private key")
            }
            if (encryptedAs != null && pass != null) throw WrongPassphrase()
            throw UnsupportedKey(error.message ?: "Unsupported private key")
        }
        val publicKey = try {
            SshSigning.encodePublicKey(keyPair)
        } catch (error: Exception) {
            throw UnsupportedKey(error.message ?: "Unsupported private key")
        }
        if (!supported(publicKey.algorithmName)) throw UnsupportedKey("Unsupported key type ${publicKey.algorithmName}")
        val comment = if (encryptedAs == null) openSshComment(block) else ""
        return SshPrivateKey(
            algorithm = publicKey.algorithmName,
            publicBlob = publicKey.publicKeyBlob,
            signatureAlgorithm = publicKey.algorithmName,
            keyPair = keyPair,
            text = block.trimEnd() + "\n",
            comment = comment,
            isEncrypted = encryptedAs != null,
        )
    }

    /**
     * Reads what a private-key file reveals without its passphrase. Encrypted OpenSSH keys carry
     * their outer public key in the clear, so the type and fingerprint are known before decrypting;
     * older encrypted PEM/PKCS#8 formats hide the public key and return null.
     */
    fun inspectPublicKey(text: String): SshPublicKeyInfo? {
        val block = extractKeyBlock(text) ?: throw UnsupportedKey("Not a recognized private key")
        val label = block.substringAfter("-----BEGIN ").substringBefore("-----")
        if (label == "DSA PRIVATE KEY") throw UnsupportedKey("Unsupported key type DSA")
        if (label !in setOf(OPENSSH_LABEL, "RSA PRIVATE KEY", "EC PRIVATE KEY", "PRIVATE KEY", "ENCRYPTED PRIVATE KEY")) {
            throw UnsupportedKey("Not a recognized private key")
        }
        if (label == OPENSSH_LABEL) {
            val header = parseOpenSshHeader(block) ?: throw UnsupportedKey("Not a recognized private key")
            validateOpenSshHeader(header)
            if (header.isEncrypted) {
                val algorithm = algorithmOf(header.publicKey)
                return SshPublicKeyInfo(
                    algorithm = algorithm,
                    publicBlob = header.publicKey,
                    fingerprint = fingerprint(header.publicKey),
                    typeName = typeName(algorithm, header.publicKey),
                    isEncrypted = true,
                    cipherName = header.cipher,
                    comment = "",
                )
            }
        } else if (encryptionKind(block) != null) {
            return null
        }
        val parsed = parse(text)
        return SshPublicKeyInfo(
            algorithm = parsed.algorithm,
            publicBlob = parsed.publicBlob,
            fingerprint = parsed.fingerprint,
            typeName = parsed.typeName,
            isEncrypted = false,
            cipherName = null,
            comment = parsed.comment,
        )
    }

    /** Creates a new unencrypted OpenSSH private key using JCA and cbssh's standard writer. */
    fun generate(
        algorithm: SshKeyAlgorithm = SshKeyAlgorithm.Ed25519,
        comment: String = "",
    ): SshPrivateKey {
        org.connectbot.sshlib.SshKeys.ensureEd25519Support()
        val keyPair = when (algorithm.type) {
            SshKeyType.ED25519 -> KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
            SshKeyType.ECDSA -> {
                val curve = when (algorithm.bits) {
                    256 -> "secp256r1"
                    384 -> "secp384r1"
                    521 -> "secp521r1"
                    else -> throw UnsupportedKey("Unsupported ECDSA size ${algorithm.bits}")
                }
                KeyPairGenerator.getInstance("EC").apply {
                    initialize(ECGenParameterSpec(curve))
                }.generateKeyPair()
            }
            SshKeyType.RSA -> KeyPairGenerator.getInstance("RSA").apply {
                initialize(RSAKeyGenParameterSpec(algorithm.bits, RSAKeyGenParameterSpec.F4))
            }.generateKeyPair()
        }
        val publicKey = SshSigning.encodePublicKey(keyPair)
        val encoded = org.connectbot.sshlib.SshKeys.encodeOpenSshPrivateKey(keyPair, null)
        val text = if (comment.isEmpty()) encoded else addOpenSshComment(encoded, comment)
        return SshPrivateKey(
            algorithm = publicKey.algorithmName,
            publicBlob = publicKey.publicKeyBlob,
            signatureAlgorithm = publicKey.algorithmName,
            keyPair = keyPair,
            text = text,
            comment = comment,
            isEncrypted = false,
        )
    }

    fun generate(type: SshKeyType, bits: Int? = null, comment: String = ""): SshPrivateKey =
        generate(SshKeyAlgorithm(type, bits), comment)

    /** The SSH key type name at the start of a wire-format public key blob. */
    fun algorithmOf(publicBlob: ByteArray): String {
        if (publicBlob.size < 4) return ""
        val length = ((publicBlob[0].toInt() and 0xff) shl 24) or
            ((publicBlob[1].toInt() and 0xff) shl 16) or
            ((publicBlob[2].toInt() and 0xff) shl 8) or
            (publicBlob[3].toInt() and 0xff)
        if (length < 0 || length > publicBlob.size - 4) return ""
        return String(publicBlob, 4, length, Charsets.US_ASCII)
    }

    /** "SHA256:" and the unpadded base64 digest of the public key, as `ssh-keygen -l` prints it. */
    fun fingerprint(publicBlob: ByteArray): String =
        "SHA256:" + Base64.getEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(publicBlob))

    /** A standard `authorized_keys` line for the public key. */
    fun authorizedKeysLine(publicBlob: ByteArray, comment: String = ""): String {
        val type = algorithmOf(publicBlob)
        val encoded = Base64.getEncoder().encodeToString(publicBlob)
        val label = comment.trim()
        return if (label.isEmpty()) "$type $encoded" else "$type $encoded $label"
    }

    /** "Ed25519", "ECDSA P-256", "RSA 3072", or "SSH Key" for an unknown type. */
    fun typeName(algorithm: String, publicBlob: ByteArray? = null): String = when {
        algorithm == "ssh-ed25519" -> "Ed25519"
        algorithm == "ssh-rsa" -> publicBlob?.let(::rsaBits)?.let { "RSA $it" } ?: "RSA"
        algorithm == "ecdsa" -> "ECDSA"
        algorithm.startsWith("ecdsa-sha2-nistp") -> "ECDSA P-" + algorithm.removePrefix("ecdsa-sha2-nistp")
        else -> "SSH Key"
    }

    private fun supported(algorithm: String): Boolean =
        algorithm == "ssh-ed25519" || algorithm == "ssh-rsa" || algorithm.startsWith("ecdsa-sha2-nistp")

    private fun rsaBits(publicBlob: ByteArray): Int? {
        val cursor = WireCursor(publicBlob)
        cursor.string() ?: return null
        cursor.string() ?: return null
        val modulus = cursor.string() ?: return null
        if (modulus.isEmpty()) return null
        return BigInteger(1, modulus).bitLength()
    }

    /**
     * Finds the PEM/OpenSSH private-key block inside pasted text, ignoring surrounding text.
     * Works on the ciphertext as-is: nothing is decrypted or rewritten here.
     */
    private fun extractKeyBlock(text: String): String? {
        val beginMarker = "-----BEGIN "
        val begin = text.indexOf(beginMarker)
        if (begin < 0) return null
        val labelStart = begin + beginMarker.length
        val labelEnd = text.indexOf("-----", labelStart)
        if (labelEnd < 0) return null
        val label = text.substring(labelStart, labelEnd)
        val endMarker = "-----END $label-----"
        val end = text.indexOf(endMarker, labelEnd + 5)
        if (end < 0) return null
        return text.substring(begin, end + endMarker.length).trimEnd()
    }

    /**
     * cbssh exposes decoding, while the UI needs to know whether to ask for a passphrase
     * before trying to decode. Only the clear-text header fields are inspected here.
     */
    private fun encryptionKind(block: String): String? = when {
        block.startsWith("-----BEGIN ENCRYPTED PRIVATE KEY-----") -> "pkcs8"
        block.startsWith("-----BEGIN RSA PRIVATE KEY-----") || block.startsWith("-----BEGIN EC PRIVATE KEY-----") ->
            if (block.contains("Proc-Type: 4,ENCRYPTED", ignoreCase = true) ||
                block.contains("DEK-Info:", ignoreCase = true)
            ) "pem" else null
        block.startsWith("-----BEGIN $OPENSSH_LABEL-----") -> parseOpenSshHeader(block)?.encryptionName()
        else -> null
    }

    private class OpenSshHeader(
        val cipher: String,
        val kdf: String,
        val publicKey: ByteArray,
    ) {
        val isEncrypted: Boolean get() = cipher != "none" || kdf != "none"

        fun encryptionName(): String? =
            if (isEncrypted) cipher.ifEmpty { kdf.ifEmpty { "encrypted" } } else null
    }

    /** Reads only the clear-text outer header of an OpenSSH key; the private section stays opaque. */
    private fun parseOpenSshHeader(block: String): OpenSshHeader? {
        if (!block.startsWith("-----BEGIN $OPENSSH_LABEL-----")) return null
        val bytes = decodeOpenSshBody(block) ?: return null
        if (bytes.size < OPENSSH_MAGIC.size || !bytes.copyOfRange(0, OPENSSH_MAGIC.size).contentEquals(OPENSSH_MAGIC)) {
            return null
        }
        val cursor = WireCursor(bytes, OPENSSH_MAGIC.size)
        val cipher = cursor.string()?.toString(Charsets.US_ASCII) ?: return null
        val kdf = cursor.string()?.toString(Charsets.US_ASCII) ?: return null
        cursor.string() ?: return null // kdfOptions
        if (cursor.uint32() != 1) return null
        val publicKey = cursor.string() ?: return null
        return OpenSshHeader(cipher, kdf, publicKey)
    }

    private fun validateOpenSshHeader(header: OpenSshHeader) {
        if (header.isEncrypted) {
            if (header.kdf != "bcrypt") {
                throw UnsupportedKey("Unsupported OpenSSH key derivation: ${header.kdf.ifEmpty { "unknown" }}")
            }
            if (header.cipher !in SUPPORTED_OPENSSH_CIPHERS) {
                throw UnsupportedKey("Unsupported OpenSSH cipher: ${header.cipher.ifEmpty { "unknown" }}")
            }
        }
        val algorithm = algorithmOf(header.publicKey)
        if (!supported(algorithm)) {
            throw UnsupportedKey("Unsupported key type ${algorithm.ifEmpty { "unknown" }}")
        }
    }

    /**
     * Separates an unsupported algorithm/cipher/curve from a wrong passphrase so callers never
     * report "wrong passphrase" for a key this app cannot decode at all.
     */
    private fun isUnsupportedAlgorithmFailure(error: Throwable): Boolean {
        var current: Throwable? = error
        val seen = HashSet<Throwable>()
        while (current != null && seen.add(current)) {
            val message = current.message.orEmpty().lowercase()
            if (current is java.security.NoSuchAlgorithmException) return true
            if (message.contains("unsupported") ||
                message.contains("unknown cipher") ||
                message.contains("unknown kdf") ||
                message.contains("unknown ec curve") ||
                message.contains("no such algorithm") ||
                message.contains("nosuchalgorithmexception")
            ) {
                return true
            }
            if (current is java.security.spec.InvalidKeySpecException &&
                (message.contains("algorithm") || message.contains("oid") ||
                    message.contains("curve") || message.contains("unknown") ||
                    message.contains("unsupported"))
            ) {
                return true
            }
            current = current.cause
        }
        return false
    }

    /** Reads the comment of an unencrypted OpenSSH key from its clear-text private section. */
    private fun openSshComment(block: String): String {
        if (!block.startsWith("-----BEGIN $OPENSSH_LABEL-----")) return ""
        val bytes = decodeOpenSshBody(block) ?: return ""
        if (bytes.size < OPENSSH_MAGIC.size || !bytes.copyOfRange(0, OPENSSH_MAGIC.size).contentEquals(OPENSSH_MAGIC)) {
            return ""
        }
        val cursor = WireCursor(bytes, OPENSSH_MAGIC.size)
        val cipher = cursor.string()?.toString(Charsets.US_ASCII) ?: return ""
        cursor.string() ?: return ""
        cursor.string() ?: return ""
        if (cursor.uint32() != 1) return ""
        val publicKey = cursor.string() ?: return ""
        val privateSection = cursor.string() ?: return ""
        if (cipher != "none") return ""
        val type = algorithmOf(publicKey)
        val fields = when {
            type == "ssh-ed25519" -> 2
            type == "ssh-rsa" -> 6
            type.startsWith("ecdsa-sha2-") -> 3
            else -> return ""
        }
        val inner = WireCursor(privateSection)
        val check1 = inner.uint32() ?: return ""
        val check2 = inner.uint32() ?: return ""
        if (check1 != check2) return ""
        val innerType = inner.string()?.toString(Charsets.US_ASCII) ?: return ""
        if (innerType != type) return ""
        for (i in 0 until fields) {
            inner.string() ?: return ""
        }
        val comment = inner.string() ?: return ""
        return comment.toString(Charsets.UTF_8)
    }

    private fun decodeOpenSshBody(block: String): ByteArray? {
        val body = block
            .substringAfter("-----BEGIN $OPENSSH_LABEL-----")
            .substringBefore("-----END $OPENSSH_LABEL-----")
            .filterNot { it.isWhitespace() }
        return try {
            Base64.getDecoder().decode(body)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Stores a comment in an unencrypted OpenSSH key from cbssh's writer (which leaves it empty).
     * Only the clear-text key container is re-serialized; the key material is unchanged.
     */
    private fun addOpenSshComment(armored: String, comment: String): String {
        val raw = decodeOpenSshBody(armored) ?: return armored
        if (raw.size < OPENSSH_MAGIC.size || !raw.copyOfRange(0, OPENSSH_MAGIC.size).contentEquals(OPENSSH_MAGIC)) {
            return armored
        }
        val cursor = WireCursor(raw, OPENSSH_MAGIC.size)
        val cipher = cursor.string() ?: return armored
        val kdf = cursor.string() ?: return armored
        val kdfOptions = cursor.string() ?: return armored
        val count = cursor.uint32() ?: return armored
        if (cipher.toString(Charsets.US_ASCII) != "none" || kdf.toString(Charsets.US_ASCII) != "none" || count != 1) {
            return armored
        }
        val publicKey = cursor.string() ?: return armored
        val privateSection = cursor.string() ?: return armored
        val inner = WireCursor(privateSection)
        val check1 = inner.uint32() ?: return armored
        val check2 = inner.uint32() ?: return armored
        if (check1 != check2) return armored
        val type = inner.string() ?: return armored
        val fields = when (type.toString(Charsets.US_ASCII)) {
            "ssh-ed25519" -> 2
            "ssh-rsa" -> 6
            else -> if (type.toString(Charsets.US_ASCII).startsWith("ecdsa-sha2-")) 3 else return armored
        }
        val values = ArrayList<ByteArray>(fields)
        for (i in 0 until fields) values.add(inner.string() ?: return armored)
        inner.string() ?: return armored // The empty comment cbssh wrote.
        val section = java.io.ByteArrayOutputStream()
        section.write(uint32(check1))
        section.write(uint32(check2))
        section.write(sshString(type))
        for (value in values) section.write(sshString(value))
        section.write(sshString(comment.toByteArray(Charsets.UTF_8)))
        var pad = 1
        while (section.size() % 8 != 0) {
            section.write(pad)
            pad++
        }
        val file = java.io.ByteArrayOutputStream()
        file.write(OPENSSH_MAGIC)
        file.write(sshString(cipher))
        file.write(sshString(kdf))
        file.write(sshString(kdfOptions))
        file.write(uint32(1))
        file.write(sshString(publicKey))
        file.write(sshString(section.toByteArray()))
        val base64 = Base64.getEncoder().encodeToString(file.toByteArray())
        val body = base64.chunked(70).joinToString("\n")
        return "-----BEGIN $OPENSSH_LABEL-----\n$body\n-----END $OPENSSH_LABEL-----\n"
    }

    private fun uint32(value: Int): ByteArray = byteArrayOf(
        (value ushr 24).toByte(),
        (value ushr 16).toByte(),
        (value ushr 8).toByte(),
        value.toByte(),
    )

    private fun sshString(value: ByteArray): ByteArray = uint32(value.size) + value

    /** Reads the length-prefixed fields of SSH's wire format. */
    private class WireCursor(private val data: ByteArray, private var position: Int = 0) {
        fun uint32(): Int? {
            if (position + 4 > data.size) return null
            val value = ((data[position].toInt() and 0xff) shl 24) or
                ((data[position + 1].toInt() and 0xff) shl 16) or
                ((data[position + 2].toInt() and 0xff) shl 8) or
                (data[position + 3].toInt() and 0xff)
            position += 4
            return value
        }

        fun string(): ByteArray? {
            if (position + 4 > data.size) return null
            val length = uint32() ?: return null
            if (length < 0 || length > data.size - position) return null
            val value = data.copyOfRange(position, position + length)
            position += length
            return value
        }
    }
}
