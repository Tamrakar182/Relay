package com.tamrakar.relay

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.security.SecureRandom

private val random = SecureRandom()

public actual fun secureRandomBytes(count: Int): ByteArray = ByteArray(count).also(random::nextBytes)

public actual fun sha256(vararg parts: ByteArray): ByteArray =
    MessageDigest.getInstance("SHA-256").apply { parts.forEach(::update) }.digest()

/**
 * Keeps each value in its own file in [directory], readable by the current user
 * only. The files aren't encrypted; on Android use `AndroidStore`.
 */
public class FileStore(private val directory: File) : RelayStore {
    private fun file(key: String): File {
        require(key.isNotEmpty() && key.all { it.isLetterOrDigit() || it in "-_." } && !key.startsWith(".")) { "invalid key" }
        return File(directory, key)
    }

    override suspend fun get(key: String): ByteArray? = withContext(Dispatchers.IO) {
        file(key).takeIf { it.exists() }?.readBytes()
    }

    override suspend fun put(key: String, value: ByteArray): Unit = withContext(Dispatchers.IO) {
        val target = file(key)
        directory.mkdirs()
        restrict(directory, executable = true)
        val temp = File.createTempFile(".new", null, directory)
        try {
            restrict(temp, executable = false)
            FileOutputStream(temp).use { it.write(value); it.fd.sync() }
            java.nio.file.Files.move(
                temp.toPath(), target.toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            )
        } finally {
            temp.delete()
        }
    }

    override suspend fun remove(key: String): Unit = withContext(Dispatchers.IO) { file(key).delete() }

    private fun restrict(f: File, executable: Boolean) {
        f.setReadable(false, false); f.setReadable(true, true)
        f.setWritable(false, false); f.setWritable(true, true)
        if (executable) { f.setExecutable(false, false); f.setExecutable(true, true) }
    }
}

internal actual class BlockingLock {
    actual fun <T> withLockBlocking(block: () -> T): T = synchronized(this, block)
}
