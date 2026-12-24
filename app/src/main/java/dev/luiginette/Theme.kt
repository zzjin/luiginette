// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette

import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Launcher blue used for filled actions, selected controls and latched keys in both themes. */
internal val ProminentFill = Color(0xFF1753C8)
internal val OnProminent = Color.White

/** One compact type scale shared by library, dialogs, settings, files and session controls. */
internal fun luiginetteTypography() = Typography(
    headlineMedium = TextStyle(fontSize = 28.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold),
    headlineSmall = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold),
    titleLarge = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.Normal),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Normal),
    bodySmall = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Normal),
    labelLarge = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium),
)

/** System-like neutral surfaces with the launcher blue accent instead of Material's purple baseline. */
internal fun luiginetteLightColors() = lightColorScheme(
    primary = ProminentFill, onPrimary = OnProminent,
    primaryContainer = Color(0xFFD8E2FF), onPrimaryContainer = Color(0xFF001A41),
    secondary = Color(0xFF5F5F66), onSecondary = Color.White,
    secondaryContainer = Color(0xFFE6E6EB), onSecondaryContainer = Color(0xFF1C1C1E),
    background = Color.White, onBackground = Color.Black,
    surface = Color.White, onSurface = Color.Black,
    surfaceVariant = Color(0xFFF2F2F7), onSurfaceVariant = Color(0xFF5F5F66),
    outline = Color(0xFFC6C6C8), outlineVariant = Color(0xFFD8D8DC),
    error = Color(0xFFD70015), onError = Color.White,
    errorContainer = Color(0xFFFFDAD6), onErrorContainer = Color(0xFF410002),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF9F9FB),
    surfaceContainer = Color(0xFFF2F2F7), surfaceContainerHigh = Color(0xFFECECF0),
    surfaceContainerHighest = Color(0xFFE6E6EA),
)

internal fun luiginetteDarkColors() = darkColorScheme(
    primary = Color(0xFF8AB4F8), onPrimary = Color(0xFF0A2A5E),
    primaryContainer = Color(0xFF17325F), onPrimaryContainer = Color(0xFFD6E3FF),
    secondary = Color(0xFF98989F), onSecondary = Color(0xFF1C1C1E),
    secondaryContainer = Color(0xFF2C2C2E), onSecondaryContainer = Color(0xFFE5E5EA),
    background = Color.Black, onBackground = Color.White,
    surface = Color.Black, onSurface = Color.White,
    surfaceVariant = Color(0xFF1C1C1E), onSurfaceVariant = Color(0xFF98989F),
    outline = Color(0xFF545458), outlineVariant = Color(0xFF38383A),
    error = Color(0xFFFF453A), onError = Color(0xFF410002),
    errorContainer = Color(0xFF93000A), onErrorContainer = Color(0xFFFFDAD6),
    surfaceContainerLowest = Color.Black, surfaceContainerLow = Color(0xFF111113),
    surfaceContainer = Color(0xFF1C1C1E), surfaceContainerHigh = Color(0xFF2C2C2E),
    surfaceContainerHighest = Color(0xFF3A3A3C),
)

@Composable
internal fun prominentButtonColors(): ButtonColors = ButtonDefaults.buttonColors(
    containerColor = ProminentFill, contentColor = OnProminent,
    disabledContainerColor = ProminentFill.copy(alpha = 0.38f),
    disabledContentColor = OnProminent.copy(alpha = 0.8f),
)
