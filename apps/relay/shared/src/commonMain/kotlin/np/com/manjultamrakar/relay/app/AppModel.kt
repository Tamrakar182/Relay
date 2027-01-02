package np.com.manjultamrakar.relay.app

import androidx.compose.ui.graphics.ImageBitmap
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import np.com.manjultamrakar.relay.ConnectionState
import np.com.manjultamrakar.relay.Device
import np.com.manjultamrakar.relay.DeviceId
import np.com.manjultamrakar.relay.Invitation
import np.com.manjultamrakar.relay.NearbyDevice
import np.com.manjultamrakar.relay.PairingRequest
import np.com.manjultamrakar.relay.Permission
import np.com.manjultamrakar.relay.Registration
import np.com.manjultamrakar.relay.Relay
import np.com.manjultamrakar.relay.RelayConfig
import np.com.manjultamrakar.relay.RelayError
import np.com.manjultamrakar.relay.RelayException
import np.com.manjultamrakar.relay.RelayStore
import np.com.manjultamrakar.relay.clipboard.Clip
import np.com.manjultamrakar.relay.clipboard.ClipContent
import np.com.manjultamrakar.relay.clipboard.Clipboard
import np.com.manjultamrakar.relay.clipboard.SystemClipboard
import np.com.manjultamrakar.relay.clipboard.clipboard
import np.com.manjultamrakar.relay.currentPlatform
import np.com.manjultamrakar.relay.messaging.Messaging
import np.com.manjultamrakar.relay.secureRandomBytes
import np.com.manjultamrakar.relay.transfer.FileDestination
import np.com.manjultamrakar.relay.transfer.FileSource
import np.com.manjultamrakar.relay.transfer.OfferedFile
import np.com.manjultamrakar.relay.transfer.Transfer
import np.com.manjultamrakar.relay.transfer.TransferStatus
import np.com.manjultamrakar.relay.transfer.Transfers
import np.com.manjultamrakar.relay.transfer.transfers

enum class Theme { System, Light, Dark, Black }

enum class QuickSave { Off, Favorites, Everyone }

@Serializable
data class Settings(
    val theme: Theme = Theme.System,
    val systemColors: Boolean = true,
    val color: String = "tangerine",
    val hue: Int? = null,
    val vivid: Boolean = true,
    val roundLetters: Boolean = false,
    val syncClipboard: Boolean = false,
    val acceptFiles: Boolean = true,
    val background: Boolean = true,
    val autostart: Boolean = false,
    val shortcut: Boolean = false,
    val tailscale: Boolean = false,
    val tailscaleServer: String = "",
    val deviceName: String = "",
    val quickSave: QuickSave? = null,
    val visible: Boolean = true,
    val localSend: Boolean = true,
    val quickShare: Boolean = true,
    val saveIn: String = "",
) {
    val saves: QuickSave get() = quickSave ?: if (acceptFiles) QuickSave.Favorites else QuickSave.Off
}

enum class Outcome { Done, Failed, Cancelled }

@Serializable
data class Past(
    val id: String,
    val device: String,
    val outgoing: Boolean,
    val name: String,
    val count: Int,
    val bytes: Long,
    val outcome: Outcome,
    val atMillis: Long,
    val location: String? = null,
    val startedAtMillis: Long? = null,
    val bytesPerSecond: Long? = null,
    val problem: String? = null,
    val savedIn: List<String> = emptyList(),
    val listKey: String? = null,
)

@Serializable
data class PastFile(val path: String, val size: Long)

sealed interface TailnetStatus {
    data object Off : TailnetStatus
    data object Joining : TailnetStatus
    class NeedsLogin(val url: String) : TailnetStatus
    data object NeedsApproval : TailnetStatus
    data object Connected : TailnetStatus
    data object Failed : TailnetStatus
}

private val alwaysAwake: StateFlow<Boolean> = MutableStateFlow(true)

interface AppPlatform {
    val clipboard: SystemClipboard

    val clipboardLimit: String?
    val destination: FileDestination
    suspend fun canSaveIn(place: String): Boolean = false
    fun destinationIn(place: String): FileDestination = destination
    fun nameOfPlace(place: String): String = place
    val tailnet: StateFlow<TailnetStatus>? get() = null
    val localSend: LocalSend? get() = null
    val quickShare: QuickShare? get() = null
    val awake: StateFlow<Boolean> get() = alwaysAwake
    fun configure(builder: RelayConfig.Builder)

    fun open(location: String)
    suspend fun folderOf(location: String): String? = null
    suspend fun preview(file: FileSource, side: Int): ImageBitmap? = null
}

class Received(val from: String, val count: Int, val name: String, val location: String) {
    val what: String get() = if (count == 1) name else "$count files"
}

sealed interface Ask {
    class Pair(val request: PairingRequest) : Ask
    class Files(val files: List<OfferedFile>, val from: String, val favorite: Boolean, val code: String? = null) : Ask
    class Text(val text: String, val from: String, val favorite: Boolean) : Ask
    class Pin(val device: String, val wrong: Boolean) : Ask
}

class Joining(val name: String?, val code: String?, val problem: String? = null)

class AppModel(private val platform: AppPlatform) {
    class Question(val ask: Ask, internal val stranger: String? = null) {
        internal val answer = CompletableDeferred<String?>()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _questions = MutableStateFlow<List<Question>>(emptyList())
    private val _settings = MutableStateFlow(Settings())
    private val _invitation = MutableStateFlow<Invitation?>(null)
    private val _joining = MutableStateFlow<Joining?>(null)
    private val _nearby = MutableStateFlow<List<NearbyDevice>>(emptyList())
    private val _people = MutableStateFlow<List<Recipient>>(emptyList())
    private val _selection = MutableStateFlow<Selection?>(null)
    private val _selected = MutableStateFlow(0)
    private val _reaching = MutableStateFlow<Set<String>>(emptySet())
    private val _texted = MutableStateFlow<Set<String>>(emptySet())
    private val _transfers = MutableStateFlow<List<Parcel>>(emptyList())
    private val cleared = MutableStateFlow<Set<Parcel>>(emptySet())
    private val names = MutableStateFlow<Map<DeviceId, String>>(emptyMap())
    private val pairingScreens = MutableStateFlow(0)
    private val _finding = MutableStateFlow(false)
    private val _scanLink = MutableStateFlow<String?>(null)
    private var scan: Job? = null
    private var join: Job? = null
    private val _ready = MutableStateFlow(false)
    private val _welcome = MutableStateFlow(false)
    private val drawing = Semaphore(2)
    private val _received = MutableSharedFlow<Received>(extraBufferCapacity = 16)
    private val _started = MutableStateFlow<Map<String, Long>>(emptyMap())
    private val _history = MutableStateFlow<List<Past>>(emptyList())
    private val saving = Mutex()
    private val notes = Channel<String>(Channel.BUFFERED)
    private var sync: Registration? = null
    private var startedWith = Settings()
    private val _restartNeeded = MutableStateFlow(false)

    val relay: Relay = Relay.create {
        namespace = "np.com.manjultamrakar.relay.app"
        defaultPermissions = setOf(Messaging.SEND, Transfers.SEND, Clipboard.SEND)
        guestPermissions = setOf(Transfers.SEND, Notes.SEND)
        approvePairing = { r -> ask(Ask.Pair(r)).also { if (it) greet(r.id) } }
        platform.configure(this)
    }

    val devices: StateFlow<List<Device>> get() = relay.devices
    val transfers: StateFlow<List<Parcel>> = _transfers.asStateFlow()
    val clips: StateFlow<List<Clip>> get() = relay.clipboard.history
    val privateMode: StateFlow<Boolean> get() = relay.clipboard.privateMode
    val clipboardLimit: String? get() = platform.clipboardLimit
    val tailnet: StateFlow<TailnetStatus>? get() = platform.tailnet
    val platformIsPhone: Boolean get() = currentPlatform.isPhone
    val hasLocalSend: Boolean get() = platform.localSend != null
    val hasQuickShare: Boolean get() = platform.quickShare != null
    val scanLink: StateFlow<String?> = _scanLink.asStateFlow()
    val restartNeeded: StateFlow<Boolean> = _restartNeeded.asStateFlow()
    val questions: StateFlow<List<Question>> = _questions.asStateFlow()
    val settings: StateFlow<Settings> = _settings.asStateFlow()
    val ready: StateFlow<Boolean> = _ready.asStateFlow()

    val welcome: StateFlow<Boolean> = _welcome.asStateFlow()

    val invitation: StateFlow<Invitation?> = _invitation.asStateFlow()

    val joining: StateFlow<Joining?> = _joining.asStateFlow()

    val nearby: StateFlow<List<NearbyDevice>> = _nearby.asStateFlow()

    val people: StateFlow<List<Recipient>> = _people.asStateFlow()

    val selection: StateFlow<Selection?> = _selection.asStateFlow()

    val selected: StateFlow<Int> = _selected.asStateFlow()

    val reaching: StateFlow<Set<String>> = _reaching.asStateFlow()

    val texted: StateFlow<Set<String>> = _texted.asStateFlow()

    val finding: StateFlow<Boolean> = _finding.asStateFlow()

    val started: StateFlow<Map<String, Long>> = _started.asStateFlow()

    val history: StateFlow<List<Past>> = _history.asStateFlow()

    val received: SharedFlow<Received> = _received.asSharedFlow()

    val messages: Flow<String> = notes.receiveAsFlow()

    private val destination = ChosenDestination(platform, { relay.store }, { _settings.value.saveIn }) { say("Can't save in ${platform.nameOfPlace(it)}, so files go to the usual place.") }

    fun start() {
        run {
            _history.value = relay.store.get(KEY_HISTORY)?.let { b -> runCatching { json.decodeFromString<List<Past>>(b.decodeToString()) }.getOrNull() }.orEmpty()
            _welcome.value = relay.store.get(KEY_SETTINGS) == null && _history.value.isEmpty()
            scope.launch { gatherTransfers() }
            scope.launch { watchTransfers() }
            startedWith = savedSettings(relay.store)
            _settings.value = startedWith
            relay.transfers.receiveInto(destination) { offer ->
                mayReceive(offer.files, offer.from.value, nameOf(offer.from), favorite = devices.value.any { it.id == offer.from })
            }
            Notes.receive(relay) { from, text -> show(from.value, nameOf(from), text) }
            relay.clipboard.loadPinned()
            relay.start()
            if (devices.value.isNotEmpty()) _welcome.value = false
            applySync()
            scope.launch { stayVisible() }
            scope.launch { rememberNames() }
            scope.launch { gatherPeople() }
            _ready.value = true
        }
    }

    suspend fun stop() {
        relay.stop()
        scope.cancel()
    }

    private suspend fun stayVisible() = coroutineScope {
        launch {
            combine(_settings, pairingScreens) { s, screens -> s.visible || screens > 0 }.distinctUntilChanged().collectLatest { on ->
                if (on) relay.pairing.beVisible { r -> ask(Ask.Pair(r)).also { if (it) greet(r.id) } }
            }
        }
        platform.localSend?.let { launch { keepRunning({ s -> s.localSend }) { it.run(Host()) } } }
        platform.quickShare?.let { launch { keepRunning({ s -> s.quickShare }) { it.run(Host()) } } }
    }

    private suspend fun keepRunning(wanted: (Settings) -> Boolean, service: suspend () -> Unit) {
        combine(_settings, platform.awake) { s, awake -> awake && s.visible && wanted(s) }.distinctUntilChanged().collectLatest { on ->
            while (on) {
                try {
                    service()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
                delay(10.seconds)
            }
        }
    }

    private inner class Host : NearbyHost {
        override val name get() = this@AppModel.relay.deviceName
        override val relay get() = this@AppModel.relay.deviceId!!
        override val store get() = this@AppModel.relay.store
        override val destination get() = this@AppModel.destination
        override suspend fun accept(sender: String, from: String, files: List<OfferedFile>, code: String?) = mayReceive(files, sender, from, favorite = false, code)
        override fun message(sender: String, from: String, text: String) { show(sender, from, text) }
    }

    private suspend fun mayReceive(files: List<OfferedFile>, sender: String, from: String, favorite: Boolean, code: String? = null): Boolean {
        val s = _settings.value
        return when {
            !favorite && !s.visible -> false
            s.saves == QuickSave.Everyone || s.saves == QuickSave.Favorites && favorite -> true
            favorite -> ask(Ask.Files(files, from, true))
            else -> askAboutStranger(sender, Ask.Files(files, from, false, code))
        }
    }

    private suspend fun askAboutStranger(sender: String, what: Ask): Boolean {
        val q = Question(what, sender)
        if (!addFromStranger(q)) return false
        return try {
            withTimeoutOrNull(5.minutes) { q.answer.await() } != null
        } finally {
            _questions.update { it - q }
        }
    }

    private fun addFromStranger(q: Question): Boolean {
        while (true) {
            val now = _questions.value
            if (now.any { it.stranger == q.stranger } || now.count { it.stranger != null } >= MAX_STRANGERS) return false
            if (_questions.compareAndSet(now, now + q)) return true
        }
    }

    private fun show(sender: String, from: String, text: String): Boolean =
        _settings.value.visible && text.isNotBlank() && addFromStranger(Question(Ask.Text(text, from, false), sender))

    fun close(q: Question) = _questions.update { it - q }

    fun copy(q: Question, text: String) = run {
        close(q)
        platform.clipboard.write(ClipContent(text))
        say("Copied")
    }

    private suspend fun rememberNames() {
        relay.guests.collect { all -> names.update { m -> m + all.filter { it.id in m || m.size < MAX_NAMES }.associate { it.id to it.name } } }
    }

    private suspend fun gatherPeople() {
        combine(_nearby, platform.localSend?.devices ?: flowOf(emptyList()), platform.quickShare?.devices ?: flowOf(emptyList()), devices) { near, others, sharing, paired ->
            val known = paired.map { it.id }.toSet()
            val open = near.filter { it.acceptsGuests && it.id !in known }
            val byRelay = others.filter { it.relay != null }.associateBy { it.relay }
            val taken = known + open.map { it.id }
            (open.map { Recipient.Nearby(it, byRelay[it.id]) } + others.filter { it.relay == null || it.relay !in taken }.map { Recipient.Nearby(null, it) } + sharing.map { Recipient.QuickShare(it) })
                .sortedWith(compareBy({ it.name.lowercase() }, { it.key }))
        }.collect { _people.value = it }
    }

    private suspend fun gatherTransfers() {
        val known = HashMap<Transfer, RelayParcel>()
        combine(relay.transfers.all, platform.localSend?.parcels ?: flowOf(emptyList()), platform.quickShare?.parcels ?: flowOf(emptyList()), cleared) { mine, others, sharing, gone ->
            known.keys.retainAll(mine.toSet())
            (mine.map { t -> known.getOrPut(t) { RelayParcel(t) { nameOf(t.device) } } } + others + sharing).filter { it !in gone }
        }.collect { now ->
            val before = _transfers.value
            _transfers.value = before.filter { it in now } + now.filter { it !in before }
        }
    }

    private suspend fun watchTransfers() {
        val seen = HashSet<Parcel>()
        transfers.collect { all ->
            seen.retainAll(all.toSet())
            for (t in all) if (seen.add(t)) scope.launch { record(t) }
        }
    }

    private suspend fun record(t: Parcel) {
        var startedAt: Long? = null
        var already = 0L
        var moving = Duration.ZERO
        var since: TimeSource.Monotonic.ValueTimeMark? = null
        val end = t.status.onEach { s ->
            val mark = since
            if (s.phase == TransferStatus.Phase.Active && mark == null) {
                since = TimeSource.Monotonic.markNow()
                if (startedAt == null) {
                    val now = Clock.System.now().toEpochMilliseconds()
                    startedAt = now
                    already = s.bytesDone
                    _started.update { it + (t.id to now) }
                }
            } else if (s.phase != TransferStatus.Phase.Active && mark != null) {
                moving += mark.elapsedNow()
                since = null
            }
        }.first { it.phase.isFinal }
        val now = Clock.System.now().toEpochMilliseconds()
        val done = end.phase == TransferStatus.Phase.Completed
        val name = t.files.first().path.substringAfterLast('/')
        val at = if (!t.outgoing && done) t.savedTo.first { it.isNotEmpty() } else t.savedTo.value
        val key = KEY_FILES + secureRandomBytes(16).toHexString()
        val past = Past(
            t.id, t.device, t.outgoing, name, t.files.size, end.bytesTotal,
            when (end.phase) {
                TransferStatus.Phase.Completed -> Outcome.Done
                TransferStatus.Phase.Cancelled -> Outcome.Cancelled
                else -> Outcome.Failed
            },
            now, at.singleOrNull().takeIf { done },
            startedAtMillis = startedAt ?: now.takeIf { done },
            bytesPerSecond = if (moving < 50.milliseconds) null else ((end.bytesDone - already) * 1000 / moving.inWholeMilliseconds).takeIf { it > 0 },
            problem = end.error?.takeIf { end.phase == TransferStatus.Phase.Failed }?.let { problemOf(t, it) },
            savedIn = at.take(MAX_PLACES).mapNotNull { platform.folderOf(it) }.distinct(),
            listKey = key,
        )
        relay.store.put(key, json.encodeToString(t.files.map { PastFile(it.path, it.size) }).encodeToByteArray())
        remember { listOf(past) + it }
        _started.update { it - t.id }
        if (past.outcome == Outcome.Failed && end.error != RelayError.TransferRejected) say("${if (t.files.size == 1) name else "${t.files.size} files"} didn't ${if (t.outgoing) "reach" else "arrive from"} ${t.device}")
        if (done && at.isNotEmpty()) _received.emit(Received(t.device, t.files.size, name, at.first()))
    }

    suspend fun filesOf(p: Past): List<PastFile>? {
        if (p.listKey == null) return if (p.count == 1) listOf(PastFile(p.name, p.bytes)) else null
        return relay.store.get(p.listKey)?.let { b -> runCatching { json.decodeFromString<List<PastFile>>(b.decodeToString()) }.getOrNull() }
    }

    private suspend fun remember(edit: (List<Past>) -> List<Past>) = saving.withLock {
        val before = _history.value
        _history.value = edit(before).take(MAX_HISTORY)
        relay.store.put(KEY_HISTORY, json.encodeToString(_history.value).encodeToByteArray())
        val kept = _history.value.mapNotNull { it.listKey }.toSet()
        for (p in before) if (p.listKey != null && p.listKey !in kept) relay.store.remove(p.listKey)
    }

    private fun greet(id: DeviceId) = run {
        withTimeoutOrNull(2.minutes) { devices.first { l -> l.any { it.id == id } } } ?: return@run
        say("Paired with ${nameOf(id)}")
    }

    fun nameOf(id: DeviceId): String = devices.value.firstOrNull { it.id == id }?.name ?: names.value[id] ?: if (id == relay.deviceId) "This device" else id.short

    private suspend fun ask(what: Ask): Boolean = askFor(what) != null

    private suspend fun askFor(what: Ask): String? {
        val q = Question(what)
        _questions.update { it + q }
        return try {
            q.answer.await()
        } finally {
            _questions.update { it - q }
        }
    }

    fun answer(q: Question, yes: Boolean) {
        q.answer.complete(if (yes) "" else null)
    }

    fun answer(q: Question, text: String) {
        q.answer.complete(text)
    }

    fun invite() = run {
        stopInviting()
        val invitation = relay.pairing.createInvite()
        _invitation.value = invitation
        relay.pairing.isOpen.collect { open ->
            if (open) return@collect
            _invitation.update { if (it === invitation) null else it }
            throw CancellationException()
        }
    }

    fun stopInviting() {
        _invitation.value?.let(relay.pairing::revoke)
        _invitation.value = null
    }

    fun copyInvitation() = run {
        val i = _invitation.value ?: return@run
        relay.clipboard.copySecret(platform.clipboard, i.code)
        say("Copied. Paste it in Relay on the other device.")
    }

    fun accept(code: String) {
        if (join?.isActive == true) return
        _joining.value = Joining(null, null)
        join = run {
            try {
                val r = relay.pairing.accept(code.trim()) { name, digits -> _joining.value = Joining(name, digits) }
                _joining.value = null
                say("Paired with ${r.name}")
            } catch (e: RelayException) {
                _joining.value = Joining(null, null, explain(e.error))
            }
        }
    }

    suspend fun seekNearby() {
        ready.first { it }
        withTimeoutOrNull(10.minutes) {
            pairingScreens.update { it + 1 }
            try {
                search()
            } finally {
                pairingScreens.update { it - 1 }
            }
        }
    }

    suspend fun search(): Unit = coroutineScope {
        ready.first { it }
        platform.localSend?.let { launch { it.search() } }
        val settled = TimeSource.Monotonic.markNow() + 4.seconds
        _finding.value = true
        try {
            launch {
                delay(12.seconds)
                _finding.value = false
            }
            relay.pairing.nearby().collectLatest { found ->
                if (found.isEmpty() && !settled.hasPassedNow()) delay(settled - TimeSource.Monotonic.markNow())
                _nearby.value = found
            }
        } finally {
            _finding.value = false
        }
    }

    fun pairNearby(d: NearbyDevice) {
        if (join?.isActive == true) return
        _joining.value = Joining(d.name, null)
        join = run {
            try {
                val r = relay.pairing.pairNearby(d.id) { r ->
                    ask(Ask.Pair(r)).also { yes -> if (yes) _joining.value = Joining(r.name, r.verificationCode) else stopJoining() }
                }
                _joining.value = null
                say("Paired with ${r.name}")
            } catch (e: RelayException) {
                _joining.value = Joining(null, null, explain(e.error))
            }
        }
    }

    fun stopPairing() {
        stopJoining()
        for (q in _questions.value) if (q.ask is Ask.Pair) answer(q, false)
    }

    fun stopJoining() {
        join?.cancel()
        _joining.value = null
    }

    fun connect(d: Device) = run { relay.connect(d.id) }
    fun disconnect(d: Device) = relay.disconnect(d.id)
    fun remove(d: Device) = run { relay.remove(d.id); say("Removed ${d.name}") }
    fun rename(d: Device, name: String) = run { relay.rename(d.id, name.ifBlank { null }) }
    fun allow(d: Device, p: Permission, on: Boolean) = run { relay.setPermissions(d.id, if (on) d.permissions + p else d.permissions - p) }

    fun copyReport(d: Device) = run {
        val totals = relay.statistics(d.id)
        val events = relay.diagnostics.events.replayCache.filter { it.peer == d.id.short || it.peer == null }.takeLast(200)
        val now = listOf(
            "state" to d.state.name, "error" to d.lastError?.name, "path" to d.path?.kind?.name, "interface" to d.path?.networkInterface,
            "medium" to d.path?.medium?.name, "ip version" to d.path?.ipv6?.let { if (it) "6" else "4" },
            "found by" to d.path?.coordination, "round trip" to (totals?.roundTrip ?: d.path?.roundTrip)?.toString(), "other device" to d.platform.name,
            "sent" to totals?.let { "${it.bytesSent} bytes" }, "received" to totals?.let { "${it.bytesReceived} bytes" },
            "packets lost" to totals?.let { "${it.packetsLost} of ${it.packetsSent} sent (${lossPercent(it)})" },
            "negotiation" to totals?.negotiation?.toString(), "path search" to totals?.pathSearch?.toString(), "handshake" to totals?.handshake?.toString(),
        ).mapNotNull { (k, v) -> v?.let { "$k: $it" } }
        platform.clipboard.write(ClipContent(now.joinToString("\n") + "\n" + events.joinToString("\n") { json.encodeToString(it) }))
        say("Copied the report")
    }

    fun send(to: DeviceId, files: suspend () -> List<FileSource>) = run {
        val list = files()
        if (fits(list)) relay.transfers.send(to, list)
    }

    fun send(to: Recipient, files: suspend () -> List<FileSource>) = run {
        val list = files()
        if (fits(list)) reaching(to) { deliver(to, list) }
    }

    private suspend fun reaching(to: Recipient, block: suspend () -> Unit) {
        _reaching.update { it + to.key }
        try {
            block()
        } finally {
            _reaching.update { it - to.key }
        }
    }

    private fun fits(list: List<FileSource>): Boolean {
        if (list.isEmpty()) say("Nothing to send")
        if (list.size > Transfers.MAX_FILES) say("That's more than ${Transfers.MAX_FILES} files. Send them in parts, or as an archive.")
        return list.size in 1..Transfers.MAX_FILES
    }

    private suspend fun deliver(to: Recipient, files: List<FileSource>) {
        when (to) {
            is Recipient.Favorite -> relay.transfers.send(to.device.id, files)
            is Recipient.Nearby -> reach(to, { relay.transfers.send(it, files) }) { service, d -> service.send(d, files) { wrong -> askFor(Ask.Pin(d.name, wrong)) } }
            is Recipient.QuickShare -> platform.quickShare?.send(to.device, files)
        }
    }

    private suspend fun reach(to: Recipient.Nearby, byRelay: suspend (DeviceId) -> Unit, byLocalSend: suspend (LocalSend, LocalSendDevice) -> Unit) {
        val service = platform.localSend
        val other = to.localSend
        val near = to.relay
        if (near != null) {
            val reached = try {
                relay.connectNearby(near.id)
                true
            } catch (e: RelayException) {
                if (service == null || other == null) throw e
                false
            }
            if (reached) {
                names.update { it + (near.id to near.name) }
                return byRelay(near.id)
            }
        }
        if (service != null && other != null) byLocalSend(service, other)
    }

    fun picked(target: String, files: suspend () -> List<FileSource>) {
        when (target) {
            TO_SELECTION -> select(files)
            else -> recipient(target)?.let { send(it, files) } ?: say("That device is gone")
        }
    }

    private fun recipient(key: String): Recipient? =
        devices.value.firstOrNull { it.id.value == key }?.let { Recipient.Favorite(it) } ?: people.value.firstOrNull { it.key == key }

    fun select(files: suspend () -> List<FileSource>) = run {
        val list = files()
        if (list.isEmpty()) return@run
        val all = (_selection.value as? Selection.Files)?.files.orEmpty() + list
        if (!fits(all)) return@run
        _texted.value = emptySet()
        _selection.value = Selection.Files(all)
        _selected.update { it + 1 }
    }

    fun selectText(text: String) {
        if (text.isBlank()) return
        _texted.value = emptySet()
        _selection.value = Selection.Text(text)
        _selected.update { it + 1 }
    }

    fun selectClipboard() = run {
        val c = platform.clipboard.read() ?: return@run say("The clipboard is empty")
        val text = c.text
        val image = c.image
        if (text != null) selectText(text)
        else if (image != null) select { listOf(BytesSource("Clipboard.${c.imageType.substringAfter('/')}", c.imageType, image)) }
    }

    fun clearSelection() {
        _texted.value = emptySet()
        _selection.value = null
    }

    fun unselect(file: FileSource) = _selection.update { now ->
        if (now !is Selection.Files) now else (now.files - file).let { if (it.isEmpty()) null else Selection.Files(it) }
    }

    fun showScanLink() {
        val service = platform.quickShare ?: return
        if (scan?.isActive == true) return
        scan = run {
            val device = try {
                withTimeoutOrNull(10.minutes) { service.awaitScan { _scanLink.value = it } }
            } finally {
                _scanLink.value = null
            }
            if (device != null) sendSelection(Recipient.QuickShare(device))
        }
    }

    fun hideScanLink() {
        scan?.cancel()
    }

    fun sendSelection(to: Recipient) = run {
        if (to.key in _reaching.value) return@run
        reaching(to) {
            when (val s = _selection.value) {
                is Selection.Files -> deliver(to, s.files)
                is Selection.Text -> {
                    deliverText(to, s.text)
                    if (_selection.value === s) _texted.update { it + to.key }
                }
                null -> Unit
            }
        }
    }

    fun sendText(to: Recipient, text: String) = run { deliverText(to, text) }

    private suspend fun deliverText(to: Recipient, text: String) {
        when {
            to is Recipient.Favorite -> relay.clipboard.send(to.device.id, relay.clipboard.add(ClipContent(text)))
            text.encodeToByteArray().size > Notes.MAX_BYTES -> return deliver(to, listOf(BytesSource("Text.txt", "text/plain", text.encodeToByteArray())))
            to is Recipient.Nearby -> reach(to, { Notes.send(relay, it, text) }) { service, d -> service.sendText(d, text) { wrong -> askFor(Ask.Pin(d.name, wrong)) } }
            to is Recipient.QuickShare -> platform.quickShare?.sendText(to.device, text)
        }
        say("Sent to ${to.name}")
    }

    fun findAt(address: String) = run {
        val service = platform.localSend
        if (service == null || !_settings.value.let { it.visible && it.localSend }) return@run say("Turn on LocalSend devices in Settings first")
        val found = service.find(address)
        say(if (found == null) "No device answered there" else "Found ${found.name}")
    }

    fun clearFinished(outgoing: Boolean) = run {
        cleared.update { it + _transfers.value.filter { t -> t.outgoing == outgoing && t.status.value.phase.isFinal } }
        remember { l -> l.filter { it.outgoing != outgoing } }
    }

    fun open(location: String) = run { platform.open(location) }

    fun sendText(to: DeviceId, text: String) = run {
        relay.clipboard.send(to, relay.clipboard.add(ClipContent(text)))
        say("Sent to ${nameOf(to)}")
    }

    fun sendClipboard(to: DeviceId) = run {
        val c = platform.clipboard.read() ?: return@run say("The clipboard is empty")
        relay.clipboard.send(to, relay.clipboard.add(c))
        say("Sent to ${nameOf(to)}")
    }

    suspend fun shareClipboard(wait: Duration = Duration.ZERO): String {
        ready.first { it }
        val content = platform.clipboard.read() ?: return "The clipboard is empty"
        withTimeoutOrNull(wait) { devices.first { l -> l.any { it.state == ConnectionState.Connected } } }
        val to = devices.value.filter { it.state == ConnectionState.Connected }
        if (to.isEmpty()) return "No device is connected"
        val clip = relay.clipboard.add(content)
        val sent = to.filter {
            try {
                relay.clipboard.send(it.id, clip)
                true
            } catch (_: RelayException) {
                false
            }
        }
        return if (sent.isEmpty()) "Couldn't send the clipboard" else "Sent to ${sent.joinToString { it.name }}"
    }

    fun send(to: DeviceId, clip: Clip) = run { relay.clipboard.send(to, clip); say("Sent to ${nameOf(to)}") }
    fun copy(clip: Clip) = run { platform.clipboard.write(clip.content); say("Copied") }
    fun pin(clip: Clip) = run { relay.clipboard.pin(clip.id, !clip.pinned) }
    fun remove(clip: Clip) = run { relay.clipboard.remove(clip.id) }
    fun clearClips() = run { relay.clipboard.clear() }
    fun setPrivate(on: Boolean) = relay.clipboard.setPrivateMode(on)

    fun endWelcome() {
        if (_welcome.compareAndSet(true, false)) change { it }
    }

    suspend fun preview(file: FileSource, side: Int): ImageBitmap? = drawing.withPermit {
        try {
            platform.preview(file, side)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    fun change(edit: (Settings) -> Settings) = run {
        _settings.update(edit)
        relay.store.put(KEY_SETTINGS, json.encodeToString(_settings.value).encodeToByteArray())
        applySync()
        _restartNeeded.value = _settings.value.let { it.tailscale != startedWith.tailscale || it.tailscale && it.tailscaleServer != startedWith.tailscaleServer }
    }

    private fun applySync() {
        val on = _settings.value.syncClipboard
        if (on && sync == null) sync = relay.clipboard.sync(platform.clipboard)
        if (!on) sync = sync?.cancel().let { null }
    }

    fun nameOfPlace(place: String) = platform.nameOfPlace(place)

    fun say(text: String) {
        notes.trySend(text)
    }

    private fun run(block: suspend () -> Unit): Job =
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: RelayException) {
                say(explain(e.error))
            } catch (_: Exception) {
                say("That didn't work.")
            }
        }

    companion object {
        private const val KEY_SETTINGS = "app-settings"
        private const val KEY_HISTORY = "app-history"
        private const val KEY_FILES = "app-history-files-"
        private const val MAX_PLACES = 50
        private const val MAX_HISTORY = 200
        private const val MAX_STRANGERS = 4
        private const val MAX_NAMES = 500
        const val TO_SELECTION = "selection"
        private val json = Json { ignoreUnknownKeys = true }

        suspend fun savedSettings(store: RelayStore): Settings =
            store.get(KEY_SETTINGS)?.let { b -> runCatching { json.decodeFromString<Settings>(b.decodeToString()) }.getOrNull() } ?: Settings()
    }
}

fun summary(ask: Ask): String = when (ask) {
    is Ask.Files -> "${ask.from} wants to send you ${if (ask.files.size == 1) "a file" else "${ask.files.size} files"}"
    is Ask.Text -> "${ask.from} sent you a message"
    is Ask.Pair -> "${ask.request.name} wants to be a favorite"
    is Ask.Pin -> "${ask.device} asks for a PIN"
}

internal fun problemOf(t: Parcel, e: RelayError) = if (!t.outgoing && e == RelayError.TransferRejected) "Declined" else explain(e)

fun explain(e: RelayError): String = when (e) {
    RelayError.DirectPathUnavailable, RelayError.IceNegotiationFailed ->
        "Relay couldn't establish a direct connection. Your files remain on this device. Try the same Wi-Fi network."
    RelayError.DisallowedPath -> "A VPN carries all of this device's traffic, so nothing was sent. Turn off its exit node, or exclude Relay in its settings."
    RelayError.DeviceOffline, RelayError.CoordinationUnavailable -> "The device can't be reached. Is Relay open there?"
    RelayError.InvitationInvalid -> "That code has expired, was used already, or is incomplete. Make a new one on the other device."
    RelayError.SourceChanged -> "That file has changed or is gone."
    RelayError.PairingRejected, RelayError.TransferRejected -> "The other device declined."
    else -> e.message
}
