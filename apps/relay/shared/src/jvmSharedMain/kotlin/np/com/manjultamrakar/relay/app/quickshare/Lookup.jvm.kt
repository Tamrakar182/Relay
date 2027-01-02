package np.com.manjultamrakar.relay.app.quickshare

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import np.com.manjultamrakar.relay.app.net.IOException
import np.com.manjultamrakar.relay.app.net.Ip
import np.com.manjultamrakar.relay.app.net.Local
import np.com.manjultamrakar.relay.app.net.closingWhenCancelled
import np.com.manjultamrakar.relay.app.net.inet
import np.com.manjultamrakar.relay.app.net.ip
import np.com.manjultamrakar.relay.app.net.network
import kotlin.time.Duration.Companion.seconds
import java.io.Closeable
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket

private val ANNOUNCE_EVERY = 3.seconds
private val SCAN_EVERY = 2.seconds

internal actual suspend fun lookUp(network: Local, hurry: StateFlow<Boolean>, found: (Ip, List<Announcement>) -> Unit) {
    while (true) {
        try {
            Lookup(network).use { lookup -> search(lookup, hurry, found) }
        } catch (_: IOException) {
            currentCoroutineContext().ensureActive()
        }
        delay(SEARCH_EVERY)
    }
}

private suspend fun search(lookup: Lookup, hurry: StateFlow<Boolean>, found: (Ip, List<Announcement>) -> Unit) = coroutineScope {
    val asking = launch {
        hurry.collectLatest { fast ->
            while (true) {
                lookup.ask()
                delay(if (fast) SCAN_EVERY else SEARCH_EVERY)
            }
        }
    }
    closingWhenCancelled(lookup::close) {
        while (true) {
            val (address, announced) = lookup.next()
            ensureActive()
            found(address, announced)
        }
    }
    asking.cancel()
}

internal actual suspend fun announce(network: Local, name: String, port: Int, texts: Map<String, String>, heardHere: Boolean) {
    val announcer = Announcer(network, name, port, texts, heardHere)
    fun quietly(send: () -> Unit) = try {
        send()
    } catch (_: IOException) {
    }
    try {
        while (true) {
            quietly(announcer::announce)
            delay(ANNOUNCE_EVERY)
        }
    } finally {
        quietly(announcer::leave)
    }
}

private class Lookup(private val network: Local) : Closeable {
    private val socket = MulticastSocket(InetSocketAddress(network.address.inet, 0)).apply {
        networkInterface = network.network
        timeToLive = 255
    }
    private val question = Dns.question(ServiceName.TYPE)

    fun ask() = socket.send(DatagramPacket(question, question.size, group))

    fun next(): Pair<Ip, List<Announcement>> {
        val packet = DatagramPacket(ByteArray(9000), 9000)
        while (true) {
            socket.receive(packet)
            if (packet.port == group.port && packet.address.ip?.let(network::reaches) == true) {
                return packet.address.ip!! to Dns.announcements(packet.data.copyOf(packet.length), ServiceName.TYPE)
            }
            packet.length = packet.data.size
        }
    }

    override fun close() = socket.close()
}

private val group = InetSocketAddress(InetAddress.getByAddress(byteArrayOf(224.toByte(), 0, 0, 251.toByte())), 5353)

private class Announcer(private val network: Local, private val name: String, private val port: Int, private val texts: Map<String, String>, private val heardHere: Boolean) {
    private val server = "relay-" + network.address.toString().replace('.', '-') + ".local."

    fun announce() = send(LIFETIME_SECONDS)

    fun leave() = send(0)

    @Suppress("DEPRECATION")
    private fun send(lifetime: Int) {
        val message = Dns.announcement(ServiceName.TYPE, name, server, port, texts, network.address.bytes, lifetime)
        MulticastSocket(InetSocketAddress(network.address.inet, group.port)).use { socket ->
            socket.networkInterface = network.network
            socket.timeToLive = 255
            socket.loopbackMode = !heardHere
            socket.send(DatagramPacket(message, message.size, group))
        }
    }

    private companion object {
        const val LIFETIME_SECONDS = 120
    }
}
