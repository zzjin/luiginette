// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's RemoteDesktopInteraction MacKeyboardLayout.

package net.zzjin.luiginette.interaction

/** Compact US ANSI Mac keyboard deck layout for sessions where a physical keyboard is absent. */
object MacKeyboardLayout {
    sealed interface KeyAction {
        data class Symbol(val keysym: Int) : KeyAction
        data class Modifier(val auxiliary: Auxiliary) : KeyAction
    }

    data class Key(
        val id: String,
        val label: String,
        val action: KeyAction,
        val weight: Float = 1f,
    )

    data class Row(val id: Int, val keys: List<Key>, val heightFactor: Float = 1f)

    private fun sym(label: String, keysym: Int, weight: Float = 1f, id: String = label) =
        Key(id, label, KeyAction.Symbol(keysym), weight)

    private fun char(label: String, weight: Float = 1f) =
        Key(label, label, KeyAction.Symbol(label.first().code), weight)

    private fun mod(label: String, aux: Auxiliary, weight: Float = 1.25f) =
        Key("mod-${aux.name.lowercase()}", label, KeyAction.Modifier(aux), weight)

    val rows: List<Row> = listOf(
        Row(
            0,
            buildList {
                add(sym("esc", Keys.Escape, 1.2f, "esc"))
                for (n in 1..12) add(sym("F$n", Keys.F1 + n - 1, 0.9f, "f$n"))
            },
            heightFactor = 0.78f,
        ),
        Row(
            1,
            listOf(
                char("`"), char("1"), char("2"), char("3"), char("4"), char("5"),
                char("6"), char("7"), char("8"), char("9"), char("0"), char("-"), char("="),
                sym("⌫", Keys.Backspace, 1.5f, "backspace"),
            ),
        ),
        Row(
            2,
            listOf(
                sym("⇥", Keys.Tab, 1.5f, "tab"),
                char("q"), char("w"), char("e"), char("r"), char("t"),
                char("y"), char("u"), char("i"), char("o"), char("p"),
                char("["), char("]"), char("\\"),
            ),
        ),
        Row(
            3,
            listOf(
                sym("⇪", Keys.CapsLock, 1.75f, "capslock"),
                char("a"), char("s"), char("d"), char("f"), char("g"),
                char("h"), char("j"), char("k"), char("l"), char(";"), char("'"),
                sym("↩", Keys.Return, 1.75f, "return"),
            ),
        ),
        Row(
            4,
            listOf(
                mod("⇧", Auxiliary.Shift, 2.25f),
                char("z"), char("x"), char("c"), char("v"), char("b"), char("n"), char("m"),
                char(","), char("."), char("/"),
                sym("↑", Keys.Up, 1f, "up"),
                sym("⌦", Keys.Delete, 1.25f, "delete"),
            ),
        ),
        Row(
            5,
            listOf(
                mod("fn", Auxiliary.Function, 1.0f),
                mod("⌃", Auxiliary.Control, 1.1f),
                mod("⌥", Auxiliary.Option, 1.1f),
                mod("⌘", Auxiliary.Command, 1.3f),
                sym(" ", ' '.code, 4.5f, "space"),
                sym("←", Keys.Left, 1f, "left"),
                sym("↓", Keys.Down, 1f, "down"),
                sym("→", Keys.Right, 1f, "right"),
            ),
        ),
    )
}
