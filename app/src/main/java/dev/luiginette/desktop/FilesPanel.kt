// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette.desktop

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.luiginette.AppDialog
import dev.luiginette.R
import dev.luiginette.transfer.TransferQueue
import java.io.File

@Composable
internal fun FilesDialog(actions: DesktopActions, close: () -> Unit, onSftpUpload: (String) -> Unit) {
    var path by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf<File?>(null) }
    val context = LocalContext.current
    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val file = saving
        if (uri != null && file != null) {
            Thread {
                try {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        file.inputStream().use { it.copyTo(out) }
                    }
                } catch (_: Exception) {
                    // The save simply did not happen; the download stays in the list.
                }
            }.start()
        }
        saving = null
    }
    LaunchedEffect(Unit) { actions.refreshDownloads() }
    val download = actions.downloadProgress
    val queue = actions.transferQueue?.items?.collectAsState()?.value.orEmpty()
    val save: (File) -> Unit = { file -> saving = file; saveLauncher.launch(file.name) }
    AppDialog(
        title = stringResource(R.string.files_title),
        closeLabel = stringResource(R.string.desk_done),
        closeTag = "close-files",
        onDismiss = close,
    ) { modifier ->
        BoxWithConstraints(modifier) {
            val wide = maxWidth >= 620.dp
            val local: @Composable () -> Unit = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Card(stringResource(R.string.files_fetch_title)) {
                        OutlinedTextField(
                            path, { path = it }, Modifier.fillMaxWidth().testTag("fetch-path"),
                            label = { Text(stringResource(R.string.fetch_path_hint)) }, singleLine = true,
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            FilledTonalButton(
                                onClick = { actions.fetchMacFile(path.trim()); path = "" },
                                enabled = path.isNotBlank() && download == null,
                                modifier = Modifier.testTag("fetch-mac-file"),
                            ) { Text(stringResource(R.string.fetch_file)) }
                        }
                    }
                    if (download != null || queue.isNotEmpty()) {
                        Card(stringResource(R.string.files_transfers_title)) {
                            if (download != null) {
                                Text("${(download * 100).toInt()}%", style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                LinearProgressIndicator(progress = { download.toFloat() }, modifier = Modifier.fillMaxWidth())
                                TextButton(
                                    onClick = { actions.cancelDownload() },
                                    modifier = Modifier.testTag("cancel-download"),
                                ) { Text(stringResource(R.string.cancel)) }
                            }
                            for (item in queue) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text(item.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        "${transferState(item.state)} ${(item.progress * 100).toInt()}%",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (item.isActive) {
                                        TextButton(
                                            onClick = { actions.cancelTransfer(item.id) },
                                            modifier = Modifier.testTag("cancel-transfer-" + item.id),
                                        ) { Text(stringResource(R.string.cancel)) }
                                    }
                                }
                                if (item.isActive) {
                                    LinearProgressIndicator(progress = { item.progress.toFloat() }, modifier = Modifier.fillMaxWidth())
                                }
                            }
                            if (queue.any { !it.isActive }) {
                                TextButton(
                                    onClick = { actions.clearCompletedTransfers() },
                                    modifier = Modifier.testTag("clear-completed-transfers"),
                                ) { Text(stringResource(R.string.transfer_clear_completed)) }
                            }
                        }
                    }
                    Card(stringResource(R.string.downloaded_files)) {
                        if (actions.completedDownloads.isEmpty()) {
                            Text(stringResource(R.string.no_downloads), style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        for (file in actions.completedDownloads) {
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("download-" + file.name)
                                    .clip(RoundedCornerShape(12.dp)).clickable { save(file) }.padding(start = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(file.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis)
                                    Text(
                                        android.text.format.Formatter.formatFileSize(context, file.length()),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                IconButton(
                                    onClick = { actions.deleteDownload(file) },
                                    modifier = Modifier.testTag("delete-download-" + file.name),
                                ) {
                                    Icon(Icons.Default.Delete, stringResource(R.string.download_delete),
                                        Modifier.size(20.dp), tint = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }
            }
            val remote: @Composable () -> Unit = {
                Card(stringResource(R.string.sftp_title)) {
                    val current = actions.sftpPath
                    if (!actions.sshAvailable()) {
                        FileLogin(actions)
                    } else if (current == null) {
                        if (actions.canSignOutFiles) SignOutFiles(actions)
                        Text(stringResource(R.string.sftp_open_hint), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        FilledTonalButton(
                            onClick = { actions.sftpOpen(".") }, enabled = !actions.sftpBusy,
                            modifier = Modifier.fillMaxWidth().testTag("sftp-open"),
                        ) { Text(stringResource(R.string.sftp_title)) }
                    } else {
                        if (actions.canSignOutFiles) SignOutFiles(actions)
                        Text(current, style = MaterialTheme.typography.bodyMedium, maxLines = 2,
                            overflow = TextOverflow.Ellipsis)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (current != "/") {
                                OutlinedButton(
                                    onClick = { actions.sftpParent() }, enabled = !actions.sftpBusy,
                                    modifier = Modifier.weight(1f).testTag("sftp-parent"),
                                ) { Text("..  " + stringResource(R.string.sftp_parent), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            }
                            FilledTonalButton(
                                onClick = { onSftpUpload(current) }, enabled = !actions.sftpBusy,
                                modifier = Modifier.weight(1f).testTag("sftp-upload"),
                            ) { Text(stringResource(R.string.sftp_upload_here), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                        if (actions.sftpBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
                        if (actions.sftpEntries.isEmpty() && !actions.sftpBusy) {
                            Text(stringResource(R.string.sftp_empty), style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        for (entry in actions.sftpEntries) {
                            val full = current.trimEnd('/') + "/" + entry.name
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("sftp-" + entry.name)
                                    .clip(RoundedCornerShape(12.dp)).clickable(enabled = !actions.sftpBusy) {
                                        if (entry.isDirectory) actions.sftpOpen(full) else actions.sftpDownload(full)
                                    }.padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(if (entry.isDirectory) entry.name + "/" else entry.name, Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                entry.attrs.size?.takeIf { !entry.isDirectory }?.let { size ->
                                    Text(android.text.format.Formatter.formatFileSize(context, size),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
            val localScroll = Modifier.verticalScroll(rememberScrollState())
            // Direct sessions can sign in to SSH just for files, so the SFTP card is always offered.
            if (wide) {
                Row(Modifier.fillMaxWidth().heightIn(max = maxHeight), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Column(Modifier.weight(1f).then(localScroll).padding(end = 2.dp)) { local() }
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) { remote() }
                }
            } else {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    local()
                    remote()
                }
            }
        }
    }
}

@Composable
private fun FileLogin(actions: DesktopActions) {
    if (actions.fileLoginBusy) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            Text(stringResource(R.string.ssh_files_signing_in), Modifier.weight(1f).testTag("sftp-login-busy"),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = { actions.signOutFiles() }, modifier = Modifier.testTag("sftp-cancel-login")) {
                Text(stringResource(R.string.cancel))
            }
        }
        return
    }
    Text(stringResource(R.string.ssh_files_sign_in_hint), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    val error = actions.fileLoginError
    if (error != null) {
        Text(error, Modifier.testTag("sftp-login-error"), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error)
    }
    FilledTonalButton(
        onClick = { actions.signInFiles() },
        modifier = Modifier.fillMaxWidth().testTag("sftp-sign-in"),
    ) { Text(stringResource(if (error != null) R.string.retry else R.string.ssh_files_sign_in)) }
}

@Composable
private fun SignOutFiles(actions: DesktopActions) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton(onClick = { actions.signOutFiles() }, modifier = Modifier.testTag("sftp-sign-out")) {
            Text(stringResource(R.string.ssh_files_sign_out))
        }
    }
}

@Composable
private fun transferState(state: TransferQueue.State): String = stringResource(when (state) {
    TransferQueue.State.WAITING -> R.string.transfer_state_waiting
    TransferQueue.State.RUNNING -> R.string.transfer_state_running
    TransferQueue.State.COMPLETED -> R.string.transfer_state_completed
    TransferQueue.State.FAILED -> R.string.transfer_state_failed
    TransferQueue.State.CANCELLED -> R.string.transfer_state_cancelled
})

@Composable
private fun Card(title: String, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface)
            content()
        }
    }
}
