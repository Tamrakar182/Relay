package np.com.manjultamrakar.relay.app.localsend

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import np.com.manjultamrakar.relay.DeviceId
import np.com.manjultamrakar.relay.RelayError
import np.com.manjultamrakar.relay.RelayException
import np.com.manjultamrakar.relay.app.BytesSource
import np.com.manjultamrakar.relay.app.LocalSend
import np.com.manjultamrakar.relay.app.LocalSendDevice
import np.com.manjultamrakar.relay.app.NearbyHost
import np.com.manjultamrakar.relay.app.Parcel
import np.com.manjultamrakar.relay.app.Progress
import np.com.manjultamrakar.relay.app.net.IOException
import np.com.manjultamrakar.relay.app.net.Identity
import np.com.manjultamrakar.relay.app.net.Ip
import np.com.manjultamrakar.relay.app.net.Listener
import np.com.manjultamrakar.relay.app.net.Local
import np.com.manjultamrakar.relay.app.net.Multicast
import np.com.manjultamrakar.relay.app.net.blocking
import np.com.manjultamrakar.relay.app.net.closingWhenCancelled
import np.com.manjultamrakar.relay.app.net.loadIdentity
import np.com.manjultamrakar.relay.app.net.localNetworks
import np.com.manjultamrakar.relay.app.net.multicastAllowed
import np.com.manjultamrakar.relay.transfer.FileSource
import np.com.manjultamrakar.relay.transfer.OfferedFile
import np.com.manjultamrakar.relay.transfer.TransferStatus.Phase
import kotlin.concurrent.Volatile
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

class LocalSendLan(private val phone: Boolean, private val port: Int = PORT, private val hold: () -> AutoCloseable? = { null }) : LocalSend {
    private class Active(val scope: CoroutineScope, val client: LocalSendClient, val about: () -> About, val identity: Identity)

    private inner class Outgoing(override val device: String, override val peer: String, val address: Ip, sources: List<FileSource>) : Parcel {
        val progress = Progress(sources.sumOf { it.size })
        @Volatile var session: String? = null
        lateinit var job: Job
        override val id = Uuid.random().toString()
        override val outgoing = true
        override val files = sources.map { OfferedFile(it.path, it.size, it.mimeType) }
        override val status = progress.status
        override val savedTo = MutableStateFlow(emptyList<String>()).asStateFlow()

        override fun cancel() {
            progress.end(Phase.Cancelled)
            job.cancel()
        }
    }

    private val active = MutableStateFlow<Active?>(null)
    private val sockets = MutableStateFlow<Pair<Multicast, List<Local>>?>(null)
    private val known = MutableStateFlow<Map<String, LocalSendDevice>>(emptyMap())
    private val _devices = MutableStateFlow<List<LocalSendDevice>>(emptyList())
    private val _parcels = MutableStateFlow<List<Parcel>>(emptyList())
    private val answering = MutableStateFlow<Set<String>>(emptySet())
    private val group = Ip.of(byteArrayOf(224.toByte(), 0, 0, 167.toByte()))

    override val devices = _devices.asStateFlow()
    override val parcels = _parcels.asStateFlow()

    override suspend fun run(host: NearbyHost) = coroutineScope {
        val identity = withContext(blocking) { loadIdentity(host.store) }
        val server = withContext(blocking) {
            try {
                Listener(port)
            } catch (_: IOException) {
                Listener(0)
            }
        }
        val about = { About(host.name, deviceModel = "Relay", deviceType = if (phone) "mobile" else "desktop", fingerprint = identity.fingerprint, port = server.port, relay = host.relay.value) }
        val client = LocalSendClient(identity, about)
        val listener = LocalSendServer(
            identity, host, about, this,
            registered = { info, from -> heard(info, info.fingerprint.uppercase(), from) },
            cancelled = { from, id -> _parcels.value.forEach { if (it is Outgoing && it.session == id && it.address == from) it.cancel() } },
            added = { p -> _parcels.update { it + p } },
        )
        val held = hold()
        active.value = Active(this, client, about, identity)
        val closer = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                server.close()
                sockets.value?.first?.close()
            }
        }
        try {
            launch {
                try {
                    listener.serve(server)
                } catch (_: IOException) {
                    currentCoroutineContext().ensureActive()
                }
            }
            flow { while (true) { emit(localNetworks()); delay(5.seconds) } }.distinctUntilChanged().flowOn(blocking).collectLatest { listen(it, client, identity) }
        } finally {
            active.value = null
            closer.cancel()
            held?.close()
            known.value = emptyMap()
            _devices.value = emptyList()
        }
    }

    private suspend fun listen(networks: List<Local>, client: LocalSendClient, identity: Identity) {
        if (networks.isEmpty()) return
        if (!multicastAllowed) while (true) {
            scan(client)
            delay(SCAN_EVERY)
        }
        val socket = try {
            withContext(blocking) { Multicast(group, port, networks) }
        } catch (_: IOException) {
            return
        }
        try {
            coroutineScope {
                closingWhenCancelled(socket::close) {
                    sockets.value = socket to networks
                    launch { announceOften() }
                    while (true) {
                        val (sender, message) = socket.receive()
                        val from = sender ?: continue
                        val info = try {
                            json.decodeFromString<About>(message.decodeToString())
                        } catch (_: IllegalArgumentException) {
                            continue
                        }
                        if (info.fingerprint.equals(identity.fingerprint, ignoreCase = true) || info.protocol != "https" || info.port !in 1..65535 || networks.none { it.reaches(from) }) continue
                        answer(info, from, client)
                    }
                }
            }
        } catch (_: IOException) {
            currentCoroutineContext().ensureActive()
        } finally {
            sockets.value = null
            socket.close()
        }
    }

    private fun answer(info: About, from: Ip, client: LocalSendClient) {
        val key = "$from:${info.port}"
        if (answering.value.size >= MAX_ANSWERS || key in answering.value) return
        answering.update { it + key }
        active.value?.scope?.launch {
            try {
                client.register(from, info.port)?.let { (about, fingerprint) -> heard(about.copy(port = info.port), fingerprint, from) }
            } finally {
                answering.update { it - key }
            }
        } ?: answering.update { it - key }
    }

    private fun heard(info: About, fingerprint: String, from: Ip): LocalSendDevice? {
        val mine = active.value?.identity ?: return null
        if (fingerprint == mine.fingerprint || info.port !in 1..65535 || info.protocol != "https") return null
        val name = info.alias.filterNot { it.isISOControl() }.trim().take(100).ifEmpty { "Unknown device" }
        val device = LocalSendDevice(fingerprint, name, info.deviceType == "mobile", from.toString(), info.port, info.relay?.takeIf { it.length in 8..200 }?.let(::DeviceId))
        known.update { if (it.size < MAX_KNOWN || fingerprint in it) it + (fingerprint to device) else it }
        publish()
        return device
    }

    private fun publish() {
        _devices.value = known.value.values.sortedWith(compareBy({ it.name.lowercase() }, { it.fingerprint }))
    }

    private suspend fun announceOften() {
        for (wait in listOf(100, 500, 2000)) {
            delay(wait.milliseconds)
            announce()
        }
    }

    private suspend fun announce() = withContext(blocking) {
        val (socket, networks) = sockets.value ?: return@withContext
        val message = json.encodeToString((active.value ?: return@withContext).about().copy(announce = true)).encodeToByteArray()
        for (n in networks) try {
            socket.send(message, n)
        } catch (_: IOException) {
        }
    }

    override suspend fun search() {
        var scanned = false
        while (true) {
            val a = active.first { it != null }!!
            announce()
            coroutineScope {
                for (d in known.value.values) launch {
                    val address = ipOf(d)
                    val found = a.client.register(address, d.port)
                    if (found == null || found.second != d.fingerprint) {
                        known.update { m -> if (m[d.fingerprint] == d) m - d.fingerprint else m }
                        publish()
                    } else {
                        heard(found.first.copy(port = d.port), d.fingerprint, address)
                    }
                }
            }
            delay(3.seconds)
            if (multicastAllowed && known.value.isEmpty() && !scanned) {
                scanned = true
                scan(a.client)
            }
            delay(7.seconds)
        }
    }

    private suspend fun scan(client: LocalSendClient) = coroutineScope {
        val turns = Semaphore(50)
        withContext(blocking) { localNetworks() }.flatMap { it.neighbours() }.distinct().map { a ->
            async { turns.withPermit { client.register(a, port, 500.milliseconds)?.let { (about, fingerprint) -> heard(about.copy(port = port), fingerprint, a) } } }
        }.awaitAll()
    }

    override suspend fun find(address: String): LocalSendDevice? {
        val text = address.trim()
        val at = if (':' in text) text.substringAfter(':').toIntOrNull()?.takeIf { it in 1..65535 } ?: return null else port
        val ip = Ip.parse(text.substringBefore(':')) ?: return null
        val (about, fingerprint) = (active.value ?: return null).client.register(ip, at, 3.seconds) ?: return null
        return heard(about.copy(port = at), fingerprint, ip)
    }

    override fun send(to: LocalSendDevice, files: List<FileSource>, pin: suspend (Boolean) -> String?): Parcel {
        val a = active.value ?: throw RelayException(RelayError.DeviceOffline)
        val parcel = Outgoing(to.name, to.key, ipOf(to), files)
        parcel.job = a.scope.launch(start = CoroutineStart.LAZY) {
            try {
                a.client.send(to, files, null, parcel.progress, pin) { parcel.session = it }
                parcel.progress.end(Phase.Completed)
            } catch (e: CancellationException) {
                parcel.progress.end(Phase.Cancelled)
                throw e
            } catch (e: Exception) {
                val error = (e as? RelayException)?.error ?: if (e is IOException) RelayError.ConnectionLost else RelayError.Internal
                parcel.progress.end(if (error == RelayError.TransferCancelled) Phase.Cancelled else Phase.Failed, error)
            }
        }
        _parcels.update { it + parcel }
        parcel.job.start()
        return parcel
    }

    override suspend fun sendText(to: LocalSendDevice, text: String, pin: suspend (Boolean) -> String?) {
        val a = active.value ?: throw RelayException(RelayError.DeviceOffline)
        val bytes = text.encodeToByteArray()
        try {
            a.client.send(to, listOf(BytesSource("message.txt", "text/plain", bytes)), text, Progress(bytes.size.toLong()), pin) {}
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            throw RelayException(RelayError.DeviceOffline, cause = e)
        }
    }

    private companion object {
        const val MAX_ANSWERS = 8
        const val MAX_KNOWN = 64
        val SCAN_EVERY = 30.seconds
    }
}
