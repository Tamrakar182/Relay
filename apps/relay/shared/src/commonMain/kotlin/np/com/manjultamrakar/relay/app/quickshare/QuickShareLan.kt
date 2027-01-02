package np.com.manjultamrakar.relay.app.quickshare

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import np.com.manjultamrakar.relay.RelayError
import np.com.manjultamrakar.relay.RelayException
import np.com.manjultamrakar.relay.app.NearbyHost
import np.com.manjultamrakar.relay.app.Parcel
import np.com.manjultamrakar.relay.app.Progress
import np.com.manjultamrakar.relay.app.QuickShare
import np.com.manjultamrakar.relay.app.QuickShareDevice
import np.com.manjultamrakar.relay.app.net.Connection
import np.com.manjultamrakar.relay.app.net.IOException
import np.com.manjultamrakar.relay.app.net.Ip
import np.com.manjultamrakar.relay.app.net.Listener
import np.com.manjultamrakar.relay.app.net.Local
import np.com.manjultamrakar.relay.app.net.blocking
import np.com.manjultamrakar.relay.app.net.closingWhenCancelled
import np.com.manjultamrakar.relay.app.net.isNear
import np.com.manjultamrakar.relay.app.net.localNetworks
import np.com.manjultamrakar.relay.transfer.FileSource
import np.com.manjultamrakar.relay.transfer.OfferedFile
import np.com.manjultamrakar.relay.transfer.TransferStatus.Phase
import kotlin.concurrent.Volatile
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlin.uuid.Uuid

internal class QuickShareParcel(override val device: String, override val outgoing: Boolean, override val files: List<OfferedFile>, private val scope: CoroutineScope, override val peer: String? = null) : Parcel {
    private val locations = MutableStateFlow<List<String>>(emptyList())
    private val shownCode = MutableStateFlow<String?>(null)
    val progress = Progress(files.sumOf { it.size })
    lateinit var job: Job
    @Volatile var link: Link? = null
        set(value) {
            field = value
            shownCode.value = value?.code
        }
    override val id = Uuid.random().toString()
    override val status = progress.status
    override val savedTo = locations.asStateFlow()
    override val code = shownCode.asStateFlow()

    fun saved(location: String) = locations.update { it + location }

    fun failed(e: Throwable) {
        val error = when (e) {
            is CancellationException -> RelayError.TransferCancelled
            is RelayException -> e.error
            is IOException -> RelayError.ConnectionLost
            else -> RelayError.Internal
        }
        if (error == RelayError.TransferCancelled) progress.end(Phase.Cancelled) else progress.end(Phase.Failed, error)
    }

    override fun cancel() {
        progress.end(Phase.Cancelled)
        val telling = scope.launch(blocking) {
            try {
                link?.run { send(Sharing(Sharing.CANCEL)); sayGoodbye() }
            } catch (_: IOException) {
            }
            job.cancel()
        }
        scope.launch {
            delay(1.seconds)
            job.cancel()
            telling.cancel()
        }
    }
}

class QuickShareLan(private val phone: Boolean) : QuickShare {
    private val kind = if (phone) Endpoint.PHONE else Endpoint.LAPTOP
    private class Active(val scope: CoroutineScope, val host: NearbyHost, val id: String)
    private class Found(val endpoint: Endpoint, val device: QuickShareDevice, val seen: TimeMark)

    private val active = MutableStateFlow<Active?>(null)
    private val found = MutableStateFlow<Map<String, Found>>(emptyMap())
    private val _devices = MutableStateFlow<List<QuickShareDevice>>(emptyList())
    private val _parcels = MutableStateFlow<List<Parcel>>(emptyList())
    private val scans = MutableStateFlow<Map<String, ScanCode>>(emptyMap())
    private val scanning = MutableStateFlow(false)
    private val places = Semaphore(MAX_CONNECTIONS)
    override val devices = _devices.asStateFlow()
    override val parcels = _parcels.asStateFlow()

    override suspend fun run(host: NearbyHost) = coroutineScope {
        val id = ServiceName.newId()
        active.value = Active(this, host, id)
        try {
            flow { while (true) { emit(localNetworks()); delay(5.seconds) } }.distinctUntilChanged().flowOn(blocking).collectLatest { serveOn(it, host, id, this) }
        } finally {
            active.value = null
        }
    }

    private suspend fun serveOn(networks: List<Local>, host: NearbyHost, id: String, transfers: CoroutineScope): Unit = withContext(blocking) {
        val about = mapOf(ENDPOINT to base64(Endpoint(host.name, kind).encode()), RELAY to host.relay.value)
        val servers = ArrayList<Listener>()
        try {
            for (n in networks) {
                launch { search(n, id) }
                val server = try {
                    Listener(0, n.address)
                } catch (_: IOException) {
                    continue
                }
                servers += server
                launch { serve(server, host, transfers) }
                launch { announce(n, ServiceName.of(id), server.port, about, heardHere = !phone) }
            }
            awaitCancellation()
        } finally {
            servers.forEach { it.close() }
            found.value = emptyMap()
            publish()
        }
    }

    private suspend fun search(network: Local, mine: String) = coroutineScope {
        launch {
            while (true) {
                delay(FORGET_EVERY)
                found.update { all -> all.filterValues { it.seen.elapsedNow() < FORGET_AFTER } }
                publish()
            }
        }
        lookUp(network, scanning) { address, announced ->
            if (!phone || address != network.address) {
                for (a in announced) add(a, address, mine)
                publish()
            }
        }
    }

    private fun add(announced: Announcement, address: Ip, mine: String) {
        val id = ServiceName.idIn(announced.name) ?: return
        val endpoint = announced.texts[ENDPOINT]?.let(::fromBase64)?.let(Endpoint::decode) ?: return
        if (id == mine || RELAY in announced.texts || announced.port == 0) return
        val isPhone = endpoint.kind == Endpoint.PHONE || endpoint.kind == Endpoint.TABLET || endpoint.kind == Endpoint.FOLDABLE
        val device = QuickShareDevice(id, endpoint.name.orEmpty(), isPhone, address.toString(), announced.port)
        val now = Found(endpoint, device, TimeSource.Monotonic.markNow())
        found.update { if (it.size < MAX_FOUND || announced.name in it) it + (announced.name to now) else it }
    }

    private fun publish() {
        _devices.value = found.value.values.map { it.device }.filter { it.name.isNotEmpty() }.sortedWith(compareBy({ it.name.lowercase() }, { it.id }))
    }

    private suspend fun serve(server: Listener, host: NearbyHost, transfers: CoroutineScope) {
        while (true) {
            val socket = try {
                withContext(blocking) { server.accept() }
            } catch (_: IOException) {
                currentCoroutineContext().ensureActive()
                delay(1.seconds)
                continue
            }
            if (!socket.isNear() || !places.tryAcquire()) {
                withContext(blocking) { socket.close() }
                continue
            }
            transfers.launch {
                try {
                    closingWhenCancelled(socket::close) { receive(socket, host, transfers) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                } finally {
                    withContext(NonCancellable + blocking) { socket.close() }
                    places.release()
                }
            }
        }
    }

    private suspend fun receive(socket: Connection, host: NearbyHost, scope: CoroutineScope) {
        val link = Link.accept(socket)
        val job = currentCoroutineContext()[Job]!!
        Receiving(link, host, socket.remote.toString()) { name, files ->
            QuickShareParcel(name, false, files, scope).also { p ->
                p.job = job
                p.link = link
                _parcels.update { it + p }
            }
        }.run()
    }

    override suspend fun awaitScan(show: (String) -> Unit): QuickShareDevice {
        active.first { it != null }
        val code = withContext(Dispatchers.Default) { ScanCode() }
        show(code.link)
        val (match, name) = try {
            scanning.value = true
            found.mapNotNull { all -> all.values.firstNotNullOfOrNull { f -> code.nameOf(f.endpoint)?.let { f to it } } }.first()
        } finally {
            scanning.value = false
        }
        scans.value = mapOf(match.device.id to code)
        return match.device.copy(name = name.ifEmpty { "Android device" })
    }

    private suspend fun <T> connected(a: Active, to: QuickShareDevice, block: suspend (Link, ScanCode?) -> T): T {
        val socket = Connection()
        return closingWhenCancelled(socket::close) {
            val address = Ip.parse(to.address) ?: throw RelayException(RelayError.DeviceOffline)
            socket.connect(address, to.port, 5_000)
            if (!socket.isNear()) throw RelayException(RelayError.DisallowedPath)
            block(Link.connect(socket, a.id, Endpoint(a.host.name, kind), Endpoint(to.name, if (to.phone) Endpoint.PHONE else Endpoint.LAPTOP)), scans.value[to.id])
        }
    }

    override fun send(to: QuickShareDevice, files: List<FileSource>): Parcel {
        val a = active.value ?: throw RelayException(RelayError.DeviceOffline)
        val parcel = QuickShareParcel(to.name, true, files.map { OfferedFile(it.path, it.size, it.mimeType) }, a.scope, to.key)
        parcel.job = a.scope.launch(start = CoroutineStart.LAZY) {
            try {
                connected(a, to) { link, scan ->
                    parcel.link = link
                    link.sendFiles(files, scan, parcel.progress)
                }
                parcel.progress.end(Phase.Completed)
            } catch (e: CancellationException) {
                parcel.failed(e)
                throw e
            } catch (e: Exception) {
                parcel.failed(e)
            }
        }
        _parcels.update { it + parcel }
        parcel.job.start()
        return parcel
    }

    override suspend fun sendText(to: QuickShareDevice, text: String) {
        val a = active.value ?: throw RelayException(RelayError.DeviceOffline)
        try {
            connected(a, to) { link, scan -> link.sendText(text, scan) }
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            throw RelayException(RelayError.DeviceOffline, cause = e)
        }
    }

    private companion object {
        const val ENDPOINT = "n"
        const val RELAY = "relay"
        const val MAX_FOUND = 64
        val FORGET_EVERY = 2.seconds
        val FORGET_AFTER = 35.seconds
        const val MAX_CONNECTIONS = 16
    }
}
