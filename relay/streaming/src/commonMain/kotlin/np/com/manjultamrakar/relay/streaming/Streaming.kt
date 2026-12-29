package np.com.manjultamrakar.relay.streaming

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.serializer
import np.com.manjultamrakar.relay.DeviceId
import np.com.manjultamrakar.relay.Permission
import np.com.manjultamrakar.relay.Registration
import np.com.manjultamrakar.relay.Relay
import np.com.manjultamrakar.relay.RelayError
import np.com.manjultamrakar.relay.RelayException
import np.com.manjultamrakar.relay.TraceContext
import np.com.manjultamrakar.relay.protocol.FrameType
import np.com.manjultamrakar.relay.protocol.MAX_FRAME
import np.com.manjultamrakar.relay.protocol.RelayJson
import np.com.manjultamrakar.relay.protocol.Wire
import np.com.manjultamrakar.relay.protocol.WireError
import np.com.manjultamrakar.relay.protocol.decodeJson
import np.com.manjultamrakar.relay.protocol.readFrame
import np.com.manjultamrakar.relay.protocol.send
import np.com.manjultamrakar.relay.protocol.writeFrame
import np.com.manjultamrakar.relay.transport.RelayStream
import np.com.manjultamrakar.relay.transport.StreamPriority
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** Lets a device open streams that don't name a permission of their own. */
public val OpenStreams: Permission = Permission("streams.open")

public class StreamOptions(
    /** Received items, up to 1 MiB each, held before the sender waits. */
    public val buffer: Int = 16,
    /** Limit for what this side sends. Null for none. */
    public val bytesPerSecond: Long? = null,
    /** Ranks what this side sends against its other streams and transfers to the same device. */
    public val priority: StreamPriority = StreamPriority.Normal,
) {
    init {
        require(buffer in 1..1024) { "invalid buffer" }
        require(bytesPerSecond == null || bytesPerSecond > 0) { "invalid bytesPerSecond" }
    }
}

public class DataStream<In, Out> internal constructor(
    public val device: DeviceId,
    public val trace: TraceContext,
    private val raw: RelayStream,
    private val options: StreamOptions,
    decode: (ByteArray) -> In,
    private val encode: (Out) -> ByteArray,
) {
    private val received = Channel<ByteArray>(options.buffer)
    private val stopped = CompletableDeferred<RelayException?>()
    private val sending = Mutex()
    private var nextSend = TimeSource.Monotonic.markNow()
    internal var finished = false
        private set
    internal var itemsSent = 0L
        private set

    /** What the other side sends. Each item goes to one collector. Throws if the link breaks. */
    public val incoming: Flow<In> = received.receiveAsFlow().map(decode)

    /** Waits while the other side is slower. Cancelling this ends the stream. */
    public suspend fun send(item: Out) {
        val body = encode(item)
        require(body.size <= MAX_FRAME) { "stream items are limited to $MAX_FRAME bytes" }
        sending.withLock {
            check(!finished) { "already finished" }
            options.bytesPerSecond?.let { rate ->
                val wait = -nextSend.elapsedNow()
                if (wait > Duration.ZERO) delay(wait) else nextSend = TimeSource.Monotonic.markNow()
                nextSend += (body.size.toDouble() / rate).seconds
            }
            write { raw.writeFrame(FrameType.STREAM_DATA, body) }
            itemsSent++
        }
    }

    /** Says that nothing more will be sent. Receiving goes on. */
    public suspend fun finish(): Unit = sending.withLock {
        if (finished) return
        write { raw.writeFrame(FrameType.STREAM_CLOSE, ByteArray(0)) }
        finished = true
    }

    /** Finishes and waits for the other side to finish. Items it still sends are dropped. */
    public suspend fun finishAndWait() {
        finish()
        received.receiveAsFlow().collect {}
    }

    private suspend fun write(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: RelayException) {
            throw withTimeoutOrNull(1.seconds) { stopped.await() } ?: e
        }
    }

    internal suspend fun pump(): Boolean {
        var ended = false
        val failure = try {
            while (true) {
                val f = raw.readFrame() ?: break
                when (f.type) {
                    FrameType.STREAM_DATA -> {
                        if (ended) throw RelayException(RelayError.MalformedData, "data after the end")
                        received.send(f.body)
                    }
                    FrameType.STREAM_CLOSE -> {
                        ended = true
                        received.close()
                    }
                    FrameType.ERROR -> throw Wire.decode<WireError>(f.body).toException()
                }
            }
            if (ended) null else RelayException(RelayError.ConnectionLost, "stream ended early")
        } catch (e: RelayException) {
            e
        }
        received.close(failure)
        stopped.complete(failure)
        return failure == null
    }
}

/** Accepts streams named [name]. Returning from [handler] ends the stream. */
public inline fun <reified In, reified Out> Relay.onStream(
    name: String,
    permission: Permission = OpenStreams,
    options: StreamOptions = StreamOptions(),
    noinline handler: suspend DataStream<In, Out>.() -> Unit,
): Registration {
    val input = serializer<In>()
    val output = serializer<Out>()
    return onStreamWith(name, permission, options, { decodeJson(input, it) }, { RelayJson.encodeToString(output, it).encodeToByteArray() }, handler)
}

/** Like [onStream], for items that are plain bytes. */
public fun Relay.onByteStream(
    name: String,
    permission: Permission = OpenStreams,
    options: StreamOptions = StreamOptions(),
    handler: suspend DataStream<ByteArray, ByteArray>.() -> Unit,
): Registration = onStreamWith(name, permission, options, { it }, { it }, handler)

@PublishedApi
internal fun <In, Out> Relay.onStreamWith(
    name: String,
    permission: Permission,
    options: StreamOptions,
    decode: (ByteArray) -> In,
    encode: (Out) -> ByteArray,
    handler: suspend DataStream<In, Out>.() -> Unit,
): Registration {
    val removed = CompletableDeferred<Unit>()
    val registration = serve(serviceName(name), permission) { incoming ->
        val raw = incoming.stream
        raw.setPriority(options.priority)
        val stream = DataStream(incoming.device, incoming.trace, raw, options, decode, encode)
        coroutineScope {
            var error: RelayError? = null
            var hungUp = false
            val work = launch {
                error = try {
                    diagnostics.span("stream.handle", incoming.device, incoming.trace) { a ->
                        a["stream"] = name
                        try {
                            stream.handler()
                        } finally {
                            a["sent"] = stream.itemsSent.toString()
                        }
                    }
                    null
                } catch (e: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    RelayError.HandlerFailed
                } catch (e: RelayException) {
                    if (e.error == RelayError.MalformedData) e.error else RelayError.HandlerFailed
                } catch (e: Exception) {
                    RelayError.HandlerFailed
                }
            }
            val removal = launch {
                removed.await()
                work.cancel()
            }
            val pump = launch {
                if (!stream.pump()) {
                    hungUp = true
                    work.cancel()
                }
            }
            work.join()
            removal.cancel()
            try {
                if (!hungUp) {
                    if (work.isCancelled) error = RelayError.ServiceUnavailable
                    error?.let { raw.send(FrameType.ERROR, WireError(it.name)) } ?: stream.finish()
                    raw.finish()
                }
            } catch (_: RelayException) {
            }
            raw.close()
            pump.cancel()
        }
    }
    return Registration {
        registration.cancel()
        removed.complete(Unit)
    }
}

/**
 * Opens a stream and runs [block]. Returning hangs up; end with [DataStream.finishAndWait] to be sure all was handled.
 */
public suspend inline fun <reified In, reified Out, T> Relay.stream(
    device: DeviceId,
    name: String,
    options: StreamOptions = StreamOptions(),
    noinline block: suspend DataStream<In, Out>.() -> T,
): T {
    val input = serializer<In>()
    val output = serializer<Out>()
    return streamWith(device, name, options, { decodeJson(input, it) }, { RelayJson.encodeToString(output, it).encodeToByteArray() }, block)
}

/** Like [stream], for items that are plain bytes. */
public suspend fun <T> Relay.byteStream(
    device: DeviceId,
    name: String,
    options: StreamOptions = StreamOptions(),
    block: suspend DataStream<ByteArray, ByteArray>.() -> T,
): T = streamWith(device, name, options, { it }, { it }, block)

@PublishedApi
internal suspend fun <In, Out, T> Relay.streamWith(
    device: DeviceId,
    name: String,
    options: StreamOptions,
    decode: (ByteArray) -> In,
    encode: (Out) -> ByteArray,
    block: suspend DataStream<In, Out>.() -> T,
): T {
    val trace = TraceContext.create()
    return diagnostics.span("stream.open", device, trace) { attrs ->
        attrs["stream"] = name
        val raw = openStream(device, serviceName(name), trace)
        try {
            raw.setPriority(options.priority)
            raw.read(ByteArray(0))
            val stream = DataStream(device, trace, raw, options, decode, encode)
            coroutineScope {
                val pump = launch { stream.pump() }
                val result = try {
                    stream.block()
                } finally {
                    attrs["sent"] = stream.itemsSent.toString()
                }
                if (stream.finished) {
                    try {
                        raw.finish()
                    } catch (_: RelayException) {
                    }
                }
                raw.close()
                pump.cancel()
                result
            }
        } finally {
            raw.close()
        }
    }
}

private fun serviceName(name: String): String {
    require(name.isNotEmpty() && name.length <= 200) { "invalid stream name" }
    return "stream:$name"
}
