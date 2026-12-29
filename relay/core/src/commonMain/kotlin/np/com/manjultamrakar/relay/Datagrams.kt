package np.com.manjultamrakar.relay

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import np.com.manjultamrakar.relay.protocol.MAX_DATAGRAM
import np.com.manjultamrakar.relay.transport.Link
import np.com.manjultamrakar.relay.transport.LinkStatus
import np.com.manjultamrakar.relay.transport.RelayStream
import kotlin.concurrent.Volatile

public enum class DatagramResult {
    /** Handed to the network. It may still get lost. */
    Sent,

    /** Larger than `MAX_DATAGRAM`. */
    TooLarge,

    /** Not sent, because the connection is busy or paused. */
    Dropped,

    /** Not sent, because the exchange or the connection has ended. */
    Closed,
}

/** Datagrams that belong to one stream and end with it. */
public class DatagramFlow internal constructor(
    private val link: Link,
    private val head: ByteArray,
    internal val accepts: () -> Boolean,
    private val onClose: () -> Unit,
) : AutoCloseable {
    private val received = Channel<ByteArray>(BUFFER, BufferOverflow.DROP_OLDEST)

    @Volatile
    private var closed = false

    /** What the other side sends. The oldest are dropped if nobody collects them in time. */
    public val incoming: Flow<ByteArray> = received.receiveAsFlow()

    /** Never waits. */
    public fun send(data: ByteArray): DatagramResult = when {
        data.size > MAX_DATAGRAM -> DatagramResult.TooLarge
        closed || link.status.value == LinkStatus.Down -> DatagramResult.Closed
        link.sendDatagram(head + data) -> DatagramResult.Sent
        else -> DatagramResult.Dropped
    }

    internal fun deliver(data: ByteArray) {
        received.trySend(data)
    }

    override fun close(): Unit = close(null)

    /** Ends [incoming], with [cause] if there is one. */
    public fun close(cause: Throwable?) {
        closed = true
        onClose()
        received.close(cause)
    }

    private companion object {
        const val BUFFER = 64
    }
}

/** A [stream] together with its [datagrams]. */
public class DatagramStream internal constructor(public val stream: RelayStream, public val datagrams: DatagramFlow) : AutoCloseable {
    override fun close() {
        datagrams.close()
        stream.close()
    }
}

internal class DatagramRouter(private val link: Link) {
    private val flows = MutableStateFlow<Map<Int, DatagramFlow>>(emptyMap())
    private val opened = MutableStateFlow(0)

    fun open(): Pair<Int, DatagramFlow> {
        var id = 0
        opened.update { id = it % MAX_FLOW + 1; id }
        val flow = register(id * 2 + 1, id * 2) { true } ?: throw RelayException(RelayError.Internal, "too many datagram exchanges")
        return id to flow
    }

    fun accept(id: Int, accepts: () -> Boolean): DatagramFlow {
        if (id !in 1..MAX_FLOW) throw RelayException(RelayError.MalformedData, "invalid datagram flow")
        return register(id * 2, id * 2 + 1, accepts) ?: throw RelayException(RelayError.MalformedData, "datagram flow already used")
    }

    private fun register(receives: Int, sends: Int, accepts: () -> Boolean): DatagramFlow? {
        lateinit var flow: DatagramFlow
        flow = DatagramFlow(link, varint(sends), accepts) { flows.update { if (it[receives] === flow) it - receives else it } }
        var added = false
        flows.update {
            added = receives !in it
            if (added) it + (receives to flow) else it
        }
        return flow.takeIf { added }
    }

    suspend fun run() {
        while (true) {
            val data = link.receiveDatagram() ?: return
            var id = 0
            var at = 0
            while (at < minOf(data.size, MAX_HEAD)) {
                val b = data[at].toInt()
                id = id or ((b and 0x7f) shl (7 * at++))
                if (b >= 0) {
                    flows.value[id]?.takeIf { it.accepts() }?.deliver(data.copyOfRange(at, data.size))
                    break
                }
            }
        }
    }

    private companion object {
        const val MAX_FLOW = 1 shl 24
        const val MAX_HEAD = 4

        fun varint(value: Int): ByteArray {
            val out = ArrayList<Byte>(MAX_HEAD)
            var rest = value
            while (rest > 0x7f) {
                out += ((rest and 0x7f) or 0x80).toByte()
                rest = rest ushr 7
            }
            out += rest.toByte()
            return out.toByteArray()
        }
    }
}
