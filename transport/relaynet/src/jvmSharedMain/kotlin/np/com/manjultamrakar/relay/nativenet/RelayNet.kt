package np.com.manjultamrakar.relay.nativenet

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

private val threads: ExecutorService = AtomicInteger().let { n ->
    Executors.newCachedThreadPool { r ->
        Thread(r, "relay-net-${n.incrementAndGet()}").apply { isDaemon = true }
    }
}

private fun failure(code: Long) = NativeException(NativeError.of((-code).toInt()))

private fun Long.checked(): Long = if (this < 0) throw failure(this) else this

private fun ByteArray?.text(): String = this?.decodeToString() ?: throw NativeException(NativeError.InvalidArgument)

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

public class SignalingChannel internal constructor(raw: Long) : NativeHandle(raw) {
    public val authenticatedPeer: String? = Native.channelPeer(raw).text().ifEmpty { null }
    public val method: String = Native.channelMethod(raw).text()

    /** Exactly one side is the [initiator]. With a null [peer], check [NativeSession.peer] before trusting it. */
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

public class TcpSignalingListener(identity: NativeIdentity, address: String = ":0") :
    SignalingListener(Native.listen(identity.raw, address.encodeToByteArray()).checked()) {
    public val port: Int = Native.listenerPort(raw).checked().toInt()

    public fun allow(deviceIds: Collection<String>, anyone: Boolean = false): Unit = allowOn(raw, deviceIds, anyone)
}

public class TailscaleSignalingListener internal constructor(raw: Long) : SignalingListener(raw) {
    public fun allow(deviceIds: Collection<String>, anyone: Boolean = false): Unit = allowOn(raw, deviceIds, anyone)
}

private fun allowOn(listener: Long, deviceIds: Collection<String>, anyone: Boolean) {
    Native.listenerAllow(listener, (deviceIds + if (anyone) listOf("*") else emptyList()).toJson()).checked()
}

/** This process as a device of its own on a Tailscale network. */
public class TailscaleNode private constructor(raw: Long) : NativeHandle(raw) {
    /** JSON with `state`, `loginUrl` and `addresses`. */
    public fun status(): String = Native.tailscaleStatus(raw).text()

    /** Secret state that lets [start] rejoin without a key. */
    public fun save(): String = Native.tailscaleSave(raw).text()

    /** Waits until [status] or [save] differ from version [seen] and returns the new version. */
    public suspend fun awaitChange(seen: Long): Long =
        withContextHandle(Duration.INFINITE, returnsHandle = false) { Native.tailscaleWait(it, raw, seen) }

    public fun listen(identity: NativeIdentity): TailscaleSignalingListener =
        TailscaleSignalingListener(Native.tailscaleListen(raw, identity.raw).checked())

    public suspend fun dial(identity: NativeIdentity, address: String, peer: String, timeout: Duration = 10.seconds): SignalingChannel =
        SignalingChannel(
            withContextHandle(timeout, returnsHandle = true) {
                Native.tailscaleDial(it, raw, identity.raw, address.encodeToByteArray(), peer.encodeToByteArray())
            },
        )

    public companion object {
        /** [configJson] has `authKey`, `hostname`, `controlUrl`, `workDir` and `saved`. */
        public suspend fun start(configJson: String): TailscaleNode =
            TailscaleNode(blocking({}, Native::free) { Native.tailscaleStart(configJson.encodeToByteArray()) })
    }
}

public class TailcatSignalingListener private constructor(raw: Long) : SignalingListener(raw) {
    /** Contains a secret. Share it only in an invitation and never log it. */
    public val address: String = Native.tailcatAddress(raw).text()

    /** Secret state that lets [start] keep the same address. */
    public fun save(): String = Native.tailcatSave(raw).text()

    public companion object {
        public suspend fun start(saved: String? = null, timeout: Duration = 30.seconds): TailcatSignalingListener =
            TailcatSignalingListener(withContextHandle(timeout, returnsHandle = true) { Native.tailcatListen(it, saved?.encodeToByteArray()) })
    }
}

public class NativeSession internal constructor(raw: Long) : NativeHandle(raw) {
    public val peer: String = Native.sessionPeer(raw).text()

    public fun info(): String = Native.sessionInfo(raw).text()

    public fun states(): Flow<NativeSessionState> = flow {
        while (true) {
            val code = withContextHandle(Duration.INFINITE, returnsHandle = false) { Native.sessionNextState(it, raw) }
            val state = NativeSessionState.entries.first { it.value.toLong() == code }
            emit(state)
            if (state == NativeSessionState.Closed) return@flow
        }
    }

    public suspend fun openStream(unidirectional: Boolean = false, timeout: Duration = Duration.INFINITE): NativeStream =
        NativeStream(withContextHandle(timeout, returnsHandle = true) { Native.streamOpen(it, raw, unidirectional) })

    public suspend fun acceptStream(unidirectional: Boolean = false, timeout: Duration = Duration.INFINITE): NativeStream =
        NativeStream(withContextHandle(timeout, returnsHandle = true) { Native.streamAccept(it, raw, unidirectional) })

    /** Never waits. Returns false if the datagram was dropped because the path is busy or paused. */
    public fun sendDatagram(data: ByteArray): Boolean = Native.datagramSend(raw, data).checked() == 1L

    /** Waits for a datagram, puts it into [buffer] and returns its size. */
    public suspend fun receiveDatagram(buffer: ByteBuffer): Int {
        require(buffer.isDirect && buffer.hasRemaining()) { "needs a direct buffer with space" }
        val start = buffer.position()
        val n = withContextHandle(Duration.INFINITE, returnsHandle = false) {
            Native.datagramReceive(it, raw, buffer, start, buffer.remaining())
        }.toInt()
        buffer.position(start + n)
        return n
    }

    public companion object {
        public const val MAX_DATAGRAM: Int = 1150
    }
}

public class NativeStream internal constructor(raw: Long) : NativeHandle(raw) {
    /** Returns the byte count, or -1 at the end. */
    public suspend fun read(buffer: ByteBuffer): Int {
        require(buffer.isDirect && buffer.hasRemaining()) { "needs a direct buffer with space" }
        val h = raw
        val start = buffer.position()
        val n = blocking({ Native.streamAbort(h) }) { Native.streamRead(h, buffer, start, buffer.remaining()) }.toInt()
        if (n == 0) return -1
        buffer.position(start + n)
        return n
    }

    public suspend fun write(buffer: ByteBuffer) {
        require(buffer.isDirect) { "needs a direct buffer" }
        if (!buffer.hasRemaining()) return
        val h = raw
        blocking({ Native.streamAbort(h) }) { Native.streamWrite(h, buffer, buffer.position(), buffer.remaining()) }
        buffer.position(buffer.limit())
    }

    /** Streams with a lower [urgency], from 0 to 7, are sent first. */
    public fun setPriority(urgency: Int) {
        Native.streamPriority(raw, urgency).checked()
    }

    /** Ends the sending side. Closing without this aborts it. */
    public fun finish() {
        Native.streamFinish(raw).checked()
    }
}

public object RelayNet {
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

internal fun Collection<String>.toJson(): ByteArray = joinToString(",", "[", "]") { s ->
    require(s.none { it == '"' || it == '\\' || it < ' ' }) { "unsupported character" }
    "\"$s\""
}.encodeToByteArray()
