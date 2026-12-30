// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package net.zzjin.luiginette.session

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CurtainTest {
    /** The same vectors as the reference's CurtainTests. */
    @Test fun raiseAndLowerWireMessages() {
        // Raise with note "Hi": type 0x0c, pad, visible=0, note length 2, "Hi".
        assertArrayEquals(
            byteArrayOf(0x0c, 0, 0, 0, 0, 2, 0x48, 0x69),
            Curtain.message(curtained = true, note = "Hi"),
        )
        // Lowering sends visible=1 and no note, whatever the caller passes.
        assertArrayEquals(
            byteArrayOf(0x0c, 0, 0, 1, 0, 0),
            Curtain.message(curtained = false, note = "ignored"),
        )
    }

    @Test fun theNoteIsClampedTo512BytesOnGraphemeBoundaries() {
        // 200 hiragana "あ" are 600 bytes; 170 fit (510 bytes), never half a character.
        assertEquals(510, Curtain.clampedNoteBytes("あ".repeat(200)).size)
        // A flag emoji is one grapheme cluster of 8 UTF-8 bytes: 64 fit exactly.
        assertEquals(512, Curtain.clampedNoteBytes("🇯🇵".repeat(100)).size)
        assertEquals(0, Curtain.clampedNoteBytes("").size)
    }

    @Test fun curtainStateFollowsLayoutFlags() {
        // Vectors from the reference's CurtainTests: 0x4 console, 0x6 available, 0x3 curtained.
        assertEquals(Curtain.State.UNAVAILABLE, Curtain.state(0x4))
        assertEquals(Curtain.State.AVAILABLE, Curtain.state(0x6))
        assertEquals(Curtain.State.CURTAINED, Curtain.state(0x3))
        assertEquals(Curtain.State.UNAVAILABLE, Curtain.state(0xc))
        assertEquals(Curtain.State.UNAVAILABLE, Curtain.state(0x5))
    }

    @Test fun unavailableReasonsFollowReferencePriority() {
        assertEquals(
            Curtain.UnavailableReason.REQUIRES_STANDARD,
            Curtain.unavailableReason(0x6, readOnly = false, highPerformance = true),
        )
        assertEquals(
            Curtain.UnavailableReason.NOT_PERMITTED,
            Curtain.unavailableReason(0x6, readOnly = true, highPerformance = false),
        )
        assertEquals(
            Curtain.UnavailableReason.NONE,
            Curtain.unavailableReason(0x6, readOnly = false, highPerformance = false),
        )
        assertEquals(
            Curtain.UnavailableReason.REMOTE_SCREEN_LOCKED,
            Curtain.unavailableReason(Curtain.FLAG_LOCK_SCREEN or Curtain.FLAG_ON_CONSOLE, false, false),
        )
        assertEquals(
            Curtain.UnavailableReason.REMOTE_SCREEN_LOCKED,
            Curtain.unavailableReason(Curtain.FLAG_LOGIN_WINDOW or Curtain.FLAG_ON_CONSOLE, false, false),
        )
        assertEquals(
            Curtain.UnavailableReason.REMOTE_MANAGEMENT_OFF,
            Curtain.unavailableReason(Curtain.FLAG_ON_CONSOLE, false, false),
        )
        assertEquals(
            Curtain.UnavailableReason.NOT_ON_CONSOLE,
            Curtain.unavailableReason(0, false, false),
        )
    }

    @Test fun localObserveModeDoesNotLookLikeServerReadOnly() {
        assertEquals(
            Curtain.UnavailableReason.NONE,
            Curtain.unavailableReason(
                flags = 0x6,
                serverReadOnly = false,
                localObserveMode = true,
                highPerformance = false,
            ),
        )
        assertEquals(
            Curtain.UnavailableReason.NOT_PERMITTED,
            Curtain.unavailableReason(
                flags = 0x6,
                serverReadOnly = true,
                localObserveMode = true,
                highPerformance = false,
            ),
        )
        assertEquals(
            Curtain.UnavailableReason.REQUIRES_STANDARD,
            Curtain.unavailableReason(
                flags = 0x6,
                serverReadOnly = false,
                localObserveMode = true,
                highPerformance = true,
            ),
        )
    }

    @Test fun controlModeWireValues() {
        assertArrayEquals(byteArrayOf(0x0a, 0, 0, 0), ControlMode.OBSERVE.message())
        assertArrayEquals(byteArrayOf(0x0a, 0, 0, 1), ControlMode.CONTROL.message())
        assertArrayEquals(byteArrayOf(0x0a, 0, 0, 2), ControlMode.EXCLUSIVE.message())
    }

    @Test fun shortcutCatalogKeepsTheReferenceIDs() {
        val ids = net.zzjin.luiginette.interaction.ShortcutCatalog.all.map { it.id }
        val expected = listOf(
            "system.spotlight", "system.appSwitcher", "system.missionControl", "system.appWindows",
            "system.spaceLeft", "system.spaceRight", "system.forceQuit", "system.lockScreen",
            "system.logOut", "system.toggleDock", "system.characterViewer",
            "windows.close", "windows.minimise", "windows.hide", "windows.quit", "windows.new",
            "windows.newTab", "windows.cycle", "windows.fullScreen", "windows.settings",
            "editing.copy", "editing.cut", "editing.paste", "editing.undo", "editing.redo",
            "editing.selectAll", "editing.find", "editing.save",
            "screenshots.screen", "screenshots.selection", "screenshots.toolbar",
        )
        assertEquals(expected, ids)
        val catalog = net.zzjin.luiginette.interaction.ShortcutCatalog
        assertEquals(
            mapOf(
                "system.appSwitcher" to "⌘⇥",
                "system.forceQuit" to "⌥⌘⎋",
                "windows.cycle" to "⌘`",
                "editing.redo" to "⇧⌘Z",
                "screenshots.selection" to "⇧⌘4",
            ),
            catalog.all.filter { it.id in setOf(
                "system.appSwitcher", "system.forceQuit", "windows.cycle", "editing.redo", "screenshots.selection",
            ) }.associate { it.id to it.symbols },
        )
        assertEquals(listOf("system", "windows", "editing", "screenshots"), catalog.categories)
        assertEquals(listOf(11, 9, 8, 3), catalog.categories.map { catalog.inCategory(it).size })
        assertEquals(75L, catalog.HOLD_MS)
        // Every chord is a non-empty press of the key with its modifiers.
        assertTrue(catalog.all.all { it.strokes.single().size > 1 })
    }
}
