package np.com.manjultamrakar.relay.testing

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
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
import np.com.manjultamrakar.relay.transport.TransportHost
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Connects Relay instances in memory. Give each its own [transport]. */
public class SimulatedNetwork {
    /** Added before every write is delivered. */
    public var latency: Duration = Duration.ZERO

    /** Bytes per second for each stream, or null for no limit. */
    public var bandwidth: Long? = null

    /** Makes every connection attempt fail this way. */
    public var dialError: RelayError? = null

    private val nodes = MutableStateFlow<Map<DeviceId, Node>>(emptyMap())
    private val links = MutableStateFlow<Set<SimulatedLink>>(emptySet())
    private val paused = MutableStateFlow(false)
    private val _delivered = MutableStateFlow(0L)

    /** Bytes delivered over all links. */
    public val deliveredBytes: Long get() = _delivered.value

    public fun transport(): RelayTransport = object : RelayTransport {
        override suspend fun start(seed: ByteArray, host: TransportHost): ActiveTransport {
            val id = DeviceId("sim-" + sha256(seed).take(12).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') })
            return Node(id, host).also { n -> nodes.update { it + (id to n) } }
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

    private inner class Node(override val deviceId: DeviceId, val host: TransportHost) : ActiveTransport {
        override suspend fun hints(): List<String> = listOf("sim:${deviceId.value}")
        override val nearby = nodes.map { it.keys - deviceId }

        override suspend fun dial(peer: DeviceId, hints: List<String>): Link {
            delay(latency)
            dialError?.let { throw RelayException(it, "simulated") }
            val other = nodes.value[peer] ?: throw RelayException(RelayError.DeviceOffline)
            if (deviceId !in other.host.trusted.value && !other.host.pairing.value) throw RelayException(RelayError.NotPaired)
            val mine = SimulatedLink(peer)
            val theirs = SimulatedLink(deviceId)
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

    private inner class SimulatedLink(override val peer: DeviceId) : Link {
        lateinit var other: SimulatedLink
        private val up = LinkStatus.Up(DataPath("sim0", DataPath.Kind.Simulated, latency * 2, "simulated"))
        override val status = MutableStateFlow<LinkStatus>(up)
        private val incoming = Channel<RelayStream>(Channel.UNLIMITED)
        private val streams = MutableStateFlow<Set<Pipe>>(emptySet())

        override suspend fun open(): RelayStream {
            if (status.value == LinkStatus.Down) throw RelayException(RelayError.ConnectionLost)
            val a = Pipe()
            val b = Pipe()
            streams.update { it + a + b }
            if (other.incoming.trySend(End(read = a, write = b)).isFailure) throw RelayException(RelayError.ConnectionLost)
            return End(read = b, write = a)
        }

        override suspend fun accept(): RelayStream? = incoming.receiveCatching().getOrNull()

        fun setPaused(value: Boolean) {
            status.update { if (it == LinkStatus.Down) it else if (value) LinkStatus.Paused else up }
        }

        private fun down() {
            status.value = LinkStatus.Down
            incoming.close()
            streams.value.forEach { it.fail() }
            links.update { it - this }
        }

        override fun close() {
            down()
            other.down()
        }
    }

    private inner class Pipe {
        private val data = Channel<ByteArray>(8)
        private var rest = ByteArray(0)
        private var at = 0

        suspend fun write(b: ByteArray) {
            paused.first { !it }
            if (latency > Duration.ZERO) delay(latency)
            bandwidth?.let { delay((b.size.toDouble() / it).seconds) }
            try {
                data.send(b)
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                throw RelayException(RelayError.ConnectionLost)
            }
            _delivered.update { it + b.size }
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

        override suspend fun finish(): Unit = write.finish()

        override fun close() {
            write.fail()
            read.abandon()
        }
    }

    private companion object {
        const val CHUNK = 64 * 1024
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
