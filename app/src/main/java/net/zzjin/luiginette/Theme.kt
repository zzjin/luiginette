// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButtonColors
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Shapes
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Unified corner tokens shared by cards, dialogs, fields, menus and inline surfaces. */
internal val InsetShape = RoundedCornerShape(16.dp)
internal val CardShape = RoundedCornerShape(22.dp)
internal val CardShapeLarge = RoundedCornerShape(28.dp)
internal val MenuShape = RoundedCornerShape(18.dp)
internal val SheetShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
internal val CardTopShape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)
internal val DeckShape = CardTopShape

/** Complete shape scale exposed through [MaterialTheme.shapes] so native Material controls match our shells. */
internal fun luiginetteShapes() = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = InsetShape,
    large = CardShape,
    extraLarge = CardShapeLarge,
)

/** Launcher blue used for filled actions, selected controls and latched keys in each theme. */
internal val ProminentFillLight = Color(0xFF1753C8)
internal val ProminentFillDark = Color(0xFF3B7BF6)
internal val OnProminent = Color.White

/** Soft grouped surfaces: quiet canvas, luminous cards and hairline separators. */
internal val GroupedLight = Color(0xFFF2F2F7)
internal val GroupedDark = Color(0xFF0B0B0D)
internal val CardLight = Color(0xFFFFFFFF)
internal val CardDark = Color(0xFF1C1C1E)
internal val InsetLight = Color(0xFFECECF2)
internal val InsetDark = Color(0xFF2C2C30)
internal val HairlineLight = Color(0x16000000)
internal val HairlineDark = Color(0x24FFFFFF)
internal val TrackLight = Color(0xFFE6E6EC)
internal val TrackDark = Color(0xFF3A3A3E)

/** One compact, calm type scale shared by library, dialogs, settings, files and session controls. */
internal fun luiginetteTypography() = Typography(
    headlineMedium = TextStyle(fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
    headlineSmall = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp),
    titleLarge = TextStyle(fontSize = 21.sp, lineHeight = 27.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.15).sp),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 23.sp, fontWeight = FontWeight.Normal),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Normal),
    bodySmall = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Normal),
    labelLarge = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium),
)

/** System-like grouped neutrals with the launcher blue accent instead of Material's purple baseline. */
internal fun luiginetteLightColors() = lightColorScheme(
    primary = ProminentFillLight, onPrimary = OnProminent,
    primaryContainer = Color(0xFFDCE6FF), onPrimaryContainer = Color(0xFF08245F),
    secondary = Color(0xFF5F636D), onSecondary = Color.White,
    secondaryContainer = Color(0xFFE7E9F0), onSecondaryContainer = Color(0xFF1C1C1E),
    background = GroupedLight, onBackground = Color(0xFF141416),
    surface = GroupedLight, onSurface = Color(0xFF141416),
    surfaceVariant = InsetLight, onSurfaceVariant = Color(0xFF6B6B73),
    outline = Color(0xFFC7C7CF), outlineVariant = Color(0xFFE3E3EA),
    error = Color(0xFFD70015), onError = Color.White,
    errorContainer = Color(0xFFFFE4E3), onErrorContainer = Color(0xFF5C0A0A),
    surfaceContainerLowest = CardLight, surfaceContainerLow = Color(0xFFF7F7FA),
    surfaceContainer = Color(0xFFEFEFF4), surfaceContainerHigh = CardLight,
    surfaceContainerHighest = Color(0xFFE9E9EF),
    surfaceBright = CardLight, surfaceDim = GroupedLight,
    inverseSurface = Color(0xFF2A2A2E), inverseOnSurface = Color(0xFFF5F5F7),
)

internal fun luiginetteDarkColors() = darkColorScheme(
    primary = ProminentFillDark, onPrimary = OnProminent,
    primaryContainer = Color(0xFF1D3A6E), onPrimaryContainer = Color(0xFFD9E5FF),
    secondary = Color(0xFF98989F), onSecondary = Color(0xFF1C1C1E),
    secondaryContainer = Color(0xFF2C2C30), onSecondaryContainer = Color(0xFFE5E5EA),
    background = GroupedDark, onBackground = Color(0xFFF5F5F7),
    surface = GroupedDark, onSurface = Color(0xFFF5F5F7),
    surfaceVariant = CardDark, onSurfaceVariant = Color(0xFF98989F),
    outline = Color(0xFF4A4A50), outlineVariant = Color(0xFF303036),
    error = Color(0xFFFF453A), onError = OnProminent,
    errorContainer = Color(0xFF4E1215), onErrorContainer = Color(0xFFFFDAD6),
    surfaceContainerLowest = Color(0xFF101013), surfaceContainerLow = Color(0xFF151518),
    surfaceContainer = CardDark, surfaceContainerHigh = Color(0xFF242428),
    surfaceContainerHighest = Color(0xFF2E2E33),
    surfaceBright = Color(0xFF2A2A2E), surfaceDim = GroupedDark,
    inverseSurface = Color(0xFFF5F5F7), inverseOnSurface = Color(0xFF1C1C1E),
)

/** App-wide theme entry; follows the system unless the caller pins [darkTheme]. */
@Composable
internal fun LuiginetteTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) luiginetteDarkColors() else luiginetteLightColors(),
        typography = luiginetteTypography(),
        shapes = luiginetteShapes(),
        content = content,
    )
}

/** Session theme entry: the remote session and all of its modal layers are always dark. */
@Composable
internal fun LuiginetteSessionTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = luiginetteDarkColors(),
        typography = luiginetteTypography(),
        shapes = luiginetteShapes(),
        content = content,
    )
}

@Composable
internal fun prominentButtonColors(): ButtonColors = ButtonDefaults.buttonColors(
    containerColor = MaterialTheme.colorScheme.primary,
    contentColor = MaterialTheme.colorScheme.onPrimary,
    disabledContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.32f),
    disabledContentColor = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.78f),
)

/** Soft capsule switches shared by the library settings and the computer editor. */
@Composable
internal fun luiginetteSwitchColors(): SwitchColors = SwitchDefaults.colors(
    checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
    checkedTrackColor = MaterialTheme.colorScheme.primary,
    checkedBorderColor = Color.Transparent,
    uncheckedThumbColor = Color.White,
    uncheckedTrackColor = if (isDarkColors()) TrackDark else TrackLight,
    uncheckedBorderColor = Color.Transparent,
    disabledUncheckedTrackColor = if (isDarkColors()) TrackDark.copy(alpha = 0.5f) else TrackLight.copy(alpha = 0.6f),
    disabledCheckedTrackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f),
)

/** Radio buttons share the theme accent in the editor and both SSH key pickers. */
@Composable
internal fun luiginetteRadioButtonColors(): RadioButtonColors = RadioButtonDefaults.colors(
    selectedColor = MaterialTheme.colorScheme.primary,
    unselectedColor = MaterialTheme.colorScheme.onSurfaceVariant,
    disabledSelectedColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.38f),
    disabledUnselectedColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
)

@Composable
internal fun luiginetteSliderColors(): SliderColors = SliderDefaults.colors(
    thumbColor = MaterialTheme.colorScheme.primary,
    activeTrackColor = MaterialTheme.colorScheme.primary,
    inactiveTrackColor = trackColor(),
    disabledThumbColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.38f),
    disabledActiveTrackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.38f),
)
