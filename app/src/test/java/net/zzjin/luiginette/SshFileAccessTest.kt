// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette

import net.zzjin.luiginette.library.Computer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SshFileAccessTest {
    @Test fun fileLoginNeverBorrowsJumpHostCredentials() {
        val target = Computer(
            host = "192.0.2.1", tunnelHost = "192.0.2.2", tunnelPort = 2222,
            tunnelUsername = "jump", tunnelPasswordCipher = "stored", tunnelKeyName = "jump-key",
        ).fileTarget("dev")
        assertEquals("192.0.2.1", target.tunnelServerHost)
        assertEquals(22, target.tunnelPort)
        assertEquals("dev", target.tunnelAccount)
        assertNull(target.tunnelPasswordCipher)
        assertNull(target.tunnelKeyName)
    }

    @Test fun fileLoginKeepsCustomSettingsOnlyForTheSameHost() {
        val target = Computer(
            host = "desktop.example", tunnelHost = "Desktop.EXAMPLE", tunnelPort = 2222,
            tunnelUsername = "dev", tunnelPasswordCipher = "stored", tunnelKeyName = "key",
        ).fileTarget("other")
        assertEquals("desktop.example", target.tunnelServerHost)
        assertEquals(2222, target.tunnelPort)
        assertEquals("dev", target.tunnelAccount)
        assertEquals("stored", target.tunnelPasswordCipher)
        assertEquals("key", target.tunnelKeyName)
    }
}
