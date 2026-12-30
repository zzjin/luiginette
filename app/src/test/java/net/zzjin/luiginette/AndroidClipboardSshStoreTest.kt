// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette

import android.content.ClipData
import android.content.ClipDescription
import android.content.Context
import android.os.PersistableBundle
import net.zzjin.luiginette.clipboard.ClipboardContent
import net.zzjin.luiginette.library.SshStore
import net.zzjin.luiginette.library.normalizeMdnsHostname
import net.zzjin.luiginette.ssh.SshHostKey
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36, 37])
class AndroidClipboardSshStoreTest {
    private lateinit var context: Context

    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.deleteDatabase("ssh.db")
    }

    @After fun tearDown() {
        context.deleteDatabase("ssh.db")
    }

    @Test fun sensitiveClipboardIsHiddenFromBackgroundReadButExplicitReadWorks() {
        val clip = ClipData.newPlainText("dev", "correct horse battery staple")
        clip.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        }

        assertTrue(AndroidClipboard.isSensitive(clip))
        assertNull(AndroidClipboard.read(clip))
        assertEquals(ClipboardContent("correct horse battery staple"), AndroidClipboard.read(clip, allowSensitive = true))
    }

    @Test fun writtenClipboardIsMarkedAsOwnWriteAndDoesNotEcho() {
        val content = ClipboardContent("hello", "<b>hello</b>")
        val clip = AndroidClipboard.write(content)

        assertTrue(AndroidClipboard.isOwnWrite(clip))
        assertNull(AndroidClipboard.read(clip))
        assertEquals(content, AndroidClipboard.read(clip, allowSensitive = true))
    }

    @Test fun imageOnlyClipboardWriteStaysValidAndMarked() {
        val clip = AndroidClipboard.write(ClipboardContent("", png = byteArrayOf(1, 2, 3)))

        assertTrue(AndroidClipboard.isOwnWrite(clip))
        assertEquals(1, clip.itemCount)
        assertFalse(AndroidClipboard.isSensitive(clip))
    }

    @Test fun mdnsHostnamesNormalizeLocalSuffixOnce() {
        assertEquals("MacBook.local", normalizeMdnsHostname("MacBook"))
        assertEquals("MacBook.local", normalizeMdnsHostname("MacBook.local"))
        assertEquals("MacBook.local", normalizeMdnsHostname("MacBook.local."))
        assertEquals("mac.local", normalizeMdnsHostname("  mac.local.  "))
        assertNull(normalizeMdnsHostname(""))
        assertNull(normalizeMdnsHostname("   "))
        assertNull(normalizeMdnsHostname(null))
    }

    @Test fun endpointsNormalizeCaseRootDotAndIpv6() {
        assertEquals("mac.local:22", SshStore.normalizeEndpoint("Mac.LOCAL.:22"))
        assertEquals("mac.local:22", SshStore.normalizeEndpoint("mac.local:22"))
        assertEquals("mac.local", SshStore.normalizeEndpoint("Mac.LOCAL."))
        assertEquals("[2001:db8::1]:22", SshStore.normalizeEndpoint("2001:DB8::1:22"))
        assertEquals("[2001:db8::1]:22", SshStore.normalizeEndpoint("[2001:DB8::1]:22"))
        assertEquals("[2001:db8::1%en0]:22", SshStore.normalizeEndpoint("[2001:DB8::1%en0]:22"))
        assertEquals("192.0.2.1:5900", SshStore.normalizeEndpoint("192.0.2.1:5900"))
        assertEquals("", SshStore.normalizeEndpoint("   "))
    }

    @Test fun storedHostKeysMatchAcrossDnsAliases() {
        val firstKey = SshHostKey("ssh-ed25519", byteArrayOf(4, 5, 6), "SHA256:first")
        val updatedKey = SshHostKey("ssh-ed25519", byteArrayOf(7, 8, 9), "SHA256:updated")
        SshStore(context).use { store ->
            store.saveHostKey("Mac.LOCAL.:22", firstKey)
            assertTrue(store.hostKey("Mac.LOCAL.:22")!!.blob.contentEquals(firstKey.blob))
            assertTrue(store.hostKey("mac.local:22")!!.blob.contentEquals(firstKey.blob))

            store.saveHostKey("mac.local:22", updatedKey)
            assertTrue(store.hostKey("mac.local:22")!!.blob.contentEquals(updatedKey.blob))
            assertTrue(store.hostKey("Mac.LOCAL.:22")!!.blob.contentEquals(updatedKey.blob))
            assertEquals(listOf("mac.local:22"), store.hosts().map { it.first })

            store.deleteHost("Mac.LOCAL.:22")
            assertNull(store.hostKey("mac.local:22"))
            assertTrue(store.hosts().isEmpty())
        }
    }

    @Test fun ipv6HostKeysMatchBracketedAndBareFormsAndDeleteBoth() {
        val key = SshHostKey("ssh-ed25519", byteArrayOf(10, 11), "SHA256:v6")
        SshStore(context).use { store ->
            store.saveHostKey("2001:DB8::1:22", key)

            assertTrue(store.hostKey("[2001:db8::1]:22")!!.blob.contentEquals(key.blob))
            assertTrue(store.hostKey("2001:DB8::1:22")!!.blob.contentEquals(key.blob))
            assertEquals(listOf("[2001:db8::1]:22"), store.hosts().map { it.first })

            store.deleteHost("2001:DB8::1:22")
            assertNull(store.hostKey("[2001:db8::1]:22"))
            assertTrue(store.hosts().isEmpty())
        }
    }
}
