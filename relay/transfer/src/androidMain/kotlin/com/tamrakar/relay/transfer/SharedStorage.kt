package com.tamrakar.relay.transfer

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer

/**
 * Saves received files where the person's other apps find them: pictures, videos
 * and music in the gallery's folders, everything else in Downloads, each under
 * [folder]. Needs Android 10 and no permission.
 *
 * Folders stay together in Downloads, whatever they hold. Unfinished files are
 * hidden from other apps, and Android deletes them after a week. The place
 * returned for a finished file is a `content:` address.
 */
public class SharedStorage(context: Context, private val folder: String = "Relay") : FileDestination {
    private val app = context.applicationContext
    private val resolver = app.contentResolver
    private val partials = app.getSharedPreferences("relay-partials", Context.MODE_PRIVATE)

    init {
        require(Build.VERSION.SDK_INT >= 29) { "needs Android 10" }
        require(folder.isNotEmpty() && '/' !in folder && folder != "..") { "not a folder name" }
    }

    override suspend fun freeSpace(): Long? = withContext(Dispatchers.IO) {
        app.getExternalFilesDir(null)?.usableSpace?.takeIf { it > 0 }
    }

    override suspend fun open(key: String, path: String, size: Long): FileDestination.PartialFile = withContext(Dispatchers.IO) {
        val old = partials.getString(key, null)?.let(Uri::parse)
        old?.let(::openOrNull)?.let { return@withContext Partial(key, old, it) }
        val uri = create(path)
        partials.edit().putString(key, uri.toString()).commit()
        Partial(key, uri, openOrNull(uri) ?: throw IOException("can't write the new file"))
    }

    /** Null if Android or the person has deleted it. */
    private fun openOrNull(uri: Uri): ParcelFileDescriptor? = try {
        resolver.openFileDescriptor(uri, "rw")
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }

    private fun create(path: String): Uri {
        val name = path.substringAfterLast('/')
        val parent = path.substringBeforeLast('/', "")
        val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"
        val media = when (type.substringBefore('/').takeIf { parent.isEmpty() }) {
            "image" -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_PICTURES
            "video" -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_MOVIES
            "audio" -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_MUSIC
            else -> null
        }
        fun insert(into: Uri, directory: String) = resolver.insert(into, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, type)
            put(MediaStore.MediaColumns.RELATIVE_PATH, listOf(directory, folder, parent).filter { it.isNotEmpty() }.joinToString("/"))
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        })
        val uri = try {
            media?.let { (into, directory) -> insert(into, directory) }
        } catch (_: IllegalArgumentException) {
            null // a type this gallery doesn't take
        }
        return uri ?: insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, Environment.DIRECTORY_DOWNLOADS) ?: throw IOException("Android refused the file")
    }

    private inner class Partial(private val key: String, private val uri: Uri, private val file: ParcelFileDescriptor) : FileDestination.PartialFile {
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
            // Android renames it here if the name was taken in the meantime.
            val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            if (resolver.update(uri, done, null, null) != 1) throw IOException("the unfinished file is gone")
            partials.edit().remove(key).commit()
            uri.toString()
        }

        override suspend fun discard(): Unit = withContext(Dispatchers.IO) {
            close()
            resolver.delete(uri, null, null)
            partials.edit().remove(key).commit()
        }

        override fun close() {
            channel.close()
            file.close()
        }
    }
}
