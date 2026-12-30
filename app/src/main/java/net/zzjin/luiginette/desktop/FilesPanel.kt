// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.desktop

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import net.zzjin.luiginette.AppTextField
import net.zzjin.luiginette.CardSection
import net.zzjin.luiginette.CompactQuietCapsule
import net.zzjin.luiginette.DestructiveIconButton
import net.zzjin.luiginette.QuietCapsule
import net.zzjin.luiginette.R
import net.zzjin.luiginette.TonalCapsule
import net.zzjin.luiginette.ssh.SftpEntry
import net.zzjin.luiginette.transfer.TransferQueue
import java.io.File

@Composable
internal fun FilesContent(
    actions: DesktopActions,
    onSftpUpload: (String) -> Unit,
    canNativeFetch: Boolean = true,
    modifier: Modifier = Modifier,
) {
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
    BoxWithConstraints(modifier) {
        val wide = maxWidth >= 620.dp
        val local: @Composable () -> Unit = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (canNativeFetch) {
                    CardSection(stringResource(R.string.files_fetch_title)) {
                        AppTextField(
                            path, { path = it }, stringResource(R.string.fetch_path_hint),
                            Modifier.fillMaxWidth().testTag("fetch-path"), singleLine = true,
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TonalCapsule(
                                onClick = { actions.fetchMacFile(path.trim()); path = "" },
                                enabled = path.isNotBlank() && download == null,
                                modifier = Modifier.testTag("fetch-mac-file"),
                            ) { Text(stringResource(R.string.fetch_file), style = MaterialTheme.typography.labelLarge) }
                        }
                    }
                }
                if (download != null || queue.isNotEmpty()) {
                    CardSection(stringResource(R.string.files_transfers_title)) {
                        if (download != null) {
                            Text("${(download * 100).toInt()}%", style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            LinearProgressIndicator(progress = { download.toFloat() }, modifier = Modifier.fillMaxWidth())
                            CompactQuietCapsule(
                                onClick = { actions.cancelDownload() },
                                modifier = Modifier.testTag("cancel-download"),
                            ) { Text(stringResource(R.string.cancel), style = MaterialTheme.typography.labelLarge) }
                        }
                        for (item in queue) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(item.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    "${transferState(item.state)} ${(item.progress * 100).toInt()}%",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (item.isActive) {
                                    CompactQuietCapsule(
                                        onClick = { actions.cancelTransfer(item.id) },
                                        modifier = Modifier.testTag("cancel-transfer-" + item.id),
                                    ) { Text(stringResource(R.string.cancel), style = MaterialTheme.typography.labelLarge) }
                                }
                            }
                            if (item.isActive) {
                                LinearProgressIndicator(progress = { item.progress.toFloat() }, modifier = Modifier.fillMaxWidth())
                            }
                        }
                        if (queue.any { !it.isActive }) {
                            CompactQuietCapsule(
                                onClick = { actions.clearCompletedTransfers() },
                                modifier = Modifier.testTag("clear-completed-transfers"),
                            ) { Text(stringResource(R.string.transfer_clear_completed), style = MaterialTheme.typography.labelLarge) }
                        }
                    }
                }
                CardSection(stringResource(R.string.downloaded_files)) {
                    if (actions.completedDownloads.isEmpty()) {
                        Text(stringResource(R.string.no_downloads), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    for (file in actions.completedDownloads) {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("download-" + file.name)
                                .clip(MaterialTheme.shapes.small).clickable { save(file) }.padding(start = 10.dp),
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
                            DestructiveIconButton(
                                onClick = { actions.deleteDownload(file) },
                                modifier = Modifier.testTag("delete-download-" + file.name),
                                contentDescription = stringResource(R.string.download_delete),
                            )
                        }
                    }
                }
            }
        }
        val remote: @Composable () -> Unit = {
            CardSection(stringResource(R.string.sftp_title)) {
                val current = actions.sftpPath
                if (!actions.sshAvailable()) {
                    FileLogin(actions)
                } else if (current == null) {
                    if (actions.canSignOutFiles) SignOutFiles(actions)
                    Text(stringResource(R.string.sftp_open_hint), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TonalCapsule(
                        onClick = { actions.sftpOpen(".") }, enabled = !actions.sftpBusy,
                        modifier = Modifier.fillMaxWidth().testTag("sftp-open"),
                    ) { Text(stringResource(R.string.sftp_title), style = MaterialTheme.typography.labelLarge) }
                } else {
                    if (actions.canSignOutFiles) SignOutFiles(actions)
                    SftpBreadcrumbs(actions, current)
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (current != "/") {
                            QuietCapsule(
                                onClick = { actions.sftpParent() }, enabled = !actions.sftpBusy,
                                modifier = Modifier.weight(1f).testTag("sftp-parent"),
                            ) { Text("..  " + stringResource(R.string.sftp_parent), style = MaterialTheme.typography.labelLarge,
                                maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                        TonalCapsule(
                            onClick = { onSftpUpload(current) }, enabled = !actions.sftpBusy,
                            modifier = Modifier.weight(1f).testTag("sftp-upload"),
                        ) { Text(stringResource(R.string.sftp_upload_here), style = MaterialTheme.typography.labelLarge,
                            maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        CompactQuietCapsule(
                            onClick = { actions.sftpReload() }, enabled = !actions.sftpBusy,
                            modifier = Modifier.testTag("sftp-reload"),
                        ) { Text(stringResource(R.string.sftp_reload), style = MaterialTheme.typography.labelLarge,
                            maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                    if (actions.sftpBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    val entries = remember(actions.sftpEntries) { sortSftpEntries(actions.sftpEntries) }
                    if (entries.isEmpty() && !actions.sftpBusy) {
                        Text(stringResource(R.string.sftp_empty), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    for (entry in entries) {
                        val full = current.trimEnd('/') + "/" + entry.name
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("sftp-" + entry.name)
                                .clip(MaterialTheme.shapes.small).clickable(enabled = !actions.sftpBusy) {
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
        // Direct sessions can sign in to SSH just for files, so the SFTP card is always offered.
        if (wide) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.weight(1f).padding(end = 2.dp)) { local() }
                Column(Modifier.weight(1f)) { remote() }
            }
        } else {
            Column(Modifier.fillMaxWidth().padding(bottom = 4.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                local()
                remote()
            }
        }
    }
}

@Composable
private fun SftpBreadcrumbs(actions: DesktopActions, current: String) {
    val segments = current.split('/').filter { it.isNotEmpty() }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).testTag("sftp-breadcrumbs"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        SftpCrumb(
            label = "/",
            tag = "sftp-crumb-root",
            current = segments.isEmpty(),
            enabled = !actions.sftpBusy,
        ) { actions.sftpOpen("/") }
        var path = ""
        segments.forEachIndexed { index, segment ->
            path += "/$segment"
            Text(
                "/",
                Modifier.clearAndSetSemantics {},
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SftpCrumb(
                label = segment,
                tag = "sftp-crumb-$index",
                current = index == segments.lastIndex,
                enabled = !actions.sftpBusy,
            ) { actions.sftpOpen(path) }
        }
    }
}

@Composable
private fun SftpCrumb(
    label: String,
    tag: String,
    current: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier.testTag(tag).clip(MaterialTheme.shapes.small)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        shape = MaterialTheme.shapes.small,
        color = if (current) MaterialTheme.colorScheme.primary else Color.Transparent,
        contentColor = if (current) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
    ) {
        Text(
            label,
            Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

internal fun sortSftpEntries(entries: List<SftpEntry>): List<SftpEntry> =
    entries.sortedWith { left, right ->
        if (left.isDirectory != right.isDirectory) {
            if (left.isDirectory) -1 else 1
        } else {
            val natural = compareNatural(left.name, right.name)
            if (natural != 0) natural else left.name.compareTo(right.name)
        }
    }

/** Case-insensitive natural order: ASCII digit runs compare by numeric value, then zero padding. */
private fun compareNatural(left: String, right: String): Int {
    var i = 0
    var j = 0
    while (i < left.length && j < right.length) {
        val a = left[i]
        val b = right[j]
        if (a in '0'..'9' && b in '0'..'9') {
            val startA = i
            while (i < left.length && left[i] in '0'..'9') i++
            val startB = j
            while (j < right.length && right[j] in '0'..'9') j++
            val digitsA = left.substring(startA, i)
            val digitsB = right.substring(startB, j)
            val significantA = digitsA.trimStart('0')
            val significantB = digitsB.trimStart('0')
            if (significantA.length != significantB.length) {
                return significantA.length - significantB.length
            }
            val numeric = significantA.compareTo(significantB)
            if (numeric != 0) return numeric
            val zerosA = digitsA.length - significantA.length
            val zerosB = digitsB.length - significantB.length
            if (zerosA != zerosB) return zerosA - zerosB
        } else {
            val lowerA = a.lowercaseChar()
            val lowerB = b.lowercaseChar()
            if (lowerA != lowerB) return lowerA.compareTo(lowerB)
            i++
            j++
        }
    }
    return (left.length - i) - (right.length - j)
}

@Composable
private fun FileLogin(actions: DesktopActions) {
    if (actions.fileLoginBusy) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            Text(stringResource(R.string.ssh_files_signing_in), Modifier.weight(1f).testTag("sftp-login-busy"),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            CompactQuietCapsule(onClick = { actions.signOutFiles() }, modifier = Modifier.testTag("sftp-cancel-login")) {
                Text(stringResource(R.string.cancel), style = MaterialTheme.typography.labelLarge)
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
    TonalCapsule(
        onClick = { actions.signInFiles() },
        modifier = Modifier.fillMaxWidth().testTag("sftp-sign-in"),
    ) { Text(stringResource(if (error != null) R.string.retry else R.string.ssh_files_sign_in),
        style = MaterialTheme.typography.labelLarge) }
}

@Composable
private fun SignOutFiles(actions: DesktopActions) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        CompactQuietCapsule(onClick = { actions.signOutFiles() }, modifier = Modifier.testTag("sftp-sign-out")) {
            Text(stringResource(R.string.ssh_files_sign_out), style = MaterialTheme.typography.labelLarge)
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
