package com.tamrakar.relay.app

import com.tamrakar.relay.transfer.FileSource
import com.tamrakar.relay.transfer.asSources
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Keeps each file in a folder of its own, under its own name. */
class FolderShelf(private val root: File) : ShelfStorage {
    override suspend fun save(id: String, file: FileSource) = withContext(Dispatchers.IO) {
        val dir = File(root, id)
        try {
            if (!dir.mkdirs()) throw IOException("can't make a folder")
            val name = file.path.substringAfterLast('/').map { if (it.isISOControl() || it in "/\\:") '_' else it }.joinToString("").take(100)
            File(dir, if (name.trim('.', ' ').isEmpty()) "file" else name).outputStream().use { out ->
                file.open(0).use { r ->
                    val b = ByteArray(256 * 1024)
                    var left = file.size
                    while (left > 0) {
                        val n = r.read(b, 0, minOf(b.size.toLong(), left).toInt())
                        if (n < 0) throw IOException("the file got shorter")
                        out.write(b, 0, n)
                        left -= n
                    }
                }
            }
        } catch (e: Throwable) {
            dir.deleteRecursively()
            throw e
        }
    }

    override suspend fun sources(id: String): List<FileSource> = withContext(Dispatchers.IO) {
        File(root, id).listFiles()?.singleOrNull()?.asSources().orEmpty()
    }

    override suspend fun delete(id: String): Unit = withContext(Dispatchers.IO) { File(root, id).deleteRecursively() }
}
