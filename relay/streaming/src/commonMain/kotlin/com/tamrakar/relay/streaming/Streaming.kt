package com.tamrakar.relay.streaming

import com.tamrakar.relay.DeviceId
import com.tamrakar.relay.Permission
import com.tamrakar.relay.Registration
import com.tamrakar.relay.Relay
import com.tamrakar.relay.RelayError
import com.tamrakar.relay.RelayException
import com.tamrakar.relay.TraceContext
import com.tamrakar.relay.protocol.FrameType
import com.tamrakar.relay.protocol.MAX_FRAME
import com.tamrakar.relay.protocol.RelayJson
import com.tamrakar.relay.protocol.Wire
import com.tamrakar.relay.protocol.WireError
import com.tamrakar.relay.protocol.decodeJson
import com.tamrakar.relay.protocol.readFrame
import com.tamrakar.relay.protocol.send
import com.tamrakar.relay.protocol.writeFrame
import com.tamrakar.relay.transport.RelayStream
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
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** Lets a device open streams that don't name a permission of their own. */
public val OpenStreams: Permission = Permission("streams.open")

public class StreamOptions(
    /** Received items to hold, of up to 1 MiB each, before the sender has to wait. */
    public val buffer: Int = 16,
    /** Limits what this side sends, or null for no limit. */
    public val bytesPerSecond: Long? = null,
) {
    init {
        require(buffer in 1..1024) { "invalid buffer" }
        require(bytesPerSecond == null || bytesPerSecond > 0) { "invalid bytesPerSecond" }
    }
}

/**
 * Items flowing in order in both directions: this side receives [In] and sends
 * [Out]. If the link breaks, the stream fails with [RelayError.ConnectionLost]
 * and isn't resumed, because only the application knows where to continue.
 */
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

    /**
     * What the other side sends. It completes when that side finishes, and
     * throws if it fails or the link breaks. Each item goes to one collector;
     * collecting again continues with the next one.
     */
    public val incoming: Flow<In> = received.receiveAsFlow().map(decode)

    /**
     * Sends one item, waiting while the other side is slower. Cancelling this
     * while it waits ends the stream.
     */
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

    /**
     * Finishes, then waits for the other side to finish too, dropping what it
     * still sends. Returning means that its handler completed.
     */
    public suspend fun finishAndWait() {
        finish()
        received.receiveAsFlow().collect {}
    }

    private suspend fun write(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: RelayException) {
            // The other side stopped reading; its reason is on the way.
            throw withTimeoutOrNull(1.seconds) { stopped.await() } ?: e
        }
    }

    /** Receives until the stream ends. Returns false if the other side gave up or was lost. */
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
                    // Others come from a newer version.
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

/**
 * Lets paired devices that hold [permission] open the stream [name]. Returning
 * from [handler] ends the stream, and the other side sees a clean end. If it
 * throws, the other side sees [RelayError.HandlerFailed]. The handler is
 * cancelled when the other side hangs up or the registration is cancelled.
 */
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
                    RelayError.HandlerFailed // a timeout inside the handler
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
                // It hung up just now.
            }
            // Close first: cancelling a read would discard what was just sent.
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
 * Opens the stream [name] on [device], connecting first if needed, and runs
 * [block] with it. Returning from [block] hangs up. Unless [DataStream.finish]
 * was called, that also cancels the handler on the other side. To know that it
 * handled everything, end with [DataStream.finishAndWait].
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
            raw.read(ByteArray(0)) // waits for the other side to accept or refuse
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
                        // The other side ended first.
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
