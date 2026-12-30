package np.com.manjultamrakar.relay.direct

import np.com.manjultamrakar.relay.ConnectionState
import np.com.manjultamrakar.relay.DataPath
import np.com.manjultamrakar.relay.InMemoryStore
import np.com.manjultamrakar.relay.Relay
import np.com.manjultamrakar.relay.RelayConfig
import np.com.manjultamrakar.relay.messaging.Messaging
import np.com.manjultamrakar.relay.messaging.messaging
import np.com.manjultamrakar.relay.messaging.send
import np.com.manjultamrakar.relay.transfer.FolderDestination
import np.com.manjultamrakar.relay.transfer.Transfers
import np.com.manjultamrakar.relay.transfer.asSources
import np.com.manjultamrakar.relay.transfer.transfers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import java.io.File
import java.security.MessageDigest
import java.util.Random
import org.junit.Assume.assumeTrue
import org.junit.Before
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@Serializable
data class BuildCompleted(val project: String, val durationMs: Long)

class EndToEndTest {
    private val systemNetwork = setOf("lan", "system-tailscale")

    @Before
    fun needsDirectSockets() = assumeTrue("a VPN forbids direct sockets", directAllowed())

    private fun device(name: String, block: DirectBuilder.() -> Unit) = Relay.create {
        namespace = "np.com.manjultamrakar.relay.e2e"
        device { this.name = name }
        store = InMemoryStore()
        defaultPermissions = setOf(Messaging.SEND, Transfers.SEND)
        directForTest(block)
    }

    private fun scenario(coordination: Set<String>, block: DirectBuilder.() -> Unit) = runBlocking(Dispatchers.Default) {
        val dir = File.createTempFile("relay", "").apply { delete(); mkdirs() }
        val a = device("Desktop", block)
        val b = device("Phone", block)
        try {
            withTimeout(55.seconds) {
                a.start(); b.start()
                a.messaging; a.transfers
                b.transfers.receiveInto(FolderDestination(File(dir, "inbox"))) { true }
                var got: BuildCompleted? = null
                b.messaging.on<BuildCompleted>("build.completed") { got = it.payload }

                a.pairing.accept(b.pairing.createInvite())
                val path = a.devices.first { it.singleOrNull()?.path != null }.single().path!!
                println("$coordination: $path")
                assertTrue(path.coordination in coordination, "$path")
                assertEquals(DataPath.Kind.DirectLan, path.kind)
                assertTrue(path.medium != null && path.ipv6 != null, "$path")

                assertTrue(a.send(b.deviceId!!, "build.completed", BuildCompleted("Collector", 12000)).processed)
                assertEquals(BuildCompleted("Collector", 12000), got)

                val file = File(dir, "video.mp4").apply {
                    val random = Random(1)
                    outputStream().use { out -> repeat(30) { out.write(ByteArray(1_000_000).also(random::nextBytes)) } }
                }
                val t = a.transfers.send(b.deviceId!!, file.asSources())
                t.status.first { it.bytesDone > 8_000_000 }
                a.disconnect(b.deviceId!!)
                a.devices.first { it.single().state != ConnectionState.Connected }
                t.await()
                val s = a.statistics(b.deviceId!!)!!
                println("$coordination: $s")
                assertTrue(s.bytesSent > 1_000_000 && s.packetsSent > 1000 && s.packetsLost in 0..s.packetsSent, "$s")
                for (time in listOf(s.roundTrip, s.negotiation, s.pathSearch, s.handshake)) assertTrue(time!!.isPositive(), "$s")
                val ended = a.diagnostics.events.first { it.name == "connection" }
                assertTrue(ended.attributes.getValue("bytesSent").toLong() > 1_000_000, "$ended")
                assertContentEquals(digest(file), digest(File(dir, "inbox/video.mp4")))

                val trace = a.diagnostics.export()
                for (secret in listOf("Collector", "video", "tcom", "192.168", "10.0.2")) assertTrue(secret !in trace, "$secret leaked")
            }
        } finally {
            a.stop(); b.stop()
            dir.deleteRecursively()
        }
    }

    private fun digest(f: File): ByteArray = MessageDigest.getInstance("SHA-256").also { d ->
        f.inputStream().use { s ->
            val b = ByteArray(65536)
            while (true) d.update(b, 0, s.read(b).takeIf { it >= 0 } ?: break)
        }
    }.digest()

    @Test
    fun overLan() = scenario(systemNetwork) { lan(); stunServers() }

    @Test
    fun overTailcat() {
        if (!liveTests()) return
        scenario(setOf("tailcat")) { tailcat() }
    }

    @Test
    fun pairsWithANearbyDevice(): Unit = runBlocking(Dispatchers.Default) {
        val a = device("Desktop") { lan(); stunServers() }
        val b = device("Phone") { lan(); stunServers() }
        try {
            withTimeout(40.seconds) {
                a.start(); b.start()
                var there = ""
                val open = launch { b.pairing.beVisible { there = it.verificationCode; true } }
                val d = a.pairing.nearby().first { l -> l.any { it.id == b.deviceId } }.first { it.id == b.deviceId }
                assertEquals("Phone", d.name)
                assertEquals(a.pairing.pairNearby(d.id) { true }.verificationCode, there)
                open.cancel()
                assertTrue(a.devices.first { it.singleOrNull()?.path != null }.single().path!!.coordination in systemNetwork)
                a.disconnect(d.id)
                a.connect(d.id)
            }
        } finally {
            a.stop(); b.stop()
        }
    }

    @Test
    fun savedAddressesStillWorkAfterBothRestart(): Unit = runBlocking(Dispatchers.Default) {
        val stores = List(2) { InMemoryStore() }
        fun both() = stores.map { s ->
            Relay.create {
                namespace = "np.com.manjultamrakar.relay.e2e"
                store = s
                directForTest { lan(discovery = false); stunServers() }
            }
        }
        repeat(2) { round ->
            val (a, b) = both()
            try {
                withTimeout(25.seconds) {
                    a.start(); b.start()
                    if (round == 0) a.pairing.accept(b.pairing.createInvite())
                    for (d in listOf(a, b)) d.devices.first { it.singleOrNull()?.state == ConnectionState.Connected }
                    for (s in stores) while ("tcp:" !in s.get("peers")!!.decodeToString()) delay(20)
                }
            } finally {
                a.stop(); b.stop()
            }
        }
    }

    @Test
    fun tailcatTakesOverFromADeadAddress(): Unit = runBlocking(Dispatchers.Default) {
        if (!liveTests()) return@runBlocking
        val store = InMemoryStore()
        val a = device("A") { lan(discovery = false); tailcat(); stunServers() }
        fun b() = Relay.create {
            namespace = "np.com.manjultamrakar.relay.e2e"
            this.store = store
            autoConnect = false
            directForTest { lan(discovery = false); tailcat(); stunServers() }
        }
        val first = b()
        try {
            withTimeout(50.seconds) {
                a.start(); first.start()
                a.pairing.accept(first.pairing.createInvite())
                assertTrue(a.devices.first { it.singleOrNull()?.path != null }.single().path!!.coordination in systemNetwork)
                first.stop()
                store.remove("lan-port")
                val second = b()
                second.start()
                try {
                    assertEquals("tailcat", a.devices.first { it.single().path != null }.single().path!!.coordination)
                } finally {
                    second.stop()
                }
            }
        } finally {
            a.stop(); first.stop()
        }
    }

    @Test
    fun discoveryFindsAMovedDevice(): Unit = runBlocking(Dispatchers.Default) {
        val store = InMemoryStore()
        val a = device("A") { lan(); stunServers() }
        fun b() = Relay.create {
            namespace = "np.com.manjultamrakar.relay.e2e"
            this.store = store
            autoConnect = false
            directForTest { lan(); stunServers() }
        }
        val first = b()
        try {
            a.start(); first.start()
            withTimeout(20.seconds) { first.pairing.accept(a.pairing.createInvite()) }
            first.stop()
            a.devices.first { it.single().state != ConnectionState.Connected }
            val second = b()
            second.start()
            try {
                withTimeout(30.seconds) { a.devices.first { it.single().state == ConnectionState.Connected } }
            } finally {
                second.stop()
            }
        } finally {
            a.stop()
        }
    }
}
