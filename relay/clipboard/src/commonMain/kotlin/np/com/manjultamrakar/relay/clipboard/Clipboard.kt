package np.com.manjultamrakar.relay.clipboard

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber
import np.com.manjultamrakar.relay.Device
import np.com.manjultamrakar.relay.DeviceId
import np.com.manjultamrakar.relay.Permission
import np.com.manjultamrakar.relay.Registration
import np.com.manjultamrakar.relay.Relay
import np.com.manjultamrakar.relay.RelayError
import np.com.manjultamrakar.relay.RelayException
import np.com.manjultamrakar.relay.protocol.Wire
import np.com.manjultamrakar.relay.secureRandomBytes
import np.com.manjultamrakar.relay.streaming.DataStream
import np.com.manjultamrakar.relay.streaming.StreamOptions
import np.com.manjultamrakar.relay.streaming.byteStream
import np.com.manjultamrakar.relay.streaming.onByteStream
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal class ClipHeader(
    @ProtoNumber(1) val id: String = "",
    @ProtoNumber(2) val origin: String = "",
    @ProtoNumber(3) val sequence: Long = 0,
    @ProtoNumber(4) val copiedAtMillis: Long = 0,
    @ProtoNumber(5) val expiresInMillis: Long = 0,
    @ProtoNumber(6) val textSize: Int = 0,
    @ProtoNumber(7) val htmlSize: Int = 0,
    @ProtoNumber(8) val imageSize: Int = 0,
    @ProtoNumber(9) val imageType: String = "",
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal class PinnedClip(@ProtoNumber(1) val header: ClipHeader = ClipHeader(), @ProtoNumber(2) val body: ByteArray = ByteArray(0))

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal class PinnedClips(@ProtoNumber(1) val clips: List<PinnedClip> = emptyList())

public class Clipboard internal constructor(private val relay: Relay) {
    private val lock = Mutex()
    private var loaded = false
    private var highest = 0L
    private var latest: Pair<Long, String>? = null
    private var system: SystemClipboard? = null
    private var written: Set<String> = emptySet()
    private var writes = 0
    private val seen = ArrayDeque<String>()
    private val _history = MutableStateFlow<List<Clip>>(emptyList())
    private val _private = MutableStateFlow(false)

    /** Recent and pinned clips, newest first. */
    public val history: StateFlow<List<Clip>> = _history.asStateFlow()

    /** While true, copied content is not recorded or sent automatically. */
    public val privateMode: StateFlow<Boolean> = _private.asStateFlow()

    /** How long new clips are kept unless pinned. */
    public var expiresIn: Duration = 1.hours
        set(value) {
            require(value.isPositive() && value.isFinite()) { "invalid expiry" }
            field = value
        }

    init {
        relay.onByteStream(SERVICE, SEND, StreamOptions(buffer = 4)) { receive() }
    }

    public fun setPrivateMode(on: Boolean) {
        _private.value = on
    }

    /** Adds something to the history, as if it had been copied here. It isn't sent. */
    public suspend fun add(content: ClipContent): Clip = lock.withLock { record(content) }

    private suspend fun record(content: ClipContent): Clip {
        load()
        require(content.size() <= MAX_SIZE) { "clips are limited to $MAX_SIZE bytes" }
        val me = relay.deviceId ?: throw RelayException(RelayError.NotRunning)
        val now = now()
        val clip = Clip(secureRandomBytes(12).toHexString(), me, ++highest, now, now + expiresIn.inWholeMilliseconds, content, false)
        latest = clip.order
        insert(clip)
        return clip
    }

    /** Returns once [clip] has arrived. */
    public suspend fun send(device: DeviceId, clip: Clip) {
        relay.diagnostics.span("clipboard.send", device) { attrs ->
            val (header, body) = encode(clip)
            attrs["bytes"] = body.size.toString()
            relay.byteStream(device, SERVICE) {
                send(Wire.encode(header))
                var at = 0
                while (at < body.size) {
                    val n = minOf(CHUNK, body.size - at)
                    send(body.copyOfRange(at, at + n))
                    at += n
                }
                finishAndWait()
            }
        }
    }

    /** Syncs [clipboard] with other devices until cancelled. Sensitive clips are never sent. */
    public fun sync(clipboard: SystemClipboard, receive: Boolean = true, sendTo: (Device) -> Boolean = { true }): Registration {
        check(system == null) { "already in sync" }
        val scope = relay.scope
        if (receive) system = clipboard
        val job = scope.launch {
            clipboard.changes.collectLatest {
                val before = lock.withLock { writes }
                val content = clipboard.read() ?: return@collectLatest
                delay(clipboard.reportedWithin)
                if (content.sensitive || privateMode.value || content.size() > MAX_SIZE) return@collectLatest
                val clip = lock.withLock {
                    when {
                        content.key in written -> null
                        writes != before -> null
                        else -> record(content)
                    }
                } ?: return@collectLatest
                supervisorScope {
                    relay.devices.value.filter { it.path != null && sendTo(it) }.forEach { d ->
                        launch {
                            try {
                                send(d.id, clip)
                            } catch (_: RelayException) {
                            }
                        }
                    }
                }
            }
        }
        job.invokeOnCompletion { if (system === clipboard) system = null }
        return Registration {
            if (system === clipboard) system = null
            job.cancel()
        }
    }

    /** Puts a secret on [clipboard] without recording it or letting [sync] send it. */
    public suspend fun copySecret(clipboard: SystemClipboard, text: String): Unit = lock.withLock {
        val content = ClipContent(text, sensitive = true)
        written = written + content.key
        clipboard.write(content)
    }

    /** Keeps a clip until removed, even after a restart. */
    public suspend fun pin(id: String, pinned: Boolean = true): Unit = lock.withLock {
        load()
        val expires = if (pinned) null else now() + expiresIn.inWholeMilliseconds
        _history.update { l -> l.map { if (it.id == id && it.pinned != pinned) it.with(expires, pinned) else it } }
        savePinned()
        if (!pinned) forgetLater(expiresIn)
    }

    public suspend fun remove(id: String): Unit = lock.withLock {
        load()
        val old = _history.value.firstOrNull { it.id == id }
        _history.update { l -> l.filterNot { it.id == id } }
        if (old?.pinned == true) savePinned()
    }

    /** Removes everything that isn't pinned. */
    public suspend fun clear(): Unit = lock.withLock { _history.update { l -> l.filter { it.pinned } } }

    public suspend fun loadPinned(): Unit = lock.withLock { load() }

    private suspend fun load() {
        if (loaded) return
        val saved = relay.store.get(KEY_PINNED)?.let { Wire.decode<PinnedClips>(it).clips }.orEmpty().map { decode(it.header, it.body, pinned = true) }
        highest = maxOf(highest, saved.maxOfOrNull { it.sequence } ?: 0)
        _history.value = saved.sortedWith(NEWEST)
        loaded = true
    }

    private suspend fun savePinned() {
        val pinned = _history.value.filter { it.pinned }.map { c -> encode(c).let { PinnedClip(it.first, it.second) } }
        relay.store.put(KEY_PINNED, Wire.encode(PinnedClips(pinned)))
    }

    private fun insert(clip: Clip) {
        val same = _history.value.firstOrNull { it.content.key == clip.content.key }
        if (same?.pinned == true) return
        var bytes = 0L
        var count = 0
        _history.value = (_history.value.filterNot { it === same } + clip).sortedWith(NEWEST).filter {
            if (it.pinned) return@filter true
            bytes += it.content.size()
            ++count <= MAX_HISTORY && bytes <= MAX_HISTORY_BYTES
        }
        clip.expiresAtMillis?.let { forgetLater((it - now()).milliseconds) }
    }

    private fun forgetLater(after: Duration) {
        relay.scope.launch {
            delay(after + 10.milliseconds)
            lock.withLock { _history.update { l -> l.filterNot { c -> c.expiresAtMillis?.let { it <= now() } == true } } }
        }
    }

    private suspend fun DataStream<ByteArray, ByteArray>.receive() {
        var header: ClipHeader? = null
        var body = ByteArray(0)
        var at = 0
        incoming.collect { part ->
            if (header == null) {
                val h = Wire.decode<ClipHeader>(part)
                val sizes = listOf(h.textSize, h.htmlSize, h.imageSize)
                if (sizes.any { it < -1 || it > MAX_SIZE } || sizes.sumOf { maxOf(it, 0) } > MAX_SIZE || h.id.length !in 1..64 ||
                    h.origin.length !in 1..128 || h.expiresInMillis <= 0 || h.sequence !in 1..MAX_SEQUENCE
                ) {
                    throw RelayException(RelayError.MalformedData)
                }
                header = h
                body = ByteArray(sizes.sumOf { maxOf(it, 0) })
            } else {
                if (part.size > body.size - at) throw RelayException(RelayError.MalformedData)
                part.copyInto(body, at)
                at += part.size
            }
        }
        val h = header
        if (h == null || at != body.size) throw RelayException(RelayError.MalformedData)
        accept(decode(h, body, pinned = false))
    }

    private suspend fun accept(clip: Clip): Unit = lock.withLock {
        load()
        if (clip.id in seen || _history.value.any { it.id == clip.id }) return
        seen.addLast(clip.id)
        if (seen.size > 1000) seen.removeFirst()
        highest = maxOf(highest, clip.sequence)
        insert(clip)
        val newest = latest
        if (newest != null && compareValuesBy(clip.order, newest, { it.first }, { it.second }) <= 0) return
        latest = clip.order
        val target = system ?: return
        try {
            written = setOf(clip.content.key)
            writes++
            target.write(clip.content)
            target.read()?.let { if (it.resembles(clip.content)) written = written + it.key }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            relay.diagnostics.span("clipboard.write") { it["failed"] = "true" }
        }
    }

    private fun encode(c: Clip): Pair<ClipHeader, ByteArray> {
        val text = c.content.text?.encodeToByteArray()
        val html = c.content.html?.encodeToByteArray()
        val image = c.content.image
        val left = c.expiresAtMillis?.let { (it - now()).coerceAtLeast(1) } ?: expiresIn.inWholeMilliseconds
        val header = ClipHeader(
            c.id, c.origin.value, c.sequence, c.copiedAtMillis, left, text?.size ?: -1, html?.size ?: -1, image?.size ?: -1, c.content.imageType,
        )
        return header to listOfNotNull(text, html, image).fold(ByteArray(0)) { a, b -> a + b }
    }

    private fun decode(h: ClipHeader, body: ByteArray, pinned: Boolean): Clip {
        var at = 0
        fun part(size: Int): ByteArray? = if (size < 0) null else body.copyOfRange(at, at + size).also { at += size }
        return try {
            Clip(
                h.id, DeviceId(h.origin), h.sequence, h.copiedAtMillis,
                if (pinned) null else now() + minOf(h.expiresInMillis, expiresIn.inWholeMilliseconds),
                ClipContent(part(h.textSize)?.decodeToString(), part(h.htmlSize)?.decodeToString(), part(h.imageSize), h.imageType),
                pinned,
            )
        } catch (e: IllegalArgumentException) {
            throw RelayException(RelayError.MalformedData, cause = e)
        }
    }

    public companion object {
        /** Lets a device send clips here. */
        public val SEND: Permission = Permission("clipboard.send")
        public const val MAX_SIZE: Int = 16 shl 20
        private const val SERVICE = "relay.clipboard"
        private const val KEY_PINNED = "clipboard-pinned"
        private const val CHUNK = 256 * 1024
        private const val MAX_HISTORY = 100
        private const val MAX_HISTORY_BYTES = 64L shl 20
        private const val MAX_SEQUENCE = 1L shl 52
        private val NEWEST = compareByDescending<Clip> { it.sequence }.thenByDescending { it.origin.value }
        private val Clip.order get() = sequence to origin.value
        private fun now() = Clock.System.now().toEpochMilliseconds()
        private fun ClipContent.size(): Int = (text?.encodeToByteArray()?.size ?: 0) + (html?.encodeToByteArray()?.size ?: 0) + (image?.size ?: 0)

        private fun ClipContent.resembles(other: ClipContent): Boolean {
            val a = text ?: return true
            val b = other.text ?: return true
            return a.filter { it.isLetterOrDigit() } == b.filter { it.isLetterOrDigit() }
        }

        internal fun of(relay: Relay) = relay.extension(SERVICE, ::Clipboard)
    }
}

/** First use lets paired devices send clips here. */
public val Relay.clipboard: Clipboard get() = Clipboard.of(this)
