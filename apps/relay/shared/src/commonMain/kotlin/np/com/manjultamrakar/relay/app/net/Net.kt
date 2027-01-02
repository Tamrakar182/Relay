package np.com.manjultamrakar.relay.app.net

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal expect open class IOException : Exception {
    constructor()
    constructor(message: String?)
}

internal expect open class EOFException() : IOException

internal expect open class SocketTimeoutException() : IOException

internal expect val blocking: CoroutineDispatcher

internal expect class Guard() {
    fun <T> locked(block: () -> T): T
}

internal data class Ip(val number: Int) {
    val bytes get() = ByteArray(4) { (number ushr (24 - 8 * it)).toByte() }

    override fun toString() = bytes.joinToString(".") { (it.toInt() and 0xff).toString() }

    companion object {
        fun of(bytes: ByteArray) = Ip(bytes.fold(0) { n, b -> (n shl 8) or (b.toInt() and 0xff) })

        fun parse(text: String): Ip? {
            val parts = text.split('.').map { it.toIntOrNull()?.takeIf { n -> n in 0..255 } ?: return null }
            return if (parts.size == 4) of(ByteArray(4) { parts[it].toByte() }) else null
        }
    }
}

internal data class Local(val name: String, val address: Ip, private val prefix: Int) {
    private val mask get() = if (prefix == 0) 0 else -1 shl (32 - prefix)

    fun reaches(other: Ip) = address.number and mask == other.number and mask

    fun neighbours(): List<Ip> {
        val base = address.number and 0xffffff00.toInt()
        return (1..254).map { Ip(base or it) }.filter { it != address && reaches(it) }
    }
}

private val virtual = listOf("tun", "tap", "wg", "ppp", "ipsec", "tailscale", "utun", "dummy", "zt", "feth", "docker", "veth", "br-", "virbr", "vmnet", "vboxnet", "rmnet", "ccmni")

internal expect fun systemNetworks(): List<Local>

internal fun localNetworks(): List<Local> = systemNetworks().filter { n -> virtual.none(n.name::startsWith) }

internal expect class Connection() {
    val local: Ip?
    val remote: Ip?
    var timeoutMillis: Int
    fun connect(to: Ip, port: Int, timeoutMillis: Int)

    fun secure(identity: Identity, expected: String?, server: Boolean): String?
    fun read(into: ByteArray, offset: Int, length: Int): Int
    fun write(from: ByteArray, offset: Int, length: Int)
    fun close()
}

internal fun Connection.isNear(): Boolean {
    val here = local ?: return false
    val there = remote ?: return false
    return localNetworks().any { it.address == here && it.reaches(there) }
}

internal expect class Listener(port: Int, address: Ip? = null) {
    val port: Int
    fun accept(): Connection
    fun close()
}

internal expect val multicastAllowed: Boolean

internal expect class Multicast(group: Ip, port: Int, networks: List<Local>) {
    fun receive(): Pair<Ip?, ByteArray>
    fun send(message: ByteArray, via: Local)
    fun close()
}

internal suspend fun <T> closingWhenCancelled(close: () -> Unit, block: suspend () -> T): T = coroutineScope {
    val closer = launch(start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            close()
        }
    }
    try {
        withContext(blocking) { block() }
    } catch (e: IOException) {
        ensureActive()
        throw e
    } finally {
        closer.cancel()
    }
}

internal class Input(private val connection: Connection, size: Int) {
    private val buffer = ByteArray(size)
    private var at = 0
    private var end = 0

    private fun fill(): Boolean {
        val n = connection.read(buffer, 0, buffer.size)
        at = 0
        end = maxOf(n, 0)
        return n > 0
    }

    fun read(): Int = if (at == end && !fill()) -1 else buffer[at++].toInt() and 0xff

    fun unread() {
        at--
    }

    fun read(into: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (at == end) {
            if (length >= buffer.size) return connection.read(into, offset, length)
            if (!fill()) return -1
        }
        val n = minOf(length, end - at)
        buffer.copyInto(into, offset, at, at + n)
        at += n
        return n
    }

    fun readFully(into: ByteArray) {
        var done = 0
        while (done < into.size) {
            val n = read(into, done, into.size - done)
            if (n < 0) throw EOFException()
            done += n
        }
    }

    fun readInt(): Int = ByteArray(4).also(::readFully).fold(0) { n, b -> (n shl 8) or (b.toInt() and 0xff) }
}

internal class Output(private val connection: Connection, size: Int) {
    private val buffer = ByteArray(size)
    private var filled = 0

    fun write(from: ByteArray, offset: Int = 0, length: Int = from.size) {
        if (length > buffer.size - filled) flush()
        if (length >= buffer.size) return connection.write(from, offset, length)
        from.copyInto(buffer, filled, offset, offset + length)
        filled += length
    }

    fun writeInt(value: Int) = write(ByteArray(4) { (value ushr (24 - 8 * it)).toByte() })

    fun flush() {
        if (filled == 0) return
        val n = filled
        filled = 0
        connection.write(buffer, 0, n)
    }
}
