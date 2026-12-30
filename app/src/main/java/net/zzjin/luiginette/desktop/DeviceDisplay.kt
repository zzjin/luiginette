// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.desktop

import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.WindowManager
import androidx.compose.ui.unit.IntSize

/**
 * The current display's real pixel resolution, independent of system bars, full-screen mode,
 * the IME, and the app's window bounds. Rotation or a display/fold change updates it; window
 * modes and keyboards only scale and map the picture on the Android side.
 */
internal fun deviceDisplaySize(context: Context): IntSize {
    val bounds = context.getSystemService(WindowManager::class.java)?.maximumWindowMetrics?.bounds
    return if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
        IntSize(bounds.width(), bounds.height())
    } else {
        IntSize.Zero
    }
}

/**
 * Whether the device's physical display advertises any HDR transfer function (HDR10, HLG,
 * HDR10+, or Dolby Vision). Uses [DisplayManager] rather than `context.display`, because an
 * application context's `display` property throws; failures fall back to non-HDR.
 */
internal fun deviceSupportsHdrDisplay(context: Context): Boolean = runCatching {
    val display = context.getSystemService(DisplayManager::class.java)
        ?.getDisplay(Display.DEFAULT_DISPLAY)
    display?.hdrCapabilities?.supportedHdrTypes?.isNotEmpty() == true
}.getOrDefault(false)
