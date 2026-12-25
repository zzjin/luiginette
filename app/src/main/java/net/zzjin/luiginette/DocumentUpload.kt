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

/** A temporary Storage Access Framework grant belongs to this session, never to the library. */
internal class DocumentUpload(private val app: Context, private val session: StandardSession, private val scope: CoroutineScope) {
    class Document(val uri: Uri, val plan: UploadPlan) {
        val name get() = plan.name
        val size get() = plan.size
    }
    var document by mutableStateOf<Document?>(null)
        private set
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

    fun choose(uri: Uri) {
        if (work?.isActive == true || uri.scheme != "content") return
        work = scope.launch {
            document = try {
                withContext(Dispatchers.IO) {
                    if (DocumentsContract.isTreeUri(uri) && uri.pathSegments.size == 2) {
                        return@withContext Document(uri, scanTree(uri))
                    }
                    val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
                    app.contentResolver.query(uri, columns, null, null, null)?.use { row ->
                        require(row.moveToFirst())
                        val name = row.getString(row.getColumnIndexOrThrow(columns[0]))
                        val index = row.getColumnIndexOrThrow(columns[1])
                        require(!row.isNull(index))
                        val size = row.getLong(index)
                        val node = UploadPlan.Node(uri.toString(), name, size)
                        Document(uri, UploadPlan.scan(node, { _, _ -> }) {
                            requireNotNull(app.contentResolver.openInputStream(uri))
                        })
                    }
                }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            if (document == null) toast(R.string.upload_invalid)
        }
    }

    private suspend fun scanTree(tree: Uri): UploadPlan {
        val context = currentCoroutineContext()
        val resolver = app.contentResolver
        val columns = arrayOf(SafDocument.COLUMN_DOCUMENT_ID, SafDocument.COLUMN_DISPLAY_NAME,
            SafDocument.COLUMN_MIME_TYPE, SafDocument.COLUMN_SIZE)
        fun query(uri: Uri, accept: (UploadPlan.Node) -> Unit) {
            context.ensureActive()
            requireNotNull(resolver.query(uri, columns, null, null, null)).use { cursor ->
                val indices = columns.map(cursor::getColumnIndexOrThrow)
                while (cursor.moveToNext()) {
                    context.ensureActive()
                    val mime = requireNotNull(cursor.getString(indices[2]))
                    val size = if (mime == SafDocument.MIME_TYPE_DIR) null else {
                        require(!cursor.isNull(indices[3]))
                        cursor.getLong(indices[3])
                    }
                    accept(UploadPlan.Node(cursor.getString(indices[0]), cursor.getString(indices[1]), size))
                }
                require(!cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING))
                require(!cursor.extras.containsKey(DocumentsContract.EXTRA_ERROR))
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

    /** Uploads the chosen document into a Mac [directory] (the folder a drag was dropped on). */
    suspend fun uploadToDirectory(directory: String): Boolean {
        if (work?.isActive == true || progress.value != null) return false
        return sendSelected(directory)
    }

    private suspend fun sendSelected(directory: String): Boolean {
        val target = document ?: return false
        progress.value = 0
        val success = try {
            session.upload(target.plan, { written ->
                progress.value = (written * 100 / target.size.coerceAtLeast(1)).toInt()
            }, directory).success
        } catch (_: TimeoutCancellationException) { false }
        catch (_: CancellationException) { return false }
        catch (_: Exception) { false }
        document = null
        dragArmed = false
        progress.value = null
        return success
    }

    fun stop(notify: Boolean = false) {
        if (notify && progress.value != null) toast(R.string.upload_cancelled)
        work?.cancel()
        document = null
        dragArmed = false
        progress.value = null
    }

    private fun toast(message: Int) = Toast.makeText(app, message, Toast.LENGTH_LONG).show()
}

@Composable
internal fun UploadDialog(transfer: DocumentUpload, ready: Boolean, onDrag: () -> Unit = {}) {
    if (transfer.dragArmed) return
    val file = transfer.document ?: return
    val percent by transfer.progress.collectAsStateWithLifecycle()
    val close = { transfer.stop(notify = true) }
    AppAlertDialog(
        onDismissRequest = close,
        title = if (percent == null) stringResource(R.string.upload_title)
        else stringResource(R.string.upload_progress, percent ?: 0),
        content = {
            Text(file.name, modifier = Modifier.fillMaxWidth(), maxLines = 3, overflow = TextOverflow.Ellipsis)
            if (file.plan.folderCount > 0) Text(stringResource(R.string.upload_folder_count, file.plan.fileCount))
            Text(Formatter.formatFileSize(LocalContext.current, file.size))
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
