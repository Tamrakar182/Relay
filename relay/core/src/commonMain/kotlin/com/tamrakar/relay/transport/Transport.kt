package com.tamrakar.relay.transport

import com.tamrakar.relay.DataPath
import com.tamrakar.relay.DeviceId
import com.tamrakar.relay.RelayStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf

/**
 * Finds devices and opens links to them. Implementations must authenticate the
 * other device, and must fail instead of using a path that isn't direct.
 *
 * Applications choose a transport but don't call it.
 */
public interface RelayTransport {
    /** Starts using [seed], the device's 32-byte secret. */
    public suspend fun start(seed: ByteArray, host: TransportHost): ActiveTransport
}

/** What Relay provides to a running transport. */
public interface TransportHost {
    /** Lives until Relay stops. */
    public val scope: CoroutineScope
    public val store: RelayStore

    /** Devices that may connect now. */
    public val trusted: StateFlow<Set<DeviceId>>

    /** True while an invitation is open or this device is visible, when unknown devices may connect too. */
    public val pairing: StateFlow<Boolean>

    /** Hands over a link that another device opened. */
    public fun onIncoming(link: Link)
}

public interface ActiveTransport {
    public val deviceId: DeviceId

    /**
     * Opaque strings that help others reach this device. They may be secrets,
     * so they're only given to paired devices and put in invitations.
     */
    public suspend fun hints(): List<String>

    /** Devices seen on this network, which can be dialed without hints. */
    public val nearby: Flow<Set<DeviceId>> get() = flowOf(emptySet())

    /** Opens a link to [peer], trying [hints] in order of preference. */
    public suspend fun dial(peer: DeviceId, hints: List<String>): Link
    public suspend fun close()
}

/** An authenticated connection to one device. */
public interface Link {
    public val peer: DeviceId
    public val status: StateFlow<LinkStatus>
    public suspend fun open(): RelayStream

    /** Returns the next stream the peer opened, or null once the link ended. */
    public suspend fun accept(): RelayStream?
    public fun close()
}

public sealed interface LinkStatus {
    public data class Up(val path: DataPath) : LinkStatus
    public data object Paused : LinkStatus
    public data object Down : LinkStatus
}

/** A reliable, ordered byte stream in both directions. */
public interface RelayStream {
    /** Returns the number of bytes read, or -1 after the peer finished. */
    public suspend fun read(into: ByteArray, offset: Int = 0, length: Int = into.size - offset): Int

    /** Writes everything, waiting while the peer is slower. */
    public suspend fun write(from: ByteArray, offset: Int = 0, length: Int = from.size - offset)

    /** Says that nothing more will be written. */
    public suspend fun finish()

    /** Releases the stream. Anything unfinished is cancelled on both sides. */
    public fun close()
}

public inline fun <T> RelayStream.use(block: (RelayStream) -> T): T = try {
    block(this)
} finally {
    close()
}
