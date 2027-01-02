package np.com.manjultamrakar.relay.app.quickshare

import kotlinx.coroutines.flow.StateFlow
import np.com.manjultamrakar.relay.app.net.Ip
import np.com.manjultamrakar.relay.app.net.Local
import kotlin.time.Duration.Companion.seconds

internal class Announcement(val name: String, val port: Int, val texts: Map<String, String>)

internal val SEARCH_EVERY = 10.seconds

internal expect suspend fun lookUp(network: Local, hurry: StateFlow<Boolean>, found: (Ip, List<Announcement>) -> Unit)

internal expect suspend fun announce(network: Local, name: String, port: Int, texts: Map<String, String>, heardHere: Boolean)

internal object Dns {
    private const val A = 1
    private const val PTR = 12
    private const val TXT = 16
    private const val SRV = 33

    fun question(type: String): ByteArray =
        byteArrayOf(0, 1, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0) + encoded(type) + byteArrayOf(0, PTR.toByte(), 0x80.toByte(), 1)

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
                val key = entry.substringBefore('=')
                if ('=' in entry && key !in all) all[key] = entry.substringAfter('=')
            }
            return all
        }
    }
}
