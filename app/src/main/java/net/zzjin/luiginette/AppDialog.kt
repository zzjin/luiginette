// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** Shared dialog base: dimmed backdrop, safe-area padding, 28dp card, hairline rim and soft shadow. */
@Composable
private fun DialogScaffold(
    onDismissRequest: () -> Unit,
    dismissible: Boolean,
    panelMaxWidth: (Dp) -> Dp,
    immersive: Boolean = false,
    content: @Composable (Modifier) -> Unit,
) {
    Dialog(
        onDismissRequest = { if (dismissible) onDismissRequest() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = dismissible,
            dismissOnClickOutside = false,
        ),
    ) {
        KeepDialogSystemBarsHidden(immersive)
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.32f))
                    .pointerInput(dismissible) { detectTapGestures { if (dismissible) onDismissRequest() } },
            )
            BoxWithConstraints(
                Modifier.fillMaxSize().windowInsetsPadding(overlaySafeInsets()).padding(12.dp),
                contentAlignment = Alignment.Center,
            ) {
                val shape = CardShapeLarge
                Surface(
                    Modifier.widthIn(max = panelMaxWidth(maxWidth)).fillMaxWidth()
                        .heightIn(max = maxHeight)
                        .then(
                            if (isDarkColors()) Modifier else Modifier.shadow(
                                elevation = 18.dp, shape = shape, clip = false,
                                ambientColor = Color.Black.copy(alpha = 0.22f),
                                spotColor = Color.Black.copy(alpha = 0.22f),
                            ),
                        )
                        .pointerInput(Unit) { detectTapGestures { } },
                    shape = shape,
                    color = cardColor(),
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    border = BorderStroke(0.75.dp, hairlineColor()),
                ) {
                    content(Modifier)
                }
            }
        }
    }
}

/** Wide, height-bounded dialog for settings, file panels and SSH key management. */
@Composable
internal fun AppDialog(
    title: String,
    closeLabel: String,
    closeTag: String,
    onDismiss: () -> Unit,
    onDismissRequest: (() -> Unit)? = null,
    dismissible: Boolean = true,
    closeEnabled: Boolean = true,
    immersive: Boolean = false,
    onBack: (() -> Unit)? = null,
    backTag: String = "dialog-back",
    content: @Composable (Modifier) -> Unit,
) {
    DialogScaffold(
        onDismissRequest = onDismissRequest ?: onDismiss,
        dismissible = dismissible,
        panelMaxWidth = { available -> if (available >= 640.dp) 860.dp else 620.dp },
        immersive = immersive,
    ) { modifier ->
        Column(modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 12.dp, bottom = 16.dp)) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 52.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onBack != null) {
                    SoftIconButton(
                        onClick = onBack,
                        enabled = closeEnabled,
                        modifier = Modifier.padding(end = 8.dp).testTag(backTag),
                        containerColor = insetColor(),
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                            contentDescription = stringResource(R.string.desk_back),
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }
                Text(
                    title, Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleLarge,
                )
                CompactTonalCapsule(
                    onClick = onDismiss,
                    enabled = closeEnabled,
                    modifier = Modifier.testTag(closeTag),
                ) { Text(closeLabel, style = MaterialTheme.typography.labelLarge) }
            }
            content(Modifier.fillMaxWidth().weight(1f, fill = false))
        }
    }
}

/** Compact centered alert dialog sharing the exact same shell tokens as [AppDialog]. */
@Composable
internal fun AppAlertDialog(
    onDismissRequest: () -> Unit,
    title: String,
    dismissible: Boolean = true,
    immersive: Boolean = false,
    content: (@Composable ColumnScope.() -> Unit)? = null,
    actions: (@Composable () -> Unit)? = null,
) {
    DialogScaffold(
        onDismissRequest = onDismissRequest,
        dismissible = dismissible,
        panelMaxWidth = { 440.dp },
        immersive = immersive,
    ) { modifier ->
        Column(modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 18.dp, bottom = 16.dp)) {
            Text(
                title,
                Modifier.fillMaxWidth().semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
            )
            if (content != null) {
                Column(
                    Modifier.fillMaxWidth().weight(1f, fill = false).padding(top = 10.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CompositionLocalProvider(
                        LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant,
                        LocalTextStyle provides MaterialTheme.typography.bodyMedium,
                    ) { content() }
                }
            }
            if (actions != null) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) { actions() }
            }
        }
    }
}
