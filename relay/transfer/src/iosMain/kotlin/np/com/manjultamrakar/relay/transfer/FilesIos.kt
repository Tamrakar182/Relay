@file:OptIn(ExperimentalForeignApi::class)

package np.com.manjultamrakar.relay.transfer

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import np.com.manjultamrakar.relay.RelayError
import np.com.manjultamrakar.relay.RelayException
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileSystemFreeSize
import platform.Foundation.NSNumber
import platform.Foundation.NSURL
import platform.UniformTypeIdentifiers.UTType
import platform.posix.EEXIST
import platform.posix.EINTR
import platform.posix.ENOSPC
import platform.posix.O_CREAT
import platform.posix.O_RDONLY
import platform.posix.O_RDWR
import platform.posix.S_IFDIR
import platform.posix.S_IFMT
import platform.posix.S_IFREG
import platform.posix.close
import platform.posix.errno
import platform.posix.free
import platform.posix.fstat
import platform.posix.fsync
import platform.posix.link
import platform.posix.lstat
import platform.posix.open
import platform.posix.pread
import platform.posix.pwrite
import platform.posix.realpath
import platform.posix.rmdir
import platform.posix.stat
import platform.posix.unlink

private class FileFailure(action: String, val code: Int = errno) : Exception("can't $action: error $code")

internal actual fun isOutOfSpace(e: Throwable): Boolean = e is FileFailure && e.code == ENOSPC

private class Facts(val size: Long, val modifiedMillis: Long, val kind: Int)

private fun factsOf(path: String): Facts? = memScoped {
    val s = alloc<stat>()
    if (lstat(path, s.ptr) != 0) return null
    Facts(s.st_size, s.st_mtimespec.tv_sec * 1000 + s.st_mtimespec.tv_nsec / 1_000_000, s.st_mode.toInt() and S_IFMT)
}

private class DiskFile(private val file: String, override val path: String, private val facts: Facts) : FileSource {
    override val size get() = facts.size
    override val modifiedMillis get() = facts.modifiedMillis
    override val mimeType: String? = UTType.typeWithFilenameExtension(file.substringAfterLast('/').substringAfterLast('.', ""))?.preferredMIMEType

    override suspend fun open(offset: Long): FileSource.Reader = withContext(Dispatchers.IO) {
        requireUnchanged()
        val descriptor = open(file, O_RDONLY)
        if (descriptor < 0) throw RelayException(RelayError.SourceChanged, cause = FileFailure("open the file"))
        Reader(descriptor, offset)
    }

    private inner class Reader(private val descriptor: Int, private var at: Long) : FileSource.Reader {
        override suspend fun read(into: ByteArray, offset: Int, length: Int): Int = withContext(Dispatchers.IO) {
            if (length == 0) return@withContext 0
            val n = into.usePinned { retrying { pread(descriptor, it.addressOf(offset), length.convert(), at) } }
            if (n < 0) throw FileFailure("read the file")
            at += n
            if (n == 0L) requireUnchanged()
            if (n == 0L) -1 else n.toInt()
        }

        override fun close() {
            close(descriptor)
        }
    }

    private fun requireUnchanged() {
        val now = factsOf(file)
        if (now == null || now.size != size || now.modifiedMillis != modifiedMillis) throw RelayException(RelayError.SourceChanged)
    }
}

private inline fun retrying(call: () -> Long): Long {
    while (true) {
        val n = call()
        if (n >= 0 || errno != EINTR) return n
    }
}

/** The file, or every file in the folder. Links inside a folder are skipped. */
public fun NSURL.asSources(): List<FileSource> {
    val root = requireNotNull(path) { "not a file" }.trimEnd('/')
    val name = root.substringAfterLast('/')
    val facts = requireNotNull(factsOf(root)) { "no such file" }
    if (facts.kind == S_IFREG) return listOf(DiskFile(root, name, facts))
    require(facts.kind == S_IFDIR) { "not a file or folder" }
    val all = NSFileManager.defaultManager.enumeratorAtPath(root) ?: return emptyList()
    return generateSequence { all.nextObject() as String? }.mapNotNull { inside ->
        factsOf("$root/$inside")?.takeIf { it.kind == S_IFREG }?.let { DiskFile("$root/$inside", "$name/$inside", it) }
    }.toList()
}

/** Saves received files in a folder. */
public class FolderDestination(folder: NSURL) : FileDestination {
    private val root = requireNotNull(folder.path) { "not a folder" }.trimEnd('/')
    private val partials = "$root/.relay-partial"
    private val changingFolders = Mutex()

    override suspend fun freeSpace(): Long? = withContext(Dispatchers.IO) {
        makeFolder(root)
        (NSFileManager.defaultManager.attributesOfFileSystemForPath(root, null)?.get(NSFileSystemFreeSize) as? NSNumber)?.longLongValue?.takeIf { it > 0 }
    }

    override suspend fun open(key: String, path: String, size: Long): FileDestination.PartialFile = withContext(Dispatchers.IO) {
        require(key.all { it.isLetterOrDigit() || it == '-' }) { "invalid key" }
        val file = "$partials/$key"
        changingFolders.withLock {
            if (!makeFolder(partials)) throw FileFailure("create the partial folder")
            val descriptor = open(file, O_RDWR or O_CREAT, 0x180)
            if (descriptor < 0) throw FileFailure("create the file")
            Partial(file, descriptor, path)
        }
    }

    private inner class Partial(private val file: String, private val descriptor: Int, private val path: String) : FileDestination.PartialFile {
        private var open = true

        override val length: Long
            get() = memScoped {
                val s = alloc<stat>()
                if (fstat(descriptor, s.ptr) != 0) throw FileFailure("read the file's size")
                s.st_size
            }

        override suspend fun write(position: Long, from: ByteArray, offset: Int, length: Int) = withContext(Dispatchers.IO) {
            if (length == 0) return@withContext
            from.usePinned {
                var done = 0
                while (done < length) {
                    val n = retrying { pwrite(descriptor, it.addressOf(offset + done), (length - done).convert(), position + done) }
                    if (n < 0) throw FileFailure("write the file")
                    done += n.toInt()
                }
            }
        }

        override suspend fun flush() = withContext(Dispatchers.IO) {
            if (fsync(descriptor) != 0) throw FileFailure("save the file")
        }

        override suspend fun commit(): String = withContext(Dispatchers.IO) {
            close()
            changingFolders.withLock {
                val wanted = "$root/$path"
                val folder = wanted.substringBeforeLast('/')
                val name = wanted.substringAfterLast('/')
                if (!makeFolder(folder)) throw FileFailure("create the folder")
                val parent = realPath(folder)
                val base = realPath(root)
                if (parent != base && !parent.startsWith("$base/")) throw RelayException(RelayError.MalformedData, "unsafe path")
                val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
                var target = "$parent/$name"
                var n = 1
                while (link(file, target) != 0) {
                    if (errno != EEXIST) throw FileFailure("move the file")
                    target = "$parent/${name.take(dot)} (${n++})${name.drop(dot)}"
                }
                unlink(file)
                rmdir(partials)
                target
            }
        }

        override suspend fun discard(): Unit = withContext(Dispatchers.IO) {
            close()
            changingFolders.withLock {
                unlink(file)
                rmdir(partials)
            }
        }

        override fun close() {
            if (!open) return
            open = false
            close(descriptor)
        }
    }

    private fun makeFolder(path: String) = NSFileManager.defaultManager.createDirectoryAtPath(path, true, null, null)

    private fun realPath(path: String): String {
        val found = realpath(path, null) ?: throw FileFailure("find the folder")
        try {
            return found.toKString()
        } finally {
            free(found)
        }
    }
}
