// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CredentialRouteTest {
    private fun saved(
        host: String = "studio-mac.local",
        port: Int = 5900,
        tunnelEnabled: Boolean = true,
        tunnelHost: String = "",
        tunnelPort: Int = 22,
        protection: SecretProtection = SecretProtection.KEYSTORE,
    ) = SavedComputer(
        Computer(
            name = "Studio",
            host = host,
            port = port,
            protection = protection,
            passwordCipher = "desktop-cipher",
            tunnelEnabled = tunnelEnabled,
            tunnelHost = tunnelHost,
            tunnelPort = tunnelPort,
            tunnelPasswordCipher = "ssh-cipher",
        ),
    )

    private fun Draft.ciphers(encryptions: MutableList<String> = mutableListOf()): Pair<String?, String?> {
        val prepared = requireNotNull(result())
        return credentialCiphers(prepared.computer) { password, biometric ->
            val text = String(password)
            encryptions += text
            "enc:$text:${if (biometric) "bio" else "key"}"
        }
    }

    @Test fun theTunnelServerDefaultsToTheComputerAndIgnoresHostCase() {
        val implicit = Computer(host = "Studio-Mac.local")
        assertTrue(implicit.tunnelServerIsComputer)
        assertEquals("localhost", implicit.hostFromServer)

        val explicit = implicit.copy(tunnelHost = "studio-mac.LOCAL")
        assertTrue(explicit.tunnelServerIsComputer)
        assertEquals("localhost", explicit.hostFromServer)

        val padded = implicit.copy(tunnelHost = "  STUDIO-MAC.LOCAL  ")
        assertTrue(padded.tunnelServerIsComputer)
        assertEquals("localhost", padded.hostFromServer)

        val gateway = implicit.copy(tunnelHost = "gate.example.com")
        assertFalse(gateway.tunnelServerIsComputer)
        assertEquals("Studio-Mac.local", gateway.hostFromServer)
    }

    @Test fun invalidSshPortsAreNotSaved() {
        val base = saved()
        for (invalid in listOf("0", "65536", "abc", "22x", "-22", " 22")) {
            val draft = Draft(base, isNew = false, tunnelPort = invalid)
            assertFalse(invalid, draft.validTunnelPort)
            assertNull(invalid, draft.result())
        }
        assertEquals(22, Draft(base, isNew = false, tunnelPort = "").result()?.computer?.tunnelPort)
        assertEquals(2222, Draft(base, isNew = false, tunnelPort = "2222").result()?.computer?.tunnelPort)
    }

    @Test fun changingTheSshServerOrPortClearsBothSavedPasswords() {
        val base = saved()
        for (draft in listOf(
            Draft(base, isNew = false, tunnelHost = "gate.example.com"),
            Draft(base, isNew = false, tunnelPort = "2222"),
        )) {
            val encryptions = mutableListOf<String>()
            val (desktop, ssh) = draft.ciphers(encryptions)
            assertNull(desktop)
            assertNull(ssh)
            assertTrue(encryptions.isEmpty())
        }
    }

    @Test fun equivalentRoutesIgnoreHostCaseAndDefaultHosts() {
        val implicit = saved(host = "studio-mac.local", tunnelHost = "", tunnelPort = 22)
        val same = Draft(
            implicit, isNew = false, host = "STUDIO-MAC.local", tunnelHost = "Studio-Mac.LOCAL", tunnelPort = "",
        )
        assertEquals("desktop-cipher" to "ssh-cipher", same.ciphers())

        val explicit = saved(tunnelHost = "Studio-Mac.local", tunnelPort = 22)
        val defaulted = Draft(explicit, isNew = false, tunnelHost = "", tunnelPort = "22")
        assertEquals("desktop-cipher" to "ssh-cipher", defaulted.ciphers())
    }

    @Test fun theDesktopRouteThroughSshChangesWithTheTunnel() {
        val direct = saved(tunnelEnabled = false, tunnelHost = "gate.example.com", tunnelPort = 22)
        val movedTunnel = Draft(direct, isNew = false, tunnelHost = "other.example.com")
        val (desktop, ssh) = movedTunnel.ciphers()
        assertEquals("desktop-cipher", desktop)
        assertNull(ssh)

        val tunneled = saved(tunnelEnabled = true, tunnelHost = "gate.example.com", tunnelPort = 22)
        val changedTunnelPort = Draft(tunneled, isNew = false, tunnelPort = "2222")
        val (tunneledDesktop, tunneledSsh) = changedTunnelPort.ciphers()
        assertNull(tunneledDesktop)
        assertNull(tunneledSsh)

        val toggledTunnel = Draft(direct, isNew = false, tunnelEnabled = true)
        val (toggledDesktop, toggledSsh) = toggledTunnel.ciphers()
        assertNull(toggledDesktop)
        assertEquals("ssh-cipher", toggledSsh)
    }

    @Test fun changingTheComputerAddressClearsTheDefaultTunnelServerPasswordToo() {
        val defaultHost = saved(host = "studio-mac.local", tunnelHost = "")
        val (desktop, ssh) = Draft(defaultHost, isNew = false, host = "studio-mac.example.com").ciphers()
        assertNull(desktop)
        assertNull(ssh)

        val explicitTunnel = saved(tunnelHost = "gate.example.com")
        val (explicitDesktop, explicitSsh) =
            Draft(explicitTunnel, isNew = false, host = "studio-mac.example.com").ciphers()
        assertNull(explicitDesktop)
        assertEquals("ssh-cipher", explicitSsh)
    }

    @Test fun typedPasswordsReplaceClearedOrKeptOnes() {
        val base = saved()
        val changed = Draft(base, isNew = false, tunnelHost = "gate.example.com", password = "new-desktop")
        val (desktop, ssh) = changed.ciphers()
        assertEquals("enc:new-desktop:key", desktop)
        assertNull(ssh)

        val both = Draft(
            base, isNew = false, tunnelHost = "gate.example.com", password = "d", tunnelPassword = "s",
        )
        assertEquals("enc:d:key" to "enc:s:key", both.ciphers())

        val unchanged = Draft(base, isNew = false, password = "new-desktop")
        assertEquals("enc:new-desktop:key" to "ssh-cipher", unchanged.ciphers())
    }

    @Test fun provenSrpSurvivesSameTargetEditsAndResetsOnAddressChange() {
        val base = SavedComputer(
            Computer(name = "Studio", host = "studio-mac.local", port = 5900, provenSrp = true),
        )
        assertTrue(Draft(base, isNew = false, name = "Renamed").result()!!.computer.provenSrp)
        assertTrue(Draft(base, isNew = false, account = "dev").result()!!.computer.provenSrp)
        assertTrue(Draft(base, isNew = false, host = "studio-mac.local:5900").result()!!.computer.provenSrp)
        assertFalse(Draft(base, isNew = false, host = "192.0.2.20").result()!!.computer.provenSrp)
        assertFalse(Draft(base, isNew = false, port = "5901").result()!!.computer.provenSrp)
    }

    @Test fun changingProtectionClearsWithoutRetypingAndEncryptsNewOnes() {
        val base = saved()
        val cleared = Draft(base, isNew = false, protection = SecretProtection.BIOMETRIC)
        val (desktop, ssh) = cleared.ciphers()
        assertNull(desktop)
        assertNull(ssh)

        val retyped = Draft(
            base, isNew = false, protection = SecretProtection.BIOMETRIC,
            password = "d", tunnelPassword = "s",
        )
        assertEquals("enc:d:bio" to "enc:s:bio", retyped.ciphers())

        val none = Draft(base, isNew = false, protection = SecretProtection.NONE, password = "d", tunnelPassword = "s")
        assertEquals(null to null, none.ciphers())
    }
}
