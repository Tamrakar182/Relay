package np.com.manjultamrakar.relay.direct

import kotlin.concurrent.Volatile
import kotlin.time.Duration
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import np.com.manjultamrakar.relay.ConnectionStatistics
import np.com.manjultamrakar.relay.DataPath
import np.com.manjultamrakar.relay.DeviceId
import np.com.manjultamrakar.relay.RelayConfig
import np.com.manjultamrakar.relay.RelayDsl
import np.com.manjultamrakar.relay.RelayError
import np.com.manjultamrakar.relay.RelayException
import np.com.manjultamrakar.relay.nativenet.NativeBuffer
import np.com.manjultamrakar.relay.nativenet.NativeError
import np.com.manjultamrakar.relay.nativenet.NativeException
import np.com.manjultamrakar.relay.nativenet.NativeIdentity
import np.com.manjultamrakar.relay.nativenet.NativeSession
import np.com.manjultamrakar.relay.nativenet.NativeSessionState
import np.com.manjultamrakar.relay.nativenet.NativeStream
import np.com.manjultamrakar.relay.nativenet.RelayNet
import np.com.manjultamrakar.relay.nativenet.SignalingChannel
import np.com.manjultamrakar.relay.nativenet.SignalingListener
import np.com.manjultamrakar.relay.nativenet.TailcatSignalingListener
import np.com.manjultamrakar.relay.nativenet.TcpSignalingListener
import np.com.manjultamrakar.relay.transport.ActiveTransport
import np.com.manjultamrakar.relay.transport.Link
import np.com.manjultamrakar.relay.transport.LinkStatus
import np.com.manjultamrakar.relay.transport.RelayStream
import np.com.manjultamrakar.relay.transport.RelayTransport
import np.com.manjultamrakar.relay.transport.StreamPriority
import np.com.manjultamrakar.relay.transport.TransportHost
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds

@RelayDsl
public class DirectBuilder internal constructor() {
    internal var lan = false
    internal var advertise = true
    internal var tailcat = false
    internal var tailscale: TailscaleBuilder? = null
    internal var stun: List<String>? = null

    /** Finds devices on the local network or at known addresses. [discovery] announces this device over mDNS. */
    public fun lan(discovery: Boolean = true) {
        lan = true
        advertise = discovery
    }

    /**
     * Finds devices anywhere without an account. Only connection setup uses Tailscale's public, rate-limited relays.
     */
    public fun tailcat() {
        tailcat = true
    }

    /**
     * Finds devices through a Tailscale network that this application joins by itself, without the Tailscale app.
     * Only connection setup goes over it, possibly through its relays.
     */
    public fun tailscale(block: TailscaleBuilder.() -> Unit) {
        val b = TailscaleBuilder().apply(block)
        require(b.authKey != null || b.listener != null) { "set authKey or onStatus, or nobody can log in" }
        require(b.hostname.length in 1..63 && b.hostname.all { it.isLetterOrDigit() || it == '-' }) { "invalid hostname" }
        tailscale = b
    }

    /** STUN servers, such as `stun:example.org:3478`; an empty list means none. */
    public fun stunServers(vararg uris: String) {
        stun = uris.toList()
    }
}

internal class DirectTransport(private val options: DirectBuilder, private val platform: PlatformNetwork) : RelayTransport {
    init {
        require(options.lan || options.tailcat || options.tailscale != null) { "enable lan(), tailcat() or tailscale { }" }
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

internal expect val blockingDispatcher: CoroutineDispatcher

internal interface PlatformNetwork {
    val addressCheck: Duration
    val changes: Flow<Unit> get() = emptyFlow()
    val resumed: Flow<Unit> get() = emptyFlow()
    val workDirectory: String

    fun localAddresses(): List<String>

    fun acquire(): AutoCloseable?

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
    private val tailscale = options.tailscale?.let { EmbeddedTailscale(it, identity, host.store, platform.workDirectory) }
    private val discovered = MutableStateFlow<Map<String, List<String>>>(emptyMap())
    private val moved = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val answering = Semaphore(8)
    override val nearby = discovered.map { m -> m.keys.mapTo(mutableSetOf(), ::DeviceId) }

    suspend fun begin() {
        if (options.lan) {
            closing.addFirst(AutoCloseable { tcp?.close() })
            var open = openLan()
            host.scope.launch {
                platform.resumed.collect {
                    open.cancelAndJoin()
                    tcp?.close()
                    open = reopenLan()
                }
            }
        }
        tailscale?.let { t -> host.scope.launch { joinTailnet(t) } }
        if (options.tailcat) host.scope.launch {
            var wait = 1.seconds
            while (tailcat() == null) {
                delay(wait)
                wait = (wait * 2).coerceAtMost(60.seconds)
            }
        }
    }

    private suspend fun openLan(): Job {
        val l = listen()
        tcp = l
        return host.scope.launch {
            keepAllowed(l::allow)
            serve(l)
            if (options.advertise) launch(blockingDispatcher) { announce(l.port) }
        }
    }

    private suspend fun reopenLan(): Job {
        while (true) {
            try {
                return openLan()
            } catch (_: NativeException) {
                delay(1.seconds)
            }
        }
    }

    private suspend fun announce(port: Int) {
        val d = platform.discover(identity.deviceId, port) { id, address ->
            if (id != identity.deviceId) {
                val before = discovered.getAndUpdate { m -> m + (id to (listOf(address) + m[id].orEmpty()).distinct().take(MAX_ADDRESSES)) }
                if (address !in before[id].orEmpty() && DeviceId(id) in host.trusted.value) moved.tryEmit(Unit)
            }
        }
        try {
            awaitCancellation()
        } finally {
            d.close()
        }
    }

    private suspend fun listen(): TcpSignalingListener {
        val saved = host.store.get(KEY_PORT)?.decodeToString()?.toIntOrNull()
        if (saved != null) try {
            return TcpSignalingListener(identity, ":$saved")
        } catch (_: NativeException) {
        }
        return TcpSignalingListener(identity).also { host.store.put(KEY_PORT, it.port.toString().encodeToByteArray()) }
    }

    private fun CoroutineScope.keepAllowed(allow: (Collection<String>, Boolean) -> Unit) {
        launch {
            combine(host.trusted, host.pairing) { ids, open -> ids to open }.collect { (ids, open) ->
                try {
                    allow(ids.map { it.value }, open)
                } catch (e: NativeException) {
                    if (e.error != NativeError.Closed) throw e
                }
            }
        }
    }

    private suspend fun joinTailnet(t: EmbeddedTailscale) = t.run { node ->
        closing.addFirst(node)
        val l = node.listen(identity).also(closing::addFirst)
        host.scope.keepAllowed(l::allow)
        host.scope.serve(l)
    }

    private suspend fun tailcat(): TailcatSignalingListener? = tailcatStart.withLock {
        tailcat.value ?: try {
            val saved = host.store.get(KEY_TAILCAT)?.decodeToString()
            TailcatSignalingListener.start(saved, 15.seconds).also {
                if (saved == null) host.store.put(KEY_TAILCAT, it.save().encodeToByteArray())
                closing.addFirst(it)
                tailcat.value = it
                host.scope.serve(it)
            }
        } catch (_: NativeException) {
            currentCoroutineContext().ensureActive()
            null
        }
    }

    private fun CoroutineScope.serve(l: SignalingListener) {
        launch {
            while (true) {
                val channel = try {
                    l.accept()
                } catch (e: NativeException) {
                    return@launch
                }
                launch { channel.use { answer(it) } }
            }
        }
    }

    private suspend fun answer(channel: SignalingChannel) = answering.withPermit {
        try {
            val session = channel.connect(identity, peer = null, initiator = false, stunServers = options.stun)
            val peer = DeviceId(session.peer)
            if (peer in host.trusted.value || host.pairing.value) host.onIncoming(NativeLink(peer, session, channel.method, host.scope))
            else session.close()
        } catch (_: NativeException) {
        }
    }

    override val hintChanges = merge(
        if (options.lan) flow { while (true) { emit(platform.localAddresses()); delay(platform.addressCheck) } }.distinctUntilChanged().map { }.flowOn(blockingDispatcher) else emptyFlow(),
        tailscale?.addressChanges ?: emptyFlow(),
        platform.changes,
        moved,
    )

    override suspend fun hints(): List<String> = buildList {
        tcp?.let { l ->
            platform.localAddresses().map { "$it:${l.port}" }.sortedByDescending(EmbeddedTailscale::reaches).take(MAX_ADDRESSES).forEach { add("tcp:$it") }
        }
        tailscale?.addresses()?.forEach { add("tcp:$it") }
        if (options.tailcat) tailcat()?.let { add("tailcat:${it.address}") }
    }

    override suspend fun dial(peer: DeviceId, hints: List<String>): Link {
        val known = hints.filter { it.startsWith("tcp:") }.map { it.removePrefix("tcp:") }
        val near = nearWays((discovered.value[peer.value].orEmpty() + known).distinct().take(16), peer)
        val farError = MutableStateFlow<RelayException?>(null)
        val far = if (options.tailcat) hints.filter { it.startsWith("tailcat:") }.take(2).map { tailcatWay(it.removePrefix("tailcat:"), farError) } else emptyList()
        fun unreachable() = farError.value ?: RelayException(if (near.isEmpty()) RelayError.CoordinationUnavailable else RelayError.DeviceOffline)

        val channel = firstAnswer(near, far) ?: throw unreachable()
        val usedTailcat = channel.method == "tailcat"
        return try {
            negotiate(channel, peer)
        } catch (e: RelayException) {
            if (usedTailcat || far.isEmpty() || e.error !in SIGNALING_FAILURES) throw e
            negotiate(firstAnswer(emptyList(), far) ?: throw unreachable(), peer)
        }
    }

    private fun nearWays(addresses: List<String>, peer: DeviceId) = buildList<suspend () -> SignalingChannel?> {
        if (options.lan) for (a in addresses) add {
            try {
                RelayNet.dialTcp(identity, a, peer.value, 3.seconds)
            } catch (_: NativeException) {
                null
            }
        }
        if (tailscale != null) for (a in addresses.filter(EmbeddedTailscale::reaches)) add { tailscale.dial(a, peer.value) }
    }

    private fun tailcatWay(address: String, error: MutableStateFlow<RelayException?>): suspend () -> SignalingChannel? = {
        try {
            RelayNet.dialTailcat(address, 20.seconds)
        } catch (e: NativeException) {
            currentCoroutineContext().ensureActive()
            error.value = if (e.error == NativeError.Timeout) RelayException(RelayError.DeviceOffline) else e.toRelay()
            null
        }
    }

    private suspend fun firstAnswer(near: List<suspend () -> SignalingChannel?>, far: List<suspend () -> SignalingChannel?>): SignalingChannel? {
        val nearLeft = MutableStateFlow(near.size)
        val ways = near.map<_, suspend () -> SignalingChannel?> { way -> { way().also { if (it == null) nearLeft.update { n -> n - 1 } } } } +
            far.map<_, suspend () -> SignalingChannel?> { way -> { withTimeoutOrNull(HEAD_START) { nearLeft.first { it == 0 } }; way() } }
        if (ways.isEmpty()) return null
        val results = Channel<SignalingChannel?>(ways.size, onUndeliveredElement = { it?.close() })
        return coroutineScope {
            val tries = ways.map { way -> launch { results.send(way()) } }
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

    private suspend fun negotiate(channel: SignalingChannel, peer: DeviceId): Link = channel.use {
        try {
            NativeLink(peer, it.connect(identity, peer.value, initiator = true, stunServers = options.stun), it.method, host.scope)
        } catch (e: NativeException) {
            currentCoroutineContext().ensureActive()
            throw e.toRelay()
        }
    }

    override suspend fun close(): Unit = withContext(blockingDispatcher) {
        tailcatStart.withLock { closing.forEach { it.close() } }
    }

    private companion object {
        const val KEY_TAILCAT = "tailcat"
        const val KEY_PORT = "lan-port"
        const val MAX_ADDRESSES = 8
        val HEAD_START = 1.seconds
        val SIGNALING_FAILURES = setOf(RelayError.CoordinationUnavailable, RelayError.ConnectionLost)
    }
}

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
            } finally {
                statistics()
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
            medium = when (p["medium"]?.jsonPrimitive?.content) {
                "wifi" -> DataPath.Medium.WiFi
                "mobile" -> DataPath.Medium.Mobile
                "cable" -> DataPath.Medium.Cable
                else -> null
            },
            ipv6 = p.getValue("ipv6").jsonPrimitive.boolean,
        )
    }

    override suspend fun open(): RelayStream = mapping { DirectStream(session.openStream()) }

    override suspend fun accept(): RelayStream? = try {
        DirectStream(session.acceptStream())
    } catch (e: NativeException) {
        currentCoroutineContext().ensureActive()
        null
    }

    override val supportsDatagrams get() = true
    private val datagram = lazy(LazyThreadSafetyMode.NONE) { NativeBuffer(MAX_RECEIVED_DATAGRAM) }

    override fun sendDatagram(data: ByteArray): Boolean = try {
        session.sendDatagram(data)
    } catch (_: NativeException) {
        false
    }

    override suspend fun receiveDatagram(): ByteArray? = try {
        val b = datagram.value
        b.startFilling()
        val n = session.receiveDatagram(b)
        b.startReading()
        ByteArray(n).also { b.take(it, 0, n) }
    } catch (e: NativeException) {
        currentCoroutineContext().ensureActive()
        null
    }

    @Volatile
    private var lastStatistics: ConnectionStatistics? = null

    override fun statistics(): ConnectionStatistics? {
        try {
            val o = Json.parseToJsonElement(session.info()).jsonObject
            val timing = o.getValue("timing").jsonObject
            fun JsonObject.number(name: String) = getValue(name).jsonPrimitive.long
            lastStatistics = ConnectionStatistics(
                bytesSent = o.number("bytesSent"),
                bytesReceived = o.number("bytesReceived"),
                packetsSent = o.number("packetsSent"),
                packetsLost = o.number("packetsLost"),
                roundTrip = o.number("rttNs").nanoseconds,
                negotiation = timing.number("coordinationNs").nanoseconds,
                pathSearch = timing.number("iceNs").nanoseconds,
                handshake = timing.number("quicNs").nanoseconds,
            )
        } catch (_: NativeException) {
        }
        return lastStatistics
    }

    override fun close() {
        statistics()
        status.value = LinkStatus.Down
        session.close()
    }

    private companion object {
        const val MAX_RECEIVED_DATAGRAM = 2048
    }
}

private class DirectStream(private val s: NativeStream) : RelayStream {
    private val input = lazy(LazyThreadSafetyMode.NONE) { NativeBuffer(BUFFER).apply { startReading() } }
    private val output = lazy(LazyThreadSafetyMode.NONE) { NativeBuffer(BUFFER) }

    override suspend fun read(into: ByteArray, offset: Int, length: Int): Int = mapping {
        if (length == 0) return 0
        val b = input.value
        if (b.left == 0) {
            b.startFilling()
            val n = s.read(b)
            b.startReading()
            if (n < 0) return -1
        }
        val n = minOf(length, b.left)
        b.take(into, offset, n)
        n
    }

    override suspend fun write(from: ByteArray, offset: Int, length: Int): Unit = mapping {
        val b = output.value
        var at = offset
        while (at < offset + length) {
            b.startFilling()
            val n = minOf(b.left, offset + length - at)
            b.add(from, at, n)
            b.startReading()
            s.write(b)
            at += n
        }
    }

    override fun setPriority(priority: StreamPriority) {
        try {
            s.setPriority(
                when (priority) {
                    StreamPriority.High -> 1
                    StreamPriority.Normal -> 3
                    StreamPriority.Low -> 5
                },
            )
        } catch (_: NativeException) {
        }
    }

    override suspend fun finish(): Unit = mapping { s.finish() }

    override fun close(): Unit = s.close()

    private companion object {
        const val BUFFER = 64 * 1024
    }
}

internal const val SERVICE_TYPE = "_relay._tcp"

internal fun newServiceName(id: String) = "relay-${id.take(12)}-${Random.nextInt(10_000, 100_000)}"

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
