package com.tamrakar.relay.rpc

import com.tamrakar.relay.DeviceId
import com.tamrakar.relay.Permission
import com.tamrakar.relay.Registration
import com.tamrakar.relay.Relay
import com.tamrakar.relay.RelayError
import com.tamrakar.relay.RelayException
import com.tamrakar.relay.TraceContext
import com.tamrakar.relay.protocol.FrameType
import com.tamrakar.relay.protocol.RelayJson
import com.tamrakar.relay.protocol.WireError
import com.tamrakar.relay.protocol.Wire
import com.tamrakar.relay.protocol.decodeJson
import com.tamrakar.relay.protocol.readFrame
import com.tamrakar.relay.protocol.send
import com.tamrakar.relay.protocol.writeFrame
import com.tamrakar.relay.transport.use
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.serializer
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Lets a device call methods that don't name a permission of their own. */
public val CallMethods: Permission = Permission("rpc.call")

/** Who is calling, and under which trace. */
public class Call(public val from: DeviceId, public val trace: TraceContext)

/**
 * Lets paired devices that hold [permission] call [method]. Only methods
 * registered this way can be called. The handler is cancelled if the caller
 * gives up. If it throws, the caller sees only [RelayError.HandlerFailed].
 */
public inline fun <reified Req, reified Res> Relay.handle(
    method: String,
    permission: Permission = CallMethods,
    noinline handler: suspend Call.(Req) -> Res,
): Registration {
    val req = serializer<Req>()
    val res = serializer<Res>()
    return handleBytes(method, permission) { body ->
        RelayJson.encodeToString(res, handler(decodeJson(req, body))).encodeToByteArray()
    }
}

public fun Relay.handleBytes(method: String, permission: Permission, handler: suspend Call.(ByteArray) -> ByteArray): Registration =
    serve(serviceName(method), permission) { incoming ->
        val s = incoming.stream
        val request = s.readFrame() ?: return@serve
        if (request.type != FrameType.REQUEST) throw RelayException(RelayError.MalformedData)
        coroutineScope {
            val work = launch {
                val error = try {
                    val body = diagnostics.span("rpc.handle", incoming.device, incoming.trace) { a ->
                        a["method"] = method
                        Call(incoming.device, incoming.trace).handler(request.body)
                    }
                    s.writeFrame(FrameType.RESPONSE, body)
                    null
                } catch (e: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    RelayError.HandlerFailed // a timeout inside the handler
                } catch (e: RelayException) {
                    if (e.error == RelayError.MalformedData) e.error else RelayError.HandlerFailed
                } catch (e: Exception) {
                    RelayError.HandlerFailed
                }
                if (error != null) s.send(FrameType.ERROR, WireError(error.name))
                s.finish()
            }
            // The caller keeps its side open until it has the answer.
            val watch = launch {
                try {
                    s.readFrame()
                } catch (_: RelayException) {
                }
                work.cancelAndJoin()
            }
            work.join()
            // Wait for the caller to read the answer and hang up.
            watch.join()
        }
    }

/**
 * Calls [method] on [device]. If the link breaks, an [idempotent] call is tried
 * once more; others fail, because they may have run.
 */
public suspend inline fun <reified Req, reified Res> Relay.request(
    device: DeviceId,
    method: String,
    body: Req,
    timeout: Duration = 15.seconds,
    idempotent: Boolean = false,
): Res = decodeJson(serializer<Res>(), requestBytes(device, method, RelayJson.encodeToString(serializer<Req>(), body).encodeToByteArray(), timeout, idempotent))

/** Calls a method that takes no argument, registered with a [Unit] request. */
public suspend inline fun <reified Res> Relay.request(device: DeviceId, method: String, timeout: Duration = 15.seconds): Res =
    request<Unit, Res>(device, method, Unit, timeout)

public suspend fun Relay.requestBytes(device: DeviceId, method: String, body: ByteArray, timeout: Duration = 15.seconds, idempotent: Boolean = false): ByteArray {
    val trace = TraceContext.create()
    return diagnostics.span("rpc.call", device, trace) { attrs ->
        attrs["method"] = method
        try {
            withTimeout(timeout) {
                try {
                    callOnce(device, method, body, trace)
                } catch (e: RelayException) {
                    if (!idempotent || e.error != RelayError.ConnectionLost) throw e
                    attrs["retried"] = "true"
                    callOnce(device, method, body, trace)
                }
            }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            throw RelayException(RelayError.Timeout, cause = e)
        }
    }
}

private suspend fun Relay.callOnce(device: DeviceId, method: String, body: ByteArray, trace: TraceContext): ByteArray =
    openStream(device, serviceName(method), trace).use { s ->
        s.writeFrame(FrameType.REQUEST, body)
        val f = s.readFrame() ?: throw RelayException(RelayError.ConnectionLost)
        when (f.type) {
            FrameType.RESPONSE -> f.body
            FrameType.ERROR -> throw Wire.decode<WireError>(f.body).toException()
            else -> throw RelayException(RelayError.MalformedData)
        }
    }

private fun serviceName(method: String): String {
    require(method.isNotEmpty() && method.length <= 200) { "invalid method" }
    return "rpc:$method"
}
