package np.com.manjultamrakar.relay

public expect fun secureRandomBytes(count: Int): ByteArray

public expect fun sha256(vararg parts: ByteArray): ByteArray

public expect val currentPlatform: Platform

internal expect fun defaultDeviceName(): String

internal fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
    if (a.size != b.size) return false
    var diff = 0
    for (i in a.indices) diff = diff or (a[i].toInt() xor b[i].toInt())
    return diff == 0
}

internal expect class BlockingLock() {
    fun <T> withLockBlocking(block: () -> T): T
}
