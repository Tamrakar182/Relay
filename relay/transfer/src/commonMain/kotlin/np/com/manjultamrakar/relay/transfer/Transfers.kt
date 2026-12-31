package np.com.manjultamrakar.relay.transfer

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber
import np.com.manjultamrakar.relay.ConnectionState
import np.com.manjultamrakar.relay.DeviceId
import np.com.manjultamrakar.relay.IncomingStream
import np.com.manjultamrakar.relay.Permission
import np.com.manjultamrakar.relay.Relay
import np.com.manjultamrakar.relay.RelayError
import np.com.manjultamrakar.relay.RelayException
import np.com.manjultamrakar.relay.TraceContext
import np.com.manjultamrakar.relay.protocol.FrameType
import np.com.manjultamrakar.relay.protocol.Wire
import np.com.manjultamrakar.relay.protocol.WireError
import np.com.manjultamrakar.relay.protocol.expect
import np.com.manjultamrakar.relay.protocol.readFrame
import np.com.manjultamrakar.relay.protocol.send
import np.com.manjultamrakar.relay.protocol.writeFrame
import np.com.manjultamrakar.relay.secureRandomBytes
import np.com.manjultamrakar.relay.sha256
import np.com.manjultamrakar.relay.transport.RelayStream
import np.com.manjultamrakar.relay.transport.StreamPriority
import np.com.manjultamrakar.relay.transport.use
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** Something to send. It must give the same bytes each time it's opened. */
public interface FileSource {
    /** Path to recreate on the other side, with `/` between folders. */
    public val path: String
    public val size: Long
    public val mimeType: String?

    /** Changes when the content does; 0 if unknown. */
    public val modifiedMillis: Long
    public suspend fun open(offset: Long): Reader

    public interface Reader : AutoCloseable {
        /** Returns the number of bytes read, or -1 at the end. */
        public suspend fun read(into: ByteArray, offset: Int, length: Int): Int
    }
}

public interface FileDestination {
    /** Bytes available, or null if unknown. */
    public suspend fun freeSpace(): Long?

    /** Opens or creates the unfinished copy for [key]. [path] is already safe. */
    public suspend fun open(key: String, path: String, size: Long): PartialFile

    public interface PartialFile : AutoCloseable {
        public val length: Long
        public suspend fun write(position: Long, from: ByteArray, offset: Int, length: Int)

        /** Makes everything written survive a crash. */
        public suspend fun flush()

        /** Makes the file visible under an unused name and returns its location. */
        public suspend fun commit(): String
        public suspend fun discard()
    }
}

public data class OfferedFile(val path: String, val size: Long, val mimeType: String?)

/** Files another device wants to send. */
public data class Offer(val transferId: String, val from: DeviceId, val files: List<OfferedFile>) {
    public val totalBytes: Long get() = files.sumOf { it.size }
}

public data class TransferStatus(
    val phase: Phase,
    val bytesDone: Long = 0,
    val bytesTotal: Long = 0,
    val filesDone: Int = 0,
    /** Recent speed, or 0 when nothing is moving. */
    val bytesPerSecond: Long = 0,
    /** Why it waits or failed. */
    val error: RelayError? = null,
) {
    public enum class Phase {
        /** Waiting for approval or for the device to be reachable. */
        Waiting,
        Active,
        Paused,
        Completed,
        Failed,
        Cancelled,
        ;

        public val isFinal: Boolean get() = this == Completed || this == Failed || this == Cancelled
    }

    public val remaining: Duration?
        get() = if (bytesPerSecond > 0) ((bytesTotal - bytesDone).toDouble() / bytesPerSecond).seconds else null
}

public class Transfer internal constructor(
    /** Pass it to [Transfers.send] with the same files to continue after a restart. */
    public val id: String,
    public val device: DeviceId,
    public val outgoing: Boolean,
    public val files: List<OfferedFile>,
) {
    internal val mutable = MutableStateFlow(TransferStatus(TransferStatus.Phase.Waiting, bytesTotal = files.sumOf { it.size }))
    internal val paused = MutableStateFlow(false)
    internal val locations = MutableStateFlow<List<String>>(emptyList())
    internal var job: Job? = null
    internal var onCancel: () -> Unit = {}

    internal val refused = MutableStateFlow(false)
    public val status: StateFlow<TransferStatus> = mutable.asStateFlow()

    /** Where finished incoming files are. */
    public val savedTo: StateFlow<List<String>> = locations.asStateFlow()

    /** Pauses an outgoing transfer until [resume]. */
    public fun pause() {
        check(outgoing) { "only the sender can pause" }
        paused.value = true
    }

    public fun resume() {
        paused.value = false
    }

    public fun cancel(): Unit = onCancel()

    /** Waits for the end. Throws if the transfer didn't complete. */
    public suspend fun await() {
        val s = status.first { it.phase.isFinal }
        when (s.phase) {
            TransferStatus.Phase.Completed -> Unit
            TransferStatus.Phase.Cancelled -> throw RelayException(RelayError.TransferCancelled)
            else -> throw RelayException(s.error ?: RelayError.Internal)
        }
    }

    internal val sent = SentChunks()

    private val started = TimeSource.Monotonic
    private var windowStart = started.markNow()
    private var windowBytes = 0L

    internal fun moved(bytes: Int) {
        windowBytes += bytes
        val t = windowStart.elapsedNow()
        val rate = if (t >= 500.milliseconds) {
            val now = (windowBytes / t.inWholeMicroseconds.toDouble() * 1e6).toLong()
            windowBytes = 0
            windowStart = started.markNow()
            now
        } else {
            null
        }
        mutable.update {
            if (it.phase.isFinal) it else it.copy(
                phase = TransferStatus.Phase.Active, error = null, bytesDone = it.bytesDone + bytes,
                bytesPerSecond = when {
                    rate == null -> it.bytesPerSecond
                    it.bytesPerSecond == 0L -> rate
                    else -> (it.bytesPerSecond * 3 + rate) / 4
                },
            )
        }
    }

    internal fun startAt(bytes: Long, files: Int) {
        windowBytes = 0
        windowStart = started.markNow()
        mutable.update { if (it.phase.isFinal) it else it.copy(phase = TransferStatus.Phase.Active, bytesDone = bytes, filesDone = files, bytesPerSecond = 0, error = null) }
    }
}

internal class SentChunks {
    private var file = -1
    private val chains = ArrayList<ByteArray>()

    fun chainAfter(file: Int, chunks: Long): ByteArray? = if (file == this.file) chains.getOrNull(chunks.toInt()) else null

    fun startAt(file: Int, chunks: Long) {
        if (file == this.file && chunks < chains.size) {
            chains.subList(chunks.toInt() + 1, chains.size).clear()
        } else {
            check(chunks == 0L) { "unknown start" }
            this.file = file
            chains.clear()
            chains += ByteArray(HASH_BYTES)
        }
    }

    fun add(chain: ByteArray) {
        chains += chain
    }

    private companion object {
        const val HASH_BYTES = 32
    }
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class ManifestFile(
    @ProtoNumber(1) val path: String = "",
    @ProtoNumber(2) val size: Long = 0,
    @ProtoNumber(3) val mimeType: String = "",
    @ProtoNumber(4) val modifiedMillis: Long = 0,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class Manifest(
    @ProtoNumber(1) val transferId: String = "",
    @ProtoNumber(2) val files: List<ManifestFile> = emptyList(),
    @ProtoNumber(3) val chunkSize: Int = 0,
    @ProtoNumber(4) val createdAtMillis: Long = 0,
) {
    fun chunks(file: Int): Long = (files[file].size + chunkSize - 1) / chunkSize
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class Accept(@ProtoNumber(1) val filesDone: Int = 0, @ProtoNumber(2) val chunksDone: Long = 0)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal class FileStart(
    @ProtoNumber(1) val index: Int = 0,
    @ProtoNumber(2) val firstChunk: Long = 0,
    @ProtoNumber(3) val chain: ByteArray = ByteArray(0),
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class Resume(@ProtoNumber(1) val firstChunk: Long = 0)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal class FileEnd(@ProtoNumber(1) val chain: ByteArray = ByteArray(0))

@Serializable
internal class Complete

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal class Checkpoint(
    @ProtoNumber(1) val manifest: Manifest = Manifest(),
    @ProtoNumber(2) val from: String = "",
    @ProtoNumber(3) val filesDone: Int = 0,
    @ProtoNumber(4) val chunksDone: Long = 0,
    @ProtoNumber(5) val chain: ByteArray = ByteArray(0),
    @ProtoNumber(6) val locations: List<String> = emptyList(),
)

public class Transfers internal constructor(private val relay: Relay) {
    private class Receiver(val destination: FileDestination, val decide: suspend (Offer) -> Boolean)

    private val receiver = MutableStateFlow<Receiver?>(null)
    private val _all = MutableStateFlow<List<Transfer>>(emptyList())
    private val receiving = MutableStateFlow<Map<String, Mutex>>(emptyMap())

    /** All transfers, oldest first. */
    public val all: StateFlow<List<Transfer>> = _all.asStateFlow()

    init {
        relay.serve(SERVICE, SEND, ::receive)
    }

    /** Removes finished transfers from [all]. */
    public fun clearFinished() {
        _all.update { l -> l.filterNot { it.status.value.phase.isFinal } }
    }

    /** Starts sending and returns at once. Waits while the device is unreachable. */
    public fun send(device: DeviceId, files: List<FileSource>, transferId: String? = null): Transfer =
        send(device, files, transferId, StreamPriority.Normal)

    /** With [StreamPriority.Low], the files only use what other streams to the device leave free. */
    public fun send(device: DeviceId, files: List<FileSource>, transferId: String? = null, priority: StreamPriority): Transfer {
        require(files.isNotEmpty()) { "nothing to send" }
        require(files.size <= MAX_FILES) { "at most $MAX_FILES files per transfer" }
        val id = transferId ?: secureRandomBytes(16).toHex()
        val manifest = Manifest(
            id, files.map { ManifestFile(it.path, it.size, it.mimeType.orEmpty(), it.modifiedMillis) }, CHUNK,
            Clock.System.now().toEpochMilliseconds(),
        )
        check(manifest)
        val t = Transfer(id, device, true, manifest.offered())
        val job = relay.scope.launch { deliver(t, manifest, files, priority) }
        t.job = job
        val scope = relay.scope
        t.onCancel = {
            if (!t.status.value.phase.isFinal) scope.launch {
                job.cancelAndJoin()
                t.mutable.update { it.copy(phase = TransferStatus.Phase.Cancelled, bytesPerSecond = 0) }
                val _ = runCatching { relay.openStream(device, SERVICE).use { it.send(FrameType.TRANSFER_REJECT, WireError(id)); it.finish(); it.readFrame() } }
            }
        }
        _all.update { it + t }
        return t
    }

    private suspend fun deliver(t: Transfer, manifest: Manifest, sources: List<FileSource>, priority: StreamPriority) {
        val trace = TraceContext.create()
        var failures = 0
        while (true) {
            if (t.paused.value) t.mutable.update { it.copy(phase = TransferStatus.Phase.Paused, bytesPerSecond = 0) }
            t.paused.first { !it }
            val before = t.status.value.bytesDone
            try {
                val done = relay.diagnostics.span("transfer.send", t.device, trace.child()) { attrs ->
                    attrs["files"] = manifest.files.size.toString()
                    attrs["bytes"] = t.status.value.bytesTotal.toString()
                    untilPaused(t) { relay.openStream(t.device, SERVICE, trace).use { it.setPriority(priority); sendOver(it, t, manifest, sources) } }
                }
                if (done) {
                    t.mutable.update { it.copy(phase = TransferStatus.Phase.Completed, bytesDone = it.bytesTotal, filesDone = sources.size, bytesPerSecond = 0, error = null) }
                    return
                }
                continue
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
            } catch (e: Exception) {
                val error = (e as? RelayException)?.error ?: RelayError.Internal
                if (error in FATAL || e !is RelayException) {
                    t.mutable.update { it.copy(phase = TransferStatus.Phase.Failed, bytesPerSecond = 0, error = error) }
                    return
                }
                t.mutable.update { it.copy(phase = TransferStatus.Phase.Waiting, bytesPerSecond = 0, error = error) }
            }
            if (t.status.value.bytesDone > before) failures = 0
            val wait = (200.milliseconds * (1 shl minOf(failures++, 7))).coerceAtMost(15.seconds)
            if (isConnected(t.device)) delay(wait) else withTimeoutOrNull(wait) { relay.devices.first { isConnected(t.device) } }
        }
    }

    private fun isConnected(id: DeviceId) = relay.devices.value.any { it.id == id && it.state == ConnectionState.Connected }

    private suspend fun untilPaused(t: Transfer, block: suspend () -> Unit): Boolean = coroutineScope {
        var finished = false
        val work = launch { block(); finished = true }
        val watch = launch { t.paused.first { it }; work.cancel() }
        work.join()
        watch.cancel()
        finished
    }

    private suspend fun sendOver(s: RelayStream, t: Transfer, manifest: Manifest, sources: List<FileSource>) {
        s.send(FrameType.TRANSFER_OFFER, manifest)
        val got = s.expect<Accept>(FrameType.TRANSFER_ACCEPT)
        if (got.filesDone !in 0..sources.size) throw RelayException(RelayError.MalformedData)
        t.startAt(manifest.files.take(got.filesDone).sumOf { it.size }, got.filesDone)
        val body = ByteArray(HASH + manifest.chunkSize)
        for (i in got.filesDone until sources.size) {
            val chunks = manifest.chunks(i)
            var first = if (i == got.filesDone) got.chunksDone else 0
            if (first !in 0..chunks) throw RelayException(RelayError.MalformedData)
            var chain = ByteArray(HASH)
            val unchanged = manifest.files[i].modifiedMillis != 0L && sources[i].modifiedMillis == manifest.files[i].modifiedMillis
            val remembered = if (first > 0 && unchanged) t.sent.chainAfter(i, first) else null
            var reader = sources[i].open(if (remembered != null) minOf(first * manifest.chunkSize, manifest.files[i].size) else 0)
            try {
                if (first > 0) {
                    if (remembered != null) {
                        chain = remembered
                    } else {
                        t.sent.startAt(i, 0)
                        for (c in 0 until first) chain = sha256(chain, readChunk(reader, manifest, i, c, body)).also(t.sent::add)
                    }
                    s.send(FrameType.TRANSFER_FILE, FileStart(i, first, chain))
                    val answer = s.expect<Resume>(FrameType.TRANSFER_RESUME).firstChunk
                    if (answer != first) {
                        first = 0
                        chain = ByteArray(HASH)
                        reader.close()
                        reader = sources[i].open(0)
                    }
                    t.mutable.update { it.copy(bytesDone = it.bytesDone + first * manifest.chunkSize) }
                } else {
                    s.send(FrameType.TRANSFER_FILE, FileStart(i))
                }
                t.sent.startAt(i, first)
                for (c in first until chunks) {
                    val hash = readChunk(reader, manifest, i, c, body)
                    chain = sha256(chain, hash)
                    t.sent.add(chain)
                    val n = manifest.chunkLength(i, c)
                    hash.copyInto(body)
                    s.writeFrame(FrameType.TRANSFER_CHUNK, if (n == manifest.chunkSize) body else body.copyOf(HASH + n))
                    t.moved(n)
                }
                if (reader.read(ByteArray(1), 0, 1) > 0) throw RelayException(RelayError.SourceChanged)
            } finally {
                reader.close()
            }
            s.send(FrameType.TRANSFER_FILE_END, FileEnd(chain))
            t.mutable.update { it.copy(filesDone = i + 1) }
        }
        s.finish()
        s.expect<Complete>(FrameType.TRANSFER_COMPLETE)
        withTimeoutOrNull(CLOSING_TIME) { endedCleanly(s) }
    }

    private suspend fun endedCleanly(s: RelayStream): Boolean = try {
        while (s.readFrame() != null) {}
        true
    } catch (_: RelayException) {
        false
    }

    private suspend fun readChunk(r: FileSource.Reader, m: Manifest, file: Int, c: Long, body: ByteArray): ByteArray {
        val n = m.chunkLength(file, c)
        var at = 0
        while (at < n) {
            val k = r.read(body, HASH + at, n - at)
            if (k < 0) throw RelayException(RelayError.SourceChanged)
            at += k
        }
        return sha256(body.copyOfRange(HASH, HASH + n))
    }

    /** Saves files to [destination] when [decide] returns true. Asked once per transfer. */
    public fun receiveInto(destination: FileDestination, decide: suspend (Offer) -> Boolean) {
        receiver.value = Receiver(destination, decide)
    }

    private suspend fun receive(incoming: IncomingStream) {
        val s = incoming.stream
        val first = s.readFrame() ?: return
        if (first.type == FrameType.TRANSFER_REJECT) {
            cancelIncoming(incoming.device, Wire.decode<WireError>(first.body).error)
            s.finish()
            return
        }
        if (first.type != FrameType.TRANSFER_OFFER) throw RelayException(RelayError.MalformedData)
        val manifest = Wire.decode<Manifest>(first.body)
        val key = "${incoming.device}/${manifest.transferId}"
        receiving.update { if (key in it) it else it + (key to Mutex()) }
        receiving.value.getValue(key).withLock {
            try {
                check(manifest)
                val to = receiver.value ?: throw RelayException(RelayError.ServiceUnavailable)
                relay.diagnostics.span("transfer.receive", incoming.device, incoming.trace) { attrs ->
                    attrs["files"] = manifest.files.size.toString()
                    receiveFrom(s, incoming.device, manifest, to)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val error = (e as? RelayException)?.error ?: RelayError.InsufficientStorage.takeIf { isOutOfSpace(e) } ?: RelayError.Internal
                if (error != RelayError.ConnectionLost) {
                    s.send(FrameType.ERROR, WireError(error.name))
                    s.finish()
                    while (s.readFrame() != null) {}
                }
                throw e
            }
        }
    }

    private suspend fun cancelIncoming(from: DeviceId, id: String) {
        val t = _all.value.lastOrNull { !it.outgoing && it.id == id && it.device == from }
        t?.job?.cancelAndJoin()
        forget(from, id)
        t?.mutable?.update { if (it.phase.isFinal) it else it.copy(phase = TransferStatus.Phase.Cancelled, bytesPerSecond = 0) }
    }

    private suspend fun forget(from: DeviceId, id: String) {
        val key = checkpointKey(from, id)
        relay.store.get(key)?.let { discard(Wire.decode(it), from) }
        relay.store.remove(key)
    }

    private suspend fun discard(cp: Checkpoint, from: DeviceId) {
        val i = cp.filesDone
        val f = cp.manifest.files.getOrNull(i) ?: return
        receiver.value?.destination?.open(partialKey(from, cp.manifest, i), safePath(f.path), f.size)?.use { it.discard() }
    }

    private suspend fun receiveFrom(s: RelayStream, from: DeviceId, manifest: Manifest, to: Receiver) = coroutineScope {
        if (_all.value.any { !it.outgoing && it.id == manifest.transferId && it.device == from && it.refused.value }) {
            throw RelayException(RelayError.TransferCancelled)
        }
        val key = checkpointKey(from, manifest.transferId)
        var cp = relay.store.get(key)?.let { Wire.decode<Checkpoint>(it) }
        if (cp != null && (cp.from != from.value || cp.manifest.files != manifest.files || cp.manifest.chunkSize != manifest.chunkSize)) {
            discard(cp, from)
            relay.store.remove(key)
            cp = null
        }
        val alreadySaved = cp?.filesDone == manifest.files.size
        val t = _all.value.lastOrNull {
            val phase = it.status.value.phase
            !it.outgoing && it.id == manifest.transferId && it.device == from && (!phase.isFinal || alreadySaved && phase == TransferStatus.Phase.Completed)
        }
            ?: Transfer(manifest.transferId, from, false, manifest.offered()).also { n -> _all.update { it + n } }
        t.job = currentCoroutineContext()[Job]
        val refusal = launch {
            t.refused.first { it }
            throw RelayException(RelayError.TransferCancelled)
        }
        t.onCancel = {
            if (!t.status.value.phase.isFinal) {
                t.mutable.update { if (it.phase.isFinal) it else it.copy(phase = TransferStatus.Phase.Cancelled, bytesPerSecond = 0) }
                t.refused.value = true
                relay.scope.launch { receiving.value.getValue("$from/${t.id}").withLock { forget(from, t.id) } }
            }
        }
        try {
            if (cp == null) {
                if (!to.decide(Offer(t.id, from, t.files))) throw RelayException(RelayError.TransferRejected)
                val need = manifest.files.sumOf { it.size }
                val free = to.destination.freeSpace()
                if (free != null && free < need) throw RelayException(RelayError.InsufficientStorage)
                cp = Checkpoint(manifest, from.value, chain = ByteArray(HASH))
                relay.store.put(key, Wire.encode(cp))
            }
            s.send(FrameType.TRANSFER_ACCEPT, Accept(cp.filesDone, cp.chunksDone))
            t.locations.value = cp.locations
            t.startAt(manifest.files.take(cp.filesDone).sumOf { it.size }, cp.filesDone)
            var state: Checkpoint = cp
            for (i in state.filesDone until manifest.files.size) state = receiveFile(s, t, state, i, from, to.destination, key)
            t.mutable.update { if (it.phase.isFinal) it else it.copy(phase = TransferStatus.Phase.Completed, bytesDone = it.bytesTotal, bytesPerSecond = 0, error = null) }
            if (confirmed(s)) relay.store.remove(key)
            refusal.cancel()
        } catch (e: Throwable) {
            val error = (e as? RelayException)?.error
            if (t.status.value.phase == TransferStatus.Phase.Cancelled) {
                withContext(NonCancellable) { forget(from, t.id) }
            }
            t.mutable.update {
                when {
                    it.phase.isFinal -> it
                    error in FATAL -> it.copy(phase = TransferStatus.Phase.Failed, error = error, bytesPerSecond = 0)
                    else -> it.copy(phase = TransferStatus.Phase.Waiting, error = error, bytesPerSecond = 0)
                }
            }
            throw e
        }
    }

    private suspend fun confirmed(s: RelayStream): Boolean = try {
        s.send(FrameType.TRANSFER_COMPLETE, Complete())
        s.finish()
        endedCleanly(s)
    } catch (_: RelayException) {
        false
    }

    private suspend fun receiveFile(s: RelayStream, t: Transfer, from: Checkpoint, i: Int, device: DeviceId, dest: FileDestination, key: String): Checkpoint {
        val m = from.manifest
        val file = m.files[i]
        val chunks = m.chunks(i)
        val start = s.expect<FileStart>(FrameType.TRANSFER_FILE)
        if (start.index != i) throw RelayException(RelayError.MalformedData)
        dest.open(partialKey(device, m, i), safePath(file.path), file.size).use { out ->
            var next = 0L
            var chain = ByteArray(HASH)
            if (start.firstChunk > 0) {
                val same = start.firstChunk == from.chunksDone && start.chain.contentEquals(from.chain) &&
                    out.length >= minOf(from.chunksDone * m.chunkSize, file.size)
                if (same) {
                    next = from.chunksDone
                    chain = from.chain
                }
                s.send(FrameType.TRANSFER_RESUME, Resume(next))
                t.mutable.update { it.copy(bytesDone = it.bytesDone + minOf(next * m.chunkSize, file.size)) }
            }
            suspend fun save(filesDone: Int, chunksDone: Long, chain: ByteArray, locations: List<String>) =
                Checkpoint(m, from.from, filesDone, chunksDone, chain, locations).also { relay.store.put(key, Wire.encode(it)) }

            var unsaved = 0L
            try {
                while (next < chunks) {
                    val f = s.readFrame(HASH + m.chunkSize) ?: throw RelayException(RelayError.ConnectionLost)
                    val n = m.chunkLength(i, next)
                    if (f.type != FrameType.TRANSFER_CHUNK || f.body.size != HASH + n) throw RelayException(RelayError.MalformedData)
                    val hash = sha256(f.body.copyOfRange(HASH, f.body.size))
                    if (!hash.contentEquals(f.body.copyOf(HASH))) throw RelayException(RelayError.IntegrityFailure)
                    out.write(next * m.chunkSize, f.body, HASH, n)
                    chain = sha256(chain, hash)
                    next++
                    unsaved += n
                    t.moved(n)
                    if (unsaved >= CHECKPOINT_BYTES) {
                        out.flush()
                        save(i, next, chain, from.locations)
                        unsaved = 0
                    }
                }
            } catch (e: Throwable) {
                withContext(NonCancellable) {
                    if (unsaved > 0 && t.status.value.phase != TransferStatus.Phase.Cancelled) {
                        val _ = runCatching { out.flush(); save(i, next, chain, from.locations) }
                    }
                }
                throw e
            }
            val end = s.expect<FileEnd>(FrameType.TRANSFER_FILE_END)
            if (!end.chain.contentEquals(chain)) throw RelayException(RelayError.IntegrityFailure)
            out.flush()
            return withContext(NonCancellable) {
                val locations = from.locations + out.commit()
                t.locations.value = locations
                t.mutable.update { it.copy(filesDone = i + 1) }
                save(i + 1, 0, ByteArray(HASH), locations)
            }
        }
    }

    private fun check(m: Manifest) {
        fun bad(why: String): Nothing = throw RelayException(RelayError.MalformedData, why)
        if (m.transferId.length != 32 || m.transferId.any { it !in "0123456789abcdef" }) bad("transfer ID")
        if (m.chunkSize !in 1024..(1 shl 19) || m.files.isEmpty() || m.files.size > MAX_FILES) bad("manifest")
        for (f in m.files) {
            if (f.size < 0 || f.path.length > 4096) bad("file entry")
            safePath(f.path)
        }
    }

    private fun Manifest.offered() = files.map { OfferedFile(safePath(it.path), it.size, it.mimeType.ifEmpty { null }) }

    private fun Manifest.chunkLength(file: Int, c: Long): Int = minOf(chunkSize.toLong(), files[file].size - c * chunkSize).toInt()

    public companion object {
        /** Lets a device offer files here. */
        public val SEND: Permission = Permission("files.send")
        public const val MAX_FILES: Int = 5000
        private const val SERVICE = "relay.transfer"
        private const val CHUNK = 256 * 1024
        private const val HASH = 32
        private const val CHECKPOINT_BYTES = 16L * 1024 * 1024
        private val CLOSING_TIME = 5.seconds
        private val FATAL = setOf(
            RelayError.TransferRejected, RelayError.TransferCancelled, RelayError.SourceChanged, RelayError.InsufficientStorage,
            RelayError.PermissionDenied, RelayError.NotPaired, RelayError.ServiceUnavailable, RelayError.MalformedData,
            RelayError.ProtocolIncompatible, RelayError.Internal,
        )

        private fun checkpointKey(from: DeviceId, id: String) = "transfer-${from.short}-$id"
        private fun partialKey(from: DeviceId, m: Manifest, i: Int) = "${from.short}-${m.transferId}-$i"
        internal fun of(relay: Relay) = relay.extension(SERVICE, ::Transfers)
    }
}

private fun ByteArray.toHex() = joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

internal expect fun isOutOfSpace(e: Throwable): Boolean

private val reserved = setOf("CON", "PRN", "AUX", "NUL") + (1..9).flatMap { listOf("COM$it", "LPT$it") }

/** Turns a path from another device into one that stays inside the folder it's saved to, or throws. */
public fun safePath(path: String): String {
    val parts = path.split('/', '\\').filter { it.isNotEmpty() && it != "." }.map { raw ->
        if (raw.trim() == "..") throw RelayException(RelayError.MalformedData, "unsafe path")
        val clean = raw.filterNot { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }
            .map { if (it in "<>:\"|?*") '_' else it }.joinToString("")
            .trimEnd('.', ' ').trimStart()
        val short = shorten(clean.ifEmpty { "_" })
        if (short.substringBefore('.').trim().uppercase() in reserved) "_$short" else short
    }
    if (parts.isEmpty() || parts.size > 32) throw RelayException(RelayError.MalformedData, "unsafe path")
    return parts.joinToString("/")
}

private fun shorten(name: String): String {
    if (name.encodeToByteArray().size <= 200) return name
    val ext = name.substringAfterLast('.', "").takeIf { it.length in 1..16 }?.let { ".$it" }.orEmpty()
    var stem = name.removeSuffix(ext)
    while ((stem + ext).encodeToByteArray().size > 200) stem = stem.dropLast(if (stem.last().isLowSurrogate()) 2 else 1)
    return stem + ext
}

/** First use lets devices with [Transfers.SEND] offer files. */
public val Relay.transfers: Transfers get() = Transfers.of(this)
