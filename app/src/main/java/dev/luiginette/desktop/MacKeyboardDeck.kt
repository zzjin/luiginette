// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.luiginette.OnProminent
import dev.luiginette.ProminentFill
import dev.luiginette.R
import dev.luiginette.interaction.Auxiliary
import dev.luiginette.interaction.Latch
import dev.luiginette.interaction.MacKeyboardLayout

/** Compact in-session Mac keyboard deck; wide windows show typing and control keys side by side. */
@Composable
internal fun MacKeyboardDeck(input: DesktopInput, close: () -> Unit) {
    BoxWithConstraints(
        Modifier.fillMaxWidth().background(DeckSurface)
            .windowInsetsPadding(WindowInsets.systemGestures)
            .padding(horizontal = 6.dp, vertical = 6.dp).testTag("mac-keyboard-deck"),
    ) {
        val wide = maxWidth >= 600.dp
        val rows = MacKeyboardLayout.rows
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.desk_mac_deck), Modifier.weight(1f).padding(start = 6.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                IconButton(onClick = close, modifier = Modifier.testTag("hide-mac-deck").semantics {
                    contentDescription = "Hide Mac keyboard"
                }) { Icon(Icons.Default.KeyboardArrowDown, null, tint = MaterialTheme.colorScheme.onSurface) }
            }
            if (wide) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        for (row in rows.filter { it.id in 1..4 }) DeckRow(row, input, 33f)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        for (row in rows.filter { it.id == 0 || it.id == 5 }) DeckRow(row, input, 33f)
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (row in rows) DeckRow(row, input, 36f)
                }
            }
        }
    }
}

@Composable
private fun DeckRow(row: MacKeyboardLayout.Row, input: DesktopInput, baseHeight: Float) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        val rowHeight = (baseHeight * row.heightFactor).dp
        for (key in row.keys) {
            val latch = (key.action as? MacKeyboardLayout.KeyAction.Modifier)?.let {
                input.modifiers[it.auxiliary] ?: Latch.Off
            }
            val active = latch == Latch.Once || latch == Latch.Locked
            val shiftActive = (input.modifiers[Auxiliary.Shift] ?: Latch.Off) != Latch.Off
            val label = if (shiftActive && key.label.length == 1 && key.label[0] in 'a'..'z') {
                key.label.uppercase()
            } else key.label
            val character = (key.action as? MacKeyboardLayout.KeyAction.Symbol)?.keysym in 0x21..0x7E
            Box(
                Modifier.weight(key.weight).height(rowHeight).clip(RoundedCornerShape(6.dp))
                    .background(when {
                        active -> ProminentFill
                        character -> KeyCharacterFace
                        else -> KeyControlFace
                    })
                    .testTag("deck-${key.id}")
                    .clickable(role = Role.Button) {
                        when (val action = key.action) {
                            is MacKeyboardLayout.KeyAction.Modifier -> input.modifier(action.auxiliary)
                            is MacKeyboardLayout.KeyAction.Symbol -> {
                                input.keyboard.stroke(action.keysym)
                                input.publish()
                            }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label, color = if (active) OnProminent else Color.White,
                    fontSize = when {
                        character -> 16.sp
                        label.length == 1 -> 15.sp
                        label.length <= 2 -> 12.sp
                        else -> 10.sp
                    },
                    fontWeight = if (character) FontWeight.Normal else FontWeight.Medium,
                    maxLines = 1,
                )
                if (latch == Latch.Locked) {
                    Icon(Icons.Default.Lock, null, tint = OnProminent,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 3.dp).size(8.dp))
                }
            }
        }
    }
}
