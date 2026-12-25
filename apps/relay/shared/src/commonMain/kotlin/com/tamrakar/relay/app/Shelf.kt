package com.tamrakar.relay.app

import com.tamrakar.relay.ConnectionState
import com.tamrakar.relay.DeviceId
import com.tamrakar.relay.Permission
import com.tamrakar.relay.Relay
import com.tamrakar.relay.RelayError
import com.tamrakar.relay.RelayException
import com.tamrakar.relay.secureRandomBytes
import com.tamrakar.relay.services.registerService
import com.tamrakar.relay.services.service
import com.tamrakar.relay.services.servicePermission
import com.tamrakar.relay.services.serviceVersions
import com.tamrakar.relay.transfer.FileSource
import com.tamrakar.relay.transfer.transfers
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
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

/** Text, or a file if [text] is null. */
@Serializable
data class ShelfItem(val id: String, val name: String, val size: Long, val text: String? = null, /** Null to keep it. */ val expiresAtMillis: Long? = null)

/** Holds this device's copies of files on the shelf. */
interface ShelfStorage {
    suspend fun save(id: String, file: FileSource)

    /** The copy, ready to send, or nothing if it's gone. */
    suspend fun sources(id: String): List<FileSource>
    suspend fun delete(id: String)
}

/**
 * Things put aside for any of a person's devices. Each device holds its own and
 * shows them to the others, which fetch a file straight from it when wanted.
 * There is no shared copy, so there's nothing to reconcile.
 */
class Shelf internal constructor(private val relay: Relay, private val storage: ShelfStorage, private val scope: CoroutineScope) {
    @Serializable
    internal class Want(val item: String, val transfer: String)

    private val lock = Mutex()
    private val _mine = MutableStateFlow<List<ShelfItem>>(emptyList())
    private val _others = MutableStateFlow<Map<DeviceId, List<ShelfItem>>>(emptyMap())
    private val asked = MutableStateFlow<Set<String>>(emptySet())

    /** What this device holds, newest first. */
    val mine: StateFlow<List<ShelfItem>> = _mine.asStateFlow()

    /** What the others held when last connected. */
    val others: StateFlow<Map<DeviceId, List<ShelfItem>>> = _others.asStateFlow()

    /** Whether this device asked for the files in a transfer. */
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
                if (old.isNotEmpty()) runCatching { remove(old) }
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
            // It's read again when the device returns or changes something.
        }
    }

    suspend fun addText(text: String) {
        if (text.length > MAX_TEXT) throw RelayException(RelayError.InsufficientStorage)
        val name = text.trim().lineSequence().first().take(80)
        edit { listOf(ShelfItem(newId(), name, text.encodeToByteArray().size.toLong(), text, soon())) + it }
    }

    /** Copies the files, so the originals may change or go. */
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

    /** Keeps an item until it's removed, or lets it expire again. */
    suspend fun keep(id: String, on: Boolean) = edit { l -> l.map { if (it.id == id) it.copy(expiresAtMillis = if (on) null else soon()) else it } }

    suspend fun sources(item: ShelfItem) = storage.sources(item.id)

    /** Asks its device to send a file here. */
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
            // The list travels in one message.
            if (next.size > MAX_ITEMS || next.sumOf { it.text?.length ?: 0 } > MAX_ALL_TEXT) throw RelayException(RelayError.InsufficientStorage)
            relay.store.put(KEY, json.encodeToString(next).encodeToByteArray())
            _mine.value = next
        }
        for (d in relay.devices.value) if (d.state == ConnectionState.Connected && relay.serviceVersions(d.id, SERVICE).isNotEmpty()) scope.launch {
            runCatching { relay.service(d.id, SERVICE).send("changed", Unit) }
        }
    }

    companion object {
        const val SERVICE = "relay.app.shelf"

        /** Lets a device see and fetch what's on this one's shelf. */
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
