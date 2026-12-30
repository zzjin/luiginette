// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.desktop

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.compose.foundation.AndroidExternalSurface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntSize

private fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}

/** The decoder needs a surface before it can report the first decoded frame. */
@Composable
internal fun HighPerformanceSurface(
    actions: DesktopActions,
    size: IntSize,
    modifier: Modifier,
    second: Boolean = false,
    hdr: Boolean = false,
) {
    if (!second) {
        val context = LocalContext.current
        DisposableEffect(context, hdr) {
            val window = context.findActivity()?.window
            val previous = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) window?.colorMode else null
            if (window != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && hdr) {
                window.colorMode = ActivityInfo.COLOR_MODE_HDR
            }
            onDispose {
                if (window != null && previous != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    window.colorMode = previous
                }
            }
        }
    }
    val secure = !LocalContext.current.isDebuggableBuild()
    key(actions, second) {
        AndroidExternalSurface(
            modifier = modifier.testTag(if (second) "second-display-surface" else "high-performance-surface"),
            surfaceSize = size,
            isSecure = secure,
        ) {
            onSurface { surface, _, _ ->
                if (!surface.isValid) return@onSurface
                surface.onDestroyed {
                    if (second) actions.detachSecondVideoSurface(surface)
                    else actions.detachVideoSurface(surface)
                }
                surface.onChanged { width, height ->
                    if (second) actions.attachSecondVideoSurface(surface, width, height)
                    else actions.attachVideoSurface(surface, width, height)
                }
                if (second) actions.attachSecondVideoSurface(surface, size.width, size.height)
                else actions.attachVideoSurface(surface, size.width, size.height)
            }
        }
    }
}
