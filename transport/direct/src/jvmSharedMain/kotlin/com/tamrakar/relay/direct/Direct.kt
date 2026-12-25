package com.tamrakar.relay.direct

import com.tamrakar.relay.DataPath
import com.tamrakar.relay.DeviceId
import com.tamrakar.relay.RelayConfig
import com.tamrakar.relay.RelayDsl
import com.tamrakar.relay.RelayError
import com.tamrakar.relay.RelayException
import com.tamrakar.relay.nativenet.NativeError
import com.tamrakar.relay.nativenet.NativeException
import com.tamrakar.relay.nativenet.NativeIdentity
import com.tamrakar.relay.nativenet.NativeSession
import com.tamrakar.relay.nativenet.NativeSessionState
import com.tamrakar.relay.nativenet.NativeStream
import com.tamrakar.relay.nativenet.RelayNet
import com.tamrakar.relay.nativenet.SignalingChannel
import com.tamrakar.relay.nativenet.SignalingListener
import com.tamrakar.relay.nativenet.TailcatSignalingListener
import com.tamrakar.relay.nativenet.TcpSignalingListener
import com.tamrakar.relay.transport.ActiveTransport
import com.tamrakar.relay.transport.Link
import com.tamrakar.relay.transport.LinkStatus
import com.tamrakar.relay.transport.RelayStream
import com.tamrakar.relay.transport.RelayTransport
import com.tamrakar.relay.transport.TransportHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.net.Inet6Address
import java.net.NetworkInterface
import java.nio.ByteBuffer
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

/** Which ways of finding devices to use. Data always goes over a direct path. */
@RelayDsl
public class DirectBuilder internal constructor() {
    internal var lan = false
    internal var advertise = true
    internal var tailcat = false
    internal var stun: List<String>? = null

    /**
     * Finds devices on the same network, and at known addresses, including those
     * of an existing Tailscale or Headscale network. With [discovery], this
     * device's ID is announced to the local network over mDNS.
     */
    public fun lan(discovery: Boolean = true) {
        lan = true
        advertise = discovery
    }

    /**
     * Finds devices anywhere, without an account. Connection setup, but no data,
     * goes through Tailscale's public Tailcat relays, which are rate-limited and
     * come with no uptime promise.
     */
    public fun tailcat() {
        tailcat = true
    }

    /** STUN servers, such as `stun:example.org:3478`; an empty list means none. */
    public fun stunServers(vararg uris: String) {
        stun = uris.toList()
    }
}

/** Connects devices with ICE and QUIC over direct UDP. On Android, pass the context through `direct(context)`. */
internal class DirectTransport(private val options: DirectBuilder, private val platform: PlatformNetwork) : RelayTransport {
    init {
        require(options.lan || options.tailcat) { "enable lan() or tailcat()" }
    }

    override suspend fun start(seed: ByteArray, host: TransportHost): ActiveTransport {
        val closing = ArrayDeque<AutoCloseable>()
        try {
            platform.acquire()?.let(closing::addFirst)
            val identity = NativeIdentity(seed).also(closing::addFirst)
            return Active(options, platform, identity, host, closing).also { it.begin() }
        } catch (e: Throwable) {
            closing.forEach { it.close() }
            throw if (e is NativeException) e.toRelay() else e
        }
    }
}

/** What differs between Android and desktop. */
internal interface PlatformNetwork {
    /** Starts reporting networks to the native engine, if it can't find them itself. */
    fun acquire(): AutoCloseable?

    /** Announces this device and reports others through [found]. */
    fun discover(id: String, port: Int, found: (id: String, address: String) -> Unit): AutoCloseable
}

private class Active(
    private val options: DirectBuilder,
    private val platform: PlatformNetwork,
    private val identity: NativeIdentity,
    private val host: TransportHost,
    private val closing: ArrayDeque<AutoCloseable>,
) : ActiveTransport {
    override val deviceId = DeviceId(identity.deviceId)
    private var tcp: TcpSignalingListener? = null
    private val tailcat = MutableStateFlow<TailcatSignalingListener?>(null)
    private val tailcatStart = Mutex()
    private val discovered = MutableStateFlow<Map<String, List<String>>>(emptyMap()) // newest first
    private val answering = Semaphore(8)
    override val nearby = discovered.map { m -> m.keys.mapTo(mutableSetOf(), ::DeviceId) }

    fun begin() {
        if (options.lan) {
            val l = TcpSignalingListener(identity).also(closing::addFirst)
            tcp = l
            host.scope.launch {
                combine(host.trusted, host.pairing) { ids, open -> ids to open }.collect { (ids, open) ->
                    try {
                        l.allow(ids.map { it.value }, anyone = open)
                    } catch (e: NativeException) {
                        if (e.error != NativeError.Closed) throw e // else stopping
                    }
                }
            }
            serve(l)
            if (options.advertise) {
                host.scope.launch(Dispatchers.IO) {
                    val d = platform.discover(identity.deviceId, l.port) { id, address ->
                        if (id != identity.deviceId) discovered.update { m -> m + (id to (listOf(address) + m[id].orEmpty()).distinct().take(MAX_ADDRESSES)) }
                    }
                    try {
                        kotlinx.coroutines.awaitCancellation()
                    } finally {
                        d.close()
                    }
                }
            }
        }
        // Needs the Internet, so it must not hold up the LAN.
        if (options.tailcat) host.scope.launch {
            var wait = 1.seconds
            while (tailcat() == null) {
                delay(wait)
                wait = (wait * 2).coerceAtMost(60.seconds)
            }
        }
    }

    private suspend fun tailcat(): TailcatSignalingListener? = tailcatStart.withLock {
        tailcat.value ?: try {
            val saved = host.store.get(KEY_TAILCAT)?.decodeToString()
            TailcatSignalingListener.start(saved, 15.seconds).also {
                if (saved == null) host.store.put(KEY_TAILCAT, it.save().encodeToByteArray())
                closing.addFirst(it)
                tailcat.value = it
                serve(it)
            }
        } catch (_: NativeException) {
            currentCoroutineContext().ensureActive()
            null
        }
    }

    private fun serve(l: SignalingListener) {
        host.scope.launch {
            while (true) {
                val channel = try {
                    l.accept()
                } catch (e: NativeException) {
                    return@launch // closed
                }
                launch { channel.use { answer(it) } }
            }
        }
    }

    private suspend fun answer(channel: SignalingChannel) = answering.withPermit {
        try {
            val session = channel.connect(identity, peer = null, initiator = false, stunServers = options.stun)
            val peer = DeviceId(session.peer)
            // Removed devices still know this one's Tailcat address.
            if (peer in host.trusted.value || host.pairing.value) host.onIncoming(NativeLink(peer, session, channel.method, host.scope))
            else session.close()
        } catch (_: NativeException) {
            // The caller gets the reason on its side.
        }
    }

    override suspend fun hints(): List<String> = buildList {
        tcp?.let { l -> localAddresses().forEach { add("tcp:$it:${l.port}") } }
        if (options.tailcat) tailcat()?.let { add("tailcat:${it.address}") }
    }

    override suspend fun dial(peer: DeviceId, hints: List<String>): Link {
        var last: RelayException? = null
        if (options.lan) {
            val known = hints.filter { it.startsWith("tcp:") }.map { it.removePrefix("tcp:") }
            val addresses = (discovered.value[peer.value].orEmpty() + known).take(16)
            firstAnswer(addresses, peer)?.let { return negotiate(it, peer) }
            if (addresses.isNotEmpty()) last = RelayException(RelayError.DeviceOffline)
        }
        if (options.tailcat) {
            for (h in hints.filter { it.startsWith("tailcat:") }.take(2)) {
                val channel = try {
                    RelayNet.dialTailcat(h.removePrefix("tailcat:"), 20.seconds)
                } catch (e: NativeException) {
                    currentCoroutineContext().ensureActive()
                    last = if (e.error == NativeError.Timeout) RelayException(RelayError.DeviceOffline) else e.toRelay()
                    continue
                }
                return negotiate(channel, peer)
            }
        }
        throw last ?: RelayException(RelayError.CoordinationUnavailable)
    }

    /** Tries all addresses at once and keeps the first that proves to be [peer]. */
    private suspend fun firstAnswer(addresses: Collection<String>, peer: DeviceId): SignalingChannel? {
        if (addresses.isEmpty()) return null
        val results = Channel<SignalingChannel?>(addresses.size, onUndeliveredElement = { it?.close() })
        return coroutineScope {
            val tries = addresses.map { a ->
                launch {
                    val c = try {
                        RelayNet.dialTcp(identity, a, peer.value, 3.seconds)
                    } catch (_: NativeException) {
                        null
                    }
                    results.send(c)
                }
            }
            var winner: SignalingChannel? = null
            for (i in tries.indices) {
                winner = results.receive()
                if (winner != null) break
            }
            tries.forEach { it.cancel() }
            results.cancel()
            winner
        }
    }

    // A failure here means no direct path, and another way of coordinating
    // wouldn't change that.
    private suspend fun negotiate(channel: SignalingChannel, peer: DeviceId): Link = channel.use {
        try {
            NativeLink(peer, it.connect(identity, peer.value, initiator = true, stunServers = options.stun), it.method, host.scope)
        } catch (e: NativeException) {
            currentCoroutineContext().ensureActive()
            throw e.toRelay()
        }
    }

    override suspend fun close(): Unit = withContext(Dispatchers.IO) {
        tailcatStart.withLock { closing.forEach { it.close() } }
    }

    private companion object {
        const val KEY_TAILCAT = "tailcat"
        const val MAX_ADDRESSES = 8
    }
}

/** Addresses others might reach this device at, including Tailscale's. */
private fun localAddresses(): List<String> = runCatching {
    NetworkInterface.getNetworkInterfaces().asSequence().filter { it.isUp && !it.isLoopback }
        .flatMap { it.inetAddresses.asSequence() }
        .filter { !it.isLinkLocalAddress && !it.isMulticastAddress }
        .map { if (it is Inet6Address) "[${it.hostAddress!!.substringBefore('%')}]" else it.hostAddress!! }
        .distinct().take(8).toList()
}.getOrDefault(emptyList())

private class NativeLink(
    override val peer: DeviceId,
    private val session: NativeSession,
    private val method: String,
    scope: CoroutineScope,
) : Link {
    override val status = MutableStateFlow<LinkStatus>(LinkStatus.Up(path()))

    init {
        scope.launch {
            try {
                session.states().collect {
                    when (it) {
                        NativeSessionState.Connected -> status.value = LinkStatus.Up(path())
                        NativeSessionState.Paused -> status.value = LinkStatus.Paused
                        else -> Unit
                    }
                }
            } catch (_: NativeException) {
                // Closed here.
            } finally {
                status.value = LinkStatus.Down
                session.close()
            }
        }
    }

    private fun path(): DataPath {
        val o = Json.parseToJsonElement(session.info()).jsonObject
        val p = o.getValue("path").jsonObject
        return DataPath(
            networkInterface = p.getValue("interface").jsonPrimitive.content,
            kind = if (p.getValue("local").jsonPrimitive.boolean) DataPath.Kind.DirectLan else DataPath.Kind.DirectInternet,
            roundTrip = o.getValue("rttNs").jsonPrimitive.long.nanoseconds,
            coordination = method,
        )
    }

    override suspend fun open(): RelayStream = mapping { DirectStream(session.openStream()) }

    override suspend fun accept(): RelayStream? = try {
        DirectStream(session.acceptStream())
    } catch (e: NativeException) {
        currentCoroutineContext().ensureActive()
        null
    }

    override fun close() {
        status.value = LinkStatus.Down
        session.close()
    }
}

/** Bridges byte arrays to the direct buffers that native code needs. */
private class DirectStream(private val s: NativeStream) : RelayStream {
    private val input = lazy(LazyThreadSafetyMode.NONE) { ByteBuffer.allocateDirect(BUFFER).apply { limit(0) } }
    private val output = lazy(LazyThreadSafetyMode.NONE) { ByteBuffer.allocateDirect(BUFFER) }

    override suspend fun read(into: ByteArray, offset: Int, length: Int): Int = mapping {
        if (length == 0) return 0
        val b = input.value
        if (!b.hasRemaining()) {
            b.clear()
            val n = s.read(b)
            b.flip()
            if (n < 0) return -1
        }
        val n = minOf(length, b.remaining())
        b.get(into, offset, n)
        n
    }

    override suspend fun write(from: ByteArray, offset: Int, length: Int): Unit = mapping {
        val b = output.value
        var at = offset
        while (at < offset + length) {
            b.clear()
            val n = minOf(b.remaining(), offset + length - at)
            b.put(from, at, n)
            b.flip()
            s.write(b)
            at += n
        }
    }

    override suspend fun finish(): Unit = mapping { s.finish() }

    override fun close(): Unit = s.close()

    private companion object {
        const val BUFFER = 64 * 1024
    }
}

internal const val SERVICE_TYPE = "_relay._tcp"

/**
 * Has the port, which changes with every start. Systems report a name only once,
 * so a device that restarts under the same one could keep its old address.
 */
internal fun serviceName(id: String, port: Int) = "relay-${id.take(12)}-$port"

private suspend inline fun <T> mapping(block: () -> T): T = try {
    block()
} catch (e: NativeException) {
    currentCoroutineContext().ensureActive()
    throw e.toRelay()
}

private fun NativeException.toRelay() = RelayException(
    when (error) {
        NativeError.Timeout -> RelayError.Timeout
        NativeError.CoordinationFailed -> RelayError.CoordinationUnavailable
        NativeError.AuthenticationFailed -> RelayError.AuthenticationFailed
        NativeError.IceFailed -> RelayError.IceNegotiationFailed
        NativeError.DirectPathUnavailable -> RelayError.DirectPathUnavailable
        NativeError.DisallowedPath -> RelayError.DisallowedPath
        NativeError.NoPhysicalInterface -> RelayError.NoPhysicalNetwork
        NativeError.QuicHandshakeFailed -> RelayError.QuicHandshakeFailed
        NativeError.ProtocolIncompatible -> RelayError.ProtocolIncompatible
        NativeError.Closed, NativeError.Cancelled -> RelayError.ConnectionLost
        NativeError.InvalidArgument, NativeError.Internal -> RelayError.Internal
    },
    cause = this,
)
