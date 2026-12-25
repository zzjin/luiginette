// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.desktop

import android.content.Context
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
