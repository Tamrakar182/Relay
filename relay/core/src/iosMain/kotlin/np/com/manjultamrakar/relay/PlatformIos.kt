@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package np.com.manjultamrakar.relay

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.refTo
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import platform.CoreCrypto.CC_SHA256_CTX
import platform.CoreCrypto.CC_SHA256_DIGEST_LENGTH
import platform.CoreCrypto.CC_SHA256_Final
import platform.CoreCrypto.CC_SHA256_Init
import platform.CoreCrypto.CC_SHA256_Update
import platform.Foundation.NSData
import platform.Foundation.NSDataWritingAtomic
import platform.Foundation.NSDataWritingFileProtectionCompleteUntilFirstUserAuthentication
import platform.Foundation.NSFileManager
import platform.Foundation.NSRecursiveLock
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.create
import platform.Foundation.dataWithContentsOfURL
import platform.Foundation.writeToURL
import platform.Security.SecRandomCopyBytes
import platform.Security.errSecSuccess
import platform.Security.kSecRandomDefault
import platform.UIKit.UIDevice
import platform.posix.memcpy

public actual val currentPlatform: Platform = Platform.Ios

internal actual fun defaultDeviceName(): String = UIDevice.currentDevice.name

public actual fun secureRandomBytes(count: Int): ByteArray {
    val bytes = ByteArray(count)
    if (count > 0) check(SecRandomCopyBytes(kSecRandomDefault, count.convert(), bytes.refTo(0)) == errSecSuccess) { "no random bytes" }
    return bytes
}

public actual fun sha256(vararg parts: ByteArray): ByteArray = memScoped {
    val context = alloc<CC_SHA256_CTX>()
    CC_SHA256_Init(context.ptr)
    for (part in parts) if (part.isNotEmpty()) part.usePinned { CC_SHA256_Update(context.ptr, it.addressOf(0), part.size.convert()) }
    val digest = UByteArray(CC_SHA256_DIGEST_LENGTH)
    CC_SHA256_Final(digest.refTo(0), context.ptr)
    digest.toByteArray()
}

internal actual class BlockingLock {
    private val lock = NSRecursiveLock()

    actual fun <T> withLockBlocking(block: () -> T): T {
        lock.lock()
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }
}

/** Keeps values in [directory], encrypted by iOS while the device is locked after a restart, and out of backups. */
public class IosStore(private val directory: NSURL) : RelayStore {
    private fun file(key: String): NSURL {
        require(key.isNotEmpty() && key.all { it.isLetterOrDigit() || it in "-_." } && !key.startsWith(".")) { "invalid key" }
        return directory.URLByAppendingPathComponent(key)!!
    }

    override suspend fun get(key: String): ByteArray? = withContext(Dispatchers.IO) {
        val data = NSData.dataWithContentsOfURL(file(key)) ?: run {
            check(!NSFileManager.defaultManager.fileExistsAtPath(file(key).path!!)) { "can't read a saved value" }
            return@withContext null
        }
        ByteArray(data.length.toInt()).also { bytes -> if (bytes.isNotEmpty()) bytes.usePinned { memcpy(it.addressOf(0), data.bytes, data.length) } }
    }

    override suspend fun put(key: String, value: ByteArray): Unit = withContext(Dispatchers.IO) {
        val target = file(key)
        NSFileManager.defaultManager.createDirectoryAtURL(directory, true, null, null)
        directory.setResourceValue(true, NSURLIsExcludedFromBackupKey, null)
        val data = if (value.isEmpty()) NSData() else value.usePinned { NSData.create(bytes = it.addressOf(0), length = value.size.convert()) }
        check(data.writeToURL(target, NSDataWritingAtomic or NSDataWritingFileProtectionCompleteUntilFirstUserAuthentication, null)) { "can't save a value" }
    }

    override suspend fun remove(key: String): Unit = withContext(Dispatchers.IO) { NSFileManager.defaultManager.removeItemAtURL(file(key), null) }
}
