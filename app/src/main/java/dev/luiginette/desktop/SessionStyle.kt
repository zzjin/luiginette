// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette.desktop

import android.content.Context
import android.content.pm.ApplicationInfo
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.plus
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.luiginette.ProminentFill

/** Translucent dark glass used by the control strip and the accessory bar. */
internal val Chrome = Color(0xE61C1C20)
internal val Rim = BorderStroke(0.75.dp, Color.White.copy(alpha = 0.18f))

/** Mac key tones: control/editing keys, character keys and a latched modifier (launcher blue). */
internal val KeyControlFace = Color(0xFF3A3A3C)
internal val KeyCharacterFace = Color(0xFF5B5B60)
internal val KeyActiveFace = ProminentFill

internal val StripDividerInk = Color.White.copy(alpha = 0.25f)

/** The opaque input deck surface behind the Mac keyboard. */
internal val DeckSurface = Color(0xFF1C1C1E)

/** Debug builds keep the remote picture capturable for local inspection; release protects it. */
internal fun Context.isDebuggableBuild(): Boolean =
    applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0

/** Shared duration for session chrome so Fit, the control strip and keyboards move together. */
internal const val SessionMotionMillis = 260

private val SessionMotionEasing = CubicBezierEasing(0.4f, 0f, 0.2f, 1f)

/** Material standard easing used by the session Fit zoom and every surrounding transition. */
internal fun <T> sessionTween(): TweenSpec<T> =
    tween(durationMillis = SessionMotionMillis, easing = SessionMotionEasing)

/** Reveal a control strip or keyboard panel while keeping its end/bottom edge anchored. */
internal fun sessionHorizontalEnter(): EnterTransition =
    expandHorizontally(expandFrom = Alignment.End, animationSpec = sessionTween()) +
        slideInHorizontally(animationSpec = sessionTween()) { it / 2 } +
        fadeIn(animationSpec = sessionTween())

internal fun sessionHorizontalExit(): ExitTransition =
    shrinkHorizontally(shrinkTowards = Alignment.End, animationSpec = sessionTween()) +
        slideOutHorizontally(animationSpec = sessionTween()) { it / 2 } +
        fadeOut(animationSpec = sessionTween())

internal fun sessionVerticalEnter(): EnterTransition =
    expandVertically(expandFrom = Alignment.Bottom, animationSpec = sessionTween()) +
        slideInVertically(animationSpec = sessionTween()) { it / 2 } +
        fadeIn(animationSpec = sessionTween())

internal fun sessionVerticalExit(): ExitTransition =
    shrinkVertically(shrinkTowards = Alignment.Bottom, animationSpec = sessionTween()) +
        slideOutVertically(animationSpec = sessionTween()) { it / 2 } +
        fadeOut(animationSpec = sessionTween())

/**
 * Insets for floating session UI: system bars, camera cutout, gesture areas and the IME.
 * In full screen the bars are hidden and their contribution drops to zero, while the cutout
 * stays reserved at all times. The parent keeps the IME out of [WindowInsets] via imePadding.
 */
@Composable
internal fun overlaySafeInsets(): WindowInsets =
    WindowInsets.systemBars
        .union(WindowInsets.displayCutout)
        .union(WindowInsets.systemGestures)
        .union(WindowInsets.ime)

/** Insets for overlays anchored at the bottom, such as the accessory bar and keyboard deck. */
@Composable
internal fun bottomOverlaySafeInsets(): WindowInsets =
    overlaySafeInsets().only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)

/**
 * Keeps the remote picture out of system bars and display cutouts in windowed mode. Full screen is
 * true edge-to-edge: hidden bars drop to zero and the camera cutout is ignored by the picture.
 */
@Composable
internal fun desktopBarInsets(fullScreen: Boolean): WindowInsets =
    if (fullScreen) WindowInsets.systemBars
    else WindowInsets.systemBars.union(WindowInsets.displayCutout)

internal val SessionToolbarVerticalPadding = 8.dp

/** Top safe insets for the floating session toolbar, without shifting it off the screen center. */
@Composable
internal fun sessionTopBarInsets(): WindowInsets =
    WindowInsets.systemBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Top)

/** Insets that keep floating geometry clear of bars, cutouts and gesture edges; IME is handled by layout height. */
@Composable
internal fun overlayBarInsets(): WindowInsets =
    WindowInsets.systemBars
        .union(WindowInsets.displayCutout)
        .union(WindowInsets.systemGestures)

/** AlertDialog whose content stays inside bars, cutouts, gestures and the IME on edge-to-edge windows. */
@Composable
internal fun SafeAlertDialog(
    onDismissRequest: () -> Unit,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        modifier = Modifier.windowInsetsPadding(overlaySafeInsets()),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(26.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 0.dp,
        title = title,
        text = text,
        confirmButton = confirmButton,
        dismissButton = dismissButton,
    )
}
