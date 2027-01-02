package np.com.manjultamrakar.relay.app.net

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket

internal actual typealias IOException = java.io.IOException
internal actual typealias EOFException = java.io.EOFException
internal actual typealias SocketTimeoutException = java.net.SocketTimeoutException

internal actual val blocking: CoroutineDispatcher = Dispatchers.IO

internal actual class Guard {
    actual fun <T> locked(block: () -> T): T = synchronized(this, block)
}

internal val Ip.inet: InetAddress get() = InetAddress.getByAddress(bytes)
internal val InetAddress?.ip: Ip? get() = (this as? Inet4Address)?.let { Ip.of(it.address) }
internal val Local.network: NetworkInterface? get() = NetworkInterface.getByName(name)

internal actual fun systemNetworks(): List<Local> = runCatching {
    NetworkInterface.getNetworkInterfaces().asSequence()
        .filter { n -> n.isUp && !n.isLoopback && !n.isPointToPoint && n.supportsMulticast() }
        .flatMap { n -> n.interfaceAddresses.asSequence().mapNotNull { a -> a.address.ip?.let { Local(n.name, it, a.networkPrefixLength.toInt()) } } }
        .toList()
}.getOrDefault(emptyList())

internal actual class Connection(private val raw: Socket) {
    private var input: InputStream? = null
    private var output: OutputStream? = null

    actual constructor() : this(Socket())

    init {
        if (raw.isConnected) use(raw)
    }

    private fun use(socket: Socket) {
        input = socket.getInputStream()
        output = socket.getOutputStream()
    }

    actual val local: Ip? get() = raw.localAddress.ip
    actual val remote: Ip? get() = raw.inetAddress.ip
    actual var timeoutMillis: Int = 0
        set(value) {
            field = value
            if (!raw.isClosed) raw.soTimeout = value
        }

    actual fun connect(to: Ip, port: Int, timeoutMillis: Int) {
        raw.connect(InetSocketAddress(to.inet, port), timeoutMillis)
        raw.tcpNoDelay = true
        use(raw)
    }

    actual fun secure(identity: Identity, expected: String?, server: Boolean): String? {
        val socket = identity.context(expected).socketFactory.createSocket(raw, raw.inetAddress.hostAddress, raw.port, true) as SSLSocket
        if (server) {
            socket.useClientMode = false
            socket.wantClientAuth = true
        }
        socket.startHandshake()
        use(socket)
        return try {
            fingerprintOf(socket.session.peerCertificates.first().encoded)
        } catch (_: SSLPeerUnverifiedException) {
            null
        }
    }

    actual fun read(into: ByteArray, offset: Int, length: Int): Int = (input ?: throw IOException("not connected")).read(into, offset, length)

    actual fun write(from: ByteArray, offset: Int, length: Int) = (output ?: throw IOException("not connected")).run { write(from, offset, length); flush() }

    actual fun close() = try {
        raw.close()
    } catch (_: IOException) {
    }
}

internal actual class Listener actual constructor(port: Int, address: Ip?) {
    private val server = ServerSocket(port, 50, address?.inet)
    actual val port: Int get() = server.localPort

    actual fun accept(): Connection = Connection(server.accept().apply { tcpNoDelay = true })

    actual fun close() = server.close()
}

internal actual val multicastAllowed: Boolean = true

internal actual class Multicast actual constructor(group: Ip, port: Int, networks: List<Local>) {
    private val group = InetSocketAddress(group.inet, port)
    private val packet = DatagramPacket(ByteArray(8192), 8192)
    private val socket = MulticastSocket(port).apply {
        timeToLive = 1
        for (n in networks.distinctBy { it.name }) try {
            joinGroup(this@Multicast.group, n.network)
        } catch (_: IOException) {
        }
    }

    actual fun receive(): Pair<Ip?, ByteArray> {
        packet.length = packet.data.size
        socket.receive(packet)
        return packet.address.ip to packet.data.copyOf(packet.length)
    }

    actual fun send(message: ByteArray, via: Local): Unit = synchronized(socket) {
        socket.networkInterface = via.network ?: return
        socket.send(DatagramPacket(message, message.size, group))
    }

    actual fun close() = socket.close()
}
