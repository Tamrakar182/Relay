package np.com.manjultamrakar.relay.testing

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import np.com.manjultamrakar.relay.ConnectionStatistics
import np.com.manjultamrakar.relay.DataPath
import np.com.manjultamrakar.relay.DeviceId
import np.com.manjultamrakar.relay.InMemoryStore
import np.com.manjultamrakar.relay.Permission
import np.com.manjultamrakar.relay.Relay
import np.com.manjultamrakar.relay.RelayConfig
import np.com.manjultamrakar.relay.RelayError
import np.com.manjultamrakar.relay.RelayException
import np.com.manjultamrakar.relay.sha256
import np.com.manjultamrakar.relay.transport.ActiveTransport
import np.com.manjultamrakar.relay.transport.Link
import np.com.manjultamrakar.relay.transport.LinkStatus
import np.com.manjultamrakar.relay.transport.RelayStream
import np.com.manjultamrakar.relay.transport.RelayTransport
import np.com.manjultamrakar.relay.transport.StreamPriority
import np.com.manjultamrakar.relay.transport.TransportHost
import kotlin.concurrent.Volatile
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Connects Relay instances in memory. Give each its own [transport]. */
public class SimulatedNetwork {
    /** Added before every write is delivered. */
    public var latency: Duration = Duration.ZERO

    /** Bytes per second for each stream, or null for no limit. Streams wait while one with a higher priority sends. */
    public var bandwidth: Long? = null

    /** The share of datagrams that get lost, from 0 to 1. */
    public var datagramLoss: Double = 0.0

    /** Makes every connection attempt fail this way. */
    public var dialError: RelayError? = null

    private val nodes = MutableStateFlow<Map<DeviceId, Node>>(emptyMap())
    private val links = MutableStateFlow<Set<SimulatedLink>>(emptySet())
    private val paused = MutableStateFlow(false)
    private val _delivered = MutableStateFlow(0L)

    /** Bytes delivered over all links. */
    public val deliveredBytes: Long get() = _delivered.value

    public fun transport(): RelayTransport = transport(datagrams = true)

    /** Without [datagrams], the device behaves like one running Relay 0.3.0 or older. */
    public fun transport(datagrams: Boolean): RelayTransport = object : RelayTransport {
        override suspend fun start(seed: ByteArray, host: TransportHost): ActiveTransport {
            val id = DeviceId("sim-" + sha256(seed).take(12).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') })
            return Node(id, host, datagrams).also { n -> nodes.update { it + (id to n) } }
        }
    }

    /** Ends every link, as when a network goes away. */
    public fun dropLinks() {
        links.value.forEach { it.close() }
    }

    /** Stops data without ending links, as during a short outage. */
    public fun pause() {
        paused.value = true
        links.value.forEach { it.setPaused(true) }
    }

    public fun resume() {
        links.value.forEach { it.setPaused(false) }
        paused.value = false
    }

    private inner class Node(override val deviceId: DeviceId, val host: TransportHost, val datagrams: Boolean) : ActiveTransport {
        override suspend fun hints(): List<String> = listOf("sim:${deviceId.value}")
        override val nearby = nodes.map { it.keys - deviceId }

        override suspend fun dial(peer: DeviceId, hints: List<String>): Link {
            delay(latency)
            dialError?.let { throw RelayException(it, "simulated") }
            val other = nodes.value[peer] ?: throw RelayException(RelayError.DeviceOffline)
            if (deviceId !in other.host.trusted.value && !other.host.pairing.value) throw RelayException(RelayError.NotPaired)
            val mine = SimulatedLink(peer, this)
            val theirs = SimulatedLink(deviceId, other)
            mine.other = theirs
            theirs.other = mine
            links.update { it + mine + theirs }
            other.host.onIncoming(theirs)
            return mine
        }

        override suspend fun close() {
            nodes.update { if (it[deviceId] === this) it - deviceId else it }
            links.value.filter { it.peer == deviceId || it.other.peer == deviceId }.forEach { it.close() }
        }
    }

    private inner class SimulatedLink(override val peer: DeviceId, private val owner: Node) : Link {
        lateinit var other: SimulatedLink
        private val up = LinkStatus.Up(DataPath("sim0", DataPath.Kind.Simulated, latency * 2, "simulated"))
        override val status = MutableStateFlow<LinkStatus>(up)
        private val incoming = Channel<RelayStream>(Channel.UNLIMITED)
        private val streams = MutableStateFlow<Set<Pipe>>(emptySet())
        private val sending = MutableStateFlow<List<StreamPriority>>(emptyList())
        private val sent = MutableStateFlow(0L)

        override suspend fun open(): RelayStream {
            if (status.value == LinkStatus.Down) throw RelayException(RelayError.ConnectionLost)
            val a = Pipe(sending, sent)
            val b = Pipe(other.sending, other.sent)
            streams.update { it + a + b }
            if (other.incoming.trySend(End(read = a, write = b)).isFailure) throw RelayException(RelayError.ConnectionLost)
            return End(read = b, write = a)
        }

        override suspend fun accept(): RelayStream? = incoming.receiveCatching().getOrNull()

        private val datagrams = Channel<ByteArray>(128)
        override val supportsDatagrams get() = owner.datagrams

        override fun sendDatagram(data: ByteArray): Boolean {
            if (!supportsDatagrams || status.value !is LinkStatus.Up) return false
            if (Random.nextDouble() < datagramLoss) return true
            val copy = data.copyOf()
            val deliver = { if (other.datagrams.trySend(copy).isSuccess) _delivered.update { it + copy.size } }
            if (latency == Duration.ZERO) deliver() else owner.host.scope.launch { delay(latency); deliver() }
            return true
        }

        override suspend fun receiveDatagram(): ByteArray? = datagrams.receiveCatching().getOrNull()

        override fun statistics() = ConnectionStatistics(sent.value, other.sent.value, packets(sent.value), 0, latency * 2)

        private fun packets(bytes: Long) = (bytes + PACKET - 1) / PACKET

        fun setPaused(value: Boolean) {
            status.update { if (it == LinkStatus.Down) it else if (value) LinkStatus.Paused else up }
        }

        private fun down() {
            status.value = LinkStatus.Down
            incoming.close()
            datagrams.close()
            streams.value.forEach { it.fail() }
            links.update { it - this }
        }

        override fun close() {
            down()
            other.down()
        }
    }

    private inner class Pipe(private val sending: MutableStateFlow<List<StreamPriority>>, private val sent: MutableStateFlow<Long>) {
        @Volatile
        var priority = StreamPriority.Normal
        private val data = Channel<ByteArray>(8)
        private var rest = ByteArray(0)
        private var at = 0

        suspend fun write(b: ByteArray) {
            paused.first { !it }
            if (latency > Duration.ZERO) delay(latency)
            bandwidth?.let { takeTurn((b.size.toDouble() / it).seconds) }
            try {
                data.send(b)
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                throw RelayException(RelayError.ConnectionLost)
            }
            _delivered.update { it + b.size }
            sent.update { it + b.size }
        }

        private suspend fun takeTurn(time: Duration) {
            val mine = priority
            while (sending.value.any { it < mine }) {
                sending.first { others -> others.none { it < mine } }
                delay(BETWEEN_WRITES)
            }
            sending.update { it + mine }
            try {
                delay(time)
            } finally {
                sending.update { it - mine }
            }
        }

        suspend fun read(into: ByteArray, offset: Int, length: Int): Int {
            if (at == rest.size) {
                val r = data.receiveCatching()
                rest = r.getOrNull() ?: run {
                    r.exceptionOrNull()?.let { throw RelayException(RelayError.ConnectionLost) }
                    return -1
                }
                at = 0
            }
            val n = minOf(length, rest.size - at)
            rest.copyInto(into, offset, at, at + n)
            at += n
            return n
        }

        fun finish() {
            data.close()
        }

        fun fail() {
            data.close(RelayException(RelayError.ConnectionLost))
        }

        fun abandon() {
            fail()
            while (data.tryReceive().isSuccess) {}
        }
    }

    private class End(private val read: Pipe, private val write: Pipe) : RelayStream {
        override suspend fun read(into: ByteArray, offset: Int, length: Int): Int =
            if (length == 0) 0 else read.read(into, offset, length)

        override suspend fun write(from: ByteArray, offset: Int, length: Int) {
            var i = offset
            while (i < offset + length) {
                val n = minOf(CHUNK, offset + length - i)
                write.write(from.copyOfRange(i, i + n))
                i += n
            }
        }

        override fun setPriority(priority: StreamPriority) {
            write.priority = priority
        }

        override suspend fun finish(): Unit = write.finish()

        override fun close() {
            write.fail()
            read.abandon()
        }
    }

    private companion object {
        const val CHUNK = 64 * 1024
        const val PACKET = 1200
        val BETWEEN_WRITES = 2.milliseconds
    }
}

/** A Relay instance on [network] for tests. */
public fun testRelay(
    name: String,
    network: SimulatedNetwork,
    permissions: Set<Permission> = emptySet(),
    block: RelayConfig.Builder.() -> Unit = {},
): Relay = Relay.create {
    namespace = "np.com.manjultamrakar.relay.test"
    device { this.name = name }
    store = InMemoryStore()
    transport = network.transport()
    defaultPermissions = permissions
    block()
}

/** Pairs two running instances and waits until both are connected. */
public suspend fun pair(a: Relay, b: Relay) {
    val result = b.pairing.accept(a.pairing.createInvite())
    a.devices.first { list -> list.any { it.id == b.deviceId && it.path != null } }
    b.devices.first { list -> list.any { it.id == result.device && it.path != null } }
}
