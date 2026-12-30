package np.com.manjultamrakar.relay.app

import np.com.manjultamrakar.relay.ConnectionState
import np.com.manjultamrakar.relay.Device
import np.com.manjultamrakar.relay.Invitation
import np.com.manjultamrakar.relay.DeviceId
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
import np.com.manjultamrakar.relay.messaging.Messaging
import np.com.manjultamrakar.relay.transfer.FileDestination
import np.com.manjultamrakar.relay.transfer.FileSource
import np.com.manjultamrakar.relay.transfer.Offer
import np.com.manjultamrakar.relay.transfer.Transfer
import np.com.manjultamrakar.relay.transfer.TransferStatus
import np.com.manjultamrakar.relay.transfer.Transfers
import np.com.manjultamrakar.relay.transfer.transfers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

enum class Theme { System, Light, Dark, Black }

@Serializable
data class Settings(
    val theme: Theme = Theme.System,
    val systemColors: Boolean = true,
    val color: String = "tangerine",
    val hue: Int? = null,
    val vivid: Boolean = true,
    val roundLetters: Boolean = true,
    val syncClipboard: Boolean = false,
    val acceptFiles: Boolean = true,
    val background: Boolean = true,
    val autostart: Boolean = false,
    val shortcut: Boolean = false,
    val tailscale: Boolean = false,
    val tailscaleServer: String = "",
    val deviceName: String = "",
)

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
)

sealed interface TailnetStatus {
    data object Off : TailnetStatus
    data object Joining : TailnetStatus
    class NeedsLogin(val url: String) : TailnetStatus
    data object NeedsApproval : TailnetStatus
    data object Connected : TailnetStatus
    data object Failed : TailnetStatus
}

interface AppPlatform {
    val clipboard: SystemClipboard

    val clipboardLimit: String?
    val destination: FileDestination
    val shelf: ShelfStorage
    val tailnet: StateFlow<TailnetStatus>? get() = null
    fun configure(builder: RelayConfig.Builder)

    fun open(location: String)
}

class Received(val from: String, val count: Int, val name: String, val location: String) {
    val what: String get() = if (count == 1) name else "$count files"
}

sealed interface Ask {
    class Pair(val request: PairingRequest) : Ask
    class Files(val offer: Offer, val from: String) : Ask
}

class Joining(val name: String?, val code: String?, val problem: String? = null)

class AppModel(private val platform: AppPlatform) {
    class Question(val ask: Ask) {
        internal val answer = CompletableDeferred<Boolean>()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _questions = MutableStateFlow<List<Question>>(emptyList())
    private val _settings = MutableStateFlow(Settings())
    private val _invitation = MutableStateFlow<Invitation?>(null)
    private val _joining = MutableStateFlow<Joining?>(null)
    private val _nearby = MutableStateFlow<List<NearbyDevice>>(emptyList())
    private var join: Job? = null
    private val _ready = MutableStateFlow(false)
    private val _received = MutableSharedFlow<Received>(extraBufferCapacity = 16)
    private val _history = MutableStateFlow<List<Past>>(emptyList())
    private val saving = Mutex()
    private val notes = Channel<String>(Channel.BUFFERED)
    private var sync: Registration? = null
    private var startedWith = Settings()
    private val _restartNeeded = MutableStateFlow(false)

    val relay: Relay = Relay.create {
        namespace = "np.com.manjultamrakar.relay.app"
        defaultPermissions = setOf(Messaging.SEND, Transfers.SEND, Clipboard.SEND, Shelf.SEE)
        approvePairing = { r -> ask(Ask.Pair(r)).also { if (it) greet(r.id) } }
        platform.configure(this)
    }

    val shelf = Shelf(relay, platform.shelf, scope)
    val devices: StateFlow<List<Device>> get() = relay.devices
    val transfers: StateFlow<List<Transfer>> get() = relay.transfers.all
    val clips: StateFlow<List<Clip>> get() = relay.clipboard.history
    val privateMode: StateFlow<Boolean> get() = relay.clipboard.privateMode
    val clipboardLimit: String? get() = platform.clipboardLimit
    val tailnet: StateFlow<TailnetStatus>? get() = platform.tailnet
    val restartNeeded: StateFlow<Boolean> = _restartNeeded.asStateFlow()
    val questions: StateFlow<List<Question>> = _questions.asStateFlow()
    val settings: StateFlow<Settings> = _settings.asStateFlow()
    val ready: StateFlow<Boolean> = _ready.asStateFlow()

    val invitation: StateFlow<Invitation?> = _invitation.asStateFlow()

    val joining: StateFlow<Joining?> = _joining.asStateFlow()

    val nearby: StateFlow<List<NearbyDevice>> = _nearby.asStateFlow()

    val history: StateFlow<List<Past>> = _history.asStateFlow()

    val received: SharedFlow<Received> = _received.asSharedFlow()

    val messages: Flow<String> = notes.receiveAsFlow()

    fun start() {
        run {
            _history.value = relay.store.get(KEY_HISTORY)?.let { b -> runCatching { json.decodeFromString<List<Past>>(b.decodeToString()) }.getOrNull() }.orEmpty()
            scope.launch { watchTransfers() }
            startedWith = savedSettings(relay.store)
            _settings.value = startedWith
            relay.transfers.receiveInto(platform.destination) { offer ->
                shelf.wants(offer.transferId) || _settings.value.acceptFiles || ask(Ask.Files(offer, nameOf(offer.from)))
            }
            relay.clipboard.loadPinned()
            shelf.start()
            relay.start()
            if (relay.store.get(KEY_SHELF_OFFERED) == null) {
                for (d in relay.devices.value) relay.setPermissions(d.id, d.permissions + Shelf.SEE)
                relay.store.put(KEY_SHELF_OFFERED, byteArrayOf(1))
            }
            applySync()
            _ready.value = true
        }
    }

    suspend fun stop() {
        relay.stop()
        scope.cancel()
    }

    private suspend fun watchTransfers() {
        val seen = HashSet<Transfer>()
        transfers.collect { all ->
            seen.retainAll(all.toSet())
            for (t in all) if (seen.add(t)) scope.launch {
                val end = t.status.first { it.phase.isFinal }
                val name = t.files.first().path.substringAfterLast('/')
                val at = if (!t.outgoing && end.phase == TransferStatus.Phase.Completed) t.savedTo.first { it.isNotEmpty() } else emptyList()
                val outcome = when (end.phase) {
                    TransferStatus.Phase.Completed -> Outcome.Done
                    TransferStatus.Phase.Cancelled -> Outcome.Cancelled
                    else -> Outcome.Failed
                }
                remember { listOf(Past(t.id, nameOf(t.device), t.outgoing, name, t.files.size, end.bytesTotal, outcome, Clock.System.now().toEpochMilliseconds(), at.singleOrNull())) + it }
                if (at.isNotEmpty()) _received.emit(Received(nameOf(t.device), t.files.size, name, at.first()))
            }
        }
    }

    private suspend fun remember(edit: (List<Past>) -> List<Past>) = saving.withLock {
        _history.update { edit(it).take(MAX_HISTORY) }
        relay.store.put(KEY_HISTORY, json.encodeToString(_history.value).encodeToByteArray())
    }

    private fun greet(id: DeviceId) = run {
        withTimeoutOrNull(2.minutes) { devices.first { l -> l.any { it.id == id } } } ?: return@run
        say("Paired with ${nameOf(id)}")
    }

    fun nameOf(id: DeviceId): String = devices.value.firstOrNull { it.id == id }?.name ?: if (id == relay.deviceId) "This device" else id.short

    private suspend fun ask(what: Ask): Boolean {
        val q = Question(what)
        _questions.update { it + q }
        return try {
            q.answer.await()
        } finally {
            _questions.update { it - q }
        }
    }

    fun answer(q: Question, yes: Boolean) {
        q.answer.complete(yes)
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
        try {
            withTimeoutOrNull(10.minutes) {
                launch { relay.pairing.beVisible { r -> ask(Ask.Pair(r)).also { if (it) greet(r.id) } } }
                relay.pairing.nearby().collect { _nearby.value = it }
            }
        } finally {
            _nearby.value = emptyList()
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
        when {
            list.isEmpty() -> say("Nothing to send")
            list.size > Transfers.MAX_FILES -> say("That's more than ${Transfers.MAX_FILES} files. Send them in parts, or as an archive.")
            else -> relay.transfers.send(to, list)
        }
    }

    fun clearFinished() = run {
        relay.transfers.clearFinished()
        remember { emptyList() }
    }

    fun open(location: String) = run { platform.open(location) }

    fun shelveFiles(files: suspend () -> List<FileSource>) = run {
        val list = files()
        if (list.size > Shelf.MAX_FILES) return@run say("The shelf takes ${Shelf.MAX_FILES} files at a time.")
        shelf.addFiles(list)
        if (list.isNotEmpty()) say("On the shelf")
    }

    fun shelveText(text: String) = run { shelf.addText(text); say("On the shelf") }
    fun unshelve(item: ShelfItem) = run { shelf.remove(setOf(item.id)) }
    fun keep(item: ShelfItem, on: Boolean) = run { shelf.keep(item.id, on) }
    fun fetch(from: DeviceId, item: ShelfItem) = run { shelf.fetch(from, item) }
    fun send(to: DeviceId, item: ShelfItem) = if (item.text != null) sendText(to, item.text) else send(to) { shelf.sources(item) }
    fun copy(item: ShelfItem) = run { platform.clipboard.write(ClipContent(item.text ?: return@run)); say("Copied") }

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
        private const val KEY_SHELF_OFFERED = "app-shelf-offered"
        private const val MAX_HISTORY = 200
        private val json = Json { ignoreUnknownKeys = true }

        suspend fun savedSettings(store: RelayStore): Settings =
            store.get(KEY_SETTINGS)?.let { b -> runCatching { json.decodeFromString<Settings>(b.decodeToString()) }.getOrNull() } ?: Settings()
    }
}

fun explain(e: RelayError): String = when (e) {
    RelayError.DirectPathUnavailable, RelayError.IceNegotiationFailed ->
        "Relay couldn't establish a direct connection. Your files remain on this device. Try the same Wi-Fi network."
    RelayError.DisallowedPath -> "A VPN carries all of this device's traffic, so nothing was sent. Turn off its exit node, or exclude Relay in its settings."
    RelayError.DeviceOffline, RelayError.CoordinationUnavailable -> "The device can't be reached. Is Relay open there?"
    RelayError.InvitationInvalid -> "That code has expired, was used already, or is incomplete. Make a new one on the other device."
    RelayError.SourceChanged -> "That file has changed or is gone."
    RelayError.PairingRejected -> "The other device declined."
    else -> e.message
}
