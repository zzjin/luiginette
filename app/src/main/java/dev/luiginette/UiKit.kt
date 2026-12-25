// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal val CardShape = RoundedCornerShape(22.dp)
internal val CardShapeLarge = RoundedCornerShape(28.dp)
internal val InsetShape = RoundedCornerShape(16.dp)
internal val ControlShape = RoundedCornerShape(14.dp)

/** True when the active Material theme is the session's dark palette. */
@Composable
internal fun isDarkColors(): Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f

/** Luminous card face on top of the quiet grouped canvas. */
@Composable
internal fun cardColor(): Color = if (isDarkColors()) CardDark else CardLight

@Composable
internal fun groupedColor(): Color = if (isDarkColors()) GroupedDark else GroupedLight

@Composable
internal fun insetColor(): Color = if (isDarkColors()) InsetDark else InsetLight

@Composable
internal fun hairlineColor(): Color = if (isDarkColors()) HairlineDark else HairlineLight

@Composable
internal fun trackColor(): Color = if (isDarkColors()) TrackDark else TrackLight

/** Circular, soft-elevated toolbar button that keeps a full 48dp touch target. */
@Composable
internal fun SoftIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    containerColor: Color = cardColor(),
    content: @Composable () -> Unit,
) {
    val shape = CircleShape
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.size(48.dp).shadow(
            elevation = if (isDarkColors()) 0.dp else 3.dp,
            shape = shape,
            clip = false,
            ambientColor = Color.Black.copy(alpha = 0.12f),
            spotColor = Color.Black.copy(alpha = 0.12f),
        ),
        shape = shape,
        color = containerColor,
        contentColor = contentColor,
        border = BorderStroke(0.75.dp, hairlineColor()),
    ) {
        Box(contentAlignment = Alignment.Center) { content() }
    }
}

/** Grouped inset card with a hairline rim and a whisper of lift against the grouped background. */
@Composable
internal fun LuiginetteCard(
    modifier: Modifier = Modifier,
    shape: Shape = CardShape,
    color: Color = cardColor(),
    elevation: Dp = if (isDarkColors()) 0.dp else 3.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.then(
            if (elevation > 0.dp) Modifier.shadow(
                elevation = elevation,
                shape = shape,
                clip = false,
                ambientColor = Color.Black.copy(alpha = 0.10f),
                spotColor = Color.Black.copy(alpha = 0.10f),
            ) else Modifier,
        ),
        shape = shape,
        color = color,
        border = BorderStroke(0.75.dp, hairlineColor()),
    ) {
        Column(Modifier.fillMaxWidth(), content = content)
    }
}

/** Small uppercase-like caption above (or below) a grouped card. */
@Composable
internal fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier.semantics { heading() },
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun HairlineDivider(modifier: Modifier = Modifier, startIndent: Dp = 0.dp) {
    HorizontalDivider(
        modifier = modifier.padding(start = startIndent),
        thickness = 0.75.dp,
        color = hairlineColor(),
    )
}

/** Full-width primary capsule used for the main action of a screen or card. */
@Composable
internal fun PrimaryCapsule(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp),
        enabled = enabled,
        shape = CircleShape,
        colors = prominentButtonColors(),
        contentPadding = PaddingValues(horizontal = 22.dp, vertical = 10.dp),
        content = content,
    )
}

/** Softer secondary capsule for supporting actions. */
@Composable
internal fun TonalCapsule(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    FilledTonalButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp),
        enabled = enabled,
        shape = CircleShape,
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = insetColor(),
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
        content = content,
    )
}

/** Outlined capsule that stays quiet on top of white cards. */
@Composable
internal fun QuietCapsule(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp),
        enabled = enabled,
        shape = CircleShape,
        border = BorderStroke(0.9.dp, hairlineColor()),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = cardColor(),
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
        content = content,
    )
}

/** Compact status capsule with a tinted face, used for online/read-only labels. */
@Composable
internal fun StatusCapsule(
    text: String,
    container: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
    dot: Color? = null,
) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = container,
        contentColor = contentColor,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (dot != null) {
                Box(Modifier.size(6.dp).background(dot, CircleShape))
            }
            Text(text, style = MaterialTheme.typography.labelSmall, maxLines = 1)
        }
    }
}
