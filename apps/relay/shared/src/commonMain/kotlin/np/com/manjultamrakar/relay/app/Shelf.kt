package np.com.manjultamrakar.relay.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import np.com.manjultamrakar.relay.ConnectionState
import np.com.manjultamrakar.relay.DeviceId
import np.com.manjultamrakar.relay.Permission
import np.com.manjultamrakar.relay.Relay
import np.com.manjultamrakar.relay.RelayError
import np.com.manjultamrakar.relay.RelayException
import np.com.manjultamrakar.relay.secureRandomBytes
import np.com.manjultamrakar.relay.services.registerService
import np.com.manjultamrakar.relay.services.service
import np.com.manjultamrakar.relay.services.servicePermission
import np.com.manjultamrakar.relay.services.serviceVersions
import np.com.manjultamrakar.relay.transfer.FileSource
import np.com.manjultamrakar.relay.transfer.transfers
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

@Serializable
data class ShelfItem(val id: String, val name: String, val size: Long, val text: String? = null, val expiresAtMillis: Long? = null)

interface ShelfStorage {
    suspend fun save(id: String, file: FileSource)

    suspend fun sources(id: String): List<FileSource>
    suspend fun delete(id: String)
}

class Shelf internal constructor(private val relay: Relay, private val storage: ShelfStorage, private val scope: CoroutineScope) {
    @Serializable
    internal class Want(val item: String, val transfer: String)

    private val lock = Mutex()
    private val _mine = MutableStateFlow<List<ShelfItem>>(emptyList())
    private val _others = MutableStateFlow<Map<DeviceId, List<ShelfItem>>>(emptyMap())
    private val asked = MutableStateFlow<Set<String>>(emptySet())

    val mine: StateFlow<List<ShelfItem>> = _mine.asStateFlow()

    val others: StateFlow<Map<DeviceId, List<ShelfItem>>> = _others.asStateFlow()

    internal fun wants(transferId: String) = transferId in asked.value

    internal suspend fun start() {
        _mine.value = relay.store.get(KEY)?.let { b -> runCatching { json.decodeFromString<List<ShelfItem>>(b.decodeToString()) }.getOrNull() }.orEmpty()
        relay.registerService(SERVICE) {
            request<Unit, List<ShelfItem>>("list") { _mine.value }
            request<Want, Boolean>("get") { want ->
                val item = _mine.value.firstOrNull { it.id == want.item && it.text == null }
                val files = item?.let { storage.sources(it.id) }.orEmpty()
                if (files.isNotEmpty()) relay.transfers.send(from, files, want.transfer)
                files.isNotEmpty()
            }
            event<Unit>("changed") { m -> scope.launch { read(m.from) } }
        }
        scope.launch {
            while (true) {
                val now = Clock.System.now().toEpochMilliseconds()
                val old = _mine.value.filter { i -> i.expiresAtMillis?.let { it <= now } == true }.map { it.id }.toSet()
                if (old.isNotEmpty()) {
                    val _ = runCatching { remove(old) }
                }
                delay(1.minutes)
            }
        }
        scope.launch {
            var before = emptySet<DeviceId>()
            relay.devices.collect { all ->
                _others.update { m -> m.filterKeys { id -> all.any { it.id == id } } }
                val here = all.filter { it.state == ConnectionState.Connected && relay.serviceVersions(it.id, SERVICE).isNotEmpty() }.map { it.id }.toSet()
                for (id in here - before) scope.launch { read(id) }
                before = here
            }
        }
    }

    private suspend fun read(from: DeviceId) {
        try {
            val list = relay.service(from, SERVICE).request<Unit, List<ShelfItem>>("list", Unit)
            _others.update { it + (from to list) }
        } catch (_: RelayException) {
        }
    }

    suspend fun addText(text: String) {
        if (text.length > MAX_TEXT) throw RelayException(RelayError.InsufficientStorage)
        val name = text.trim().lineSequence().first().take(80)
        edit { listOf(ShelfItem(newId(), name, text.encodeToByteArray().size.toLong(), text, soon())) + it }
    }

    suspend fun addFiles(files: List<FileSource>) {
        if (files.size > MAX_FILES || _mine.value.size + files.size > MAX_ITEMS) throw RelayException(RelayError.InsufficientStorage)
        for (f in files) {
            val item = ShelfItem(newId(), f.path.substringAfterLast('/'), f.size, null, soon())
            storage.save(item.id, f)
            edit { listOf(item) + it }
        }
    }

    suspend fun remove(ids: Set<String>) {
        edit { l -> l.filterNot { it.id in ids } }
        for (id in ids) storage.delete(id)
    }

    suspend fun keep(id: String, on: Boolean) = edit { l -> l.map { if (it.id == id) it.copy(expiresAtMillis = if (on) null else soon()) else it } }

    suspend fun sources(item: ShelfItem) = storage.sources(item.id)

    suspend fun fetch(from: DeviceId, item: ShelfItem) {
        val transfer = newId()
        asked.update { it + transfer }
        if (!relay.service(from, SERVICE).request<Want, Boolean>("get", Want(item.id, transfer))) {
            read(from)
            throw RelayException(RelayError.SourceChanged)
        }
    }

    private suspend fun edit(change: (List<ShelfItem>) -> List<ShelfItem>) {
        lock.withLock {
            val next = change(_mine.value)
            if (next.size > MAX_ITEMS || next.sumOf { it.text?.length ?: 0 } > MAX_ALL_TEXT) throw RelayException(RelayError.InsufficientStorage)
            relay.store.put(KEY, json.encodeToString(next).encodeToByteArray())
            _mine.value = next
        }
        for (d in relay.devices.value) if (d.state == ConnectionState.Connected && relay.serviceVersions(d.id, SERVICE).isNotEmpty()) scope.launch {
            val _ = runCatching { relay.service(d.id, SERVICE).send("changed", Unit) }
        }
    }

    companion object {
        const val SERVICE = "relay.app.shelf"

        val SEE: Permission = servicePermission(SERVICE)
        const val MAX_FILES = 100
        private const val MAX_ITEMS = 300
        private const val MAX_TEXT = 50_000
        private const val MAX_ALL_TEXT = 200_000
        private const val KEY = "app-shelf"
        private val json = Json { ignoreUnknownKeys = true }
        private fun soon() = (Clock.System.now() + 7.days).toEpochMilliseconds()
        private fun newId() = secureRandomBytes(16).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    }
}
