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
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import net.zzjin.luiginette.CardShape
import net.zzjin.luiginette.FloatingKeyboardPosition
import net.zzjin.luiginette.KeyboardTab
import net.zzjin.luiginette.R
import net.zzjin.luiginette.floatingOverlayInsets
import net.zzjin.luiginette.overlayBarInsets
import kotlin.math.roundToInt

internal data class FloatingBounds(val left: Float, val top: Float, val right: Float, val bottom: Float)

/**
 * Available drag bounds for a floating overlay inside the safe area. The cutout, visible system
 * bars and system gesture strips are always avoided. The control strip is reserved only while it
 * is actually shown: an expanded strip keeps its full footprint (already includes the end/bottom
 * inset, so callers must not subtract that inset twice), while a collapsed landscape strip
 * releases the end edge so overlays can still be dragged across the screen.
 */
internal fun floatingOverlayBounds(
    screenWidth: Float,
    screenHeight: Float,
    insets: WindowInsets,
    density: Density,
    direction: LayoutDirection,
    verticalStrip: Boolean,
    stripExpanded: Boolean,
    stripVisible: Boolean,
    imeBottomPx: Float,
    marginPx: Float,
    stripInsets: WindowInsets = insets,
): FloatingBounds {
    val leftInset = insets.getLeft(density, direction)
    val rightInset = insets.getRight(density, direction)
    val topInset = insets.getTop(density)
    val bottomInset = insets.getBottom(density)
    val clearance = controlStripClearancePx(stripInsets, density, direction)
    // In landscape the collapsed handle is a small corner button rather than a full side bar;
    // in portrait the horizontal bottom strip keeps hiding the IME row while its handle is shown.
    val reserveStrip = if (verticalStrip) stripExpanded && stripVisible else stripVisible
    val left = if (verticalStrip && direction == LayoutDirection.Rtl && reserveStrip) {
        clearance
    } else leftInset + marginPx
    val right = if (verticalStrip && direction == LayoutDirection.Ltr && reserveStrip) {
        screenWidth - clearance
    } else screenWidth - rightInset - marginPx
    val top = topInset + marginPx
    val bottom = if (!verticalStrip && reserveStrip) {
        screenHeight - clearance - imeBottomPx
    } else {
        screenHeight - maxOf(bottomInset.toFloat(), imeBottomPx) - marginPx
    }
    val safeLeft = left.coerceAtLeast(0f)
    val safeTop = top.coerceAtLeast(0f)
    return FloatingBounds(
        safeLeft,
        safeTop,
        right.coerceAtLeast(safeLeft),
        bottom.coerceAtLeast(safeTop),
    )
}

/** Position and drag callbacks shared by the draggable floating overlays. */
internal data class FloatingPlacement(
    val widthPx: Float,
    val x: Float,
    val y: Float,
    val ready: Boolean,
    val onSizeChanged: (IntSize) -> Unit,
    val onDragStart: () -> Unit,
    val onDrag: (Offset) -> Unit,
    val onDragEnd: () -> Unit,
    val onDragCancel: () -> Unit,
)

/**
 * Normalised placement inside [bounds]. Dragging moves the overlay within the bounds and saves
 * the settled position as a normalised top-left coordinate.
 */
@Composable
internal fun rememberFloatingPlacement(
    bounds: FloatingBounds,
    widthLimitPx: Float,
    position: FloatingKeyboardPosition,
    onPositionChange: (FloatingKeyboardPosition) -> Unit,
    key: Any? = Unit,
): FloatingPlacement {
    val boundsWidth = (bounds.right - bounds.left).coerceAtLeast(0f)
    val boundsHeight = (bounds.bottom - bounds.top).coerceAtLeast(0f)
    var normalized by remember(key) { mutableStateOf(position.clamped()) }
    var drag by remember(key) { mutableStateOf(Offset.Zero) }
    var size by remember(key) { mutableStateOf(IntSize.Zero) }
    val rangeX = (boundsWidth - size.width).coerceAtLeast(0f)
    val rangeY = (boundsHeight - size.height).coerceAtLeast(0f)
    val x = (bounds.left + normalized.x * rangeX + drag.x)
        .coerceIn(bounds.left, bounds.left + rangeX)
    val y = (bounds.top + normalized.y * rangeY + drag.y)
        .coerceIn(bounds.top, bounds.top + rangeY)
    return FloatingPlacement(
        widthPx = minOf(boundsWidth, widthLimitPx),
        x = x,
        y = y,
        ready = size != IntSize.Zero,
        onSizeChanged = { size = it },
        onDragStart = { drag = Offset.Zero },
        onDrag = { delta -> drag += delta },
        onDragEnd = {
            if (size != IntSize.Zero) {
                val currentRangeX = (boundsWidth - size.width).coerceAtLeast(0f)
                val currentRangeY = (boundsHeight - size.height).coerceAtLeast(0f)
                val currentX = (bounds.left + normalized.x * currentRangeX + drag.x)
                    .coerceIn(bounds.left, bounds.left + currentRangeX)
                val currentY = (bounds.top + normalized.y * currentRangeY + drag.y)
                    .coerceIn(bounds.top, bounds.top + currentRangeY)
                val nextX = if (currentRangeX > 0f) {
                    ((currentX - bounds.left) / currentRangeX).coerceIn(0f, 1f)
                } else normalized.x
                val nextY = if (currentRangeY > 0f) {
                    ((currentY - bounds.top) / currentRangeY).coerceIn(0f, 1f)
                } else normalized.y
                val next = FloatingKeyboardPosition(nextX, nextY).clamped()
                normalized = next
                drag = Offset.Zero
                onPositionChange(next)
            }
        },
        onDragCancel = { drag = Offset.Zero },
    )
}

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
    stripExpanded: Boolean,
    stripVisible: Boolean,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier) {
        val density = LocalDensity.current
        val direction = LocalLayoutDirection.current
        val insets = floatingOverlayInsets()
        val marginPx = with(density) { 8.dp.toPx() }
        val imeBottomPx = WindowInsets.ime.getBottom(density).toFloat()
        val verticalStrip = controlStripVertical(maxWidth, maxHeight)
        val screenWidth = with(density) { maxWidth.toPx() }
        val screenHeight = with(density) { maxHeight.toPx() }
        val bounds = floatingOverlayBounds(
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            insets = insets,
            density = density,
            direction = direction,
            verticalStrip = verticalStrip,
            stripExpanded = stripExpanded,
            stripVisible = stripVisible,
            imeBottomPx = imeBottomPx,
            marginPx = marginPx,
            stripInsets = overlayBarInsets(),
        )
        val placement = rememberFloatingPlacement(
            bounds = bounds,
            widthLimitPx = with(density) { 720.dp.toPx() },
            position = position,
            onPositionChange = onPositionChange,
            key = tab,
        )
        val panelMaxHeightPx = minOf(
            with(density) { heightLimit.toPx() },
            (bounds.bottom - bounds.top).coerceAtLeast(0f),
        ).coerceAtLeast(1f)

        FloatingKeyboardPanel(
            tab = tab,
            input = input,
            actions = actions,
            onClose = onClose,
            maxHeight = with(density) { panelMaxHeightPx.toDp() },
            onDragStart = placement.onDragStart,
            onDrag = placement.onDrag,
            onDragEnd = placement.onDragEnd,
            onDragCancel = placement.onDragCancel,
            modifier = Modifier
                .width(with(density) { placement.widthPx.toDp() })
                .offset { IntOffset(placement.x.roundToInt(), placement.y.roundToInt()) }
                .alpha(if (placement.ready) 1f else 0f)
                .onSizeChanged(placement.onSizeChanged),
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
