package np.com.manjultamrakar.relay.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import np.com.manjultamrakar.relay.DeviceId
import np.com.manjultamrakar.relay.InMemoryStore
import np.com.manjultamrakar.relay.app.net.localNetworks
import np.com.manjultamrakar.relay.app.net.network
import np.com.manjultamrakar.relay.app.quickshare.Dns
import np.com.manjultamrakar.relay.app.quickshare.QuickShareLan
import np.com.manjultamrakar.relay.app.quickshare.ScanCode
import np.com.manjultamrakar.relay.app.quickshare.ServiceName
import np.com.manjultamrakar.relay.transfer.FolderDestination
import np.com.manjultamrakar.relay.transfer.OfferedFile
import np.com.manjultamrakar.relay.transfer.TransferStatus.Phase
import np.com.manjultamrakar.relay.transfer.asSources
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.util.Locale
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

@RunWith(AndroidJUnit4::class)
class QuickShareOnAndroidTest {
    private val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "quickshare").apply { deleteRecursively(); mkdirs() }

    private inner class Person(override val name: String, scope: CoroutineScope) : NearbyHost {
        val inbox = File(dir, name)
        val codes = MutableStateFlow<List<String?>>(emptyList())
        val messages = MutableStateFlow<List<Pair<String, String>>>(emptyList())
        override val relay = DeviceId("relay-of-$name")
        override val store = InMemoryStore()
        override val destination = FolderDestination(inbox)
        override suspend fun accept(sender: String, from: String, files: List<OfferedFile>, code: String?): Boolean {
            codes.update { it + code }
            return true
        }
        override fun message(sender: String, from: String, text: String) = messages.update { it + (from to text) }
        val service = QuickShareLan(phone = false)
        val running = scope.launch { service.run(this@Person) }
    }

    private fun announced(person: Person): QuickShareDevice {
        val network = localNetworks().first()
        MulticastSocket(5353).use { socket ->
            socket.joinGroup(InetSocketAddress(InetAddress.getByName("224.0.0.251"), 5353), network.network)
            socket.soTimeout = 10_000
            val packet = DatagramPacket(ByteArray(9000), 9000)
            while (true) {
                packet.length = 9000
                socket.receive(packet)
                val mine = Dns.announcements(packet.data.copyOf(packet.length), ServiceName.TYPE).firstOrNull { it.texts["relay"] == person.relay.value } ?: continue
                return QuickShareDevice(ServiceName.idIn(mine.name)!!, person.name, true, packet.address.hostAddress!!, mine.port)
            }
        }
    }

    @Test
    fun announcesAndExchangesFilesAndText() = runBlocking(Dispatchers.Default) {
        Locale.setDefault(Locale.forLanguageTag("ne-NP-u-nu-deva"))
        withTimeout(50.seconds) {
            val a = Person("Ann", this)
            val b = Person("Bob", this)
            val bob = async(Dispatchers.IO) { announced(b) }.await()
            val file = File(dir, "photo.jpg").apply { writeBytes(Random(1).nextBytes(3_000_000)) }
            val sent = a.service.send(bob, file.asSources())
            assertEquals(Phase.Completed, sent.status.first { it.phase.isFinal }.phase)
            assertContentEquals(file.readBytes(), File(b.inbox, "photo.jpg").readBytes())
            val code = b.codes.value.single()!!
            assertEquals(code, sent.code.value)
            assertEquals(4, code.count { it in '0'..'9' })
            a.service.sendText(bob, "hello")
            assertEquals("Ann" to "hello", b.messages.first { it.isNotEmpty() }.single())
            a.running.cancelAndJoin()
            b.running.cancelAndJoin()
        }
    }

    @Test
    fun theScanCodeCanBeMadeAndSigned() = repeat(20) {
        assertEquals(64, ScanCode().prove(Random(it).nextBytes(32)).size)
    }
}
