// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette.desktop

import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.luiginette.ProminentFill

/** Translucent dark glass used by the control strip and the accessory bar. */
internal val Chrome = Color(0xCC1C1C20)
internal val Rim = BorderStroke(1.dp, Color.White.copy(alpha = 0.20f))

/** Mac key tones: control/editing keys, character keys and a latched modifier (launcher blue). */
internal val KeyControlFace = Color(0xFF474747)
internal val KeyCharacterFace = Color(0xFF6B6B6B)
internal val KeyActiveFace = ProminentFill

internal val StripDividerInk = Color.White.copy(alpha = 0.25f)

/** The opaque input deck surface behind the Mac keyboard. */
internal val DeckSurface = Color(0xFF1C1C1E)
