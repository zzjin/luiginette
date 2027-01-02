// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.desktop

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import net.zzjin.luiginette.R
import net.zzjin.luiginette.transfer.TransferQueue

/** Transfer queue snapshot shared by the session chrome, progress pill and files sheet. */
internal data class TransferStatus(
    val queue: List<TransferQueue.Item>,
    val active: List<TransferQueue.Item>,
    val download: Double?,
    val fraction: Double,
) {
    val hasActive: Boolean get() = active.isNotEmpty() || download != null
    val percent: Int get() = (fraction * 100).toInt()
}

@Composable
internal fun rememberTransferStatus(actions: DesktopActions): TransferStatus {
    val queue = actions.transferQueue?.items?.collectAsState()?.value.orEmpty()
    val active = queue.filter { it.isActive }
    val download = actions.downloadProgress
    val fraction = when {
        active.isNotEmpty() -> active.sumOf { it.progress.coerceIn(0.0, 1.0) } / active.size
        download != null -> download.coerceIn(0.0, 1.0)
        else -> 0.0
    }
    return TransferStatus(queue, active, download, fraction)
}

/**
 * Progress over the remote picture for transfers started outside the Files sheet, such as taking
 * a drag from the Mac. It reads the queue itself so progress updates redraw only this pill.
 */
@Composable
internal fun SessionTransferOverlay(
    actions: DesktopActions,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val transfers = rememberTransferStatus(actions)
    if (!transfers.hasActive) return
    val active = transfers.active
    val fraction = transfers.fraction
    val percent = transfers.percent
    val primary = active.firstOrNull()
    val downloads = active.all { it.direction == TransferQueue.Direction.DOWNLOAD }
    val label = when {
        active.size > 1 && downloads -> stringResource(R.string.transfer_download_multi, active.size, percent)
        active.size > 1 -> stringResource(R.string.files_transfer_progress_multi, active.size, percent)
        primary != null && primary.direction == TransferQueue.Direction.DOWNLOAD ->
            stringResource(R.string.transfer_download_named, primary.name, percent)
        primary != null -> stringResource(R.string.transfer_upload_named, primary.name, percent)
        else -> stringResource(R.string.transfer_download_progress, percent)
    }
    Box(modifier) {
        Surface(
            modifier = Modifier.align(Alignment.TopCenter).testTag("transfer-indicator")
                .clip(CircleShape).clickable(role = Role.Button, onClick = onOpen),
            shape = CircleShape,
            color = Chrome,
            contentColor = Color.White,
            border = Rim,
            shadowElevation = 6.dp,
        ) {
            Row(
                Modifier.widthIn(max = 300.dp).padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CircularProgressIndicator(
                    progress = { fraction.toFloat() },
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.2.dp,
                    color = Color.White,
                    trackColor = Color.White.copy(alpha = 0.22f),
                )
                Text(
                    label,
                    Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
