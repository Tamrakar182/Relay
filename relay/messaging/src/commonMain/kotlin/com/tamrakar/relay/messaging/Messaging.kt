package com.tamrakar.relay.messaging

import com.tamrakar.relay.DeviceId
import com.tamrakar.relay.IncomingStream
import com.tamrakar.relay.Permission
import com.tamrakar.relay.Registration
import com.tamrakar.relay.Relay
import com.tamrakar.relay.RelayError
import com.tamrakar.relay.RelayException
import com.tamrakar.relay.TraceContext
import com.tamrakar.relay.protocol.FrameType
import com.tamrakar.relay.protocol.RelayJson
import com.tamrakar.relay.protocol.Wire
import com.tamrakar.relay.protocol.decodeJson
import com.tamrakar.relay.protocol.readFrame
import com.tamrakar.relay.protocol.send
import com.tamrakar.relay.secureRandomBytes
import com.tamrakar.relay.transport.RelayStream
import com.tamrakar.relay.transport.use
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber
import kotlinx.serialization.serializer
import kotlin.io.encoding.Base64
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

public enum class Delivery {
    /** Sent once if connected. Nobody confirms it. */
    BestEffort,

    /** Sent once and confirmed. If the link breaks first, sending fails and the message may or may not have arrived. */
    AtMostOnce,

    /**
     * Resent until confirmed or expired. The receiver drops repeats, but may
     * see one again if its app restarted in between, so handlers should cope.
     */
    AtLeastOnce,
}

public enum class Priority { High, Normal }

/** A received message. */
public class Message<T>(
    public val id: String,
    public val from: DeviceId,
    public val channel: String,
    public val payload: T,
    /** The sender's clock, which may differ from this device's. */
    public val sentAtMillis: Long,
    public val trace: TraceContext,
)

/** Proof that a message arrived. */
public data class Receipt(val messageId: String, val processed: Boolean, val took: Duration)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal class Envelope(
    @ProtoNumber(1) val id: String = "",
    @ProtoNumber(2) val channel: String = "",
    @ProtoNumber(3) val payload: ByteArray = ByteArray(0),
    @ProtoNumber(4) val contentType: String = "",
    @ProtoNumber(5) val sequence: Long = 0,
    @ProtoNumber(6) val sentAtMillis: Long = 0,
    @ProtoNumber(7) val confirm: Boolean = false,
    @ProtoNumber(8) val traceId: String = "",
    @ProtoNumber(9) val spanId: String = "",
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal class Ack(
    @ProtoNumber(1) val id: String = "",
    /** True if a handler finished, false if the message was only passed to a subscriber. */
    @ProtoNumber(2) val processed: Boolean = false,
    @ProtoNumber(3) val error: String = "",
)

/** Sends and receives messages on named channels. Get it with [messaging]. */
public class Messaging internal constructor(private val relay: Relay) {
    private class Pending(
        val envelope: Envelope,
        val delivery: Delivery,
        val priority: Priority,
        val result: CompletableDeferred<Boolean> = CompletableDeferred(),
    )

    private class Outbox {
        val queue = MutableStateFlow<List<Pending>>(emptyList())
        var sequence = 0L
        var worker: kotlinx.coroutines.Job? = null
    }

    private class Subscriber(val channel: String, val processes: Boolean, val permission: Permission?, val deliver: suspend (Message<ByteArray>) -> Unit)

    private val lock = Mutex()
    private val outboxes = HashMap<DeviceId, Outbox>()
    private val subscribers = MutableStateFlow<List<Subscriber>>(emptyList())

    // Per sender: message ID to the outcome, which may still be pending.
    private val seenLock = Mutex()
    private val seen = HashMap<DeviceId, LinkedHashMap<String, Deferred<Ack>>>()

    init {
        relay.serve(SERVICE, SEND, ::receive)
    }

    /**
     * Sends [payload] and waits until the other device confirms it, except with
     * [Delivery.BestEffort]. Messages from one device arrive in order within a
     * priority. While the device is away, the message waits in memory until
     * [expiresIn] has passed. Use [enqueueBytes] for one that must outlast the app.
     */
    public suspend fun sendBytes(
        device: DeviceId,
        channel: String,
        payload: ByteArray,
        delivery: Delivery = Delivery.AtLeastOnce,
        priority: Priority = Priority.Normal,
        expiresIn: Duration = 30.seconds,
        contentType: String = "application/octet-stream",
    ): Receipt = transmit(newId(), Clock.System.now().toEpochMilliseconds(), device, channel, payload, delivery, priority, expiresIn, contentType)

    internal suspend fun transmit(
        id: String, sentAt: Long, device: DeviceId, channel: String, payload: ByteArray,
        delivery: Delivery, priority: Priority, expiresIn: Duration, contentType: String,
    ): Receipt {
        check(channel, payload)
        val start = TimeSource.Monotonic.markNow()
        val trace = TraceContext.create()
        return relay.diagnostics.span("message.send", device, trace) { attrs ->
            attrs["bytes"] = payload.size.toString()
            if (delivery == Delivery.BestEffort && relay.devices.value.none { it.id == device && it.path != null }) {
                throw RelayException(RelayError.DeviceOffline)
            }
            val (box, p) = lock.withLock {
                val box = outboxes.getOrPut(device, ::Outbox)
                val p = Pending(
                    Envelope(
                        id, channel, payload, contentType, ++box.sequence,
                        sentAt, delivery != Delivery.BestEffort, trace.traceId, trace.spanId,
                    ),
                    delivery, priority,
                )
                box.queue.update { it + p }
                if (box.worker?.isActive != true) box.worker = relay.scope.launch { drain(device, box) }
                box to p
            }
            try {
                val processed = withTimeoutOrNull(expiresIn) { p.result.await() } ?: throw RelayException(RelayError.Expired)
                Receipt(p.envelope.id, processed, start.elapsedNow())
            } finally {
                box.queue.update { it - p }
            }
        }
    }

    public suspend inline fun <reified T> send(
        device: DeviceId,
        channel: String,
        payload: T,
        delivery: Delivery = Delivery.AtLeastOnce,
        priority: Priority = Priority.Normal,
        expiresIn: Duration = 30.seconds,
    ): Receipt = sendBytes(
        device, channel, RelayJson.encodeToString(serializer<T>(), payload).encodeToByteArray(), delivery, priority, expiresIn, "application/json",
    )

    private val outgoing = Queue(relay, this)

    /** Messages from [enqueueBytes] that haven't been confirmed yet, oldest first. */
    public val queued: StateFlow<List<QueuedMessage>> get() = outgoing.waiting

    /**
     * Queued messages that were given up, and why: they expired, the device was
     * removed, or its handler refused them. New collectors get the last few again.
     */
    public val undelivered: SharedFlow<Undelivered> get() = outgoing.undelivered

    /**
     * Saves a message and returns its ID at once. It's sent when the device can
     * be reached, also after this app restarts, until [expiresIn] has passed.
     *
     * Messages arrive in the order queued for each device and channel. While
     * nobody there listens to the channel, they wait. One may arrive twice if
     * the receiving app restarts at the wrong moment, so handlers should cope.
     * The message is kept in [Relay.store].
     */
    public suspend fun enqueueBytes(
        device: DeviceId,
        channel: String,
        payload: ByteArray,
        expiresIn: Duration = 7.days,
        contentType: String = "application/octet-stream",
    ): String {
        check(channel, payload)
        require(expiresIn.isPositive()) { "already expired" }
        val now = Clock.System.now().toEpochMilliseconds()
        val until = if (expiresIn.inWholeMilliseconds > Long.MAX_VALUE - now) Long.MAX_VALUE else now + expiresIn.inWholeMilliseconds
        return newId().also { outgoing.add(QueuedMessage(it, device, channel, payload.size, now, until), payload, contentType) }
    }

    public suspend inline fun <reified T> enqueue(device: DeviceId, channel: String, payload: T, expiresIn: Duration = 7.days): String =
        enqueueBytes(device, channel, RelayJson.encodeToString(serializer<T>(), payload).encodeToByteArray(), expiresIn, "application/json")

    /** Forgets a queued message. It may already have arrived. */
    public suspend fun cancelQueued(id: String): Unit = outgoing.remove(id)

    private fun newId() = secureRandomBytes(12).let(ids::encode)

    private fun check(channel: String, payload: ByteArray) {
        require(channel.isNotEmpty() && channel.length <= 200) { "invalid channel" }
        require(payload.size <= MAX_PAYLOAD) { "messages are limited to $MAX_PAYLOAD bytes; use a transfer or a stream" }
    }

    /** Sends to every paired device at once, and returns each outcome. */
    public suspend inline fun <reified T> broadcast(channel: String, payload: T, expiresIn: Duration = 30.seconds): Map<DeviceId, Result<Receipt>> {
        val bytes = RelayJson.encodeToString(serializer<T>(), payload).encodeToByteArray()
        return broadcastBytes(channel, bytes, expiresIn, "application/json")
    }

    public suspend fun broadcastBytes(channel: String, payload: ByteArray, expiresIn: Duration, contentType: String): Map<DeviceId, Result<Receipt>> =
        coroutineScope {
            val out = MutableStateFlow<Map<DeviceId, Result<Receipt>>>(emptyMap())
            relay.devices.value.map { d ->
                launch {
                    val r = try {
                        Result.success(sendBytes(d.id, channel, payload, expiresIn = expiresIn, contentType = contentType))
                    } catch (e: RelayException) {
                        Result.failure(e)
                    }
                    out.update { it + (d.id to r) }
                }
            }.forEach { it.join() }
            out.value
        }

    private suspend fun drain(device: DeviceId, box: Outbox) {
        var failures = 0
        while (true) {
            box.queue.first { it.isNotEmpty() }
            try {
                relay.openStream(device, SERVICE).use { s -> pump(s, box) { failures = 0 } }
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
            } catch (e: RelayException) {
                when (e.error) {
                    // Waiting won't help with these.
                    RelayError.NotPaired, RelayError.PermissionDenied, RelayError.ServiceUnavailable, RelayError.ProtocolIncompatible ->
                        box.queue.value.forEach { it.result.completeExceptionally(e) }
                    else -> box.queue.value.filter { it.delivery == Delivery.BestEffort }.forEach { it.result.completeExceptionally(e) }
                }
            }
            box.queue.update { q -> q.filterNot { it.result.isCompleted } }
            delay((100.milliseconds * (1 shl minOf(failures++, 6))).coerceAtMost(5.seconds))
        }
    }

    /** Sends from the queue over one stream until it breaks. */
    private suspend fun pump(s: RelayStream, box: Outbox, progress: () -> Unit) = coroutineScope {
        val sent = MutableStateFlow<Map<String, Pending>>(emptyMap())
        try {
            launch {
                while (true) {
                    val f = s.readFrame(4096) ?: throw RelayException(RelayError.ConnectionLost)
                    if (f.type == FrameType.ERROR) throw Wire.decode<com.tamrakar.relay.protocol.WireError>(f.body).toException()
                    if (f.type != FrameType.ACK) continue
                    progress()
                    val ack = Wire.decode<Ack>(f.body)
                    val p = sent.value[ack.id] ?: continue
                    sent.update { it - ack.id }
                    if (ack.error.isEmpty()) p.result.complete(ack.processed)
                    else p.result.completeExceptionally(com.tamrakar.relay.protocol.WireError(ack.error).toException())
                    box.queue.update { it - p }
                }
            }
            while (true) {
                // A bounded window, so a slow receiver slows the sender.
                sent.first { it.size < WINDOW }
                val p = box.queue.map { q ->
                    val waiting = q.filter { it.envelope.id !in sent.value && !it.result.isCompleted }
                    waiting.firstOrNull { it.priority == Priority.High } ?: waiting.firstOrNull()
                }.first { it != null }!!
                if (p.envelope.confirm) sent.update { it + (p.envelope.id to p) }
                s.send(FrameType.EVENT, p.envelope)
                if (!p.envelope.confirm) {
                    p.result.complete(false)
                    box.queue.update { it - p }
                }
            }
            @Suppress("UNREACHABLE_CODE")
            Unit
        } finally {
            // These may have arrived, so they can't be sent again.
            sent.value.values.filter { it.delivery == Delivery.AtMostOnce }.forEach {
                it.result.completeExceptionally(RelayException(RelayError.ConnectionLost, "delivery is unknown"))
            }
        }
    }

    // Receiving

    /**
     * Runs [handler] for each message on [channel], one at a time per sender.
     * The sender's receipt says processed once it returns. If it throws, the
     * sender gets [RelayError.HandlerFailed]. With a [permission], the sender
     * needs that as well as [SEND].
     */
    public fun onBytes(channel: String, permission: Permission? = null, handler: suspend (Message<ByteArray>) -> Unit): Registration =
        add(Subscriber(channel, true, permission, handler))

    public inline fun <reified T> on(channel: String, permission: Permission? = null, noinline handler: suspend (Message<T>) -> Unit): Registration {
        val s = serializer<T>()
        return onBytes(channel, permission) { m -> handler(m.map { decodeJson(s, it) }) }
    }

    /**
     * Messages on [channel] while the flow is collected. A slow collector slows
     * the sender. Messages that aren't a [T] are refused.
     */
    public inline fun <reified T> subscribe(channel: String): Flow<Message<T>> {
        val s = serializer<T>()
        return subscribeWith(channel) { m -> m.map { decodeJson(s, it) } }
    }

    public fun subscribeBytes(channel: String): Flow<Message<ByteArray>> = subscribeWith(channel) { it }

    @PublishedApi
    internal fun <T> subscribeWith(channel: String, convert: (Message<ByteArray>) -> Message<T>): Flow<Message<T>> = channelFlow {
        val r = add(Subscriber(channel, false, null) { send(convert(it)) })
        try {
            awaitCancellation()
        } finally {
            r.cancel()
        }
    }.buffer(16)

    private fun add(s: Subscriber): Registration {
        subscribers.update { it + s }
        return Registration { subscribers.update { it - s } }
    }

    private suspend fun receive(incoming: IncomingStream) {
        val from = incoming.device
        while (true) {
            val f = incoming.stream.readFrame() ?: return
            if (f.type != FrameType.EVENT) continue
            val e = Wire.decode<Envelope>(f.body)
            if (e.id.isEmpty() || e.id.length > 64 || e.channel.length > 200) throw RelayException(RelayError.MalformedData)
            val ack = handleOnce(from, e)
            if (e.confirm) incoming.stream.send(FrameType.ACK, ack)
        }
    }

    /**
     * Handles a message, or waits for the outcome if it's a repeat. Handlers
     * run in Relay's scope: losing the link must not stop one halfway, since
     * the message would then be handled again.
     */
    private suspend fun handleOnce(from: DeviceId, e: Envelope): Ack {
        val outcome = seenLock.withLock {
            val ids = seen.getOrPut(from) { LinkedHashMap() }
            ids.getOrPut(e.id) {
                if (ids.size >= REMEMBERED) ids.remove(ids.keys.first())
                relay.scope.async { dispatch(from, e) }
            }
        }
        val ack = outcome.await()
        // A failed message may be sent again.
        if (ack.error.isNotEmpty()) seenLock.withLock { seen[from]?.let { if (it[e.id] === outcome) it.remove(e.id) } }
        return ack
    }

    private suspend fun dispatch(from: DeviceId, e: Envelope): Ack {
        val listening = subscribers.value.filter { it.channel == e.channel }
        if (listening.isEmpty()) return Ack(e.id, error = RelayError.ServiceUnavailable.name)
        val granted = relay.devices.value.firstOrNull { it.id == from }?.permissions.orEmpty()
        val targets = listening.filter { it.permission == null || it.permission in granted }
        if (targets.isEmpty()) return Ack(e.id, error = RelayError.PermissionDenied.name)
        val trace = TraceContext(e.traceId.take(64), e.spanId.take(64)).child()
        val m = Message(e.id, from, e.channel, e.payload, e.sentAtMillis, trace)
        try {
            relay.diagnostics.span("message.handle", from, trace) { attrs ->
                attrs["bytes"] = e.payload.size.toString()
                targets.forEach { it.deliver(m) }
            }
        } catch (x: CancellationException) {
            currentCoroutineContext().ensureActive() // else a collector stopped just now
            return Ack(e.id, error = RelayError.ServiceUnavailable.name)
        } catch (x: Exception) {
            val error = (x as? RelayException)?.error?.takeIf { it == RelayError.MalformedData } ?: RelayError.HandlerFailed
            return Ack(e.id, error = error.name)
        }
        return Ack(e.id, targets.all { it.processes })
    }

    public companion object {
        /** Lets a device send messages here. */
        public val SEND: Permission = Permission("messages.send")
        public const val MAX_PAYLOAD: Int = 1_000_000
        private const val SERVICE = "relay.messaging"
        private const val WINDOW = 64
        private const val REMEMBERED = 4096
        private val ids = Base64.UrlSafe
        internal fun of(relay: Relay) = relay.extension(SERVICE, ::Messaging)
    }
}

@PublishedApi
internal inline fun <A, B> Message<A>.map(block: (A) -> B): Message<B> = Message(id, from, channel, block(payload), sentAtMillis, trace)

/** Messaging on this instance. The first use makes it available to paired devices. */
public val Relay.messaging: Messaging get() = Messaging.of(this)

/** Shorthand for [Messaging.send]. */
public suspend inline fun <reified T> Relay.send(device: DeviceId, channel: String, payload: T): Receipt = messaging.send(device, channel, payload)

/** Shorthand for [Messaging.subscribe]. */
public inline fun <reified T> Relay.subscribe(channel: String): Flow<Message<T>> = messaging.subscribe(channel)
