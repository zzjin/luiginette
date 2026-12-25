// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.luiginette.desktop.overlaySafeInsets

/** Wide, height-bounded dialog for settings and the session files panel. */
@Composable
internal fun AppDialog(
    title: String,
    closeLabel: String,
    closeTag: String,
    onDismiss: () -> Unit,
    content: @Composable (Modifier) -> Unit,
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.32f))
                    .pointerInput(Unit) { detectTapGestures { onDismiss() } },
            )
            BoxWithConstraints(
                Modifier.fillMaxSize().windowInsetsPadding(overlaySafeInsets()).padding(12.dp),
                contentAlignment = Alignment.Center,
            ) {
                val shape = CardShapeLarge
                Surface(
                    Modifier.widthIn(max = if (maxWidth >= 640.dp) 860.dp else 620.dp).fillMaxWidth()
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
                ) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 12.dp, bottom = 16.dp)) {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 52.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                title, Modifier.weight(1f).semantics { heading() },
                                style = MaterialTheme.typography.titleLarge,
                            )
                            FilledTonalButton(
                                onClick = onDismiss,
                                modifier = Modifier.heightIn(min = 36.dp).testTag(closeTag),
                                shape = CircleShape,
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = insetColor(),
                                    contentColor = MaterialTheme.colorScheme.onSurface,
                                ),
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                            ) {
                                Text(closeLabel, style = MaterialTheme.typography.labelLarge)
                            }
                        }
                        content(Modifier.fillMaxWidth().weight(1f, fill = false))
                    }
                }
            }
        }
    }
}
