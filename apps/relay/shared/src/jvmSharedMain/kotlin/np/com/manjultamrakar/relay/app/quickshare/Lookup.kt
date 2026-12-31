package np.com.manjultamrakar.relay.app.quickshare

import np.com.manjultamrakar.relay.app.localsend.Local
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket

internal class Announcement(val name: String, val port: Int, val texts: Map<String, String>)

internal class Lookup(private val network: Local) : Closeable {
    private val socket = MulticastSocket(InetSocketAddress(network.address, 0)).apply {
        networkInterface = network.network
        timeToLive = 255
    }
    private val question = Dns.question(ServiceName.TYPE)

    fun ask() = socket.send(DatagramPacket(question, question.size, group))

    fun next(): Pair<InetAddress, List<Announcement>> {
        val packet = DatagramPacket(ByteArray(9000), 9000)
        while (true) {
            socket.receive(packet)
            if (packet.port == group.port && network.reaches(packet.address)) {
                return packet.address to Dns.announcements(packet.data.copyOf(packet.length), ServiceName.TYPE)
            }
            packet.length = packet.data.size
        }
    }

    override fun close() = socket.close()

}

private val group = InetSocketAddress(InetAddress.getByAddress(byteArrayOf(224.toByte(), 0, 0, 251.toByte())), 5353)

internal class Announcer(private val network: Local, private val name: String, private val port: Int, private val texts: Map<String, String>, private val heardHere: Boolean) {
    private val server = "relay-" + network.address.hostAddress!!.replace('.', '-') + ".local."

    fun announce() = send(LIFETIME_SECONDS)

    fun leave() = send(0)

    @Suppress("DEPRECATION")
    private fun send(lifetime: Int) {
        val message = Dns.announcement(ServiceName.TYPE, name, server, port, texts, network.address.address, lifetime)
        MulticastSocket(InetSocketAddress(network.address, group.port)).use { socket ->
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

internal object Dns {
    private const val A = 1
    private const val PTR = 12
    private const val TXT = 16
    private const val SRV = 33

    fun question(type: String): ByteArray = ByteArrayOutputStream().run {
        write(byteArrayOf(0, 1, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0))
        write(encoded(type))
        write(byteArrayOf(0, PTR.toByte(), 0x80.toByte(), 1))
        toByteArray()
    }

    fun announcement(type: String, name: String, server: String, port: Int, texts: Map<String, String>, address: ByteArray, lifetime: Int): ByteArray {
        fun record(owner: ByteArray, kind: Int, data: ByteArray) =
            owner + short(kind) + short(1) + short(0) + short(lifetime) + short(data.size) + data
        val instance = encoded("$name.$type")
        val about = texts.map { (key, value) -> "$key=$value".encodeToByteArray() }.fold(ByteArray(0)) { all, t -> all + t.size.toByte() + t }
        return byteArrayOf(0, 0, 0x84.toByte(), 0, 0, 0, 0, 4, 0, 0, 0, 0) +
            record(encoded(type), PTR, instance) +
            record(instance, SRV, short(0) + short(0) + short(port) + encoded(server)) +
            record(instance, TXT, about) +
            record(encoded(server), A, address)
    }

    private fun short(value: Int) = byteArrayOf((value shr 8).toByte(), value.toByte())

    private fun encoded(name: String): ByteArray =
        name.trimEnd('.').split('.').map { it.encodeToByteArray() }.fold(ByteArray(0)) { all, label -> all + label.size.toByte() + label } + 0

    fun announcements(packet: ByteArray, type: String): List<Announcement> = try {
        val ports = LinkedHashMap<String, Int>()
        val texts = HashMap<String, Map<String, String>>()
        val suffix = "." + type.trimEnd('.')
        Reader(packet).run {
            at = 2
            val isResponse = short() and 0x8000 != 0
            val questions = short()
            val records = short() + short() + short()
            repeat(questions) { name(); at += 4 }
            repeat(records) {
                val owner = name()
                val kind = short()
                at += 6
                val size = short()
                val end = at + size
                if (end > packet.size) throw IndexOutOfBoundsException()
                if (isResponse && owner.endsWith(suffix, ignoreCase = true)) {
                    val name = owner.dropLast(suffix.length)
                    if (kind == SRV) {
                        at += 4
                        ports[name] = short()
                    } else if (kind == TXT) {
                        texts[name] = texts(end)
                    }
                }
                at = end
            }
        }
        ports.mapNotNull { (name, port) -> texts[name]?.let { Announcement(name, port, it) } }
    } catch (_: IndexOutOfBoundsException) {
        emptyList()
    }

    private class Reader(private val bytes: ByteArray) {
        var at = 0

        private fun byte() = bytes[at++].toInt() and 0xff

        fun short() = (byte() shl 8) or byte()

        private fun text(size: Int): String {
            if (at + size > bytes.size) throw IndexOutOfBoundsException()
            return bytes.decodeToString(at, at + size).also { at += size }
        }

        fun name(): String {
            val labels = ArrayList<String>()
            var after = -1
            var jumps = 0
            while (true) {
                val size = byte()
                if (size == 0) break
                if (size >= 0xc0) {
                    val target = ((size and 0x3f) shl 8) or byte()
                    if (after < 0) after = at
                    if (++jumps > 16) throw IndexOutOfBoundsException()
                    at = target
                } else {
                    if (size > 63 || labels.size >= 32) throw IndexOutOfBoundsException()
                    labels += text(size)
                }
            }
            if (after >= 0) at = after
            return labels.joinToString(".")
        }

        fun texts(end: Int): Map<String, String> {
            val all = LinkedHashMap<String, String>()
            while (at < end) {
                val entry = text(byte())
                if ('=' in entry) all.putIfAbsent(entry.substringBefore('='), entry.substringAfter('='))
            }
            return all
        }
    }
}
