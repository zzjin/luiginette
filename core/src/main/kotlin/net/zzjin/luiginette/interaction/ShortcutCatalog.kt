// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's ShortcutCatalog (titles are localized in the app layer
// by id prefix; here only ids, the printed chord, and the keysyms travel).

package net.zzjin.luiginette.interaction

/** A named key combination sent with one tap. [strokes] are chords of X11 keysyms, held together. */
data class Shortcut(
    val id: String,
    val category: String,
    /** The chord as Mac menus print it, for example "⌃⌘Q". */
    val symbols: String,
    val strokes: List<List<Int>>,
)

object ShortcutCatalog {
    private const val CMD = Keys.Command
    private const val CTRL = Keys.Control
    private const val OPT = Keys.Option
    private const val SHIFT = Keys.Shift

    private fun s(id: String, category: String, symbols: String, vararg keys: Int) =
        Shortcut(id, category, symbols, listOf(keys.toList()))

    val all: List<Shortcut> = listOf(
        s("system.spotlight", "system", "⌘Space", CMD, 0x20),
        s("system.appSwitcher", "system", "⌘⇥", CMD, Keys.Tab),
        s("system.missionControl", "system", "⌃↑", CTRL, Keys.Up),
        s("system.appWindows", "system", "⌃↓", CTRL, Keys.Down),
        s("system.spaceLeft", "system", "⌃←", CTRL, Keys.Left),
        s("system.spaceRight", "system", "⌃→", CTRL, Keys.Right),
        s("system.forceQuit", "system", "⌥⌘⎋", OPT, CMD, Keys.Escape),
        s("system.lockScreen", "system", "⌃⌘Q", CTRL, CMD, 'q'.code),
        s("system.logOut", "system", "⇧⌘Q", SHIFT, CMD, 'q'.code),
        s("system.toggleDock", "system", "⌥⌘D", OPT, CMD, 'd'.code),
        s("system.characterViewer", "system", "⌃⌘Space", CTRL, CMD, 0x20),
        s("windows.close", "windows", "⌘W", CMD, 'w'.code),
        s("windows.minimise", "windows", "⌘M", CMD, 'm'.code),
        s("windows.hide", "windows", "⌘H", CMD, 'h'.code),
        s("windows.quit", "windows", "⌘Q", CMD, 'q'.code),
        s("windows.new", "windows", "⌘N", CMD, 'n'.code),
        s("windows.newTab", "windows", "⌘T", CMD, 't'.code),
        s("windows.cycle", "windows", "⌘`", CMD, 0x60),
        s("windows.fullScreen", "windows", "⌃⌘F", CTRL, CMD, 'f'.code),
        s("windows.settings", "windows", "⌘,", CMD, ','.code),
        s("editing.copy", "editing", "⌘C", CMD, 'c'.code),
        s("editing.cut", "editing", "⌘X", CMD, 'x'.code),
        s("editing.paste", "editing", "⌘V", CMD, 'v'.code),
        s("editing.undo", "editing", "⌘Z", CMD, 'z'.code),
        s("editing.redo", "editing", "⇧⌘Z", SHIFT, CMD, 'z'.code),
        s("editing.selectAll", "editing", "⌘A", CMD, 'a'.code),
        s("editing.find", "editing", "⌘F", CMD, 'f'.code),
        s("editing.save", "editing", "⌘S", CMD, 's'.code),
        s("screenshots.screen", "screenshots", "⇧⌘3", SHIFT, CMD, '3'.code),
        s("screenshots.selection", "screenshots", "⇧⌘4", SHIFT, CMD, '4'.code),
        s("screenshots.toolbar", "screenshots", "⇧⌘5", SHIFT, CMD, '5'.code),
    )

    fun byId(id: String): Shortcut? = all.firstOrNull { it.id == id }
    fun inCategory(category: String): List<Shortcut> = all.filter { it.category == category }
    val categories: List<String> = listOf("system", "windows", "editing", "screenshots")

    /** How long a shortcut holds its keys so the Mac sees live modifiers. */
    const val HOLD_MS = 75L
}
