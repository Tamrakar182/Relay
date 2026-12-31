package np.com.manjultamrakar.relay.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import np.com.manjultamrakar.relay.DeviceId
import np.com.manjultamrakar.relay.InMemoryStore
import np.com.manjultamrakar.relay.RelayError
import np.com.manjultamrakar.relay.app.localsend.LocalSendLan
import np.com.manjultamrakar.relay.transfer.FolderDestination
import np.com.manjultamrakar.relay.transfer.OfferedFile
import np.com.manjultamrakar.relay.transfer.TransferStatus.Phase
import np.com.manjultamrakar.relay.transfer.asSources
import org.junit.Assume.assumeTrue
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class LocalSendTest {
    private val dir = Files.createTempDirectory("localsend").toFile()
    private val port = ServerSocket(0).use { it.localPort }

    private inner class Person(override val name: String, scope: CoroutineScope, port: Int = this.port) : NearbyHost {
        val inbox = File(dir, name)
        val asked = MutableStateFlow<List<Pair<String, List<OfferedFile>>>>(emptyList())
        val messages = MutableStateFlow<List<Pair<String, String>>>(emptyList())
        var decide: suspend () -> Boolean = { true }
        override val relay = DeviceId("relay-of-$name")
        override val store = InMemoryStore()
        override val destination = FolderDestination(inbox)
        override suspend fun accept(sender: String, from: String, files: List<OfferedFile>, code: String?): Boolean { asked.update { it + (from to files) }; return decide() }
        override fun message(sender: String, from: String, text: String) = messages.update { it + (from to text) }
        val service = LocalSendLan(phone = false, port)
        val running = scope.launch { service.run(this@Person) }
        val searching = scope.launch { service.search() }
        suspend fun sees(name: String) = service.devices.first { l -> l.any { it.name == name } }.first { it.name == name }
        suspend fun leave() { searching.cancelAndJoin(); running.cancelAndJoin() }
    }

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun test(block: suspend CoroutineScope.() -> Unit) = runBlocking(Dispatchers.Default) { withTimeout(25.seconds) { block() } }

    private fun file(name: String, size: Int) = File(dir, name).apply { parentFile.mkdirs(); writeBytes(Random(size).nextBytes(size)) }

    private suspend fun Parcel.end() = status.first { it.phase.isFinal }

    @Test
    fun devicesFindEachOtherAndSend() = test {
        val a = Person("Ann", this)
        val b = Person("Bob", this)
        val bob = a.sees("Bob")
        assertEquals(b.relay, bob.relay)
        b.sees("Ann")
        file("trip/one é.jpg", 3_000_000); file("trip/deep/two.txt", 10); file("trip/empty", 0)
        val sent = a.service.send(bob, File(dir, "trip").asSources()) { null }
        assertEquals(Phase.Completed, sent.end().phase)
        val got = b.service.parcels.first { it.isNotEmpty() }.single()
        assertEquals(Phase.Completed, got.end().phase)
        assertEquals("Ann" to 3, got.device to got.savedTo.value.size)
        for (f in listOf("trip/one é.jpg", "trip/deep/two.txt", "trip/empty")) assertContentEquals(File(dir, f).readBytes(), File(b.inbox, f).readBytes(), f)

        a.service.sendText(bob, "hello Bob") { null }
        assertEquals("Ann" to "hello Bob", b.messages.first { it.isNotEmpty() }.single())

        b.decide = { false }
        val refused = a.service.send(bob, file("no.bin", 10).asSources()) { null }.end()
        assertEquals(Phase.Failed to RelayError.TransferRejected, refused.phase to refused.error)

        val waiting = MutableStateFlow(true)
        b.decide = { try { delay(20.seconds); true } finally { waiting.value = false } }
        val before = b.asked.value.size
        val withdrawn = a.service.send(bob, file("later.bin", 10).asSources()) { null }
        b.asked.first { it.size > before }
        withdrawn.cancel()
        waiting.first { !it }
        assertEquals(Phase.Cancelled, withdrawn.end().phase)
        assertEquals(setOf(".relay-partial", "trip"), b.inbox.list()!!.toSet() + ".relay-partial")

        val address = InetAddress.getByName(bob.address).hostAddress
        assertEquals("Bob", a.service.find("$address:${bob.port}")?.name)
        for (bad in listOf("", "bob", "1.2.3", "127.0.0.1", "$address:x")) assertNull(a.service.find(bad), bad)
        b.leave()
        a.service.devices.first { it.isEmpty() }
        a.leave()
    }

    @Test
    fun eitherSideCanStopATransfer() = test {
        val a = Person("Ann", this)
        val b = Person("Bob", this)
        val bob = a.sees("Bob")
        val big = file("big.bin", 200_000_000)
        for (side in listOf("receiver", "sender")) {
            val sent = a.service.send(bob, big.asSources()) { null }
            val got = b.service.parcels.first { l -> l.any { !it.status.value.phase.isFinal } }.last()
            got.status.first { it.bytesDone > 0 }
            if (side == "receiver") got.cancel() else sent.cancel()
            assertEquals(Phase.Cancelled, (if (side == "receiver") got else sent).end().phase, side)
            assertTrue((if (side == "receiver") sent else got).end().phase != Phase.Completed, side)
            while (File(b.inbox, ".relay-partial").list().orEmpty().isNotEmpty()) delay(10)
        }
        assertTrue(!File(b.inbox, "big.bin").exists())
        a.leave(); b.leave()
    }

    @Test
    fun worksWithTheRealLocalSend() = test {
        val cli = System.getenv("RELAY_LOCALSEND_CLI")
        assumeTrue("set RELAY_LOCALSEND_CLI", cli != null)
        val home = File(dir, "cli").apply { mkdirs() }
        val theirs = File(dir, "their-inbox").apply { mkdirs() }
        fun cli(vararg args: String) = ProcessBuilder(cli, "--alias", "Real LocalSend", "--port", "53555", "--destination", theirs.absolutePath, *args)
            .apply { environment()["XDG_CONFIG_HOME"] = home.absolutePath }.redirectErrorStream(true).directory(home)
        val a = Person("Ann", this, 53317)
        val message = cli("send", "--to", "Ann", "--text", "hi from LocalSend").redirectOutput(File(dir, "cli-text.log")).start()
        assertTrue(message.waitFor(20, TimeUnit.SECONDS))
        assertEquals("Real LocalSend" to "hi from LocalSend", withTimeout(5.seconds) { a.messages.first { it.isNotEmpty() }.single() })
        val f = file("from them.bin", 20_000_001)
        file("folder/x.txt", 100)
        val send = cli("send", "--to", "Ann", f.absolutePath, File(dir, "folder").absolutePath).redirectOutput(File(dir, "cli-send.log")).start()
        assertTrue(send.waitFor(30, TimeUnit.SECONDS) && send.exitValue() == 0, File(dir, "cli-send.log").readText())
        assertContentEquals(f.readBytes(), File(a.inbox, "from them.bin").readBytes())
        assertEquals(100, File(a.inbox, "folder/x.txt").length())

        val listening = ProcessBuilder("script", "-q", "/dev/null", cli, "--alias", "Real LocalSend", "--port", "53555", "--destination", theirs.absolutePath)
            .apply { environment()["XDG_CONFIG_HOME"] = home.absolutePath }.redirectErrorStream(true).redirectOutput(File(dir, "cli-listen.log")).start()
        try {
            while ("53555" !in File(dir, "cli-listen.log").readText()) delay(50)
            val them = a.sees("Real LocalSend")
            val mine = file("from us.bin", 30_000_001)
            val sent = a.service.send(them, mine.asSources() + File(dir, "folder").asSources()) { null }
            launch { while (!sent.status.value.phase.isFinal && sent.status.value.bytesDone == 0L) { listening.outputStream.run { write('y'.code); flush() }; delay(300) } }
            sent.end().let { assertEquals(Phase.Completed, it.phase, "${it.error} ${File(dir, "cli-listen.log").readText()}") }
            assertContentEquals(mine.readBytes(), File(theirs, "from us.bin").readBytes())
            assertEquals(listOf(100L), theirs.walk().filter { it.name.endsWith("x.txt") }.map { it.length() }.toList(), theirs.walk().toList().toString())
        } finally {
            listening.descendants().forEach { it.destroy() }
            listening.destroy()
        }
        a.leave()
    }
}
