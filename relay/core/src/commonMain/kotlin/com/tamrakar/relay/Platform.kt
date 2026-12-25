package com.tamrakar.relay

/** Cryptographically secure random bytes. */
public expect fun secureRandomBytes(count: Int): ByteArray

public expect fun sha256(vararg parts: ByteArray): ByteArray

public expect val currentPlatform: Platform

internal expect fun defaultDeviceName(): String

/** Compares without revealing where the first difference is. */
internal fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
    if (a.size != b.size) return false
    var diff = 0
    for (i in a.indices) diff = diff or (a[i].toInt() xor b[i].toInt())
    return diff == 0
}

/** A lock for short, non-suspending sections. */
internal expect class BlockingLock() {
    fun <T> withLockBlocking(block: () -> T): T
}
