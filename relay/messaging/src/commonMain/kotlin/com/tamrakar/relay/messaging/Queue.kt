package com.tamrakar.relay.messaging

import com.tamrakar.relay.DeviceId
import com.tamrakar.relay.Relay
import com.tamrakar.relay.RelayError
import com.tamrakar.relay.RelayException
import com.tamrakar.relay.protocol.Wire
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** A saved message that is waiting to be delivered. */
public data class QueuedMessage(
    val id: String,
    val device: DeviceId,
    val channel: String,
    val size: Int,
    val queuedAtMillis: Long,
    val expiresAtMillis: Long,
)

public data class Undelivered(val message: QueuedMessage, val error: RelayError)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
private class SavedMessage(
    @ProtoNumber(1) val id: String = "",
    @ProtoNumber(2) val device: String = "",
    @ProtoNumber(3) val channel: String = "",
    @ProtoNumber(4) val size: Int = 0,
    @ProtoNumber(5) val queuedAtMillis: Long = 0,
    @ProtoNumber(6) val expiresAtMillis: Long = 0,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
private class SavedList(@ProtoNumber(1) val messages: List<SavedMessage> = emptyList())

@OptIn(ExperimentalSerializationApi::class)
@Serializable
private class SavedPayload(@ProtoNumber(1) val bytes: ByteArray = ByteArray(0), @ProtoNumber(2) val contentType: String = "")

/** Messages that outlast the app. A list says what waits; each payload is saved by itself. */
internal class Queue(private val relay: Relay, private val messaging: Messaging) {
    private val lock = Mutex()
    private var loaded = false
    private val _waiting = MutableStateFlow<List<QueuedMessage>>(emptyList())
    private val _undelivered = MutableSharedFlow<Undelivered>(replay = 32)
    val waiting: StateFlow<List<QueuedMessage>> = _waiting.asStateFlow()
    val undelivered: SharedFlow<Undelivered> = _undelivered.asSharedFlow()

    init {
        relay.whileRunning(::run)
    }

    private suspend fun load() {
        if (loaded) return
        _waiting.value = relay.store.get(LIST)?.let { Wire.decode<SavedList>(it) }?.messages.orEmpty()
            .map { QueuedMessage(it.id, DeviceId(it.device), it.channel, it.size, it.queuedAtMillis, it.expiresAtMillis) }
        loaded = true
    }

    private suspend fun save(list: List<QueuedMessage>) =
        relay.store.put(LIST, Wire.encode(SavedList(list.map { SavedMessage(it.id, it.device.value, it.channel, it.size, it.queuedAtMillis, it.expiresAtMillis) })))

    suspend fun add(m: QueuedMessage, payload: ByteArray, contentType: String) {
        relay.scope // fails unless running
        if (relay.devices.value.none { it.id == m.device }) throw RelayException(RelayError.NotPaired)
        lock.withLock {
            load()
            val now = _waiting.value
            if (now.size >= MAX_MESSAGES || now.sumOf { it.size.toLong() } + m.size > MAX_BYTES) {
                throw RelayException(RelayError.InsufficientStorage, "too many messages are waiting")
            }
            withContext(NonCancellable) {
                // The list goes first both here and when loading: an entry
                // without its payload is dropped, but a payload that isn't
                // listed would stay forever.
                save(now + m)
                relay.store.put(PAYLOAD + m.id, Wire.encode(SavedPayload(payload, contentType)))
                _waiting.value = now + m
            }
        }
    }

    suspend fun remove(id: String) = lock.withLock {
        load()
        if (_waiting.value.none { it.id == id }) return@withLock
        withContext(NonCancellable) {
            relay.store.remove(PAYLOAD + id)
            _waiting.value = _waiting.value.filterNot { it.id == id }
            save(_waiting.value)
        }
    }

    /** One worker for each device and channel, so that one that nobody listens to holds up no other. */
    private suspend fun run(): Unit = coroutineScope {
        lock.withLock { load() }
        val lanes = HashSet<Pair<DeviceId, String>>()
        waiting.collect { all -> for (m in all) if (lanes.add(m.device to m.channel)) launch { work(m.device, m.channel) } }
    }

    private suspend fun work(device: DeviceId, channel: String) {
        var refusals = 0
        while (true) {
            val m = waiting.map { l -> l.firstOrNull { it.device == device && it.channel == channel } }.first { it != null }!!
            val payload = relay.store.get(PAYLOAD + m.id)?.let { Wire.decode<SavedPayload>(it) }
            if (payload == null) {
                remove(m.id) // never fully saved, or cancelled just now
                continue
            }
            val left = (m.expiresAtMillis - Clock.System.now().toEpochMilliseconds()).milliseconds
            val error = if (!left.isPositive()) RelayError.Expired else try {
                messaging.transmit(m.id, m.queuedAtMillis, device, channel, payload.bytes, Delivery.AtLeastOnce, Priority.Normal, left, payload.contentType)
                null
            } catch (e: RelayException) {
                e.error
            }
            if (error != null && error !in FINAL) {
                // Nobody listens yet, or something passing went wrong.
                val wait = (1.seconds * (1 shl minOf(refusals++, 9))).coerceAtMost(5.minutes)
                // A device that comes back may have started listening.
                withTimeoutOrNull(minOf(wait, left)) {
                    relay.devices.first { l -> l.none { it.id == device && it.path != null } }
                    relay.devices.first { l -> l.any { it.id == device && it.path != null } }
                    delay(500.milliseconds)
                }
                continue
            }
            refusals = 0
            val known = waiting.value.any { it.id == m.id }
            remove(m.id)
            if (error != null && known) _undelivered.emit(Undelivered(m, error))
        }
    }

    private companion object {
        const val LIST = "outbox"
        const val PAYLOAD = "outbox-"
        const val MAX_MESSAGES = 1000
        const val MAX_BYTES = 64L * 1024 * 1024
        val FINAL = setOf(
            RelayError.Expired, RelayError.NotPaired, RelayError.PermissionDenied, RelayError.HandlerFailed,
            RelayError.MalformedData, RelayError.ProtocolIncompatible,
        )
    }
}
