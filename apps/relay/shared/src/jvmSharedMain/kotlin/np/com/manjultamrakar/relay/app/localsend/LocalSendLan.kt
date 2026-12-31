package np.com.manjultamrakar.relay.app.localsend

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.collectLatest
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
import np.com.manjultamrakar.relay.transfer.FileSource
import np.com.manjultamrakar.relay.transfer.OfferedFile
import np.com.manjultamrakar.relay.transfer.TransferStatus.Phase
import java.io.IOException
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.ServerSocket
import java.util.UUID
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class LocalSendLan(private val phone: Boolean, private val port: Int = PORT, private val hold: () -> AutoCloseable? = { null }) : LocalSend {
    private class Active(val scope: CoroutineScope, val client: LocalSendClient, val about: () -> About, val identity: Identity)

    private inner class Outgoing(override val device: String, override val peer: String, val address: InetAddress, sources: List<FileSource>) : Parcel {
        val progress = Progress(sources.sumOf { it.size })
        @Volatile var session: String? = null
        lateinit var job: Job
        override val id = UUID.randomUUID().toString()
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
    private val sockets = MutableStateFlow<Pair<MulticastSocket, List<Local>>?>(null)
    private val known = MutableStateFlow<Map<String, LocalSendDevice>>(emptyMap())
    private val _devices = MutableStateFlow<List<LocalSendDevice>>(emptyList())
    private val _parcels = MutableStateFlow<List<Parcel>>(emptyList())
    private val answering = MutableStateFlow<Set<String>>(emptySet())
    private val group = InetSocketAddress(InetAddress.getByName("224.0.0.167"), port)

    override val devices = _devices.asStateFlow()
    override val parcels = _parcels.asStateFlow()

    override suspend fun run(host: NearbyHost) = coroutineScope {
        val identity = Identity.load(host.store)
        val server = withContext(Dispatchers.IO) {
            try {
                ServerSocket(port)
            } catch (_: IOException) {
                ServerSocket(0)
            }
        }
        val about = { About(host.name, deviceModel = "Relay", deviceType = if (phone) "mobile" else "desktop", fingerprint = identity.fingerprint, port = server.localPort, relay = host.relay.value) }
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
            flow { while (true) { emit(localNetworks()); delay(5.seconds) } }.distinctUntilChanged().flowOn(Dispatchers.IO).collectLatest { listen(it, client, identity) }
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
        val socket = try {
            withContext(Dispatchers.IO) {
                MulticastSocket(port).apply {
                    timeToLive = 1
                    for (n in networks.distinctBy { it.network.name }) try {
                        joinGroup(group, n.network)
                    } catch (_: IOException) {
                    }
                }
            }
        } catch (_: IOException) {
            return
        }
        try {
            coroutineScope {
                closingWhenCancelled(socket) {
                    sockets.value = socket to networks
                    launch { announceOften() }
                    val packet = DatagramPacket(ByteArray(8192), 8192)
                    while (true) {
                        packet.length = 8192
                        socket.receive(packet)
                        val from = packet.address
                        val info = try {
                            json.decodeFromString<About>(packet.data.decodeToString(0, packet.length))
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

    private suspend fun closingWhenCancelled(socket: MulticastSocket, block: suspend () -> Unit) = coroutineScope {
        val closer = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                socket.close()
            }
        }
        try {
            withContext(Dispatchers.IO) { block() }
        } finally {
            closer.cancel()
        }
    }

    private fun answer(info: About, from: InetAddress, client: LocalSendClient) {
        val key = "${from.hostAddress}:${info.port}"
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

    private fun heard(info: About, fingerprint: String, from: InetAddress): LocalSendDevice? {
        val mine = active.value?.identity ?: return null
        if (from !is Inet4Address || fingerprint == mine.fingerprint || info.port !in 1..65535 || info.protocol != "https") return null
        val name = info.alias.filterNot { it.isISOControl() }.trim().take(100).ifEmpty { "Unknown device" }
        val device = LocalSendDevice(fingerprint, name, info.deviceType == "mobile", from.hostAddress!!, info.port, info.relay?.takeIf { it.length in 8..200 }?.let(::DeviceId))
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

    private suspend fun announce() = withContext(Dispatchers.IO) {
        val (socket, networks) = sockets.value ?: return@withContext
        val message = json.encodeToString((active.value ?: return@withContext).about().copy(announce = true)).encodeToByteArray()
        for (n in networks) try {
            synchronized(socket) {
                socket.networkInterface = n.network
                socket.send(DatagramPacket(message, message.size, group))
            }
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
                    val address = withContext(Dispatchers.IO) { InetAddress.getByName(d.address) }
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
            if (known.value.isEmpty() && !scanned) {
                scanned = true
                scan(a.client)
            }
            delay(7.seconds)
        }
    }

    private suspend fun scan(client: LocalSendClient) = coroutineScope {
        val turns = Semaphore(50)
        withContext(Dispatchers.IO) { localNetworks() }.flatMap { it.neighbours() }.distinct().map { a ->
            async { turns.withPermit { client.register(a, port, 500.milliseconds)?.let { (about, fingerprint) -> heard(about.copy(port = port), fingerprint, a) } } }
        }.awaitAll()
    }

    override suspend fun find(address: String): LocalSendDevice? {
        val text = address.trim()
        val host = text.substringBefore(':')
        val at = if (':' in text) text.substringAfter(':').toIntOrNull()?.takeIf { it in 1..65535 } ?: return null else port
        val parts = host.split('.').map { it.toIntOrNull()?.takeIf { n -> n in 0..255 } ?: return null }
        if (parts.size != 4) return null
        val ip = InetAddress.getByAddress(ByteArray(4) { parts[it].toByte() })
        val (about, fingerprint) = (active.value ?: return null).client.register(ip, at, 3.seconds) ?: return null
        return heard(about.copy(port = at), fingerprint, ip)
    }

    override fun send(to: LocalSendDevice, files: List<FileSource>, pin: suspend (Boolean) -> String?): Parcel {
        val a = active.value ?: throw RelayException(RelayError.DeviceOffline)
        val parcel = Outgoing(to.name, to.key, InetAddress.getByName(to.address), files)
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
    }
}
