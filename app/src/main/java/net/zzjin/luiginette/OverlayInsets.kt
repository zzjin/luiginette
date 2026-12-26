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

/**
 * Keeps the remote picture out of system bars and display cutouts in windowed mode. Full screen is
 * true edge-to-edge: transient bars and the camera cutout never shrink or letterbox the picture.
 */
@Composable
internal fun desktopBarInsets(fullScreen: Boolean): WindowInsets =
    if (fullScreen) WindowInsets(0, 0, 0, 0)
    else WindowInsets.systemBars.union(WindowInsets.displayCutout)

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
 * ModalBottomSheet and Dialog own separate windows. In a full-screen session their window must
 * hide the system bars too, otherwise opening the sheet or a session dialog brings Android's
 * status/navigation bars back and shrinks the remote picture underneath them.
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
