// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette.desktop

import androidx.compose.foundation.AndroidExternalSurface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntSize

/** The decoder needs a surface before it can report the first decoded frame. */
@Composable
internal fun HighPerformanceSurface(actions: DesktopActions, size: IntSize, modifier: Modifier, second: Boolean = false) {
    key(actions, second, size) {
        AndroidExternalSurface(
            modifier = modifier.testTag(if (second) "second-display-surface" else "high-performance-surface"),
            surfaceSize = size,
            isSecure = true,
        ) {
            onSurface { surface, _, _ ->
                if (!surface.isValid) return@onSurface
                surface.onDestroyed {
                    if (second) actions.detachSecondVideoSurface(surface)
                    else actions.detachVideoSurface(surface)
                }
                if (second) actions.attachSecondVideoSurface(surface, size.width, size.height)
                else actions.attachVideoSurface(surface, size.width, size.height)
            }
        }
    }
}
