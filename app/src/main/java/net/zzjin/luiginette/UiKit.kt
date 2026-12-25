// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** True when the active Material theme is the session's dark palette. */
@Composable
internal fun isDarkColors(): Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f

/** Luminous card face on top of the quiet grouped canvas. */
@Composable
internal fun cardColor(): Color = if (isDarkColors()) CardDark else CardLight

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
        contentColor = if (enabled) contentColor else contentColor.copy(alpha = 0.38f),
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

/** Grouped card under a section label with unified 16dp padding and optional footer. */
@Composable
internal fun CardSection(
    title: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
    footer: String? = null,
    contentSpacing: Dp = 12.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SectionLabel(title, Modifier.weight(1f))
            trailing?.invoke()
        }
        LuiginetteCard(Modifier.fillMaxWidth()) {
            Column(
                Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(contentSpacing),
                content = content,
            )
        }
        if (footer != null) {
            Text(
                footer,
                Modifier.padding(horizontal = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Small grouped inset surface with the unified 16dp corner radius. */
@Composable
internal fun InsetSurface(
    modifier: Modifier = Modifier,
    shape: Shape = InsetShape,
    color: Color = insetColor(),
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    border: BorderStroke? = null,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier,
        shape = shape,
        color = color,
        contentColor = contentColor,
        border = border,
        content = content,
    )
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

/** Destructive primary capsule for actions that delete or disconnect. */
@Composable
internal fun DestructiveCapsule(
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
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.error,
            contentColor = MaterialTheme.colorScheme.onError,
            disabledContainerColor = MaterialTheme.colorScheme.error.copy(alpha = 0.32f),
            disabledContentColor = MaterialTheme.colorScheme.onError.copy(alpha = 0.78f),
        ),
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
            disabledContainerColor = insetColor().copy(alpha = 0.55f),
            disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
        ),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
        content = content,
    )
}

/** Compact tonal capsule for dialog headers and inline row actions. */
@Composable
internal fun CompactTonalCapsule(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    FilledTonalButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = 36.dp),
        enabled = enabled,
        shape = CircleShape,
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = insetColor(),
            contentColor = MaterialTheme.colorScheme.onSurface,
            disabledContainerColor = insetColor().copy(alpha = 0.55f),
            disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
        ),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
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
            disabledContainerColor = cardColor().copy(alpha = 0.55f),
            disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
        ),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
        content = content,
    )
}

/** Compact outlined capsule for inline cancel and secondary row actions. */
@Composable
internal fun CompactQuietCapsule(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = 36.dp),
        enabled = enabled,
        shape = CircleShape,
        border = BorderStroke(0.9.dp, hairlineColor()),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = cardColor(),
            contentColor = MaterialTheme.colorScheme.onSurface,
            disabledContainerColor = cardColor().copy(alpha = 0.55f),
            disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
        ),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
        content = content,
    )
}

/** Shared single-choice radio row with the full 48dp touch target and theme accent. */
@Composable
internal fun RadioChoiceRow(
    label: String,
    selected: Boolean,
    tag: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(tag)
            .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
            enabled = enabled,
            colors = luiginetteRadioButtonColors(),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Unified destructive delete icon button used by SSH rows and downloaded files. */
@Composable
internal fun DestructiveIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentDescription: String?,
) {
    IconButton(onClick = onClick, modifier = modifier, enabled = enabled) {
        Icon(
            Icons.Default.Delete,
            contentDescription,
            Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.error,
        )
    }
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
