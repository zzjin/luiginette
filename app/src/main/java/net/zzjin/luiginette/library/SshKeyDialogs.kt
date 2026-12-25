// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.library

import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import net.zzjin.luiginette.AppDialog
import net.zzjin.luiginette.AppTextField
import net.zzjin.luiginette.CardSection
import net.zzjin.luiginette.CompactQuietCapsule
import net.zzjin.luiginette.CompactTonalCapsule
import net.zzjin.luiginette.DestructiveIconButton
import net.zzjin.luiginette.InsetSurface
import net.zzjin.luiginette.PrimaryCapsule
import net.zzjin.luiginette.QuietCapsule
import net.zzjin.luiginette.R
import net.zzjin.luiginette.RadioChoiceRow
import net.zzjin.luiginette.ssh.SshKeyAlgorithm
import net.zzjin.luiginette.ssh.SshKeyType

private enum class KeyView { LIST, NEW, IMPORT }

@Composable
internal fun SshManageDialog(model: LibraryModel, dismiss: () -> Unit) {
    val context = LocalContext.current
    var view by remember { mutableStateOf(KeyView.LIST) }
    var copiedKey by remember { mutableStateOf<String?>(null) }
    var localProblem by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { model.refreshSshStore() }

    val closeAll = {
        model.cancelKeyImport()
        busy = false
        dismiss()
    }
    val backToList = {
        if (!busy) {
            model.cancelKeyImport()
            localProblem = null
            model.clearSshKeyMessage()
            view = KeyView.LIST
        }
    }
    val badKey = stringResource(R.string.ssh_key_bad)
    val imported = stringResource(R.string.ssh_key_imported)
    val shareTitle = stringResource(R.string.ssh_key_share_title)
    val announce: (LibraryModel.KeyImport) -> Unit = { outcome ->
        if (outcome != LibraryModel.KeyImport.NEEDS_PASSPHRASE) {
            val text = model.sshKeyMessage ?: if (outcome == LibraryModel.KeyImport.IMPORTED) imported else badKey
            Toast.makeText(context, text, Toast.LENGTH_LONG).show()
        }
    }
    val copyKey: (StoredSshKey) -> Unit = { key ->
        runCatching {
            val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
            clipboard?.setPrimaryClip(
                android.content.ClipData.newPlainText("SSH public key", key.authorizedKeysLine),
            )
        }.onSuccess { copiedKey = key.name }
    }
    val shareKey: (StoredSshKey) -> Unit = { key ->
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, key.authorizedKeysLine)
            putExtra(Intent.EXTRA_SUBJECT, key.name)
        }
        try {
            context.startActivity(Intent.createChooser(send, shareTitle))
        } catch (_: Exception) {
            copyKey(key)
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            Thread {
                try {
                    val name = queryKeyName(context, uri).orEmpty()
                    val text = context.contentResolver.openInputStream(uri)?.use { input ->
                        input.bufferedReader(Charsets.UTF_8).readText()
                    }
                    if (text != null) {
                        Handler(Looper.getMainLooper()).post {
                            view = KeyView.LIST
                            localProblem = null
                            model.importSshKey(name, text, onDone = announce)
                        }
                    } else {
                        Handler(Looper.getMainLooper()).post { localProblem = badKey }
                    }
                } catch (_: Exception) {
                    Handler(Looper.getMainLooper()).post { localProblem = badKey }
                }
            }.start()
        }
    }

    val message = localProblem ?: model.sshKeyMessage
    val title = stringResource(when (view) {
        KeyView.LIST -> R.string.ssh_keys_title
        KeyView.NEW -> R.string.ssh_new_key
        KeyView.IMPORT -> R.string.ssh_key_paste_title
    })
    AppDialog(
        title = title,
        closeLabel = stringResource(R.string.lib_close),
        closeTag = "close-ssh-keys",
        onDismiss = { if (!busy) closeAll() },
        onDismissRequest = {
            if (!busy) {
                if (view != KeyView.LIST) backToList() else closeAll()
            }
        },
        dismissible = !busy,
        closeEnabled = !busy,
        onBack = if (view != KeyView.LIST) backToList else null,
        backTag = "ssh-keys-back",
    ) { modifier ->
        key(view) {
            when (view) {
                KeyView.LIST -> KeyListContent(
                    modifier = modifier,
                    model = model,
                    message = message,
                    copiedKey = copiedKey,
                    announce = announce,
                    onCopy = copyKey,
                    onShare = shareKey,
                    onNew = {
                        localProblem = null
                        model.clearSshKeyMessage()
                        copiedKey = null
                        busy = false
                        view = KeyView.NEW
                    },
                    onPaste = {
                        localProblem = null
                        model.clearSshKeyMessage()
                        copiedKey = null
                        busy = false
                        view = KeyView.IMPORT
                    },
                    onPickFile = {
                        localProblem = null
                        model.clearSshKeyMessage()
                        copiedKey = null
                        busy = false
                        view = KeyView.IMPORT
                    },
                )
                KeyView.NEW -> NewKeyContent(
                    modifier = modifier,
                    model = model,
                    message = message,
                    announce = announce,
                    busy = busy,
                    onBusyChange = { busy = it },
                    onBack = backToList,
                    onCreated = {
                        localProblem = null
                        copiedKey = null
                        busy = false
                        view = KeyView.LIST
                    },
                )
                KeyView.IMPORT -> ImportKeyContent(
                    modifier = modifier,
                    model = model,
                    message = message,
                    announce = announce,
                    busy = busy,
                    onBusyChange = { busy = it },
                    onPickFile = { importLauncher.launch(arrayOf("*/*")) },
                    onBack = backToList,
                    onDone = {
                        localProblem = null
                        copiedKey = null
                        busy = false
                        view = KeyView.LIST
                    },
                )
            }
        }
    }
}

@Composable
private fun KeyListContent(
    modifier: Modifier,
    model: LibraryModel,
    message: String?,
    copiedKey: String?,
    announce: (LibraryModel.KeyImport) -> Unit,
    onCopy: (StoredSshKey) -> Unit,
    onShare: (StoredSshKey) -> Unit,
    onNew: () -> Unit,
    onPaste: () -> Unit,
    onPickFile: () -> Unit,
) {
    BoxWithConstraints(modifier) {
        val wide = maxWidth >= 620.dp
        val keys: @Composable () -> Unit = {
            CardSection(stringResource(R.string.ssh_keys_section)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CompactTonalCapsule(onClick = onNew, modifier = Modifier.testTag("new-ssh-key")) {
                        Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.ssh_new_key), style = MaterialTheme.typography.labelLarge)
                    }
                    CompactTonalCapsule(onClick = onPaste, modifier = Modifier.testTag("paste-ssh-key")) {
                        Text(stringResource(R.string.ssh_paste_key), style = MaterialTheme.typography.labelLarge)
                    }
                    CompactQuietCapsule(onClick = onPickFile, modifier = Modifier.testTag("import-ssh-key")) {
                        Text(stringResource(R.string.ssh_import_existing), style = MaterialTheme.typography.labelLarge)
                    }
                }
                if (model.sshKeys.isEmpty()) {
                    EmptySshCard(stringResource(R.string.ssh_no_keys))
                } else {
                    Text(
                        stringResource(R.string.ssh_key_instructions),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                for (key in model.sshKeys) {
                    SshRow("ssh-key-" + key.name, "delete-key-" + key.name, { model.deleteSshKey(key.name) }) {
                        Icon(Icons.Default.Lock, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
                        Column(Modifier.weight(1f).padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(key.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                            Text(
                                if (key.isEncrypted) key.typeName + " · " + stringResource(R.string.ssh_key_protected)
                                else key.typeName,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(key.fingerprint, style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                CompactQuietCapsule(onClick = { onCopy(key) }, modifier = Modifier.testTag("copy-public-key-" + key.name)) {
                                    Text(
                                        stringResource(
                                            if (copiedKey == key.name) R.string.ssh_key_copied else R.string.ssh_key_copy,
                                        ),
                                        style = MaterialTheme.typography.labelLarge,
                                    )
                                }
                                CompactQuietCapsule(onClick = { onShare(key) }, modifier = Modifier.testTag("share-public-key-" + key.name)) {
                                    Text(stringResource(R.string.ssh_key_share), style = MaterialTheme.typography.labelLarge)
                                }
                            }
                        }
                    }
                }
            }
        }
        val hosts: @Composable () -> Unit = {
            CardSection(stringResource(R.string.ssh_known_hosts)) {
                if (model.sshHosts.isEmpty()) {
                    EmptySshCard(stringResource(R.string.ssh_no_hosts))
                }
                for ((endpoint, hostKey) in model.sshHosts) {
                    SshRow("ssh-host-" + endpoint, "delete-host-" + endpoint, { model.deleteSshHost(endpoint) }) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(endpoint, style = MaterialTheme.typography.bodyLarge, maxLines = 2,
                                overflow = TextOverflow.Ellipsis)
                            Text(hostKey.fingerprint, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2,
                                overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 4.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val pending = model.pendingKeyImport
            if (pending != null) {
                CardSection(stringResource(R.string.ssh_key_passphrase_title)) {
                    PassphraseSection(model, pending, announce)
                }
            }
            if (message != null) {
                Text(
                    message,
                    modifier = Modifier.testTag("ssh-key-message"),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (wide) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Column(Modifier.weight(1f)) { keys() }
                    Column(Modifier.weight(1f)) { hosts() }
                }
            } else {
                keys()
                hosts()
            }
        }
    }
}

@Composable
private fun SshRow(keyTag: String, deleteTag: String, onDelete: () -> Unit, content: @Composable RowScope.() -> Unit) {
    InsetSurface(Modifier.fillMaxWidth().testTag(keyTag)) {
        Row(
            Modifier.fillMaxWidth().padding(start = 10.dp, end = 2.dp).heightIn(min = 52.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            content()
            DestructiveIconButton(
                onClick = onDelete,
                modifier = Modifier.testTag(deleteTag),
                contentDescription = stringResource(R.string.ssh_key_delete),
            )
        }
    }
}

@Composable
private fun EmptySshCard(message: String) {
    Text(message, Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp),
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun PassphraseSection(
    model: LibraryModel,
    pending: Pair<String, String>,
    onOutcome: (LibraryModel.KeyImport) -> Unit,
) {
    val (name, text) = pending
    var passphrase by remember(pending) { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(
                R.string.ssh_key_passphrase_needed,
                name.ifBlank { stringResource(R.string.ssh_key_unnamed) },
            ),
        )
        AppTextField(
            value = passphrase,
            onValueChange = { passphrase = it },
            label = stringResource(R.string.ssh_key_passphrase),
            modifier = Modifier.fillMaxWidth().testTag("key-passphrase"),
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                autoCorrectEnabled = false,
            ),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CompactTonalCapsule(
                onClick = { model.importSshKey(name, text, passphrase, onDone = onOutcome) },
                modifier = Modifier.testTag("import-with-passphrase"),
            ) { Text(stringResource(R.string.lib_save), style = MaterialTheme.typography.labelLarge) }
            CompactQuietCapsule(
                onClick = { model.cancelKeyImport() },
                modifier = Modifier.testTag("cancel-passphrase"),
            ) { Text(stringResource(R.string.lib_cancel), style = MaterialTheme.typography.labelLarge) }
        }
    }
}

@Composable
private fun NewKeyContent(
    modifier: Modifier,
    model: LibraryModel,
    message: String?,
    announce: (LibraryModel.KeyImport) -> Unit,
    busy: Boolean,
    onBusyChange: (Boolean) -> Unit,
    onBack: () -> Unit,
    onCreated: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var type by remember { mutableStateOf(SshKeyType.ED25519) }
    var bits by remember { mutableStateOf(SshKeyType.ED25519.defaultSize) }

    Column(modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().weight(1f, fill = false)
                .verticalScroll(rememberScrollState()).padding(bottom = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (message != null) {
                Text(
                    message,
                    modifier = Modifier.padding(bottom = 6.dp).testTag("ssh-key-message"),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            AppTextField(
                value = name,
                onValueChange = { if (it.length <= 100) name = it },
                label = stringResource(R.string.ssh_key_name),
                modifier = Modifier.fillMaxWidth().testTag("ssh-key-name"),
                singleLine = true,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Text),
            )
            Text(
                stringResource(R.string.ssh_key_type),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(top = 8.dp, bottom = 2.dp),
            )
            Column(Modifier.fillMaxWidth().testTag("ssh-key-type")) {
                for (option in SshKeyType.entries) {
                    RadioChoiceRow(
                        label = option.title,
                        selected = type == option,
                        tag = "ssh-key-type-" + option.name.lowercase(),
                        onClick = {
                            type = option
                            bits = option.defaultSize
                        },
                    )
                }
            }
            if (type != SshKeyType.ED25519) {
                Text(
                    stringResource(R.string.ssh_key_strength),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 8.dp, bottom = 2.dp),
                )
                Column(Modifier.fillMaxWidth().testTag("ssh-key-strength")) {
                    for (size in type.sizes) {
                        val label = if (type == SshKeyType.ECDSA) "P-$size" else size.toString()
                        RadioChoiceRow(
                            label = label,
                            selected = bits == size,
                            tag = "ssh-key-strength-$size",
                            onClick = { bits = size },
                        )
                    }
                }
                if (type == SshKeyType.RSA && bits < 2048) {
                    Text(
                        stringResource(R.string.ssh_key_rsa_caution, bits),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            QuietCapsule(
                onClick = onBack,
                enabled = !busy,
                modifier = Modifier.testTag("cancel-new-key"),
            ) { Text(stringResource(R.string.lib_cancel), style = MaterialTheme.typography.labelLarge) }
            PrimaryCapsule(
                onClick = {
                    onBusyChange(true)
                    model.generateSshKey(name, SshKeyAlgorithm(type, bits)) { outcome ->
                        onBusyChange(false)
                        announce(outcome)
                        if (outcome == LibraryModel.KeyImport.IMPORTED) onCreated()
                    }
                },
                enabled = !busy,
                modifier = Modifier.testTag("create-ssh-key"),
            ) {
                if (busy) {
                    CircularProgressIndicator(
                        Modifier.size(18.dp), strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                } else {
                    Text(stringResource(R.string.ssh_key_create), style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

@Composable
private fun ImportKeyContent(
    modifier: Modifier,
    model: LibraryModel,
    message: String?,
    announce: (LibraryModel.KeyImport) -> Unit,
    busy: Boolean,
    onBusyChange: (Boolean) -> Unit,
    onPickFile: () -> Unit,
    onBack: () -> Unit,
    onDone: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var text by remember { mutableStateOf("") }
    val pending = model.pendingKeyImport

    Column(modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().weight(1f, fill = false)
                .verticalScroll(rememberScrollState()).padding(bottom = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (message != null) {
                Text(
                    message,
                    modifier = Modifier.padding(bottom = 6.dp).testTag("ssh-key-message"),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (pending != null) {
                PassphraseSection(model, pending) { outcome ->
                    onBusyChange(false)
                    announce(outcome)
                    if (outcome == LibraryModel.KeyImport.IMPORTED) onDone()
                }
            } else {
                AppTextField(
                    value = name,
                    onValueChange = { if (it.length <= 100) name = it },
                    label = stringResource(R.string.ssh_key_name),
                    modifier = Modifier.fillMaxWidth().testTag("ssh-key-name"),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Text),
                )
                AppTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = stringResource(R.string.ssh_key_private),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp).testTag("ssh-key-text"),
                    placeholder = stringResource(R.string.ssh_key_private_hint),
                    textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                    singleLine = false,
                    maxLines = 8,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Text),
                )
                CompactTonalCapsule(
                    onClick = onPickFile,
                    modifier = Modifier.testTag("choose-ssh-key-file"),
                ) { Text(stringResource(R.string.ssh_import_key), style = MaterialTheme.typography.labelLarge) }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            QuietCapsule(
                onClick = onBack,
                enabled = !busy,
                modifier = Modifier.testTag("cancel-import-key"),
            ) { Text(stringResource(R.string.lib_cancel), style = MaterialTheme.typography.labelLarge) }
            if (pending == null) {
                PrimaryCapsule(
                    onClick = {
                        onBusyChange(true)
                        model.importSshKey(name, text, onDone = { outcome ->
                            onBusyChange(false)
                            announce(outcome)
                            if (outcome == LibraryModel.KeyImport.IMPORTED) onDone()
                        })
                    },
                    enabled = !busy && text.isNotBlank(),
                    modifier = Modifier.testTag("import-key-confirm"),
                ) {
                    if (busy) {
                        CircularProgressIndicator(
                            Modifier.size(18.dp), strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    } else {
                        Text(stringResource(R.string.ssh_key_import), style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

private fun queryKeyName(context: android.content.Context, uri: android.net.Uri): String? {
    val columns = arrayOf(android.provider.OpenableColumns.DISPLAY_NAME)
    context.contentResolver.query(uri, columns, null, null)?.use { row ->
        if (row.moveToFirst()) return row.getString(row.getColumnIndexOrThrow(columns[0]))
    }
    return uri.lastPathSegment
}
