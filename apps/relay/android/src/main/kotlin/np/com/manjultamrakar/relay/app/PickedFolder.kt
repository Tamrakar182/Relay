package np.com.manjultamrakar.relay.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import np.com.manjultamrakar.relay.transfer.FileDestination
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer

internal class PickedFolder(context: Context, private val tree: Uri) : FileDestination {
    private val app = context.applicationContext
    private val resolver = app.contentResolver
    private val partials = app.getSharedPreferences("picked-folder-partials", Context.MODE_PRIVATE)
    private val root = DocumentsContract.getTreeDocumentId(tree)
    private val changingFolders = Mutex()
    private val folders = HashMap<String, String>()

    override suspend fun freeSpace(): Long? = withContext(Dispatchers.IO) {
        if (root.startsWith(PHONE_STORAGE)) app.getExternalFilesDir(null)?.usableSpace?.takeIf { it > 0 } else null
    }

    override suspend fun open(key: String, path: String, size: Long): FileDestination.PartialFile = withContext(Dispatchers.IO) {
        val name = path.substringAfterLast('/')
        val old = partials.getString(key, null)?.let(Uri::parse)
        old?.let(::openOrNull)?.let { return@withContext Partial(key, name, old, it) }
        val folder = changingFolders.withLock { folderFor(path.substringBeforeLast('/', "")) }
        val uri = create(folder, "application/octet-stream", "$name.relay-partial")
        partials.edit().putString(key, uri.toString()).commit()
        Partial(key, name, uri, openOrNull(uri) ?: throw IOException("can't write the new file"))
    }

    private fun openOrNull(uri: Uri): ParcelFileDescriptor? = try {
        resolver.openFileDescriptor(uri, "rw")
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun folderFor(path: String): String {
        if (path.isEmpty()) return root
        folders[path]?.takeIf { isFolder(app, tree, it) }?.let { return it }
        val parent = folderFor(path.substringBeforeLast('/', ""))
        val name = path.substringAfterLast('/')
        val expected = if (parent.endsWith(":")) parent + name else "$parent/$name"
        val folder = if (isFolder(app, tree, expected)) expected else DocumentsContract.getDocumentId(create(parent, Document.MIME_TYPE_DIR, name))
        return folder.also { folders[path] = it }
    }

    private fun create(folder: String, type: String, name: String): Uri =
        DocumentsContract.createDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(tree, folder), type, name) ?: throw IOException("Android refused the file")

    private inner class Partial(private val key: String, private val name: String, private val uri: Uri, private val file: ParcelFileDescriptor) : FileDestination.PartialFile {
        private val channel = FileOutputStream(file.fileDescriptor).channel

        override val length: Long get() = channel.size()

        override suspend fun write(position: Long, from: ByteArray, offset: Int, length: Int) = withContext(Dispatchers.IO) {
            val b = ByteBuffer.wrap(from, offset, length)
            var at = position
            while (b.hasRemaining()) at += channel.write(b, at)
        }

        override suspend fun flush() = withContext(Dispatchers.IO) { channel.force(true) }

        override suspend fun commit(): String = withContext(Dispatchers.IO) {
            close()
            val saved = DocumentsContract.renameDocument(resolver, uri, name) ?: uri
            partials.edit().remove(key).commit()
            saved.toString()
        }

        override suspend fun discard(): Unit = withContext(Dispatchers.IO) {
            close()
            DocumentsContract.deleteDocument(resolver, uri)
            partials.edit().remove(key).commit()
        }

        override fun close() {
            channel.close()
            file.close()
        }
    }

    companion object {
        private const val STORAGE = "com.android.externalstorage.documents"
        private const val PHONE_STORAGE = "primary:"
        private const val ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

        fun isOnThisPhone(uri: Uri) = uri.authority == STORAGE

        fun startingAt(place: String): Uri =
            if (place.isEmpty()) DocumentsContract.buildDocumentUri(STORAGE, PHONE_STORAGE)
            else Uri.parse(place).let { DocumentsContract.buildDocumentUriUsingTree(it, DocumentsContract.getTreeDocumentId(it)) }

        fun keep(context: Context, tree: Uri) = context.contentResolver.takePersistableUriPermission(tree, ACCESS)

        fun isUsable(context: Context, tree: Uri): Boolean =
            context.contentResolver.persistedUriPermissions.any { it.uri == tree && it.isWritePermission } && isFolder(context, tree, DocumentsContract.getTreeDocumentId(tree))

        fun nameOf(documentId: String): String {
            val path = documentId.substringAfter(':')
            return if (documentId.startsWith(PHONE_STORAGE)) path.ifEmpty { "Phone storage" } else if (path.isEmpty()) "Memory card" else "Memory card/$path"
        }

        private fun isFolder(context: Context, tree: Uri, id: String): Boolean = runCatching {
            context.contentResolver.query(DocumentsContract.buildDocumentUriUsingTree(tree, id), arrayOf(Document.COLUMN_MIME_TYPE), null, null, null)
                ?.use { it.moveToFirst() && it.getString(0) == Document.MIME_TYPE_DIR }
        }.getOrNull() == true
    }
}
