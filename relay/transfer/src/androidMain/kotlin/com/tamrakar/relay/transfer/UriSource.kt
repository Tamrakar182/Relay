package com.tamrakar.relay.transfer

import android.content.Context
import android.net.Uri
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
    if (length < 0) length = resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1
    if (length < 0) throw RelayException(RelayError.SourceChanged, "the app that owns it doesn't say how large it is")
    val total = length
    object : FileSource {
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
