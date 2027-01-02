@file:OptIn(ExperimentalForeignApi::class)

package np.com.manjultamrakar.relay.app.net

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.allocPointerTo
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import np.com.manjultamrakar.relay.app.net.engine.rn_free
import np.com.manjultamrakar.relay.app.net.engine.rn_local_accept
import np.com.manjultamrakar.relay.app.net.engine.rn_local_address
import np.com.manjultamrakar.relay.app.net.engine.rn_local_conn_new
import np.com.manjultamrakar.relay.app.net.engine.rn_local_connect
import np.com.manjultamrakar.relay.app.net.engine.rn_local_listen
import np.com.manjultamrakar.relay.app.net.engine.rn_local_port
import np.com.manjultamrakar.relay.app.net.engine.rn_local_read
import np.com.manjultamrakar.relay.app.net.engine.rn_local_secure
import np.com.manjultamrakar.relay.app.net.engine.rn_local_timeout
import np.com.manjultamrakar.relay.app.net.engine.rn_local_write
import platform.Foundation.NSRecursiveLock
import platform.darwin.freeifaddrs
import platform.darwin.getifaddrs
import platform.darwin.ifaddrs
import platform.posix.AF_INET
import platform.posix.IFF_LOOPBACK
import platform.posix.IFF_MULTICAST
import platform.posix.IFF_POINTOPOINT
import platform.posix.IFF_UP
import platform.posix.sockaddr
import platform.posix.sockaddr_in

internal actual open class IOException actual constructor(message: String?) : Exception(message) {
    actual constructor() : this(null)
}

internal actual open class EOFException actual constructor() : IOException()

internal actual open class SocketTimeoutException actual constructor() : IOException()

internal actual val blocking: CoroutineDispatcher = Dispatchers.IO

internal actual class Guard {
    private val lock = NSRecursiveLock()

    actual fun <T> locked(block: () -> T): T {
        lock.lock()
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }
}

private fun ip(address: CPointer<sockaddr>?): Ip? {
    if (address == null || address.pointed.sa_family.toInt() != AF_INET) return null
    val bytes = address.reinterpret<sockaddr_in>().pointed.sin_addr.ptr.reinterpret<ByteVar>()
    return Ip.of(ByteArray(4) { bytes[it] })
}

internal actual fun systemNetworks(): List<Local> = memScoped {
    val first = allocPointerTo<ifaddrs>()
    if (getifaddrs(first.ptr) != 0) return emptyList()
    try {
        generateSequence(first.value) { it.pointed.ifa_next }.map { it.pointed }.mapNotNull { i ->
            val flags = i.ifa_flags.toInt()
            if (flags and IFF_UP == 0 || flags and IFF_MULTICAST == 0 || flags and (IFF_LOOPBACK or IFF_POINTOPOINT) != 0) return@mapNotNull null
            val address = ip(i.ifa_addr) ?: return@mapNotNull null
            val mask = i.ifa_netmask?.reinterpret<sockaddr_in>()?.pointed?.sin_addr?.ptr?.reinterpret<ByteVar>() ?: return@mapNotNull null
            Local(i.ifa_name?.toKString().orEmpty(), address, Ip.of(ByteArray(4) { mask[it] }).number.countOneBits())
        }.toList()
    } finally {
        freeifaddrs(first.value)
    }
}

private const val ENDED = -2L
private const val TIMED_OUT = -3L

private fun checked(result: Long): Long = when {
    result >= 0 -> result
    result == ENDED -> throw EOFException()
    result == TIMED_OUT -> throw SocketTimeoutException()
    else -> throw IOException("connection failed")
}

internal actual class Connection(private val handle: Long) {
    actual constructor() : this(rn_local_conn_new())

    actual val local: Ip? get() = address(0)
    actual val remote: Ip? get() = address(1)
    actual var timeoutMillis: Int = 0
        set(value) {
            field = value
            rn_local_timeout(handle, value.toLong())
        }

    private fun address(remote: Long): Ip? {
        val text = ByteArray(16)
        val n = text.usePinned { rn_local_address(handle, remote, it.addressOf(0), text.size.toLong()) }
        return if (n > 0) Ip.parse(text.decodeToString(0, n.toInt())) else null
    }

    actual fun connect(to: Ip, port: Int, timeoutMillis: Int) {
        to.toString().encodeToByteArray().lend { host, size -> checked(rn_local_connect(handle, host, size, port.toLong(), timeoutMillis.toLong())) }
    }

    actual fun secure(identity: Identity, expected: String?, server: Boolean): String? {
        val peer = ByteArray(64)
        val n = identity.key.lend { key, keySize ->
            identity.certificate.lend { certificate, certificateSize ->
                expected.orEmpty().encodeToByteArray().lend { wanted, wantedSize ->
                    peer.lend { out, size -> checked(rn_local_secure(handle, key, keySize, certificate, certificateSize, wanted, wantedSize, if (server) 1 else 0, out, size)) }
                }
            }
        }
        return if (n > 0) peer.decodeToString(0, n.toInt()) else null
    }

    actual fun read(into: ByteArray, offset: Int, length: Int): Int {
        val n = into.usePinned { rn_local_read(handle, it.addressOf(offset), length.toLong()) }
        return if (n == ENDED) -1 else checked(n).toInt()
    }

    actual fun write(from: ByteArray, offset: Int, length: Int) {
        if (length > 0) from.usePinned { checked(rn_local_write(handle, it.addressOf(offset), length.toLong())) }
    }

    actual fun close() = rn_free(handle)
}

internal actual class Listener actual constructor(port: Int, address: Ip?) {
    private val handle = address?.toString().orEmpty().encodeToByteArray().lend { host, size -> checked(rn_local_listen(host, size, port.toLong())) }
    actual val port: Int = checked(rn_local_port(handle)).toInt()

    actual fun accept(): Connection = Connection(checked(rn_local_accept(handle)))

    actual fun close() = rn_free(handle)
}

internal actual val multicastAllowed: Boolean = false

internal actual class Multicast actual constructor(group: Ip, port: Int, networks: List<Local>) {
    actual fun receive(): Pair<Ip?, ByteArray> = throw IOException("not allowed")
    actual fun send(message: ByteArray, via: Local): Unit = throw IOException("not allowed")
    actual fun close() = Unit
}
