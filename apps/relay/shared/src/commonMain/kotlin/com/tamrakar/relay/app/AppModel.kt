package com.tamrakar.relay.app

import com.tamrakar.relay.ConnectionState
import com.tamrakar.relay.Device
import com.tamrakar.relay.Invitation
import com.tamrakar.relay.DeviceId
import com.tamrakar.relay.NearbyDevice
import com.tamrakar.relay.PairingRequest
import com.tamrakar.relay.Permission
import com.tamrakar.relay.Registration
import com.tamrakar.relay.Relay
import com.tamrakar.relay.RelayConfig
import com.tamrakar.relay.RelayError
import com.tamrakar.relay.RelayException
import com.tamrakar.relay.RelayStore
import com.tamrakar.relay.clipboard.Clip
import com.tamrakar.relay.clipboard.ClipContent
import com.tamrakar.relay.clipboard.Clipboard
import com.tamrakar.relay.clipboard.SystemClipboard
import com.tamrakar.relay.clipboard.clipboard
import com.tamrakar.relay.messaging.Messaging
import com.tamrakar.relay.transfer.FileDestination
import com.tamrakar.relay.transfer.FileSource
import com.tamrakar.relay.transfer.Offer
import com.tamrakar.relay.transfer.Transfer
import com.tamrakar.relay.transfer.TransferStatus
import com.tamrakar.relay.transfer.Transfers
import com.tamrakar.relay.transfer.transfers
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
    /** The system's own colors, where it has them. */
    val systemColors: Boolean = true,
    /** The color that others are made from, in degrees. Null for Relay's own. */
    val hue: Int? = null,
    val vivid: Boolean = true,
    val roundLetters: Boolean = true,
    val syncClipboard: Boolean = false,
    /** Accept files from paired devices without asking. */
    val acceptFiles: Boolean = true,
    /** Keep going when the window is closed. */
    val background: Boolean = true,
    /** Start with the computer or phone, without a window. */
    val autostart: Boolean = false,
    /** Listen for the global shortcut that sends the clipboard. */
    val shortcut: Boolean = false,
)

enum class Outcome { Done, Failed, Cancelled }

/** A finished transfer, remembered after a restart. */
@Serializable
data class Past(
    val id: String,
    val device: String,
    val outgoing: Boolean,
    /** The first file, and how many there were. */
    val name: String,
    val count: Int,
    val bytes: Long,
    val outcome: Outcome,
    val atMillis: Long,
    /** Where a single received file is. */
    val location: String? = null,
)

/** What the app needs from the system it runs on. */
interface AppPlatform {
    val clipboard: SystemClipboard

    /** Null if copying on this system can be noticed at any time. */
    val clipboardLimit: String?
    val destination: FileDestination
    val shelf: ShelfStorage
    fun configure(builder: RelayConfig.Builder)

    /** Opens a received file, given where [FileDestination] put it. */
    fun open(location: String)
}

/** Files that arrived. [location] is where the first one is. */
class Received(val from: String, val count: Int, val name: String, val location: String) {
    val what: String get() = if (count == 1) name else "$count files"
}

/** Something a person has to answer before a device can go on. */
sealed interface Ask {
    class Pair(val request: PairingRequest) : Ask
    class Files(val offer: Offer, val from: String) : Ask
}

/** A device this one is waiting to be let in by. Both show the same [code]. [problem] says why it failed. */
class Joining(val name: String?, val code: String?, val problem: String? = null)

/** The app's state and actions. Uses only Relay's public API. */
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

    val relay: Relay = Relay.create {
        namespace = "com.tamrakar.relay.app"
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
    val questions: StateFlow<List<Question>> = _questions.asStateFlow()
    val settings: StateFlow<Settings> = _settings.asStateFlow()
    val ready: StateFlow<Boolean> = _ready.asStateFlow()

    /** The open invitation, or null before it's made and once it's used or expired. */
    val invitation: StateFlow<Invitation?> = _invitation.asStateFlow()

    /** Set while this device is trying to pair with another. */
    val joining: StateFlow<Joining?> = _joining.asStateFlow()

    /** Devices on this network with their pairing screen open, while [seekNearby] runs. */
    val nearby: StateFlow<List<NearbyDevice>> = _nearby.asStateFlow()

    /** Finished transfers, newest first, including those still in [transfers]. */
    val history: StateFlow<List<Past>> = _history.asStateFlow()

    /** Files as they finish arriving. */
    val received: SharedFlow<Received> = _received.asSharedFlow()

    /** Short messages to show once. */
    val messages: Flow<String> = notes.receiveAsFlow()

    fun start() {
        run {
            _history.value = relay.store.get(KEY_HISTORY)?.let { b -> runCatching { json.decodeFromString<List<Past>>(b.decodeToString()) }.getOrNull() }.orEmpty()
            scope.launch { watchTransfers() }
            _settings.value = savedSettings(relay.store)
            relay.transfers.receiveInto(platform.destination) { offer ->
                shelf.wants(offer.transferId) || _settings.value.acceptFiles || ask(Ask.Files(offer, nameOf(offer.from)))
            }
            relay.clipboard.loadPinned()
            shelf.start()
            relay.start()
            // Devices paired before there was a shelf.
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

    /** Says so once a device that was just approved is there. */
    private fun greet(id: DeviceId) = run {
        // The other person may still be comparing digits.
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

    // Pairing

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

    /** Withdraws an invitation that nobody used. */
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
        if (join?.isActive == true) return // a camera sees the same code many times
        _joining.value = Joining(null, null)
        join = run {
            try {
                val r = relay.pairing.accept(code.trim()) { name, digits -> _joining.value = Joining(name, digits) }
                _joining.value = null
                say("Paired with ${r.name}")
            } catch (e: RelayException) {
                _joining.value = Joining(null, null, explain(e.error)) // stays until it's been read
            }
        }
    }

    /** Shows this device to others nearby and finds them. Stops by itself in case the screen is left open. */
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

    /** Leaves pairing, refusing whoever is waiting to be let in. */
    fun stopPairing() {
        stopJoining()
        for (q in _questions.value) if (q.ask is Ask.Pair) answer(q, false)
    }

    fun stopJoining() {
        join?.cancel()
        _joining.value = null
    }

    // Devices

    fun connect(d: Device) = run { relay.connect(d.id) }
    fun disconnect(d: Device) = relay.disconnect(d.id)
    fun remove(d: Device) = run { relay.remove(d.id); say("Removed ${d.name}") }
    fun rename(d: Device, name: String) = run { relay.rename(d.id, name.ifBlank { null }) }
    fun allow(d: Device, p: Permission, on: Boolean) = run { relay.setPermissions(d.id, if (on) d.permissions + p else d.permissions - p) }

    /**
     * What Relay knows about a connection, for a bug report. Holds no names,
     * addresses or contents.
     */
    fun copyReport(d: Device) = run {
        val events = relay.diagnostics.events.replayCache.filter { it.peer == d.id.short || it.peer == null }.takeLast(200)
        val now = listOf(
            "state" to d.state.name, "error" to d.lastError?.name, "path" to d.path?.kind?.name, "interface" to d.path?.networkInterface,
            "found by" to d.path?.coordination, "round trip" to d.path?.roundTrip?.toString(), "other device" to d.platform.name,
        ).mapNotNull { (k, v) -> v?.let { "$k: $it" } }
        platform.clipboard.write(ClipContent(now.joinToString("\n") + "\n" + events.joinToString("\n") { json.encodeToString(it) }))
        say("Copied the report")
    }

    // Files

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

    // Shelf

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

    // Clipboard

    fun sendText(to: DeviceId, text: String) = run {
        relay.clipboard.send(to, relay.clipboard.add(ClipContent(text)))
        say("Sent to ${nameOf(to)}")
    }

    /** Sends what's on the clipboard, because the person asked to. */
    fun sendClipboard(to: DeviceId) = run {
        val c = platform.clipboard.read() ?: return@run say("The clipboard is empty")
        relay.clipboard.send(to, relay.clipboard.add(c))
        say("Sent to ${nameOf(to)}")
    }

    /**
     * Sends what's on the clipboard to every connected device, giving one up to
     * [wait] to connect. Returns what to tell the person.
     */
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
    }

    private fun applySync() {
        val on = _settings.value.syncClipboard
        if (on && sync == null) sync = relay.clipboard.sync(platform.clipboard)
        if (!on) sync = sync?.cancel().let { null }
    }

    fun say(text: String) {
        notes.trySend(text)
    }

    /** Runs an action, telling the person if it fails. */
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

        /** Settings from the last run, for what must be known before the app starts. */
        suspend fun savedSettings(store: RelayStore): Settings =
            store.get(KEY_SETTINGS)?.let { b -> runCatching { json.decodeFromString<Settings>(b.decodeToString()) }.getOrNull() } ?: Settings()
    }
}

/** What a person can do about a failure. */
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
