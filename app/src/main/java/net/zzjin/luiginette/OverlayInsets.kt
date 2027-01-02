// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette

import android.view.ViewTreeObserver
import android.view.WindowInsetsController as PlatformInsetsController
import android.view.WindowInsets as PlatformInsets
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.plus
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView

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

/**
 * Display-cutout insets that stay constant when system bars hide or show.
 * Some OEM builds (observed on OnePlus/OxygenOS) report a non-zero display-cutout source to the
 * system but deliver zero cutout insets through the Compose root view. Fall back to the window
 * metrics cutout insets so the camera hole is still avoided.
 */
@Composable
internal fun displayCutoutInsets(): WindowInsets {
    val context = LocalContext.current
    val metricsCutout = context.getSystemService(android.view.WindowManager::class.java)
        ?.currentWindowMetrics?.windowInsets
        ?.getInsets(android.view.WindowInsets.Type.displayCutout())
    val base = WindowInsets.displayCutout
    if (metricsCutout == null) return base
    return base.union(
        WindowInsets(
            metricsCutout.left,
            metricsCutout.top,
            metricsCutout.right,
            metricsCutout.bottom,
        ),
    )
}

/**
 * Insets for freely draggable overlays such as the floating keyboard and session details.
 * Only the camera cutout and visible system bars are reserved. In full screen the bars are
 * hidden and contribute zero, leaving uniform 8dp margins; edge gesture strips are not reserved
 * because Android still reports hidden-bar mandatory gesture sources (for example the full
 * status bar height at the top), which would make the top/bottom/end margins asymmetric.
 */
@Composable
internal fun floatingOverlayInsets(): WindowInsets =
    WindowInsets.systemBars.union(displayCutoutInsets())

/**
 * ModalBottomSheet and Dialog own separate windows. In a full-screen session their window must
 * hide the system bars too, otherwise opening the sheet or a session dialog brings Android's
 * status/navigation bars back over the full-screen session.
 */
@Composable
internal fun KeepDialogSystemBarsHidden(enabled: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, enabled) {
        val controller = view.windowInsetsController
        if (!enabled || controller == null) {
            onDispose {}
        } else {
            fun hide() {
                controller.systemBarsBehavior = PlatformInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(PlatformInsets.Type.systemBars())
            }
            hide()
            val focusListener = ViewTreeObserver.OnWindowFocusChangeListener { focused -> if (focused) hide() }
            view.viewTreeObserver.addOnWindowFocusChangeListener(focusListener)
            view.post { if (view.isAttachedToWindow) hide() }
            onDispose { view.viewTreeObserver.removeOnWindowFocusChangeListener(focusListener) }
        }
    }
}
