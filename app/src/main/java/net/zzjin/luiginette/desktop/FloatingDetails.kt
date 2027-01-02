// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import net.zzjin.luiginette.CardShape
import net.zzjin.luiginette.FloatingKeyboardPosition
import net.zzjin.luiginette.R
import net.zzjin.luiginette.floatingOverlayInsets
import net.zzjin.luiginette.session.ControlMode
import net.zzjin.luiginette.session.SessionState
import kotlin.math.roundToInt

/** More translucent than [Chrome] so the remote picture stays visible beneath the compact card. */
private val FloatingDetailsGlass = Color(0x991C1C20)

@Composable
internal fun sessionModeLabel(options: SessionState): String = stringResource(
    when {
        !options.highPerformance -> R.string.desk_mode
        options.statistics?.videoCodec == "hevc" -> R.string.desk_mode_hp_hevc
        else -> R.string.desk_mode_hp
    },
)

@Composable
internal fun controlModeLabel(options: SessionState): String = stringResource(
    when (if (!options.canControl) ControlMode.OBSERVE else options.controlMode) {
        ControlMode.OBSERVE -> R.string.control_observe
        ControlMode.CONTROL -> R.string.control_control
        ControlMode.EXCLUSIVE -> R.string.control_exclusive
    },
)

@Composable
internal fun soundLabel(options: SessionState, actions: DesktopActions): String = stringResource(
    when {
        !options.highPerformance -> R.string.desk_audio_standard
        actions.isAudioMuted() -> R.string.desk_sound_muted
        else -> R.string.desk_sound_on
    },
)

/**
 * Compact session details as a translucent floating card. It lives above the session picture and
 * chrome, so it stays visible after the More sheet or the control strip is dismissed or hidden.
 * Drag the header to move it; the top-right position is saved and the minus button hides it.
 */
@Composable
internal fun FloatingDetailsOverlay(
    name: String,
    size: IntSize,
    actions: DesktopActions,
    options: SessionState,
    position: FloatingKeyboardPosition,
    onPositionChange: (FloatingKeyboardPosition) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    onChromeBounds: (Rect?) -> Unit = {},
) {
    val dragLabel = stringResource(R.string.desk_float_details_drag)
    val closeLabel = stringResource(R.string.desk_float_details_close)
    BoxWithConstraints(modifier) {
        val density = LocalDensity.current
        val direction = LocalLayoutDirection.current
        val insets = floatingOverlayInsets()
        val marginPx = with(density) { 8.dp.toPx() }
        val imeBottomPx = WindowInsets.ime.getBottom(density).toFloat()
        val screenWidth = with(density) { maxWidth.toPx() }
        val screenHeight = with(density) { maxHeight.toPx() }
        val bounds = floatingOverlayBounds(
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            insets = insets,
            density = density,
            direction = direction,
            verticalStrip = false,
            stripExpanded = false,
            stripVisible = false,
            imeBottomPx = imeBottomPx,
            marginPx = marginPx,
        )
        val placement = rememberFloatingPlacement(
            bounds = bounds,
            widthLimitPx = with(density) { 236.dp.toPx() },
            position = position,
            onPositionChange = onPositionChange,
        )

        DisposableEffect(Unit) { onDispose { onChromeBounds(null) } }

        Surface(
            modifier = Modifier
                .width(with(density) { placement.widthPx.toDp() })
                .offset { IntOffset(placement.x.roundToInt(), placement.y.roundToInt()) }
                .alpha(if (placement.ready) 1f else 0f)
                .onSizeChanged(placement.onSizeChanged)
                .onGloballyPositioned { onChromeBounds(it.boundsInRoot()) }
                .testTag("floating-details"),
            shape = CardShape,
            color = FloatingDetailsGlass,
            contentColor = Color.White,
        ) {
            Column(Modifier.fillMaxWidth()) {
                val dragStart by rememberUpdatedState(placement.onDragStart)
                val dragDelta by rememberUpdatedState(placement.onDrag)
                val dragEnd by rememberUpdatedState(placement.onDragEnd)
                val dragCancel by rememberUpdatedState(placement.onDragCancel)
                Row(
                    Modifier.fillMaxWidth().height(32.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        Modifier.weight(1f).fillMaxHeight()
                            .testTag("floating-details-drag")
                            .semantics { contentDescription = "$name，$dragLabel" }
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
                            .padding(start = 10.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Text(
                            name,
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Icon(
                            Icons.Default.Lock,
                            contentDescription = stringResource(R.string.desk_encryption),
                            modifier = Modifier.size(12.dp).testTag("floating-details-lock"),
                            tint = Color.White.copy(alpha = 0.72f),
                        )
                    }
                    Box(
                        Modifier.size(32.dp).testTag("floating-details-close")
                            .clip(CircleShape)
                            .clickable(role = Role.Button, onClick = onClose)
                            .semantics { contentDescription = closeLabel },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(Modifier.size(11.dp, 1.5.dp).background(
                            Color.White.copy(alpha = 0.86f), CircleShape))
                    }
                }
                Column(
                    Modifier.fillMaxWidth()
                        .pointerInput(Unit) { detectTapGestures { } }
                        .padding(start = 10.dp, end = 10.dp, bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    val shownSize = if (options.highPerformance && options.mediaWidth > 0) {
                        IntSize(options.mediaWidth, options.mediaHeight)
                    } else size
                    val mode = sessionModeLabel(options)
                    val control = controlModeLabel(options)
                    val sound = soundLabel(options, actions)
                    Text(
                        "$mode · ${shownSize.width} × ${shownSize.height}",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.74f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "$control · $sound",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.74f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val stats = options.statistics
                    if (stats != null) {
                        Text(
                            stringResource(
                                R.string.desk_stats_compact,
                                stats.framesPerSecond,
                                stats.bitrateBitsPerSecond / 1_000_000.0,
                                stats.packetLoss * 100.0,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.86f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    val second = options.secondStatistics
                    if (second != null) {
                        Text(
                            stringResource(
                                R.string.desk_stats_leg_compact,
                                2,
                                second.framesPerSecond,
                                second.bitrateBitsPerSecond / 1_000_000.0,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.74f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
