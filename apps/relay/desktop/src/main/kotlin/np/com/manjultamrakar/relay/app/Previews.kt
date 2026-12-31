package np.com.manjultamrakar.relay.app

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import np.com.manjultamrakar.relay.transfer.FileSource
import np.com.manjultamrakar.relay.transfer.asSources
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

private const val LARGEST_PICTURE = 96_000_000

private val drawable = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp")

internal class OnDisk(val file: File, source: FileSource) : FileSource by source

internal fun File.asLocalSources(): List<FileSource> {
    val above = absoluteFile.normalize().parentFile
    return asSources().map { OnDisk(if (isFile) this else File(above, it.path), it) }
}

internal suspend fun previewOf(file: FileSource, side: Int, quickLook: Boolean): ImageBitmap? {
    if (file.path.substringAfterLast('.').lowercase() in drawable) return withContext(Dispatchers.IO) { file.bytes(LARGEST_PICTURE)?.let { smaller(it, side) } }
    return if (quickLook && file is OnDisk) thumbnail(file.file, side) else null
}

private fun smaller(bytes: ByteArray, side: Int): ImageBitmap = Image.makeFromEncoded(bytes).use { image ->
    val by = minOf(1f, side.toFloat() / maxOf(image.width, image.height))
    val width = (image.width * by).toInt().coerceAtLeast(1)
    val height = (image.height * by).toInt().coerceAtLeast(1)
    Surface.makeRasterN32Premul(width, height).use { surface ->
        surface.canvas.drawImageRect(image, Rect.makeWH(image.width.toFloat(), image.height.toFloat()), Rect.makeWH(width.toFloat(), height.toFloat()), FilterMipmap(FilterMode.LINEAR, MipmapMode.LINEAR), null, true)
        surface.makeImageSnapshot().use { it.toComposeImageBitmap() }
    }
}

private suspend fun thumbnail(file: File, side: Int): ImageBitmap? = runInterruptible(Dispatchers.IO) {
    val folder = Files.createTempDirectory("relay-preview").toFile()
    try {
        val drawing = ProcessBuilder("/usr/bin/qlmanage", "-t", "-s", "$side", "-o", folder.path, file.absolutePath)
            .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
        try {
            if (!drawing.waitFor(8, TimeUnit.SECONDS)) return@runInterruptible null
        } finally {
            drawing.destroyForcibly()
        }
        folder.listFiles()?.singleOrNull()?.readBytes()?.let { smaller(it, side) }
    } finally {
        folder.deleteRecursively()
    }
}
