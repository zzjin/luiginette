// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Publishes finished downloads into the public system Downloads folder without SAF. */
internal object DownloadStore {
    private const val RELATIVE_DIRECTORY = "Luiginette"

    suspend fun save(context: Context, top: File) {
        withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val base = "${Environment.DIRECTORY_DOWNLOADS}/$RELATIVE_DIRECTORY"
            if (top.isDirectory) {
                val root = "$base/${top.name}"
                for (file in regularFiles(top)) {
                    val parent = file.parentFile?.relativeTo(top)?.invariantSeparatorsPath.orEmpty()
                    val directory = if (parent.isEmpty()) root else "$root/$parent"
                    insert(resolver, collection, file, directory)
                }
            } else {
                insert(resolver, collection, top, base)
            }
        }
    }

    private fun regularFiles(root: File): List<File> {
        val files = mutableListOf<File>()
        fun visit(directory: File) {
            for (child in directory.listFiles() ?: return) {
                if (child.isDirectory) {
                    // Planned download trees can contain internal symlinks; copy file contents,
                    // never descend through a directory link that could form a loop.
                    if (!Files.isSymbolicLink(child.toPath())) visit(child)
                } else if (child.isFile) {
                    files += child
                }
            }
        }
        visit(root)
        return files
    }

    private fun insert(resolver: ContentResolver, collection: Uri, file: File, directory: String) {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType(file.name))
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$directory/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values)
            ?: throw IOException("Cannot create the download entry for ${file.name}")
        try {
            val output = resolver.openOutputStream(uri)
                ?: throw IOException("Cannot open the download destination for ${file.name}")
            output.use { out ->
                file.inputStream().use { input -> input.copyTo(out) }
            }
            val done = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            resolver.update(uri, done, null, null)
        } catch (error: Throwable) {
            try {
                resolver.delete(uri, null, null)
            } catch (_: Exception) {
                // The failed destination is best-effort cleanup; keep the real error.
            }
            throw error
        }
    }

    private fun mimeType(name: String): String {
        val extension = name.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
            ?: "application/octet-stream"
    }
}
