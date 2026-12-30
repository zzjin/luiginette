// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document as SafDocument
import android.provider.OpenableColumns
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import net.zzjin.luiginette.session.StandardSession
import net.zzjin.luiginette.transfer.UploadPlan
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.Instant

/** A temporary Storage Access Framework grant belongs to this session, never to the library. */
internal class DocumentUpload(private val app: Context, private val session: StandardSession, private val scope: CoroutineScope) {
    class Document(val uri: Uri, val plan: UploadPlan) {
        val name get() = plan.name
        val size get() = plan.size
    }
    var documents by mutableStateOf<List<Document>>(emptyList())
        private set
    val document: Document? get() = documents.firstOrNull()
    val totalSize: Long get() = documents.sumOf { it.size }
    val pendingNames: List<String> get() = documents.map { it.name }
    /** The upload dialog hides while the user picks a drop position on the desktop. */
    var dragArmed by mutableStateOf(false)
        private set

    fun armDrag() {
        dragArmed = true
    }

    fun disarmDrag() {
        dragArmed = false
    }
    val progress = MutableStateFlow<Int?>(null)
    private var work: Job? = null

    fun choose(uri: Uri) = choose(listOf(uri))

    fun choose(uris: List<Uri>) {
        val contentUris = uris.filter { it.scheme == "content" }
        if (work?.isActive == true || contentUris.isEmpty()) return
        work = scope.launch {
            documents = try {
                withContext(Dispatchers.IO) {
                    val scanned = ArrayList<Document>(contentUris.size)
                    for (uri in contentUris) scanned.add(scanDocument(uri))
                    scanned
                }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
            if (documents.isEmpty()) toast(R.string.upload_invalid)
        }
    }

    private suspend fun scanDocument(uri: Uri): Document {
        if (DocumentsContract.isTreeUri(uri) && uri.pathSegments.size == 2) {
            return Document(uri, scanTree(uri))
        }
        val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return requireNotNull(app.contentResolver.query(uri, columns, null, null, null)).use { row ->
            require(row.moveToFirst())
            val name = row.getString(row.getColumnIndexOrThrow(columns[0]))
            val index = row.getColumnIndexOrThrow(columns[1])
            require(!row.isNull(index))
            val size = row.getLong(index)
            val node = UploadPlan.Node(uri.toString(), name, size, modifiedAt = queryLastModified(uri))
            Document(uri, UploadPlan.scan(node, { _, _ -> }) {
                requireNotNull(app.contentResolver.openInputStream(uri))
            })
        }
    }

    /** Not every content provider exposes SAF's optional last_modified column. */
    private fun queryLastModified(uri: Uri): Instant? = runCatching {
        app.contentResolver.query(uri, arrayOf(SafDocument.COLUMN_LAST_MODIFIED), null, null, null)?.use { row ->
            if (!row.moveToFirst()) return@use null
            val index = row.getColumnIndex(SafDocument.COLUMN_LAST_MODIFIED)
            if (index < 0 || row.isNull(index)) return@use null
            val millis = row.getLong(index)
            if (millis > 0L) Instant.ofEpochMilli(millis) else null
        }
    }.getOrNull()

    private suspend fun scanTree(tree: Uri): UploadPlan {
        val context = currentCoroutineContext()
        val resolver = app.contentResolver
        val baseColumns = arrayOf(SafDocument.COLUMN_DOCUMENT_ID, SafDocument.COLUMN_DISPLAY_NAME,
            SafDocument.COLUMN_MIME_TYPE, SafDocument.COLUMN_SIZE)
        val columns = baseColumns + SafDocument.COLUMN_LAST_MODIFIED
        fun query(uri: Uri, accept: (UploadPlan.Node) -> Unit) {
            context.ensureActive()
            val cursor = runCatching { resolver.query(uri, columns, null, null, null) }
                .getOrElse { resolver.query(uri, baseColumns, null, null, null) }
            requireNotNull(cursor).use { row ->
                val indices = baseColumns.map { row.getColumnIndexOrThrow(it) }
                val modifiedIndex = row.getColumnIndex(SafDocument.COLUMN_LAST_MODIFIED)
                while (row.moveToNext()) {
                    context.ensureActive()
                    val mime = requireNotNull(row.getString(indices[2]))
                    val size = if (mime == SafDocument.MIME_TYPE_DIR) null else {
                        require(!row.isNull(indices[3]))
                        row.getLong(indices[3])
                    }
                    val modifiedAt = if (modifiedIndex >= 0 && !row.isNull(modifiedIndex)) {
                        row.getLong(modifiedIndex).takeIf { it > 0L }?.let(Instant::ofEpochMilli)
                    } else null
                    accept(UploadPlan.Node(row.getString(indices[0]), row.getString(indices[1]), size,
                        modifiedAt = modifiedAt))
                }
                require(!row.extras.getBoolean(DocumentsContract.EXTRA_LOADING))
                require(!row.extras.containsKey(DocumentsContract.EXTRA_ERROR))
            }
        }
        val id = DocumentsContract.getTreeDocumentId(tree)
        val roots = mutableListOf<UploadPlan.Node>()
        query(DocumentsContract.buildDocumentUriUsingTree(tree, id)) { roots.add(it) }
        val root = roots.single()
        require(root.id == id && root.size == null)
        return UploadPlan.scan(root, { parent, accept ->
            query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent), accept)
        }) { child ->
            requireNotNull(resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, child)))
        }
    }

    fun send() {
        if (work?.isActive == true || progress.value != null) return
        work = scope.launch {
            val success = sendSelected("~/Downloads")
            currentCoroutineContext().ensureActive()
            toast(if (success) R.string.upload_success else R.string.upload_failed)
        }
    }

    /** Uploads the chosen documents into a Mac [directory] (the folder a drag was dropped on). */
    suspend fun uploadToDirectory(directory: String): Boolean {
        if (work?.isActive == true || progress.value != null) {
            dragArmed = false
            return false
        }
        return sendSelected(directory)
    }

    private suspend fun sendSelected(directory: String): Boolean {
        val targets = documents
        if (targets.isEmpty()) {
            documents = emptyList()
            dragArmed = false
            progress.value = null
            return false
        }
        val total = targets.sumOf { it.size }
        progress.value = 0
        var completed = 0L
        val success = try {
            var ok = true
            for (target in targets) {
                val uploaded = session.upload(target.plan, { written ->
                    progress.value = ((completed + written) * 100 / total.coerceAtLeast(1))
                        .coerceIn(0L, 100L).toInt()
                }, directory).success
                if (!uploaded) {
                    ok = false
                    break
                }
                completed += target.size
            }
            ok
        } catch (_: TimeoutCancellationException) { false }
        catch (_: CancellationException) { false }
        catch (_: Exception) { false }
        documents = emptyList()
        dragArmed = false
        progress.value = null
        return success
    }

    fun stop(notify: Boolean = false) {
        if (notify && progress.value != null) toast(R.string.upload_cancelled)
        work?.cancel()
        documents = emptyList()
        dragArmed = false
        progress.value = null
    }

    private fun toast(message: Int) = Toast.makeText(app, message, Toast.LENGTH_LONG).show()
}

@Composable
internal fun UploadDialog(transfer: DocumentUpload, ready: Boolean, onDrag: () -> Unit = {}) {
    if (transfer.dragArmed) return
    val documents = transfer.documents
    val file = documents.firstOrNull() ?: return
    val percent by transfer.progress.collectAsStateWithLifecycle()
    val close = { transfer.stop(notify = true) }
    AppAlertDialog(
        onDismissRequest = close,
        title = if (percent == null) stringResource(R.string.upload_title)
        else stringResource(R.string.upload_progress, percent ?: 0),
        content = {
            Text(
                if (documents.size > 1) "${file.name} 等 ${documents.size} 个项目" else file.name,
                modifier = Modifier.fillMaxWidth(), maxLines = 3, overflow = TextOverflow.Ellipsis,
            )
            if (documents.size == 1 && file.plan.folderCount > 0) {
                Text(stringResource(R.string.upload_folder_count, file.plan.fileCount))
            }
            Text(
                Formatter.formatFileSize(
                    LocalContext.current,
                    if (documents.size > 1) transfer.totalSize else file.size,
                ),
            )
            if (percent != null) {
                LinearProgressIndicator(
                    progress = { (percent ?: 0) / 100f },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Text(stringResource(R.string.upload_warning))
        },
        actions = {
            QuietCapsule(onClick = close, modifier = Modifier.testTag("cancel-upload")) {
                Text(stringResource(R.string.cancel), style = MaterialTheme.typography.labelLarge)
            }
            if (percent == null) {
                TonalCapsule(onClick = onDrag, enabled = ready, modifier = Modifier.testTag("drag-upload")) {
                    Text(stringResource(R.string.upload_drag), style = MaterialTheme.typography.labelLarge)
                }
                PrimaryCapsule(onClick = transfer::send, enabled = ready, modifier = Modifier.testTag("confirm-upload")) {
                    Text(stringResource(R.string.upload_file), style = MaterialTheme.typography.labelLarge)
                }
            }
        },
    )
}
