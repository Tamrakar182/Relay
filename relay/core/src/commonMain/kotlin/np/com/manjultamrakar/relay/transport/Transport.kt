package np.com.manjultamrakar.relay.transport

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import np.com.manjultamrakar.relay.DataPath
import np.com.manjultamrakar.relay.DeviceId
import np.com.manjultamrakar.relay.RelayStore

/** Opens links to devices. Must authenticate the peer and fail if no direct path exists. */
public interface RelayTransport {
    /** [seed] is the device's 32-byte secret. */
    public suspend fun start(seed: ByteArray, host: TransportHost): ActiveTransport
}

public interface TransportHost {
    public val scope: CoroutineScope
    public val store: RelayStore

    /** Devices that may connect now. */
    public val trusted: StateFlow<Set<DeviceId>>

    /** True while unknown devices may connect to pair. */
    public val pairing: StateFlow<Boolean>

    /** Hands over a link that another device opened. */
    public fun onIncoming(link: Link)
}

public interface ActiveTransport {
    public val deviceId: DeviceId

    /** Opaque strings that help others reach this device. Treat them as secrets. */
    public suspend fun hints(): List<String>

    /** Emits when [hints] may have changed. */
    public val hintChanges: Flow<Unit> get() = emptyFlow()

    public val nearby: Flow<Set<DeviceId>> get() = flowOf(emptySet())

    /** Tries [hints] in order. */
    public suspend fun dial(peer: DeviceId, hints: List<String>): Link
    public suspend fun close()
}

public interface Link {
    public val peer: DeviceId
    public val status: StateFlow<LinkStatus>
    public suspend fun open(): RelayStream

    /** The next stream the peer opened, or null once the link ended. */
    public suspend fun accept(): RelayStream?
    public fun close()
}

public sealed interface LinkStatus {
    public data class Up(val path: DataPath) : LinkStatus
    public data object Paused : LinkStatus
    public data object Down : LinkStatus
}

public interface RelayStream {
    /** Returns the number of bytes read, or -1 after the peer finished. */
    public suspend fun read(into: ByteArray, offset: Int = 0, length: Int = into.size - offset): Int

    /** Writes everything, waiting while the peer is slower. */
    public suspend fun write(from: ByteArray, offset: Int = 0, length: Int = from.size - offset)

    /** Ends the sending side. */
    public suspend fun finish()

    /** Releases the stream and cancels anything unfinished. */
    public fun close()
}

public inline fun <T> RelayStream.use(block: (RelayStream) -> T): T = try {
    block(this)
} finally {
    close()
}
