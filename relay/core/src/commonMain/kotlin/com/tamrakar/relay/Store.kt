package com.tamrakar.relay

/**
 * Persistent storage for one Relay instance. It holds the device's private key,
 * so implementations must keep other apps and users out.
 */
public interface RelayStore {
    public suspend fun get(key: String): ByteArray?

    /** Replaces the value atomically. */
    public suspend fun put(key: String, value: ByteArray)
    public suspend fun remove(key: String)
}

/** Forgets everything when the process ends. */
public class InMemoryStore : RelayStore {
    private val lock = kotlinx.coroutines.sync.Mutex()
    private val map = HashMap<String, ByteArray>()

    override suspend fun get(key: String): ByteArray? = locked { map[key]?.copyOf() }
    override suspend fun put(key: String, value: ByteArray): Unit = locked { map[key] = value.copyOf() }
    override suspend fun remove(key: String): Unit = locked { map.remove(key) }

    private suspend fun <T> locked(block: () -> T): T {
        lock.lock()
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }
}
