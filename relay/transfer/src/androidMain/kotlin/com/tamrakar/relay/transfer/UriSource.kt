package com.tamrakar.relay.transfer

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.OpenableColumns
import com.tamrakar.relay.RelayError
import com.tamrakar.relay.RelayException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * A document from the file picker or a share sheet, ready to send. Reading may
 * only be allowed while the activity that received it lives; take a persistable
 * permission first if the transfer should outlast it.
 */
public suspend fun Uri.asSource(context: Context): FileSource = withContext(Dispatchers.IO) {
    val resolver = context.applicationContext.contentResolver
    val uri = this@asSource
    var name = uri.lastPathSegment ?: "file"
    var length = -1L
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
        if (c.moveToFirst()) {
            if (!c.isNull(0)) name = c.getString(0)
            if (!c.isNull(1)) length = c.getLong(1)
        }
    }
    source(context, uri, name, length)
}

/**
 * Every file in a folder chosen with `ACTION_OPEN_DOCUMENT_TREE`, ready to send.
 * Paths start with the folder's own name. Empty folders are left out.
 */
public suspend fun Uri.asSources(context: Context): List<FileSource> = withContext(Dispatchers.IO) {
    val resolver = context.applicationContext.contentResolver
    val tree = this@asSources
    val root = DocumentsContract.getTreeDocumentId(tree)
    val name = resolver.query(DocumentsContract.buildDocumentUriUsingTree(tree, root), arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)
        ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "Folder"
    val found = mutableListOf<FileSource>()
    val folders = ArrayDeque(listOf(root to name))
    while (folders.isNotEmpty() && found.size <= Transfers.MAX_FILES) {
        val (id, path) = folders.removeFirst()
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE)
        resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id), columns, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val child = path + "/" + (c.getString(1) ?: "file")
                if (c.getString(2) == Document.MIME_TYPE_DIR) folders += c.getString(0) to child
                else found += source(context, DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)), child, if (c.isNull(3)) -1 else c.getLong(3))
            }
        }
    }
    found
}

private fun source(context: Context, uri: Uri, name: String, knownSize: Long): FileSource {
    val resolver = context.applicationContext.contentResolver
    val length = if (knownSize >= 0) knownSize else resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1
    if (length < 0) throw RelayException(RelayError.SourceChanged, "the app that owns it doesn't say how large it is")
    val total = length
    return object : FileSource {
        override val path = name
        override val size = total
        override val mimeType = resolver.getType(uri)
        override val modifiedMillis = 0L

        override suspend fun open(offset: Long): FileSource.Reader = withContext(Dispatchers.IO) {
            val input = try {
                resolver.openInputStream(uri) ?: throw IOException("no stream")
            } catch (e: Exception) { // SecurityException once access ends
                throw RelayException(RelayError.SourceChanged, cause = e)
            }
            var left = offset
            while (left > 0) {
                val n = input.skip(left)
                if (n <= 0) throw RelayException(RelayError.SourceChanged)
                left -= n
            }
            object : FileSource.Reader {
                override suspend fun read(into: ByteArray, offset: Int, length: Int) =
                    withContext(Dispatchers.IO) { input.read(into, offset, length) }

                override fun close() = input.close()
            }
        }
    }
}
