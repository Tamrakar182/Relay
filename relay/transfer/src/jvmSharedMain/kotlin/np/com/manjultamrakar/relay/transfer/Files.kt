package np.com.manjultamrakar.relay.transfer

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import np.com.manjultamrakar.relay.RelayError
import np.com.manjultamrakar.relay.RelayException
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.URLConnection
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption

internal actual fun isOutOfSpace(e: Throwable): Boolean =
    e is IOException && listOf("No space left", "ENOSPC", "not enough space").any { it in e.message.orEmpty() }

private class DiskFile(private val file: File, override val path: String) : FileSource {
    override val size = file.length()
    override val modifiedMillis = file.lastModified()
    override val mimeType: String? = URLConnection.guessContentTypeFromName(file.name)

    override suspend fun open(offset: Long): FileSource.Reader = withContext(Dispatchers.IO) {
        requireUnchanged()
        val f = try {
            RandomAccessFile(file, "r")
        } catch (e: IOException) {
            throw RelayException(RelayError.SourceChanged, cause = e)
        }
        f.seek(offset)
        object : FileSource.Reader {
            override suspend fun read(into: ByteArray, offset: Int, length: Int) =
                withContext(Dispatchers.IO) { f.read(into, offset, length).also { if (it < 0) requireUnchanged() } }

            override fun close() = f.close()
        }
    }

    private fun requireUnchanged() {
        if (file.length() != size || file.lastModified() != modifiedMillis) throw RelayException(RelayError.SourceChanged)
    }
}

/** The file, or every file in the folder. Links inside a folder are skipped. */
public fun File.asSources(): List<FileSource> {
    if (isFile) return listOf(DiskFile(this, name))
    require(isDirectory) { "no such file" }
    val root = absoluteFile.normalize()
    return root.walkTopDown().onEnter { it == root || !Files.isSymbolicLink(it.toPath()) }
        .filter { Files.isRegularFile(it.toPath(), LinkOption.NOFOLLOW_LINKS) }
        .map { DiskFile(it, root.name + "/" + it.relativeTo(root).invariantSeparatorsPath) }
        .toList()
}

/** Saves received files in a folder. */
public class FolderDestination(folder: File) : FileDestination {
    private val root = folder.absoluteFile
    private val partials = File(root, ".relay-partial")
    private val changingFolders = Mutex()

    override suspend fun freeSpace(): Long? = withContext(Dispatchers.IO) {
        root.mkdirs()
        root.usableSpace.takeIf { it > 0 }
    }

    override suspend fun open(key: String, path: String, size: Long): FileDestination.PartialFile = withContext(Dispatchers.IO) {
        require(key.all { it.isLetterOrDigit() || it == '-' }) { "invalid key" }
        val file = File(partials, key)
        changingFolders.withLock {
            if (!partials.isDirectory && !partials.mkdirs()) throw IOException("can't create the partial folder")
            Partial(file, RandomAccessFile(file, "rw"), path)
        }
    }

    private inner class Partial(private val file: File, private val io: RandomAccessFile, private val path: String) : FileDestination.PartialFile {
        override val length: Long get() = io.length()

        override suspend fun write(position: Long, from: ByteArray, offset: Int, length: Int) = withContext(Dispatchers.IO) {
            io.seek(position)
            io.write(from, offset, length)
        }

        override suspend fun flush() = withContext(Dispatchers.IO) { io.fd.sync() }

        override suspend fun commit(): String = withContext(Dispatchers.IO) {
            io.close()
            changingFolders.withLock {
                val wanted = File(root, path)
                val folder = wanted.parentFile ?: throw RelayException(RelayError.MalformedData, "unsafe path")
                folder.mkdirs()
                val parent = folder.canonicalFile
                val base = root.canonicalFile
                if (parent != base && !parent.toPath().startsWith(base.toPath())) throw RelayException(RelayError.MalformedData, "unsafe path")
                var target = File(parent, wanted.name)
                var n = 1
                while (true) {
                    if (!Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                        try {
                            Files.move(file.toPath(), target.toPath())
                            break
                        } catch (_: FileAlreadyExistsException) {
                        }
                    }
                    val dot = wanted.name.lastIndexOf('.').takeIf { it > 0 } ?: wanted.name.length
                    target = File(parent, "${wanted.name.take(dot)} (${n++})${wanted.name.drop(dot)}")
                }
                partials.delete()
                target.path
            }
        }

        override suspend fun discard(): Unit = withContext(Dispatchers.IO) {
            io.close()
            changingFolders.withLock {
                file.delete()
                partials.delete()
            }
        }

        override fun close() = io.close()
    }
}
