// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import net.zzjin.luiginette.CardShape
import net.zzjin.luiginette.FloatingKeyboardPosition
import net.zzjin.luiginette.KeyboardTab
import net.zzjin.luiginette.R
import net.zzjin.luiginette.overlayBarInsets
import kotlin.math.roundToInt

/**
 * Floating keyboard surfaces for the Mac keyboard and shortcut catalog. They sit above the
 * session picture instead of taking layout height from it; the system keyboard keeps its own
 * bottom row below the picture because the Android IME is real layout.
 *
 * Both floating surfaces can be dragged by their whole top bar (except the collapse button) and
 * stay inside the safe area above the control strip. Their positions are saved per keyboard.
 */
@Composable
internal fun FloatingKeyboardOverlay(
    tab: KeyboardTab,
    input: DesktopInput,
    actions: DesktopActions,
    onClose: () -> Unit,
    heightLimit: Dp,
    position: FloatingKeyboardPosition,
    onPositionChange: (FloatingKeyboardPosition) -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier) {
        val density = LocalDensity.current
        val direction = LocalLayoutDirection.current
        val insets = overlayBarInsets()
        val marginPx = with(density) { 8.dp.toPx() }
        // Keep the panel clear of the expanded control strip (along the bottom or the end edge);
        // when the IME is still animating out it also lifts the strip inside the imePadding column.
        val stripClearancePx = controlStripClearancePx(insets, density, direction)
        val imeBottomPx = WindowInsets.ime.getBottom(density)
        val verticalStrip = controlStripVertical(maxWidth, maxHeight)
        val screenWidth = with(density) { maxWidth.toPx() }
        val screenHeight = with(density) { maxHeight.toPx() }
        val boundsLeft = (insets.getLeft(density, direction) + marginPx +
            if (verticalStrip && direction == LayoutDirection.Rtl) stripClearancePx else 0f).coerceAtLeast(0f)
        val boundsTop = insets.getTop(density) + marginPx
        val boundsRight = (screenWidth - insets.getRight(density, direction) - marginPx -
            if (verticalStrip && direction == LayoutDirection.Ltr) stripClearancePx else 0f)
            .coerceAtLeast(boundsLeft)
        val boundsBottom = (if (verticalStrip) {
            screenHeight - maxOf(insets.getBottom(density), imeBottomPx) - marginPx
        } else {
            screenHeight - stripClearancePx - imeBottomPx
        }).coerceAtLeast(boundsTop)
        val boundsWidth = (boundsRight - boundsLeft).coerceAtLeast(0f)
        val boundsHeight = (boundsBottom - boundsTop).coerceAtLeast(0f)
        val panelWidthPx = minOf(boundsWidth, with(density) { 720.dp.toPx() })
        val panelMaxHeightPx = minOf(with(density) { heightLimit.toPx() }, boundsHeight).coerceAtLeast(1f)

        var normalized by remember(tab) { mutableStateOf(position.clamped()) }
        var drag by remember(tab) { mutableStateOf(Offset.Zero) }
        var panelSize by remember(tab) { mutableStateOf(IntSize.Zero) }

        val rangeX = (boundsWidth - panelSize.width).coerceAtLeast(0f)
        val rangeY = (boundsHeight - panelSize.height).coerceAtLeast(0f)
        val baseX = boundsLeft + normalized.x * rangeX
        val baseY = boundsTop + normalized.y * rangeY
        val placedX = (baseX + drag.x).coerceIn(boundsLeft, boundsLeft + rangeX)
        val placedY = (baseY + drag.y).coerceIn(boundsTop, boundsTop + rangeY)
        val ready = panelSize != IntSize.Zero

        val startDrag: () -> Unit = { drag = Offset.Zero }
        val dragBy: (Offset) -> Unit = { delta -> drag += delta }
        val endDrag: () -> Unit = {
            if (panelSize != IntSize.Zero) {
                val currentRangeX = (boundsWidth - panelSize.width).coerceAtLeast(0f)
                val currentRangeY = (boundsHeight - panelSize.height).coerceAtLeast(0f)
                val currentX = (boundsLeft + normalized.x * currentRangeX + drag.x)
                    .coerceIn(boundsLeft, boundsLeft + currentRangeX)
                val currentY = (boundsTop + normalized.y * currentRangeY + drag.y)
                    .coerceIn(boundsTop, boundsTop + currentRangeY)
                val x = if (currentRangeX > 0f) {
                    ((currentX - boundsLeft) / currentRangeX).coerceIn(0f, 1f)
                } else normalized.x
                val y = if (currentRangeY > 0f) {
                    ((currentY - boundsTop) / currentRangeY).coerceIn(0f, 1f)
                } else normalized.y
                val next = FloatingKeyboardPosition(x, y).clamped()
                normalized = next
                drag = Offset.Zero
                onPositionChange(next)
            }
        }
        val cancelDrag: () -> Unit = { drag = Offset.Zero }

        FloatingKeyboardPanel(
            tab = tab,
            input = input,
            actions = actions,
            onClose = onClose,
            maxHeight = with(density) { panelMaxHeightPx.toDp() },
            onDragStart = startDrag,
            onDrag = dragBy,
            onDragEnd = endDrag,
            onDragCancel = cancelDrag,
            modifier = Modifier
                .width(with(density) { panelWidthPx.toDp() })
                .offset { IntOffset(placedX.roundToInt(), placedY.roundToInt()) }
                .alpha(if (ready) 1f else 0f)
                .onSizeChanged { panelSize = it },
        )
    }
}

@Composable
private fun FloatingKeyboardPanel(
    tab: KeyboardTab,
    input: DesktopInput,
    actions: DesktopActions,
    onClose: () -> Unit,
    maxHeight: Dp,
    onDragStart: () -> Unit,
    onDrag: (Offset) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.testTag("keyboard-panel").heightIn(max = maxHeight),
        shape = CardShape,
        color = Chrome,
        contentColor = Color.White,
        border = Rim,
        shadowElevation = 10.dp,
    ) {
        Column(Modifier.fillMaxWidth()) {
            val dragStart by rememberUpdatedState(onDragStart)
            val dragDelta by rememberUpdatedState(onDrag)
            val dragEnd by rememberUpdatedState(onDragEnd)
            val dragCancel by rememberUpdatedState(onDragCancel)
            Box(Modifier.fillMaxWidth().height(38.dp)) {
                // Centre the grip on the whole title row, including the collapse button side.
                Box(
                    Modifier.align(Alignment.Center).size(26.dp, 4.dp)
                        .background(Color.White.copy(alpha = 0.3f), CircleShape),
                )
                Row(
                    Modifier.fillMaxWidth().height(38.dp).padding(end = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        Modifier.weight(1f).height(38.dp).testTag("keyboard-drag-handle")
                            .pointerInput(Unit) {
                                detectDragGestures(
                                    onDragStart = { dragStart() },
                                    onDragEnd = { dragEnd() },
                                    onDragCancel = { dragCancel() },
                                    onDrag = { change, amount ->
                                        change.consume()
                                        dragDelta(amount)
                                    },
                                )
                            }
                            .padding(start = 12.dp, end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(keyboardTabLabel(tab)),
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White.copy(alpha = 0.72f),
                            maxLines = 1,
                        )
                    }
                    val hideLabel = stringResource(R.string.desk_hide_keyboard)
                    IconButton(
                        onClick = onClose,
                        modifier = Modifier.size(38.dp).testTag("hide-keyboard").semantics {
                            contentDescription = hideLabel
                        },
                    ) { Icon(Icons.Default.KeyboardArrowDown, null, tint = Color.White) }
                }
            }
            when (tab) {
                KeyboardTab.MAC -> MacKeyboardDeck(input)
                KeyboardTab.SHORTCUTS -> ShortcutsPanel(
                    actions = actions,
                    modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                )
                else -> Unit
            }
        }
    }
}
