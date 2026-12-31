package np.com.manjultamrakar.relay.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.os.Build
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.scale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import np.com.manjultamrakar.relay.transfer.FileSource
import java.nio.ByteBuffer

private const val LARGEST_PICTURE = 48_000_000

internal suspend fun previewOf(file: FileSource, side: Int): ImageBitmap? = withContext(Dispatchers.IO) {
    val found = if (file.mimeType?.startsWith("video/") == true) frameOf(file) else file.bytes(LARGEST_PICTURE)?.let { pictureOf(it, side) }
    found?.fitInto(side)?.asImageBitmap()
}

private fun pictureOf(bytes: ByteArray, side: Int): Bitmap? {
    if (Build.VERSION.SDK_INT >= 28) return ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetSampleSize(sampling(info.size.width, info.size.height, side))
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sampling(bounds.outWidth, bounds.outHeight, side) })
}

private fun sampling(width: Int, height: Int, side: Int): Int {
    var by = 1
    while (maxOf(width, height) / (by * 2) >= side) by *= 2
    return by
}

private fun Bitmap.fitInto(side: Int): Bitmap {
    val longest = maxOf(width, height)
    return if (longest <= side) this else scale((width * side / longest).coerceAtLeast(1), (height * side / longest).coerceAtLeast(1))
}

private fun frameOf(file: FileSource): Bitmap? {
    val retriever = MediaMetadataRetriever()
    return try {
        Media(file).use { retriever.setDataSource(it); retriever.frameAtTime }
    } finally {
        retriever.release()
    }
}

private class Media(private val file: FileSource) : MediaDataSource() {
    private var reader: FileSource.Reader? = null
    private var next = 0L

    override fun getSize() = file.size

    @Synchronized
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        if (position >= file.size) return -1
        return runBlocking {
            if (reader == null || position != next) {
                reader?.close()
                reader = file.open(position)
                next = position
            }
            reader!!.read(buffer, offset, size).also { if (it > 0) next += it }
        }
    }

    @Synchronized
    override fun close() {
        reader?.close()
        reader = null
    }
}
