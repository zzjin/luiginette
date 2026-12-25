// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette.library

import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import dev.luiginette.AppDialog
import dev.luiginette.CardShapeLarge
import dev.luiginette.cardColor
import dev.luiginette.insetColor
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.luiginette.AppTextField
import dev.luiginette.R
import dev.luiginette.ssh.SshKeyAlgorithm
import dev.luiginette.ssh.SshKeyType

private enum class KeyView { LIST, NEW, IMPORT }

@Composable
internal fun SshManageDialog(model: LibraryModel, dismiss: () -> Unit) {
    val context = LocalContext.current
    var view by remember { mutableStateOf(KeyView.LIST) }
    var copiedKey by remember { mutableStateOf<String?>(null) }
    var localProblem by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) { model.refreshSshStore() }

    val closeAll = {
        model.cancelKeyImport()
        dismiss()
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
    when (view) {
        KeyView.LIST -> KeyListDialog(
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
                view = KeyView.NEW
            },
            onPaste = {
                localProblem = null
                model.clearSshKeyMessage()
                copiedKey = null
                view = KeyView.IMPORT
            },
            onPickFile = {
                localProblem = null
                model.clearSshKeyMessage()
                copiedKey = null
                view = KeyView.IMPORT
            },
            onBack = closeAll,
        )
        KeyView.NEW -> NewKeyDialog(
            model = model,
            message = message,
            announce = announce,
            onBack = {
                localProblem = null
                model.clearSshKeyMessage()
                view = KeyView.LIST
            },
            onCreated = {
                localProblem = null
                copiedKey = null
                view = KeyView.LIST
            },
        )
        KeyView.IMPORT -> ImportKeyDialog(
            model = model,
            message = message,
            announce = announce,
            onPickFile = { importLauncher.launch(arrayOf("*/*")) },
            onBack = {
                model.cancelKeyImport()
                localProblem = null
                model.clearSshKeyMessage()
                view = KeyView.LIST
            },
            onDone = {
                localProblem = null
                copiedKey = null
                view = KeyView.LIST
            },
        )
    }
}

@Composable
private fun KeyListDialog(
    model: LibraryModel,
    message: String?,
    copiedKey: String?,
    announce: (LibraryModel.KeyImport) -> Unit,
    onCopy: (StoredSshKey) -> Unit,
    onShare: (StoredSshKey) -> Unit,
    onNew: () -> Unit,
    onPaste: () -> Unit,
    onPickFile: () -> Unit,
    onBack: () -> Unit,
) {
    AppDialog(
        title = stringResource(R.string.ssh_keys_title),
        closeLabel = stringResource(R.string.lib_close),
        closeTag = "close-ssh-keys",
        onDismiss = onBack,
    ) { modifier ->
        BoxWithConstraints(modifier) {
            val wide = maxWidth >= 620.dp
            val keys: @Composable () -> Unit = {
                SettingsCard(stringResource(R.string.ssh_keys_section)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = onNew, modifier = Modifier.testTag("new-ssh-key")) {
                            Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.ssh_new_key))
                        }
                        TextButton(onClick = onPaste, modifier = Modifier.testTag("paste-ssh-key")) {
                            Text(stringResource(R.string.ssh_paste_key))
                        }
                        TextButton(onClick = onPickFile, modifier = Modifier.testTag("import-ssh-key")) {
                            Text(stringResource(R.string.ssh_import_existing))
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
                                Row {
                                    TextButton(onClick = { onCopy(key) }, modifier = Modifier.testTag("copy-public-key-" + key.name)) {
                                        Text(stringResource(
                                            if (copiedKey == key.name) R.string.ssh_key_copied else R.string.ssh_key_copy,
                                        ))
                                    }
                                    TextButton(onClick = { onShare(key) }, modifier = Modifier.testTag("share-public-key-" + key.name)) {
                                        Text(stringResource(R.string.ssh_key_share))
                                    }
                                }
                            }
                        }
                    }
                }
            }
            val hosts: @Composable () -> Unit = {
                SettingsCard(stringResource(R.string.ssh_known_hosts)) {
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
                    SettingsCard(stringResource(R.string.ssh_key_passphrase_title)) {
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
}

@Composable
private fun SshRow(keyTag: String, deleteTag: String, onDelete: () -> Unit, content: @Composable RowScope.() -> Unit) {
    Surface(
        Modifier.fillMaxWidth().testTag(keyTag),
        shape = RoundedCornerShape(14.dp),
        color = insetColor(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 10.dp, end = 2.dp).heightIn(min = 52.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            content()
            IconButton(onClick = onDelete, modifier = Modifier.testTag(deleteTag)) {
                Icon(Icons.Default.Delete, stringResource(R.string.ssh_key_delete), Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.error)
            }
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
        Row {
            TextButton(
                onClick = { model.importSshKey(name, text, passphrase, onDone = onOutcome) },
                modifier = Modifier.testTag("import-with-passphrase"),
            ) { Text(stringResource(R.string.lib_save)) }
            TextButton(
                onClick = { model.cancelKeyImport() },
                modifier = Modifier.testTag("cancel-passphrase"),
            ) { Text(stringResource(R.string.lib_cancel)) }
        }
    }
}

@Composable
private fun NewKeyDialog(
    model: LibraryModel,
    message: String?,
    announce: (LibraryModel.KeyImport) -> Unit,
    onBack: () -> Unit,
    onCreated: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var type by remember { mutableStateOf(SshKeyType.ED25519) }
    var bits by remember { mutableStateOf(SshKeyType.ED25519.defaultSize) }
    var busy by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { if (!busy) onBack() },
        shape = CardShapeLarge,
        containerColor = cardColor(),
        title = { Text(stringResource(R.string.ssh_new_key), style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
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
                        Row(
                            Modifier.fillMaxWidth()
                                .selectable(
                                    type == option,
                                    role = Role.RadioButton,
                                    onClick = {
                                        type = option
                                        bits = option.defaultSize
                                    },
                                )
                                .padding(vertical = 2.dp)
                                .testTag("ssh-key-type-" + option.name.lowercase()),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = type == option, onClick = null)
                            Text(option.title, Modifier.padding(start = 8.dp))
                        }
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
                            Row(
                                Modifier.fillMaxWidth()
                                    .selectable(
                                        bits == size,
                                        role = Role.RadioButton,
                                        onClick = { bits = size },
                                    )
                                    .padding(vertical = 2.dp)
                                    .testTag("ssh-key-strength-$size"),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(selected = bits == size, onClick = null)
                                Text(label, Modifier.padding(start = 8.dp))
                            }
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
        },
        confirmButton = {
            TextButton(
                onClick = {
                    busy = true
                    model.generateSshKey(name, SshKeyAlgorithm(type, bits)) { outcome ->
                        busy = false
                        announce(outcome)
                        if (outcome == LibraryModel.KeyImport.IMPORTED) onCreated()
                    }
                },
                enabled = !busy,
                modifier = Modifier.testTag("create-ssh-key"),
            ) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Text(stringResource(R.string.ssh_key_create))
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onBack,
                enabled = !busy,
                modifier = Modifier.testTag("cancel-new-key"),
            ) { Text(stringResource(R.string.lib_cancel)) }
        },
    )
}

@Composable
private fun ImportKeyDialog(
    model: LibraryModel,
    message: String?,
    announce: (LibraryModel.KeyImport) -> Unit,
    onPickFile: () -> Unit,
    onBack: () -> Unit,
    onDone: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var text by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val pending = model.pendingKeyImport

    AlertDialog(
        onDismissRequest = { if (!busy) onBack() },
        shape = CardShapeLarge,
        containerColor = cardColor(),
        title = { Text(stringResource(R.string.ssh_key_paste_title), style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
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
                        busy = false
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
                    Spacer(Modifier.height(8.dp))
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
                    TextButton(
                        onClick = onPickFile,
                        modifier = Modifier.testTag("choose-ssh-key-file"),
                    ) { Text(stringResource(R.string.ssh_import_key)) }
                }
            }
        },
        confirmButton = {
            if (pending == null) {
                TextButton(
                    onClick = {
                        busy = true
                        model.importSshKey(name, text, onDone = { outcome ->
                            busy = false
                            announce(outcome)
                            if (outcome == LibraryModel.KeyImport.IMPORTED) onDone()
                        })
                    },
                    enabled = !busy && text.isNotBlank(),
                    modifier = Modifier.testTag("import-key-confirm"),
                ) {
                    if (busy) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Text(stringResource(R.string.ssh_key_import))
                    }
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onBack,
                enabled = !busy,
                modifier = Modifier.testTag("cancel-import-key"),
            ) { Text(stringResource(R.string.lib_cancel)) }
        },
    )
}

private fun queryKeyName(context: android.content.Context, uri: android.net.Uri): String? {
    val columns = arrayOf(android.provider.OpenableColumns.DISPLAY_NAME)
    context.contentResolver.query(uri, columns, null, null)?.use { row ->
        if (row.moveToFirst()) return row.getString(row.getColumnIndexOrThrow(columns[0]))
    }
    return uri.lastPathSegment
}
