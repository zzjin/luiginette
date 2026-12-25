// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.luiginette.DeckShape
import dev.luiginette.R
import dev.luiginette.bottomOverlaySafeInsets
import dev.luiginette.interaction.Auxiliary
import dev.luiginette.interaction.Keyboard
import dev.luiginette.interaction.Latch
import dev.luiginette.interaction.MacKeyboardLayout
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Compact in-session Mac keyboard deck; wide windows show typing and control keys side by side. */
@Composable
internal fun MacKeyboardDeck(input: DesktopInput, close: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("mac-keyboard-deck"),
        shape = DeckShape,
        color = Chrome,
        contentColor = Color.White,
        border = Rim,
    ) {
        BoxWithConstraints(
            Modifier.fillMaxWidth().windowInsetsPadding(bottomOverlaySafeInsets())
                .padding(horizontal = 8.dp, vertical = 6.dp),
        ) {
            val wide = maxWidth >= 600.dp
            val rows = MacKeyboardLayout.rows
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Box(
                    Modifier.align(Alignment.CenterHorizontally).padding(top = 2.dp).size(36.dp, 4.dp)
                        .background(Color.White.copy(alpha = 0.22f), CircleShape),
                )
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.desk_mac_deck), Modifier.weight(1f).padding(start = 6.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.72f),
                    )
                    IconButton(onClick = close, modifier = Modifier.testTag("hide-mac-deck").semantics {
                        contentDescription = "Hide Mac keyboard"
                    }) { Icon(Icons.Default.KeyboardArrowDown, null, tint = Color.White) }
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
            val pressId = remember(key.id) { 0x10000 or (key.id.hashCode() and 0xffff) }
            var pressed by remember(key.id) { mutableStateOf(false) }
            val currentInput by rememberUpdatedState(input)
            val currentAction by rememberUpdatedState(key.action)
            DisposableEffect(key.id) {
                onDispose {
                    if (currentInput.keyboard.onScreenUp(pressId)) currentInput.publish()
                }
            }
            val accent = MaterialTheme.colorScheme.primary
            val activeInk = MaterialTheme.colorScheme.onPrimary
            Box(
                Modifier.weight(key.weight).height(rowHeight).clip(MaterialTheme.shapes.extraSmall)
                    .background(
                        androidx.compose.ui.graphics.Brush.verticalGradient(
                            when {
                                active -> listOf(accent, accent.copy(alpha = 0.88f))
                                pressed -> listOf(accent.copy(alpha = 0.85f), accent.copy(alpha = 0.68f))
                                character -> listOf(KeyCharacterFace, KeyCharacterFace.copy(alpha = 0.86f))
                                else -> listOf(KeyControlFace, KeyControlFace.copy(alpha = 0.86f))
                            },
                        ),
                    )
                    .testTag("deck-${key.id}")
                    .semantics {
                        role = Role.Button
                        onClick {
                            when (val action = currentAction) {
                                is MacKeyboardLayout.KeyAction.Modifier -> currentInput.modifier(action.auxiliary)
                                is MacKeyboardLayout.KeyAction.Symbol -> {
                                    currentInput.keyboard.stroke(action.keysym)
                                    currentInput.publish()
                                }
                            }
                            true
                        }
                    }
                    .pointerInput(key.id) {
                        coroutineScope {
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false)
                                when (val action = currentAction) {
                                    is MacKeyboardLayout.KeyAction.Modifier -> {
                                        pressed = true
                                        try {
                                            currentInput.modifier(action.auxiliary)
                                            waitForUpOrCancellation()
                                        } finally {
                                            pressed = false
                                        }
                                    }
                                    is MacKeyboardLayout.KeyAction.Symbol -> {
                                        pressed = true
                                        currentInput.keyboard.onScreenDown(pressId, action.keysym)
                                        currentInput.publish()
                                        val repeater = launch {
                                            delay(Keyboard.REPEAT_DELAY_MS)
                                            while (currentInput.keyboard.onScreenRepeat(pressId)) {
                                                delay(Keyboard.REPEAT_INTERVAL_MS)
                                            }
                                        }
                                        try {
                                            waitForUpOrCancellation()
                                        } finally {
                                            repeater.cancel()
                                            pressed = false
                                            if (currentInput.keyboard.onScreenUp(pressId)) {
                                                currentInput.publish()
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label, color = if (active) activeInk else Color.White,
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
                    Icon(Icons.Default.Lock, null, tint = activeInk,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 3.dp).size(8.dp))
                }
            }
        }
    }
}
