// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.library

import android.content.Context
import android.os.Looper
import java.security.spec.AlgorithmParameterSpec
import java.security.Key
import java.security.KeyStoreSpi
import java.security.Provider
import java.security.SecureRandom
import java.security.Security
import java.security.cert.Certificate
import java.util.Base64
import java.util.Collections
import java.util.Date
import java.util.Enumeration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGeneratorSpi
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import net.zzjin.luiginette.ssh.SshKeyType
import net.zzjin.luiginette.ssh.SshKeys
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36, 37])
class ComputerStoreTest {
    private lateinit var context: Context

    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.deleteDatabase("library.db")
        context.deleteDatabase("ssh.db")
    }

    @After fun tearDown() {
        context.deleteDatabase("library.db")
        context.deleteDatabase("ssh.db")
    }

    private fun record(host: String = "192.0.2.10", port: Int = 5900, name: String = "Studio") =
        SavedComputer(Computer(name = name, host = host, port = port))

    @Test fun thumbnailsAreStoredAsBytesAndPreservedByEdits() {
        val saved = record()
        ComputerStore(context).use { store -> store.save(saved, null) }
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3)
        saveThumbnail(context, saved.computer.id, jpeg)

        ComputerStore(context).use { store ->
            val loaded = store.records().single()
            assertTrue(loaded.thumbnail!!.contentEquals(jpeg))
            // Renaming or changing another setting keeps the last frame.
            store.save(loaded.copy(computer = loaded.computer.copy(name = "Renamed")), loaded)
            val edited = store.records().single()
            assertEquals("Renamed", edited.computer.name)
            assertTrue(edited.thumbnail!!.contentEquals(jpeg))
        }
    }

    @Test fun changingTheAddressClearsTheThumbnail() {
        val saved = record()
        ComputerStore(context).use { store -> store.save(saved, null) }
        saveThumbnail(context, saved.computer.id, byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 9))

        ComputerStore(context).use { store ->
            val loaded = store.records().single()
            val moved = loaded.computer.copy(host = "192.0.2.11")
            store.save(loaded.copy(computer = moved), loaded)
            assertNull(store.records().single().thumbnail)
            assertNull(store.records().single().lastConnected)
        }
    }

    @Test fun savingAChangedPortAlsoClearsTheThumbnail() {
        val saved = record()
        ComputerStore(context).use { store -> store.save(saved, null) }
        saveThumbnail(context, saved.computer.id, byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 9))

        ComputerStore(context).use { store ->
            val loaded = store.records().single()
            store.save(loaded.copy(computer = loaded.computer.copy(port = 5901)), loaded)
            assertNull(store.records().single().thumbnail)
        }
    }

    @Test fun thumbnailsForMissingRecordsDoNotCreateOrModifyRecords() {
        saveThumbnail(context, "missing", byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        ComputerStore(context).use { store -> assertTrue(store.records().isEmpty()) }

        val saved = record()
        ComputerStore(context).use { store -> store.save(saved, null) }
        saveThumbnail(context, saved.computer.id, byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 7))
        ComputerStore(context).use { store -> store.delete(saved.computer.id) }
        saveThumbnail(context, saved.computer.id, byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 8))
        ComputerStore(context).use { store -> assertTrue(store.records().isEmpty()) }
    }

    @Test fun clipboardModeIsStoredPerComputer() {
        val saved = SavedComputer(Computer(name = "Studio", host = "192.0.2.10", clipboardMode = ClipboardMode.AUTOMATIC))
        ComputerStore(context).use { store -> store.save(saved, null) }
        ComputerStore(context).use { store ->
            assertEquals(ClipboardMode.AUTOMATIC, store.records().single().computer.clipboardMode)
            val loaded = store.records().single()
            store.save(loaded.copy(computer = loaded.computer.copy(clipboardMode = ClipboardMode.OFF)), loaded)
            assertEquals(ClipboardMode.OFF, store.records().single().computer.clipboardMode)
        }
    }

    @Test fun provenSrpSurvivesEditsButResetsWhenTheTargetChanges() {
        val base = record()
        val proven = base.copy(computer = base.computer.copy(provenSrp = true))
        ComputerStore(context).use { store ->
            store.save(proven, null)
            assertTrue(store.records().single().computer.provenSrp)

            // Editing the name or preferences keeps the anti-downgrade proof, even if the draft
            // object passed in lost the flag.
            val loaded = store.records().single()
            store.save(
                loaded.copy(computer = loaded.computer.copy(name = "Renamed", provenSrp = false)),
                loaded,
            )
            val renamed = store.records().single()
            assertEquals("Renamed", renamed.computer.name)
            assertTrue(renamed.computer.provenSrp)

            store.save(renamed.copy(computer = renamed.computer.copy(host = "192.0.2.11")), renamed)
            assertFalse(store.records().single().computer.provenSrp)
        }

        val other = SavedComputer(Computer(name = "Other", host = "192.0.2.12", port = 5900))
        ComputerStore(context).use { store ->
            store.save(other, null)
            markProvenSrp(context, other.computer.id)
            assertTrue(store.records().single { it.computer.id == other.computer.id }.computer.provenSrp)

            val loaded = store.records().single { it.computer.id == other.computer.id }
            store.save(loaded.copy(computer = loaded.computer.copy(port = 5901)), loaded)
            assertFalse(store.records().single { it.computer.id == other.computer.id }.computer.provenSrp)
        }
    }

    @Test fun markProvenSrpUpdatesStoredRecords() {
        val saved = record()
        ComputerStore(context).use { store ->
            store.save(saved, null)
            assertFalse(store.records().single().computer.provenSrp)
            markProvenSrp(context, saved.computer.id)
            assertTrue(store.records().single().computer.provenSrp)
        }
    }

    @Test fun encryptedOpenSshKeyImportsWithoutAskingForPassphrase() {
        val generated = SshKeys.generate(SshKeyType.ED25519, comment = "dev")
        val text = syntheticEncryptedOpenSshKey(generated.publicBlob)
        assertThrows(SshKeys.EncryptedKey::class.java) { SshKeys.parse(text, null) }
        val info = SshKeys.inspectPublicKey(text)
        assertNotNull(info)
        assertTrue(info!!.isEncrypted)
        assertTrue(info.publicBlob.contentEquals(generated.publicBlob))

        val previous = Security.getProvider(ANDROID_KEYSTORE)
        if (previous != null) Security.removeProvider(ANDROID_KEYSTORE)
        Security.addProvider(StubAndroidKeyStoreProvider())
        try {
            val app = context.applicationContext as android.app.Application
            val model = LibraryModel(app)
            val outcome = CompletableFuture<LibraryModel.KeyImport>()
            model.importSshKey("Encrypted OpenSSH", text, null) { outcome.complete(it) }
            val deadline = System.currentTimeMillis() + 5_000
            while (!outcome.isDone && System.currentTimeMillis() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertTrue("import did not finish", outcome.isDone)
            assertEquals(LibraryModel.KeyImport.IMPORTED, outcome.get(1, TimeUnit.SECONDS))
            assertNull(model.pendingKeyImport)
            SshStore(app).use { store ->
                val stored = store.keys().single { it.name == "Encrypted OpenSSH" }
                assertTrue(stored.isEncrypted)
                assertTrue(stored.publicBlob.contentEquals(generated.publicBlob))
            }
        } finally {
            Security.removeProvider(ANDROID_KEYSTORE)
            StubAndroidKeyStore.keys.clear()
            if (previous != null) Security.addProvider(previous)
        }
    }
}

private fun u32(value: Int): ByteArray = byteArrayOf(
    (value ushr 24).toByte(),
    (value ushr 16).toByte(),
    (value ushr 8).toByte(),
    value.toByte(),
)

private fun sshString(value: ByteArray): ByteArray = u32(value.size) + value

private fun sshString(value: String): ByteArray = sshString(value.toByteArray(Charsets.US_ASCII))

private fun syntheticEncryptedOpenSshKey(publicKey: ByteArray): String {
    val body = "openssh-key-v1\u0000".toByteArray(Charsets.US_ASCII) +
        sshString("aes256-ctr") +
        sshString("bcrypt") +
        sshString(ByteArray(0)) +
        u32(1) +
        sshString(publicKey) +
        sshString(ByteArray(8))
    val encoded = Base64.getEncoder().encodeToString(body)
    return "-----BEGIN OPENSSH PRIVATE KEY-----\n" +
        encoded.chunked(70).joinToString("\n") +
        "\n-----END OPENSSH PRIVATE KEY-----\n"
}

private const val ANDROID_KEYSTORE = "AndroidKeyStore"

private object StubAndroidKeyStore {
    val keys = ConcurrentHashMap<String, Key>()
}

/** A test-only substitute for the device Keystore used by [SecretStore]. */
private class StubAndroidKeyStoreProvider : Provider(ANDROID_KEYSTORE, 1.0, "Robolectric test Keystore") {
    override fun getService(type: String, algorithm: String): Provider.Service? = when {
        type == "KeyStore" && algorithm == ANDROID_KEYSTORE ->
            object : Provider.Service(this, type, algorithm, StubKeyStoreSpi::class.java.name, null, null) {
                override fun newInstance(constructorParameter: Any?): Any = StubKeyStoreSpi()
            }
        type == "KeyGenerator" && algorithm == "AES" ->
            object : Provider.Service(this, type, algorithm, StubKeyGeneratorSpi::class.java.name, null, null) {
                override fun newInstance(constructorParameter: Any?): Any = StubKeyGeneratorSpi()
            }
        else -> null
    }
}

class StubKeyStoreSpi : KeyStoreSpi() {
    override fun engineGetKey(alias: String?, password: CharArray?): Key? = StubAndroidKeyStore.keys[alias]

    override fun engineGetCertificateChain(alias: String?): Array<Certificate>? = null

    override fun engineGetCertificate(alias: String?): Certificate? = null

    override fun engineGetCreationDate(alias: String?): Date = Date(0)

    override fun engineSetKeyEntry(alias: String?, key: Key?, password: CharArray?, chain: Array<out Certificate>?) {
        if (alias != null && key != null) StubAndroidKeyStore.keys[alias] = key
    }

    override fun engineSetKeyEntry(alias: String?, key: ByteArray?, chain: Array<out Certificate>?) = Unit

    override fun engineSetCertificateEntry(alias: String?, cert: Certificate?) = Unit

    override fun engineDeleteEntry(alias: String?) {
        StubAndroidKeyStore.keys.remove(alias)
    }

    override fun engineAliases(): Enumeration<String> = Collections.enumeration(StubAndroidKeyStore.keys.keys)

    override fun engineContainsAlias(alias: String?): Boolean =
        alias != null && StubAndroidKeyStore.keys.containsKey(alias)

    override fun engineSize(): Int = StubAndroidKeyStore.keys.size

    override fun engineIsKeyEntry(alias: String?): Boolean = engineContainsAlias(alias)

    override fun engineIsCertificateEntry(alias: String?): Boolean = false

    override fun engineGetCertificateAlias(cert: Certificate?): String? = null

    override fun engineStore(stream: java.io.OutputStream?, password: CharArray?) = Unit

    override fun engineLoad(stream: java.io.InputStream?, password: CharArray?) = Unit

    override fun engineGetEntry(
        alias: String?,
        protParam: java.security.KeyStore.ProtectionParameter?,
    ): java.security.KeyStore.Entry? =
        StubAndroidKeyStore.keys[alias]?.let { java.security.KeyStore.SecretKeyEntry(it as SecretKey) }
}

class StubKeyGeneratorSpi : KeyGeneratorSpi() {
    protected override fun engineInit(random: SecureRandom?) = Unit

    protected override fun engineInit(keysize: Int, random: SecureRandom?) = Unit

    protected override fun engineInit(params: AlgorithmParameterSpec?, random: SecureRandom?) = Unit

    protected override fun engineGenerateKey(): SecretKey = SecretKeySpec(ByteArray(32) { 7 }, "AES")
}
