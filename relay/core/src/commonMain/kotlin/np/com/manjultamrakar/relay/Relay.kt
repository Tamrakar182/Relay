package np.com.manjultamrakar.relay

import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.SharedFlow
import np.com.manjultamrakar.relay.protocol.FEATURE_DATAGRAMS
import np.com.manjultamrakar.relay.protocol.FrameType
import np.com.manjultamrakar.relay.protocol.Empty
import np.com.manjultamrakar.relay.protocol.Hello
import kotlinx.coroutines.async
import np.com.manjultamrakar.relay.protocol.PairNonce
import np.com.manjultamrakar.relay.protocol.Hints
import np.com.manjultamrakar.relay.protocol.PROTOCOL_VERSION
import np.com.manjultamrakar.relay.protocol.PairRequest
import np.com.manjultamrakar.relay.protocol.PairResponse
import np.com.manjultamrakar.relay.protocol.Services
import np.com.manjultamrakar.relay.protocol.StreamOpen
import np.com.manjultamrakar.relay.protocol.Wire
import np.com.manjultamrakar.relay.protocol.WireError
import np.com.manjultamrakar.relay.protocol.expect
import np.com.manjultamrakar.relay.protocol.readFrame
import np.com.manjultamrakar.relay.protocol.send
import np.com.manjultamrakar.relay.transport.ActiveTransport
import np.com.manjultamrakar.relay.transport.Link
import np.com.manjultamrakar.relay.transport.LinkStatus
import np.com.manjultamrakar.relay.transport.RelayStream
import np.com.manjultamrakar.relay.transport.StreamPriority
import np.com.manjultamrakar.relay.transport.TransportHost
import np.com.manjultamrakar.relay.transport.use
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber
import kotlin.concurrent.Volatile
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class PeerRecord(
    @ProtoNumber(1) val id: String = "",
    @ProtoNumber(2) val name: String = "",
    @ProtoNumber(3) val platform: String = "",
    @ProtoNumber(4) val alias: String = "",
    @ProtoNumber(5) val permissions: List<String> = emptyList(),
    @ProtoNumber(6) val hints: List<String> = emptyList(),
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class PeerList(@ProtoNumber(1) val peers: List<PeerRecord> = emptyList())

public fun interface Registration {
    public fun cancel()
}

public class IncomingStream internal constructor(
    public val device: DeviceId,
    public val stream: RelayStream,
    public val trace: TraceContext,
    /** Null unless the other device opened this with [Relay.openDatagrams]. */
    public val datagrams: DatagramFlow? = null,
)

public class Relay private constructor(internal val config: RelayConfig) {
    public enum class State { Stopped, Starting, Running, Stopping }

    private class ActiveLink(val link: Link, val initiator: DeviceId, datagrams: Boolean, val guest: Boolean = false) {
        val datagrams = if (datagrams) DatagramRouter(link) else null
        val since = TimeSource.Monotonic.markNow()
    }

    private class Guest(val active: ActiveLink, val device: NearbyDevice)

    private data class Peer(
        val record: PeerRecord,
        val link: ActiveLink? = null,
        val state: ConnectionState = ConnectionState.Disconnected,
        val path: DataPath? = null,
        val services: Set<String> = emptySet(),
        val error: RelayError? = null,
    )

    internal class Running(val scope: CoroutineScope, val active: ActiveTransport, val trusted: StateFlow<Set<DeviceId>>) {
        val networkChanges: SharedFlow<Unit> = active.hintChanges.shareIn(scope, SharingStarted.Eagerly)
    }

    private class Service(val name: String, val permission: Permission?, val handler: suspend (IncomingStream) -> Unit)

    private val lifecycle = Mutex()
    private val storeLock = Mutex()
    private val dialLocks = MutableStateFlow<Map<DeviceId, Mutex>>(emptyMap())
    private val peers = MutableStateFlow<Map<DeviceId, Peer>>(emptyMap())
    private val services = MutableStateFlow<Map<String, Service>>(emptyMap())
    private val current = MutableStateFlow<Running?>(null)
    private val _state = MutableStateFlow(State.Stopped)
    private val _devices = MutableStateFlow<List<Device>>(emptyList())
    private val extensions = MutableStateFlow<Map<String, Any>>(emptyMap())
    private val visiting = MutableStateFlow<Set<DeviceId>>(emptySet())
    private val visits = MutableStateFlow<Map<DeviceId, ActiveLink>>(emptyMap())
    private val guestLinks = MutableStateFlow<Map<DeviceId, Guest>>(emptyMap())
    private val _guests = MutableStateFlow<List<NearbyDevice>>(emptyList())

    public val state: StateFlow<State> = _state.asStateFlow()

    /** Paired devices, sorted by name. */
    public val devices: StateFlow<List<Device>> = _devices.asStateFlow()

    /** Unpaired devices connected to this one now. */
    public val guests: StateFlow<List<NearbyDevice>> = _guests.asStateFlow()

    /** Null until started. */
    public val deviceId: DeviceId? get() = current.value?.active?.deviceId
    public val deviceName: String get() = config.deviceName
    public val namespace: String get() = config.namespace
    public val pairing: Pairing = Pairing(this)
    public val diagnostics: Diagnostics = Diagnostics(config.diagnosticsCapacity)

    internal fun running(): Running = current.value ?: throw RelayException(RelayError.NotRunning)

    public val scope: CoroutineScope get() = running().scope

    public val store: RelayStore get() = config.store

    private fun change(id: DeviceId, block: (Peer) -> Peer) {
        peers.update { m -> m[id]?.let { m + (id to block(it)) } ?: m }
        publish()
    }

    private fun publish() {
        do {
            val map = peers.value
            _devices.value = map.values.map { p ->
                Device(
                    id = DeviceId(p.record.id),
                    name = p.record.alias.ifEmpty { p.record.name },
                    platform = platformOf(p.record.platform),
                    permissions = p.record.permissions.mapTo(mutableSetOf(), ::Permission),
                    state = p.state, path = p.path, services = p.services, lastError = p.error,
                )
            }.sortedWith(compareBy({ it.name.lowercase() }, { it.id.value }))
        } while (map !== peers.value)
    }

    public suspend fun start(): Unit = lifecycle.withLock {
        if (current.value != null) return
        _state.value = State.Starting
        val scope = CoroutineScope(
            SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> diagnostics.unexpected(e) },
        )
        try {
            diagnostics.span("start") {
                val seed = config.store.get(KEY_SEED) ?: secureRandomBytes(32).also { config.store.put(KEY_SEED, it) }
                val saved = config.store.get(KEY_PEERS)?.let { Wire.decode<PeerList>(it).peers }.orEmpty()
                peers.value = saved.associate { DeviceId(it.id) to Peer(it) }
                publish()
                val trusted = peers.map { it.keys }.stateIn(scope, SharingStarted.Eagerly, peers.value.keys)
                val active = config.transport.start(
                    seed,
                    object : TransportHost {
                        override val scope = scope
                        override val store = config.store
                        override val trusted = trusted
                        override val pairing = this@Relay.pairing.strangers
                        override fun onIncoming(link: Link) {
                            scope.launch { welcome(link) }
                        }
                    },
                )
                seed.fill(0)
                startLock.withLockBlocking {
                    current.value = Running(scope, active, trusted)
                    for (work in onStart) scope.launch { work() }
                }
            }
        } catch (e: Throwable) {
            scope.cancel()
            _state.value = State.Stopped
            throw e
        }
        _state.value = State.Running
        if (config.autoConnect) peers.value.keys.forEach(::keepConnected)
    }

    public suspend fun stop(): Unit = lifecycle.withLock {
        val r = current.value ?: return
        withContext(NonCancellable) {
            _state.value = State.Stopping
            pairing.revokeAll()
            current.value = null
            for (p in peers.value.values) p.link?.link?.close()
            for (v in visits.value.values) v.link.close()
            for (g in guestLinks.value.values) g.active.link.close()
            r.active.close()
            r.scope.coroutineContext.job.cancelAndJoin()
            peers.update { m -> m.mapValues { (_, p) -> Peer(p.record) } }
            visiting.value = emptySet()
            visits.value = emptyMap()
            guestLinks.value = emptyMap()
            _guests.value = emptyList()
            publish()
            _state.value = State.Stopped
        }
    }

    /** Accepts streams to [service]. If set, [permission] is required. */
    public fun serve(service: String, permission: Permission?, handler: suspend (IncomingStream) -> Unit): Registration {
        val s = Service(service, permission, handler)
        services.update {
            require(service !in it) { "$service is already registered" }
            it + (service to s)
        }
        return Registration { services.update { m -> if (m[service] === s) m - service else m } }
    }

    @Suppress("UNCHECKED_CAST")
    public fun <T : Any> extension(key: String, create: (Relay) -> T): T {
        extensions.value[key]?.let { return it as T }
        return extensionLock.withLockBlocking {
            extensions.value[key] as T? ?: create(this).also { e -> extensions.update { it + (key to e) } }
        }
    }

    private val extensionLock = BlockingLock()
    private val startLock = BlockingLock()
    private val onStart = mutableListOf<suspend () -> Unit>()

    public fun whileRunning(work: suspend () -> Unit): Unit = startLock.withLockBlocking {
        onStart += work
        current.value?.scope?.launch { work() }
    }

    /** Opens a stream to [service], connecting first if needed. */
    public suspend fun openStream(device: DeviceId, service: String, trace: TraceContext = TraceContext.create()): RelayStream =
        openOn(linkTo(device).link, StreamOpen(service, trace.traceId, trace.spanId))

    /**
     * Opens a stream to [service] that also carries datagrams, connecting first if needed.
     * Fails with [RelayError.Unsupported] if the other device can't receive them.
     */
    public suspend fun openDatagrams(device: DeviceId, service: String, trace: TraceContext = TraceContext.create()): DatagramStream {
        val active = linkTo(device)
        val (id, flow) = (active.datagrams ?: throw RelayException(RelayError.Unsupported, "no datagrams")).open()
        try {
            return DatagramStream(openOn(active.link, StreamOpen(service, trace.traceId, trace.spanId, id)), flow)
        } catch (e: Throwable) {
            flow.close()
            throw e
        }
    }

    private suspend fun openOn(link: Link, open: StreamOpen): RelayStream {
        val raw = link.open()
        try {
            raw.send(FrameType.STREAM_OPEN, open)
        } catch (e: Throwable) {
            raw.close()
            throw e
        }
        return ConfirmedStream(raw)
    }

    private class ConfirmedStream(private val raw: RelayStream) : RelayStream by raw {
        private val lock = Mutex()
        @Volatile private var confirmed = false
        private var refusal: RelayException? = null

        private suspend fun confirm() {
            if (confirmed) return
            lock.withLock {
                refusal?.let { throw RelayException(it.error, cause = it) }
                if (confirmed) return
                try {
                    raw.expect<Empty>(FrameType.STREAM_ACCEPT)
                } catch (e: RelayException) {
                    refusal = e
                    throw e
                }
                confirmed = true
            }
        }

        override suspend fun read(into: ByteArray, offset: Int, length: Int): Int {
            confirm()
            return raw.read(into, offset, length)
        }

        override suspend fun write(from: ByteArray, offset: Int, length: Int) {
            try {
                raw.write(from, offset, length)
            } catch (e: RelayException) {
                if (e.error == RelayError.ConnectionLost) confirm()
                throw e
            }
        }
    }

    /** Connects now, or returns at once if already connected. */
    public suspend fun connect(device: DeviceId) {
        linkTo(device)
    }

    /**
     * Connects to a visible device on this network without pairing. It allows only its guest permissions.
     * Until [disconnect], streams to [device] reconnect the same way.
     */
    public suspend fun connectNearby(device: DeviceId) {
        val new = device !in peers.value && device !in visiting.value
        if (new) visiting.update { it + device }
        try {
            linkTo(device)
        } catch (e: Throwable) {
            if (new) visiting.update { it - device }
            throw e
        }
    }

    /** Current totals for the open connection to [device], or null if there is none. */
    public fun statistics(device: DeviceId): ConnectionStatistics? =
        peers.value[device]?.link?.link?.takeIf { it.status.value != LinkStatus.Down }?.statistics()

    private fun recordEnd(active: ActiveLink) {
        val s = active.link.statistics() ?: return
        val t = TraceContext.create()
        val lasted = active.since.elapsedNow()
        val attributes = buildMap {
            put("bytesSent", s.bytesSent.toString())
            put("bytesReceived", s.bytesReceived.toString())
            put("packetsSent", s.packetsSent.toString())
            put("packetsLost", s.packetsLost.toString())
            for ((name, time) in listOf("roundTripMicros" to s.roundTrip, "negotiationMicros" to s.negotiation, "pathSearchMicros" to s.pathSearch, "handshakeMicros" to s.handshake)) {
                if (time != null) put(name, time.inWholeMicroseconds.toString())
            }
        }
        val started = (Clock.System.now() - lasted).toEpochMilliseconds()
        diagnostics.record(TraceEvent("connection", t.traceId, t.spanId, started, lasted.inWholeMicroseconds, active.link.peer.short, attributes))
    }

    public fun disconnect(device: DeviceId) {
        peers.value[device]?.link?.link?.close()
        leave(device)
    }

    private fun leave(device: DeviceId) {
        visiting.update { it - device }
        visits.value[device]?.link?.close()
        guestLinks.value[device]?.active?.link?.close()
    }

    private suspend fun visit(r: Running, id: DeviceId): ActiveLink {
        fun live() = visits.value[id]?.takeIf { it.link.status.value != LinkStatus.Down }
        live()?.let { return it }
        dialLocks.update { if (id in it) it else it + (id to Mutex()) }
        return dialLocks.value.getValue(id).withLock {
            live() ?: diagnostics.span("visit", id) {
                val link = r.active.dial(id, emptyList())
                val (control, hello) = greet(link, asGuest = true)
                closingOnFailure(link) {
                    if (!isLocal(link) || !hello.guest) throw RelayException(RelayError.PermissionDenied)
                }
                val active = ActiveLink(link, r.active.deviceId, datagrams = false)
                visits.update { it + (id to active) }
                r.scope.launch {
                    link.status.first { it == LinkStatus.Down }
                }.invokeOnCompletion {
                    visits.update { m -> if (m[id] === active) m - id else m }
                    recordEnd(active)
                    control.close()
                    link.close()
                }
                active
            }
        }
    }

    private fun isLocal(link: Link): Boolean =
        (link.status.value as? LinkStatus.Up)?.path?.kind.let { it != null && it != DataPath.Kind.DirectInternet }

    private fun acceptsGuest(link: Link): Boolean =
        pairing.isVisible && config.guestPermissions.isNotEmpty() && isLocal(link) &&
            guestLinks.value.let { it.size < MAX_GUESTS || link.peer in it }

    private suspend fun host(r: Running, link: Link, control: RelayStream, hello: Hello) {
        val id = link.peer
        val active = ActiveLink(link, id, datagrams = false, guest = true)
        val guest = Guest(active, NearbyDevice(id, hello.name, platformOf(hello.platform), hello.visible))
        fun publishGuests() {
            do {
                val map = guestLinks.value
                _guests.value = map.values.map { it.device }
            } while (map !== guestLinks.value)
        }
        guestLinks.getAndUpdate { it + (id to guest) }[id]?.active?.link?.close()
        publishGuests()
        val busy = MutableStateFlow(0)
        try {
            coroutineScope {
                launch {
                    while (true) {
                        val s = link.accept() ?: break
                        if (busy.value >= MAX_GUEST_STREAMS) s.close() else {
                            busy.update { it + 1 }
                            launch { serveStream(active, s) }.invokeOnCompletion { busy.update { it - 1 } }
                        }
                    }
                }
                launch {
                    busy.collectLatest {
                        if (it == 0) {
                            delay(GUEST_IDLE)
                            link.close()
                        }
                    }
                }
                link.status.first { it == LinkStatus.Down }
                coroutineContext.job.cancelChildren()
            }
        } finally {
            guestLinks.update { m -> if (m[id] === guest) m - id else m }
            publishGuests()
            recordEnd(active)
            control.close()
            link.close()
        }
    }

    private suspend fun linkTo(id: DeviceId): ActiveLink {
        val r = running()
        if (id !in peers.value && id in visiting.value) return visit(r, id)
        fun live() = (peers.value[id] ?: throw RelayException(RelayError.NotPaired)).link
            ?.takeIf { it.link.status.value != LinkStatus.Down }
        live()?.let { return it }
        dialLocks.update { if (id in it) it else it + (id to Mutex()) }
        return dialLocks.value.getValue(id).withLock {
            live() ?: diagnostics.span("connect", id) { attrs ->
                change(id) { it.copy(state = ConnectionState.Connecting) }
                try {
                    val link = r.active.dial(id, peers.value[id]?.record?.hints.orEmpty())
                    val (control, hello) = greet(link)
                    if (!hello.paired) {
                        link.close()
                        throw RelayException(RelayError.NotPaired, "the other device removed this one")
                    }
                    (link.status.value as? LinkStatus.Up)?.path?.let {
                        attrs["path"] = it.kind.name
                        attrs["coordination"] = it.coordination ?: ""
                        it.medium?.let { m -> attrs["medium"] = m.name }
                        it.ipv6?.let { v6 -> attrs["ip"] = if (v6) "6" else "4" }
                    }
                    adopt(r, link, control, hello, initiator = r.active.deviceId)
                } catch (e: Throwable) {
                    live()?.let { if (e !is CancellationException) return@span it }
                    change(id) {
                        if (it.link != null) it
                        else if (e is CancellationException && e !is TimeoutCancellationException) it.copy(state = ConnectionState.Disconnected)
                        else it.copy(state = ConnectionState.Failed, error = (e as? RelayException)?.error ?: RelayError.Internal)
                    }
                    throw e
                }
            }
        }
    }

    private fun hello(link: Link) = Hello(
        PROTOCOL_VERSION, PROTOCOL_VERSION, config.deviceName, config.platform.name, config.namespace,
        services.value.keys.toList(), paired = link.peer in peers.value, visible = pairing.isVisible, guest = acceptsGuest(link),
        features = if (link.supportsDatagrams) listOf(FEATURE_DATAGRAMS) else emptyList(),
    )

    private fun check(h: Hello) {
        if (h.minVersion > PROTOCOL_VERSION || h.maxVersion < PROTOCOL_VERSION) {
            throw RelayException(RelayError.ProtocolIncompatible, "version ${h.minVersion} to ${h.maxVersion}")
        }
        if (h.namespace != config.namespace) throw RelayException(RelayError.ProtocolIncompatible, "different application")
        if (h.name.length > RelayConfig.MAX_NAME || h.services.size > 1000 || h.features.size > 100) throw RelayException(RelayError.MalformedData)
    }

    private suspend fun greet(link: Link, asGuest: Boolean = false): Pair<RelayStream, Hello> = closingOnFailure(link) {
        withTimeoutAs(SETUP_TIMEOUT) {
            val control = link.open()
            control.send(FrameType.HELLO, if (asGuest) hello(link).copy(paired = false, guest = true) else hello(link).copy(guest = false))
            control to control.expect<Hello>(FrameType.HELLO_ACK, MAX_HELLO).also(::check)
        }
    }

    private suspend fun welcome(link: Link) {
        try {
            diagnostics.span("accept", link.peer) {
                closingOnFailure(link) {
                    val control = withTimeoutAs(SETUP_TIMEOUT) { link.accept() } ?: throw RelayException(RelayError.ConnectionLost)
                    val hello = try {
                        withTimeoutAs(SETUP_TIMEOUT) { control.expect<Hello>(FrameType.HELLO, MAX_HELLO) }.also(::check)
                    } catch (e: RelayException) {
                        reject(control, link, e)
                        throw e
                    }
                    val mine = hello(link)
                    control.send(FrameType.HELLO_ACK, mine)
                    if (hello.guest) {
                        if (!mine.guest) {
                            withTimeoutOrNull(2.seconds) { link.accept() }
                            throw RelayException(RelayError.PermissionDenied)
                        }
                        val r = running()
                        r.scope.launch { host(r, link, control, hello) }
                        return@closingOnFailure
                    } else if (!hello.paired) {
                        pairIncoming(link, control, hello)
                    } else if (link.peer !in peers.value) {
                        withTimeoutOrNull(2.seconds) { link.accept() }
                        throw RelayException(RelayError.NotPaired)
                    }
                    adopt(running(), link, control, hello, initiator = link.peer)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    private suspend fun reject(control: RelayStream, link: Link, e: RelayException) {
        val _ = runCatching {
            withTimeoutOrNull(2.seconds) {
                control.send(FrameType.ERROR, WireError(e.error.name))
                control.finish()
                link.accept()
            }
        }
        currentCoroutineContext().ensureActive()
    }

    private suspend fun pairIncoming(link: Link, control: RelayStream, hello: Hello) {
        val request = withTimeoutAs(SETUP_TIMEOUT) { control.expect<PairRequest>(FrameType.PAIR_REQUEST, 1024) }
        suspend fun refuse(error: RelayError): Nothing {
            control.send(FrameType.PAIR_RESPONSE, PairResponse(false, error.name))
            control.finish()
            withTimeoutOrNull(2.seconds) { link.accept() }
            throw RelayException(error)
        }
        if (request.commitment.isNotEmpty()) {
            pairing.asking { approve ->
                val nonce = secureRandomBytes(NONCE)
                control.send(FrameType.PAIR_NONCE, PairNonce(nonce))
                val theirs = withTimeoutAs(SETUP_TIMEOUT) { control.expect<PairNonce>(FrameType.PAIR_NONCE, 1024) }.nonce
                val me = running().active.deviceId
                if (theirs.size != NONCE || !constantTimeEquals(Pairing.commitment(link.peer, me, theirs), request.commitment)) refuse(RelayError.MalformedData)
                val digits = Pairing.verificationCode(me, link.peer, theirs + nonce)
                agree(link, control, { approve(PairingRequest(link.peer, hello.name, platformOf(hello.platform), digits)) }) { remember(link.peer, hello) }
            } ?: refuse(RelayError.PairingRejected)
            return
        }
        if (!pairing.redeem(request.secret)) refuse(RelayError.InvitationInvalid)
        val me = running().active.deviceId
        val ask = PairingRequest(link.peer, hello.name, platformOf(hello.platform), Pairing.verificationCode(me, link.peer, request.secret))
        val approved = withTimeoutOrNull(APPROVAL_TIMEOUT) { config.approvePairing(ask) } ?: false
        if (!approved) refuse(RelayError.PairingRejected)
        remember(link.peer, hello)
        control.send(FrameType.PAIR_RESPONSE, PairResponse(true))
    }

    private suspend fun agree(link: Link, control: RelayStream, ask: suspend () -> Boolean, save: (suspend () -> Unit)?): Unit = coroutineScope {
        val theirs = async {
            val r = withTimeoutAs(APPROVAL_TIMEOUT + SETUP_TIMEOUT) { control.expect<PairResponse>(FrameType.PAIR_RESPONSE, 1024) }
            if (!r.accepted) throw WireError(r.error).toException()
        }
        val mine = async { withTimeoutOrNull(APPROVAL_TIMEOUT) { ask() } ?: false }
        if (!mine.await()) {
            control.send(FrameType.PAIR_RESPONSE, PairResponse(false, RelayError.PairingRejected.name))
            theirs.cancel()
            withTimeoutOrNull(2.seconds) { link.accept() }
            throw RelayException(RelayError.PairingRejected)
        }
        if (save != null) {
            theirs.await()
            save()
        }
        control.send(FrameType.PAIR_RESPONSE, PairResponse(true))
        theirs.await()
    }

    internal suspend fun look(id: DeviceId): NearbyDevice? {
        if (id in peers.value) return null
        return try {
            val link = running().active.dial(id, emptyList())
            try {
                greet(link).second.takeIf { it.visible }?.let { NearbyDevice(id, it.name, platformOf(it.platform), it.guest) }
            } finally {
                link.close()
            }
        } catch (_: RelayException) {
            null
        }
    }

    internal suspend fun pairWithNearby(id: DeviceId, confirm: suspend (PairingRequest) -> Boolean): PairingResult {
        val r = running()
        return diagnostics.span("pair", id) {
            val link = r.active.dial(id, emptyList())
            closingOnFailure(link) {
                val control = link.open()
                val nonce = secureRandomBytes(NONCE)
                val (hello, theirs) = withTimeoutAs(SETUP_TIMEOUT) {
                    control.send(FrameType.HELLO, hello(link).copy(paired = false, guest = false))
                    val hello = control.expect<Hello>(FrameType.HELLO_ACK, MAX_HELLO).also(::check)
                    if (!hello.visible) throw RelayException(RelayError.PairingRejected)
                    control.send(FrameType.PAIR_REQUEST, PairRequest(commitment = Pairing.commitment(r.active.deviceId, id, nonce)))
                    val f = control.readFrame(1024) ?: throw RelayException(RelayError.ConnectionLost)
                    if (f.type == FrameType.PAIR_RESPONSE) throw WireError(Wire.decode<PairResponse>(f.body).error).toException()
                    if (f.type != FrameType.PAIR_NONCE) throw RelayException(RelayError.MalformedData)
                    hello to Wire.decode<PairNonce>(f.body).nonce
                }
                if (theirs.size != NONCE) throw RelayException(RelayError.MalformedData)
                control.send(FrameType.PAIR_NONCE, PairNonce(nonce))
                val digits = Pairing.verificationCode(r.active.deviceId, id, nonce + theirs)
                agree(link, control, { confirm(PairingRequest(id, hello.name, platformOf(hello.platform), digits)) }, null)
                remember(id, hello)
                adopt(r, link, control, hello, initiator = r.active.deviceId)
                PairingResult(id, hello.name, digits)
            }
        }
    }

    internal suspend fun pairWith(id: DeviceId, secret: ByteArray, hints: List<String>, onWaiting: (String, String) -> Unit): PairingResult {
        val r = running()
        if (id == r.active.deviceId) throw RelayException(RelayError.InvitationInvalid, "this device made it")
        return diagnostics.span("pair", id) {
            val link = r.active.dial(id, hints)
            closingOnFailure(link) {
                val control = link.open()
                val hello = withTimeoutAs(SETUP_TIMEOUT) {
                    control.send(FrameType.HELLO, hello(link).copy(paired = false, guest = false))
                    control.expect<Hello>(FrameType.HELLO_ACK, MAX_HELLO).also(::check)
                }
                val digits = Pairing.verificationCode(r.active.deviceId, id, secret)
                control.send(FrameType.PAIR_REQUEST, PairRequest(secret))
                onWaiting(hello.name, digits)
                val res = withTimeoutAs(APPROVAL_TIMEOUT + SETUP_TIMEOUT) { control.expect<PairResponse>(FrameType.PAIR_RESPONSE, 1024) }
                if (!res.accepted) throw WireError(res.error).toException()
                remember(id, hello, hints)
                adopt(r, link, control, hello, initiator = r.active.deviceId)
                PairingResult(id, hello.name, digits)
            }
        }
    }

    private suspend fun remember(id: DeviceId, hello: Hello, hints: List<String>? = null) {
        val old = peers.getAndUpdate { m ->
            val known = m[id]?.record?.copy(name = hello.name, platform = hello.platform)
                ?: PeerRecord(id.value, hello.name, hello.platform, permissions = config.defaultPermissions.map { it.name })
            val record = if (hints == null) known else known.copy(hints = hints)
            m + (id to (m[id]?.copy(record = record) ?: Peer(record)))
        }
        publish()
        savePeers()
        current.value?.trusted?.first { id in it || id !in peers.value }
        if (config.autoConnect && id !in old) keepConnected(id)
    }

    private suspend fun savePeers(): Unit = storeLock.withLock {
        config.store.put(KEY_PEERS, Wire.encode(PeerList(peers.value.values.map { it.record })))
    }

    /** Forgets a device. It can't connect again without a new invitation. */
    public suspend fun remove(device: DeviceId) {
        val old = peers.getAndUpdate { it - device }
        publish()
        savePeers()
        old[device]?.link?.link?.close()
        leave(device)
    }

    /** Replaces what [device] may do. Applies to new streams at once. */
    public suspend fun setPermissions(device: DeviceId, permissions: Set<Permission>): Unit =
        editRecord(device) { it.copy(permissions = permissions.map(Permission::name)) }

    /** Sets a local name for [device]. Null restores the device's own. */
    public suspend fun rename(device: DeviceId, alias: String?) {
        require((alias?.length ?: 0) <= RelayConfig.MAX_NAME) { "name too long" }
        editRecord(device) { it.copy(alias = alias?.trim().orEmpty()) }
    }

    private suspend fun editRecord(id: DeviceId, block: (PeerRecord) -> PeerRecord) {
        if (id !in peers.value) throw RelayException(RelayError.NotPaired)
        change(id) { it.copy(record = block(it.record)) }
        savePeers()
    }

    private fun adopt(r: Running, link: Link, control: RelayStream, hello: Hello, initiator: DeviceId): ActiveLink {
        val id = link.peer
        val new = ActiveLink(link, initiator, datagrams = link.supportsDatagrams && FEATURE_DATAGRAMS in hello.features)
        fun wins(old: ActiveLink?): Boolean = old == null || old.link.status.value == LinkStatus.Down ||
            old.initiator == initiator || old.since.elapsedNow() > SIMULTANEOUS ||
            initiator == minOf(r.active.deviceId, id, compareBy { it.value })
        val before = peers.getAndUpdate { m ->
            val p = m[id] ?: return@getAndUpdate m
            if (!wins(p.link)) return@getAndUpdate m
            val record = p.record.copy(name = hello.name.ifBlank { p.record.name })
            m + (id to p.copy(record = record, link = new, state = ConnectionState.Connected, services = hello.services.toSet(), error = null))
        }
        if (id !in before) {
            link.close()
            throw RelayException(RelayError.NotPaired)
        }
        publish()
        if (peers.value[id]?.record?.name != before.getValue(id).record.name) r.scope.launch { savePeers() }
        val old = before.getValue(id).link
        val won = peers.value[id]?.link === new
        val loser = if (won) old?.link else link
        if (loser != null) r.scope.launch { delay(LOSER_GRACE); loser.close() }

        control.setPriority(StreamPriority.High)
        val job = r.scope.launch {
            launch { exchangeUpdates(r, new, control) }
            new.datagrams?.let { launch { it.run() } }
            launch {
                while (true) {
                    val s = link.accept() ?: break
                    launch { serveStream(new, s) }
                }
            }
            link.status.takeWhile { it != LinkStatus.Down }.collect { st ->
                change(id) {
                    if (it.link !== new) it
                    else when (st) {
                        is LinkStatus.Up -> it.copy(state = ConnectionState.Connected, path = st.path)
                        else -> it.copy(state = ConnectionState.Paused)
                    }
                }
            }
            change(id) { if (it.link === new) it.copy(link = null, state = ConnectionState.Disconnected, path = null) else it }
            coroutineContext.job.cancel()
        }
        job.invokeOnCompletion { recordEnd(new); control.close(); link.close() }
        return if (won) new else peers.value[id]?.link ?: new
    }

    private suspend fun exchangeUpdates(r: Running, active: ActiveLink, control: RelayStream) {
        val id = active.link.peer
        try {
            coroutineScope {
                val writing = Mutex()
                launch {
                    services.map { it.keys }.distinctUntilChanged().collect { names ->
                        writing.withLock { control.send(FrameType.SERVICES, Services(names.toList())) }
                    }
                }
                launch {
                    merge(flowOf(Unit), r.active.hintChanges).map { r.active.hints() }.distinctUntilChanged().collect { hints ->
                        writing.withLock { control.send(FrameType.HINTS, Hints(hints)) }
                    }
                }
                while (true) {
                    val f = control.readFrame(MAX_HELLO) ?: break
                    when (f.type) {
                        FrameType.HINTS -> {
                            val hints = Wire.decode<Hints>(f.body).hints.filter { it.length <= 4096 }.take(32)
                            if (peers.value[id]?.record?.hints != hints) editRecord(id) { it.copy(hints = hints) }
                        }
                        FrameType.SERVICES -> {
                            val names = Wire.decode<Services>(f.body).services.take(1000).toSet()
                            change(id) { if (it.link === active) it.copy(services = names) else it }
                        }
                    }
                }
                coroutineContext.job.cancel()
            }
        } catch (_: RelayException) {
        }
    }

    private fun granted(active: ActiveLink, service: Service): Boolean =
        if (active.guest) pairing.isVisible && service.permission != null && service.permission in config.guestPermissions
        else service.permission == null || service.permission.name in peers.value[active.link.peer]?.record?.permissions.orEmpty()

    private suspend fun serveStream(active: ActiveLink, stream: RelayStream): Unit = stream.use {
        val id = active.link.peer
        try {
            val open = withTimeoutAs(SETUP_TIMEOUT) { stream.expect<StreamOpen>(FrameType.STREAM_OPEN, 4096) }
            val service = services.value[open.service]
            val refusal = when {
                service == null -> RelayError.ServiceUnavailable
                !granted(active, service) -> RelayError.PermissionDenied
                else -> null
            }
            val trace = TraceContext(open.traceId.take(64), open.spanId.take(64)).child()
            if (refusal != null || service == null) {
                diagnostics.record(TraceEvent("refuse", trace.traceId, trace.spanId, 0, 0, id.short, error = refusal?.name))
                stream.send(FrameType.ERROR, WireError((refusal ?: RelayError.ServiceUnavailable).name))
                stream.finish()
                return
            }
            val datagrams = if (open.flow == 0) null else active.datagrams?.accept(open.flow) { granted(active, service) }
            try {
                stream.send(FrameType.STREAM_ACCEPT, Empty())
                service.handler(IncomingStream(id, stream, trace, datagrams))
            } finally {
                datagrams?.close()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val t = TraceContext.create()
            diagnostics.record(TraceEvent("serve", t.traceId, t.spanId, 0, 0, id.short, error = (e as? RelayException)?.error?.name ?: RelayError.Internal.name))
        }
    }

    private fun keepConnected(id: DeviceId) {
        val r = current.value ?: return
        r.scope.launch {
            var failures = 0
            while (id in peers.value) {
                peers.map { it[id] == null || it[id]?.link == null }.first { it }
                if (id !in peers.value) return@launch
                val base = if (failures == 0) Duration.ZERO else (500.milliseconds * (1 shl minOf(failures, 7))).coerceAtMost(1.minutes)
                val turn = if (r.active.deviceId.value < id.value) Duration.ZERO else 1.seconds
                val changed = withTimeoutOrNull(base * Random.nextDouble(0.5, 1.5)) { r.networkChanges.first() } != null
                if (changed) failures = 0
                delay(turn)
                if (peers.value[id]?.link != null) continue
                try {
                    linkTo(id)
                    failures = 0
                } catch (e: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    failures++
                } catch (_: Exception) {
                    failures++
                }
            }
        }
    }

    public companion object {
        private const val KEY_SEED = "identity"
        private const val KEY_PEERS = "peers"
        private const val MAX_HELLO = 64 * 1024
        private val SETUP_TIMEOUT = 10.seconds
        private const val NONCE = 16
        private const val MAX_GUESTS = 16
        private const val MAX_GUEST_STREAMS = 8
        private val GUEST_IDLE = 30.seconds
        private val APPROVAL_TIMEOUT = 2.minutes
        private val SIMULTANEOUS = 10.seconds
        private val LOSER_GRACE = 5.seconds

        public fun create(block: RelayConfig.Builder.() -> Unit): Relay = Relay(RelayConfig(RelayConfig.Builder().apply(block)))

        private fun platformOf(name: String) = Platform.entries.firstOrNull { it.name == name } ?: Platform.Unknown

        private inline fun <T> closingOnFailure(link: Link, block: () -> T): T = try {
            block()
        } catch (e: Throwable) {
            link.close()
            throw e
        }

        private suspend fun <T> withTimeoutAs(limit: Duration, block: suspend () -> T): T = try {
            withTimeout(limit) { block() }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            throw RelayException(RelayError.Timeout, cause = e)
        }
    }
}
