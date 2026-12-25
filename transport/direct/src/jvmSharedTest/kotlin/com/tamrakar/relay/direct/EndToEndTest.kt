package com.tamrakar.relay.direct

import com.tamrakar.relay.ConnectionState
import com.tamrakar.relay.DataPath
import com.tamrakar.relay.InMemoryStore
import com.tamrakar.relay.Relay
import com.tamrakar.relay.RelayConfig
import com.tamrakar.relay.messaging.Messaging
import com.tamrakar.relay.messaging.messaging
import com.tamrakar.relay.messaging.send
import com.tamrakar.relay.transfer.FolderDestination
import com.tamrakar.relay.transfer.Transfers
import com.tamrakar.relay.transfer.asSources
import com.tamrakar.relay.transfer.transfers
import kotlinx.coroutines.Dispatchers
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

/** The whole SDK over the native engine, with two devices in one process. */
class EndToEndTest {
    @Before
    fun needsDirectSockets() = assumeTrue("a VPN forbids direct sockets", directAllowed())

    private fun device(name: String, block: DirectBuilder.() -> Unit) = Relay.create {
        namespace = "com.tamrakar.relay.e2e"
        device { this.name = name }
        store = InMemoryStore()
        defaultPermissions = setOf(Messaging.SEND, Transfers.SEND)
        directForTest(block)
    }

    private fun scenario(coordination: String, block: DirectBuilder.() -> Unit) = runBlocking(Dispatchers.Default) {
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
                assertEquals(coordination, path.coordination)
                assertEquals(DataPath.Kind.DirectLan, path.kind)

                assertTrue(a.send(b.deviceId!!, "build.completed", BuildCompleted("Collector", 12000)).processed)
                assertEquals(BuildCompleted("Collector", 12000), got)

                val file = File(dir, "video.mp4").apply {
                    val random = Random(1)
                    outputStream().use { out -> repeat(30) { out.write(ByteArray(1_000_000).also(random::nextBytes)) } }
                }
                val t = a.transfers.send(b.deviceId!!, file.asSources())
                t.status.first { it.bytesDone > 8_000_000 }
                // The session ends mid-transfer: a real one must take its place.
                a.disconnect(b.deviceId!!)
                a.devices.first { it.single().state != ConnectionState.Connected }
                t.await()
                assertContentEquals(digest(file), digest(File(dir, "inbox/video.mp4")))

                val trace = a.diagnostics.export()
                for (secret in listOf("Collector", "video", "tcom", "192.168", "10.0.2")) assertTrue(secret !in trace, "$secret leaked")
            }
        } finally {
            a.stop(); b.stop()
            dir.deleteRecursively()
        }
    }

    // Old devices have small heaps, so files are never loaded whole.
    private fun digest(f: File): ByteArray = MessageDigest.getInstance("SHA-256").also { d ->
        f.inputStream().use { s ->
            val b = ByteArray(65536)
            while (true) d.update(b, 0, s.read(b).takeIf { it >= 0 } ?: break)
        }
    }.digest()

    @Test
    fun overLan() = scenario("lan") { lan(); stunServers() }

    @Test
    fun overTailcat() {
        if (!liveTests()) return
        scenario("tailcat") { tailcat() }
    }

    /** Only mDNS knows the address here: pairing over one port, then a restart on another. */
    /** Finds, names and pairs a device over real multicast, without an invitation. */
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
                assertEquals("lan", a.devices.first { it.singleOrNull()?.path != null }.single().path!!.coordination)
                a.disconnect(d.id)
                a.connect(d.id)
            }
        } finally {
            a.stop(); b.stop()
        }
    }

    @Test
    fun discoveryFindsAMovedDevice(): Unit = runBlocking(Dispatchers.Default) {
        val store = InMemoryStore()
        val a = device("A") { lan(); stunServers() }
        fun b() = Relay.create {
            namespace = "com.tamrakar.relay.e2e"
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
