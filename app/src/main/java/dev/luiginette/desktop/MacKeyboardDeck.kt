// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.luiginette.R
import dev.luiginette.interaction.Latch
import dev.luiginette.interaction.MacKeyboardLayout

private val DeckKeyFace = Color(0xFF42444B)
private val DeckHighlight = Color(0xFFC5DAFF)

/** Compact in-session Mac keyboard deck with modifier latches, function row, and arrow keys. */
@Composable
internal fun MacKeyboardDeck(input: DesktopInput, close: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(Chrome)
            .windowInsetsPadding(WindowInsets.systemGestures)
            .padding(horizontal = 4.dp, vertical = 4.dp)
            .testTag("mac-keyboard-deck"),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.desk_mac_deck),
                color = Color.White.copy(alpha = 0.72f),
                fontSize = 12.sp,
                modifier = Modifier.weight(1f).padding(start = 6.dp),
            )
            IconButton(
                onClick = close,
                modifier = Modifier.height(28.dp).testTag("hide-mac-deck").semantics {
                    contentDescription = "Hide Mac keyboard"
                },
            ) { Icon(Icons.Default.KeyboardArrowDown, null, tint = Color.White) }
        }
        for (row in MacKeyboardLayout.rows) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                val rowHeight = (36f * row.heightFactor).dp
                for (key in row.keys) {
                    val latch = (key.action as? MacKeyboardLayout.KeyAction.Modifier)?.let {
                        input.modifiers[it.auxiliary] ?: Latch.Off
                    }
                    val active = latch == Latch.Once || latch == Latch.Locked
                    val shiftActive = (input.modifiers[dev.luiginette.interaction.Auxiliary.Shift] ?: Latch.Off) != Latch.Off
                    val displayLabel = if (shiftActive && key.label.length == 1 && key.label[0] in 'a'..'z') {
                        key.label.uppercase()
                    } else key.label
                    Box(
                        Modifier
                            .weight(key.weight)
                            .height(rowHeight)
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (active) DeckHighlight else DeckKeyFace)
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
                            displayLabel,
                            color = if (active) Color.Black else Color.White,
                            fontSize = if (displayLabel.length > 2) 10.sp else 13.sp,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}
