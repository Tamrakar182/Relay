package np.com.manjultamrakar.relay.streaming

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import np.com.manjultamrakar.relay.DatagramFlow
import np.com.manjultamrakar.relay.DatagramResult
import np.com.manjultamrakar.relay.DeviceId
import np.com.manjultamrakar.relay.Permission
import np.com.manjultamrakar.relay.Registration
import np.com.manjultamrakar.relay.Relay
import np.com.manjultamrakar.relay.RelayError
import np.com.manjultamrakar.relay.RelayException
import np.com.manjultamrakar.relay.TraceContext
import np.com.manjultamrakar.relay.protocol.FrameType
import np.com.manjultamrakar.relay.protocol.Wire
import np.com.manjultamrakar.relay.protocol.WireError
import np.com.manjultamrakar.relay.protocol.readFrame
import np.com.manjultamrakar.relay.protocol.send
import np.com.manjultamrakar.relay.transport.RelayStream

/** Exchanges small packets that may get lost or arrive out of order. */
public class DatagramChannel internal constructor(
    public val device: DeviceId,
    public val trace: TraceContext,
    private val flow: DatagramFlow,
) {
    /** What the other side sends. Ends when that side does, and throws if the link breaks. */
    public val incoming: Flow<ByteArray> = flow.incoming

    /** Sends up to `MAX_DATAGRAM` bytes without waiting. */
    public fun send(data: ByteArray): DatagramResult = flow.send(data)
}

/** Accepts datagram exchanges named [name]. Returning from [handler] ends one, and the other side ending it cancels [handler]. */
public fun Relay.onDatagrams(
    name: String,
    permission: Permission = OpenStreams,
    handler: suspend DatagramChannel.() -> Unit,
): Registration {
    val removed = CompletableDeferred<Unit>()
    val registration = serve(serviceName(name), permission) { incoming ->
        val raw = incoming.stream
        val flow = incoming.datagrams
        if (flow == null) {
            raw.fail(RelayError.Unsupported)
            return@serve
        }
        coroutineScope {
            var error: RelayError? = null
            var hungUp = false
            val work = launch {
                error = try {
                    diagnostics.span("datagrams.handle", incoming.device, incoming.trace) { a ->
                        a["stream"] = name
                        DatagramChannel(incoming.device, incoming.trace, flow).handler()
                    }
                    null
                } catch (e: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    RelayError.HandlerFailed
                } catch (_: Exception) {
                    RelayError.HandlerFailed
                }
            }
            val removal = launch {
                removed.await()
                work.cancel()
            }
            val watch = launch {
                raw.awaitEnd()
                hungUp = true
                work.cancel()
            }
            work.join()
            removal.cancel()
            try {
                if (!hungUp) {
                    if (work.isCancelled) error = RelayError.ServiceUnavailable
                    error?.let { raw.fail(it) } ?: raw.finish()
                }
            } catch (_: RelayException) {
            }
            raw.close()
            watch.cancel()
        }
    }
    return Registration {
        registration.cancel()
        removed.complete(Unit)
    }
}

/**
 * Exchanges datagrams with [name] on [device] while [block] runs.
 * Fails with [RelayError.Unsupported] if the other device can't receive them.
 */
public suspend fun <T> Relay.datagrams(device: DeviceId, name: String, block: suspend DatagramChannel.() -> T): T {
    val trace = TraceContext.create()
    return diagnostics.span("datagrams.open", device, trace) { attrs ->
        attrs["stream"] = name
        openDatagrams(device, serviceName(name), trace).use { opened ->
            val raw = opened.stream
            raw.read(ByteArray(0))
            coroutineScope {
                val watch = launch { opened.datagrams.close(raw.awaitEnd()) }
                val result = DatagramChannel(device, trace, opened.datagrams).block()
                try {
                    raw.finish()
                } catch (_: RelayException) {
                }
                raw.close()
                watch.cancel()
                result
            }
        }
    }
}

private suspend fun RelayStream.awaitEnd(): RelayException? = try {
    var end: RelayException? = null
    while (end == null) {
        val f = readFrame() ?: break
        if (f.type == FrameType.ERROR) end = Wire.decode<WireError>(f.body).toException()
    }
    end
} catch (e: RelayException) {
    e
}

private suspend fun RelayStream.fail(error: RelayError) {
    send(FrameType.ERROR, WireError(error.name))
    finish()
}

private fun serviceName(name: String): String {
    require(name.isNotEmpty() && name.length <= 200) { "invalid datagram name" }
    return "datagram:$name"
}
