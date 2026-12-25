package com.tamrakar.relay.nativenet

import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.suspendCancellableCoroutine
import java.nio.ByteBuffer
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

// Native calls block, some for a connection's whole life, so they get their own
// growing pool instead of taking threads from Dispatchers.IO.
private val threads: ExecutorService = AtomicInteger().let { n ->
    Executors.newCachedThreadPool { r ->
        Thread(r, "relay-net-${n.incrementAndGet()}").apply { isDaemon = true }
    }
}

private fun failure(code: Long) = NativeException(NativeError.of((-code).toInt()))

private fun Long.checked(): Long = if (this < 0) throw failure(this) else this

private fun ByteArray?.text(): String = this?.decodeToString() ?: throw NativeException(NativeError.InvalidArgument)

/**
 * Runs a blocking native call off the caller's thread. [interrupt] must make
 * [block] return soon. [discard] cleans up a result that arrived after the
 * caller was cancelled.
 */
private suspend fun blocking(interrupt: () -> Unit, discard: (Long) -> Unit = {}, block: () -> Long): Long =
    suspendCancellableCoroutine { cont: CancellableContinuation<Long> ->
        cont.invokeOnCancellation { interrupt() }
        threads.execute {
            val result = try {
                block()
            } catch (e: Throwable) {
                cont.resumeWithException(e)
                return@execute
            }
            if (result < 0) {
                cont.resumeWithException(failure(result))
            } else {
                cont.resume(result) { _, value, _ -> discard(value) }
            }
        }
    }

private suspend fun withContextHandle(timeout: Duration, returnsHandle: Boolean, block: (Long) -> Long): Long {
    val millis = if (timeout.isFinite()) timeout.inWholeMilliseconds.coerceAtLeast(1) else 0
    val context = Native.contextNew(millis).checked()
    return blocking(
        interrupt = { Native.contextCancel(context) },
        discard = { if (returnsHandle) Native.free(it) },
    ) {
        try {
            block(context)
        } finally {
            Native.free(context)
        }
    }
}

/** A native object. [close] is idempotent, and using a closed one throws. */
public abstract class NativeHandle internal constructor(raw: Long) : AutoCloseable {
    private val ref = AtomicLong(raw)
    internal val raw: Long
        get() = ref.get().also { if (it == 0L) throw NativeException(NativeError.Closed) }

    override fun close() {
        val h = ref.getAndSet(0)
        if (h != 0L) Native.free(h)
    }
}

/** A device's long-term key. Keep [seed][generateSeed] in secure storage. */
public class NativeIdentity(seed: ByteArray) : NativeHandle(Native.identityOpen(seed).checked()) {
    public val deviceId: String = Native.identityId(raw).text()

    public companion object {
        public fun generateSeed(): ByteArray =
            Native.identityGenerate() ?: throw NativeException(NativeError.Internal)
    }
}

/** A link that carries connection signaling only. It has no way to send app data. */
public class SignalingChannel internal constructor(raw: Long) : NativeHandle(raw) {
    /** The device proven to be at the other end, or null if the method doesn't prove it. */
    public val authenticatedPeer: String? = Native.channelPeer(raw).text().ifEmpty { null }
    public val method: String = Native.channelMethod(raw).text()

    /**
     * Negotiates a direct session. Exactly one side must be the [initiator]. The
     * other may pass a null [peer] to accept whoever is calling, and must then
     * check [NativeSession.peer] before trusting it.
     */
    public suspend fun connect(
        identity: NativeIdentity,
        peer: String?,
        initiator: Boolean,
        stunServers: List<String>? = null,
        timeout: Duration = 30.seconds,
    ): NativeSession = NativeSession(
        withContextHandle(timeout, returnsHandle = true) {
            Native.connect(it, identity.raw, raw, peer?.encodeToByteArray(), initiator, stunServers?.toJson())
        },
    )
}

public sealed class SignalingListener(raw: Long) : NativeHandle(raw) {
    public suspend fun accept(timeout: Duration = Duration.INFINITE): SignalingChannel =
        SignalingChannel(withContextHandle(timeout, returnsHandle = true) { Native.accept(it, raw) })
}

/** Authenticated coordination over TCP, for a LAN or an existing Tailscale network. */
public class TcpSignalingListener(identity: NativeIdentity, address: String = ":0") :
    SignalingListener(Native.listen(identity.raw, address.encodeToByteArray()).checked()) {
    public val port: Int = Native.listenerPort(raw).checked().toInt()

    /** Replaces the devices that may connect. Initially there are none. */
    public fun allow(deviceIds: Collection<String>, anyone: Boolean = false) {
        Native.listenerAllow(raw, (deviceIds + if (anyone) listOf("*") else emptyList()).toJson()).checked()
    }
}

/** Account-free remote coordination. */
public class TailcatSignalingListener private constructor(raw: Long) : SignalingListener(raw) {
    /** Contains a secret: share it in an invitation only, and never log it. */
    public val address: String = Native.tailcatAddress(raw).text()

    /** Secret state for [start] that keeps the address the same. */
    public fun save(): String = Native.tailcatSave(raw).text()

    public companion object {
        public suspend fun start(saved: String? = null, timeout: Duration = 30.seconds): TailcatSignalingListener =
            TailcatSignalingListener(withContextHandle(timeout, returnsHandle = true) { Native.tailcatListen(it, saved?.encodeToByteArray()) })
    }
}

/** An authenticated QUIC connection over a direct path. */
public class NativeSession internal constructor(raw: Long) : NativeHandle(raw) {
    /** The authenticated device at the other end. */
    public val peer: String = Native.sessionPeer(raw).text()

    /** Diagnostics as JSON, without addresses. */
    public fun info(): String = Native.sessionInfo(raw).text()

    /** State changes since the session was created. Collect it once. */
    public fun states(): Flow<NativeSessionState> = flow {
        while (true) {
            val code = withContextHandle(Duration.INFINITE, returnsHandle = false) { Native.sessionNextState(it, raw) }
            val state = NativeSessionState.entries.first { it.value.toLong() == code }
            emit(state)
            if (state == NativeSessionState.Closed) return@flow
        }
    }

    /** The peer sees the stream once something is written to it. */
    public suspend fun openStream(unidirectional: Boolean = false, timeout: Duration = Duration.INFINITE): NativeStream =
        NativeStream(withContextHandle(timeout, returnsHandle = true) { Native.streamOpen(it, raw, unidirectional) })

    public suspend fun acceptStream(unidirectional: Boolean = false, timeout: Duration = Duration.INFINITE): NativeStream =
        NativeStream(withContextHandle(timeout, returnsHandle = true) { Native.streamAccept(it, raw, unidirectional) })
}

/**
 * A reliable, ordered stream. Buffers must be direct; bytes go between them and
 * the network engine without a copy in between. Cancelling a read or write
 * aborts the stream.
 */
public class NativeStream internal constructor(raw: Long) : NativeHandle(raw) {
    /** Fills [buffer] from its position. Returns the byte count, or -1 at the end. */
    public suspend fun read(buffer: ByteBuffer): Int {
        require(buffer.isDirect && buffer.hasRemaining()) { "needs a direct buffer with space" }
        val h = raw
        val start = buffer.position()
        val n = blocking({ Native.streamAbort(h) }) { Native.streamRead(h, buffer, start, buffer.remaining()) }.toInt()
        if (n == 0) return -1
        buffer.position(start + n)
        return n
    }

    /** Writes everything remaining in [buffer], waiting for flow control. */
    public suspend fun write(buffer: ByteBuffer) {
        require(buffer.isDirect) { "needs a direct buffer" }
        if (!buffer.hasRemaining()) return
        val h = raw
        blocking({ Native.streamAbort(h) }) { Native.streamWrite(h, buffer, buffer.position(), buffer.remaining()) }
        buffer.position(buffer.limit())
    }

    /** Ends the sending side. Closing without this aborts it. */
    public fun finish() {
        Native.streamFinish(raw).checked()
    }
}

public object RelayNet {
    /** Native objects not yet closed, for leak checks. */
    public val liveHandles: Long get() = Native.liveHandles()

    public suspend fun dialTcp(identity: NativeIdentity, address: String, peer: String, timeout: Duration = 5.seconds): SignalingChannel =
        SignalingChannel(
            withContextHandle(timeout, returnsHandle = true) {
                Native.dial(it, identity.raw, address.encodeToByteArray(), peer.encodeToByteArray())
            },
        )

    public suspend fun dialTailcat(address: String, timeout: Duration = 30.seconds): SignalingChannel =
        SignalingChannel(withContextHandle(timeout, returnsHandle = true) { Native.tailcatDial(it, address.encodeToByteArray()) })
}

// Device IDs and URIs only, so quotes, backslashes and controls are errors.
internal fun Collection<String>.toJson(): ByteArray = joinToString(",", "[", "]") { s ->
    require(s.none { it == '"' || it == '\\' || it < ' ' }) { "unsupported character" }
    "\"$s\""
}.encodeToByteArray()
