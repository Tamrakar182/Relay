package np.com.manjultamrakar.relay.direct

import np.com.manjultamrakar.relay.DatagramResult
import np.com.manjultamrakar.relay.InMemoryStore
import np.com.manjultamrakar.relay.Relay
import np.com.manjultamrakar.relay.RelayError
import np.com.manjultamrakar.relay.RelayException
import np.com.manjultamrakar.relay.messaging.Messaging
import np.com.manjultamrakar.relay.messaging.messaging
import np.com.manjultamrakar.relay.messaging.send
import np.com.manjultamrakar.relay.protocol.MAX_DATAGRAM
import np.com.manjultamrakar.relay.services.registerService
import np.com.manjultamrakar.relay.services.service
import np.com.manjultamrakar.relay.services.servicePermission
import np.com.manjultamrakar.relay.services.serviceVersions
import np.com.manjultamrakar.relay.streaming.StreamOptions
import np.com.manjultamrakar.relay.streaming.byteStream
import np.com.manjultamrakar.relay.streaming.onByteStream
import np.com.manjultamrakar.relay.transport.StreamPriority
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assume.assumeTrue
import org.junit.Before
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

class StreamsTest {
    @Before
    fun needsDirectSockets() = assumeTrue("a VPN forbids direct sockets", directAllowed())

    private val name = "com.example.glyph"

    private fun test(block: suspend CoroutineScope.(Relay, Relay) -> Unit) = runBlocking(Dispatchers.Default) {
        fun device(n: String) = Relay.create {
            namespace = "np.com.manjultamrakar.relay.streams"
            device { this.name = n }
            store = InMemoryStore()
            defaultPermissions = setOf(Messaging.SEND, servicePermission(this@StreamsTest.name))
            directForTest { lan(discovery = false); stunServers() }
        }
        val a = device("Desktop")
        val b = device("Phone")
        try {
            withTimeout(50.seconds) {
                a.start(); b.start()
                b.pairing.accept(a.pairing.createInvite())
                block(a, b)
            }
        } finally {
            a.stop(); b.stop()
        }
    }

    @Test
    fun endsAndErrorsArrive() = test { a, b ->
        val stopped = CompletableDeferred<Unit>()
        a.registerService(name) {
            stream<Unit, Int>("count") { repeat(50) { send(it) } }
            stream<Int, Int>("boom") { incoming.first(); error("detail") }
            stream<Int, Int>("idle") {
                send(1)
                try {
                    awaitCancellation()
                } finally {
                    stopped.complete(Unit)
                }
            }
        }
        b.devices.first { b.serviceVersions(a.deviceId!!, name) == setOf(1) }
        val s = b.service(a.deviceId!!, name)
        repeat(200) {
            assertEquals(List(50) { it }, s.stream<Int, Unit, _>("count") { incoming.toList() })
            val e = assertFailsWith<RelayException> { s.stream<Int, Int, _>("boom") { send(1); incoming.collect {} } }
            assertEquals(RelayError.HandlerFailed, e.error)
        }
        s.stream<Int, Int, _>("idle") { incoming.first() }
        stopped.await()
    }

    @Test
    fun messagesStayQuickBesideABulkStream() = test { a, b ->
        val bytes = AtomicLong()
        a.registerService(name) { stream<String, Unit>("bulk") { incoming.collect { bytes.addAndGet(it.length.toLong()) } } }
        a.messaging.on<Int>("ping") {}
        b.devices.first { b.serviceVersions(a.deviceId!!, name) == setOf(1) }
        val bulk = launch {
            val chunk = "x".repeat(250_000)
            b.service(a.deviceId!!, name).stream<Unit, String, _>("bulk") { while (true) send(chunk) }
        }
        while (bytes.get() < 5_000_000) kotlinx.coroutines.delay(10)
        val before = bytes.get()
        val took = List(100) { b.send(a.deviceId!!, "ping", it).took }.sorted()
        val moved = bytes.get() - before
        bulk.cancel()
        println("message beside a bulk stream: median ${took[50]}, worst ${took.last()}, bulk moved ${moved / 1_000_000} MB meanwhile")
        assertTrue(moved > 0, "the bulk stream stood still")
        assertTrue(took[50] < 250.milliseconds, "median ${took[50]}")
    }

    @Test
    fun datagramsGoBothWaysBesideABulkStream() = test { a, b ->
        a.registerService(name) {
            datagrams("echo") { incoming.collect { send(it) } }
            stream<String, Unit>("bulk") { incoming.collect {} }
        }
        b.devices.first { b.serviceVersions(a.deviceId!!, name) == setOf(1) }
        val s = b.service(a.deviceId!!, name)
        val bulk = launch { s.stream<Unit, String, _>("bulk") { while (true) send("x".repeat(250_000)) } }
        s.datagrams("echo") {
            assertEquals(DatagramResult.TooLarge, send(ByteArray(MAX_DATAGRAM + 1)))
            val replies = Channel<ByteArray>(Channel.UNLIMITED)
            val reading = launch { incoming.collect { replies.send(it) } }
            val took = mutableListOf<Duration>()
            for (i in 1..300) {
                val sent = ByteArray(MAX_DATAGRAM) { (it + i).toByte() }
                sent[0] = (i shr 8).toByte()
                sent[1] = i.toByte()
                val start = TimeSource.Monotonic.markNow()
                if (send(sent) != DatagramResult.Sent) continue
                val back = withTimeoutOrNull(500.milliseconds) { replies.receiveAsFlow().first { it[0] == sent[0] && it[1] == sent[1] } } ?: continue
                took += start.elapsedNow()
                assertContentEquals(sent, back)
            }
            reading.cancel()
            took.sort()
            println("datagram there and back beside a bulk stream: ${took.size} of 300, median ${took[took.size / 2]}, worst ${took.last()}")
            assertTrue(took.size > 250, "only ${took.size} came back")
        }
        bulk.cancel()
    }

    @Test
    fun aHigherPriorityGoesFirst() = test { a, b ->
        val got = List(2) { AtomicLong() }
        for (i in got.indices) a.onByteStream("$i", servicePermission(name)) { incoming.collect { got[i].addAndGet(it.size.toLong()) } }
        val chunk = ByteArray(500_000)
        suspend fun besideAFastStream(slow: StreamPriority, fast: StreamPriority): Long = coroutineScope {
            got.forEach { it.set(0) }
            val bulk = launch { b.byteStream(a.deviceId!!, "0", StreamOptions(priority = slow)) { while (true) send(chunk) } }
            while (got[0].get() < 20_000_000) delay(5)
            val before = got[0].get()
            b.byteStream(a.deviceId!!, "1", StreamOptions(priority = fast)) {
                repeat(200) { send(chunk) }
                finishAndWait()
            }
            val beside = got[0].get() - before
            assertEquals(200L * chunk.size, got[1].get())
            while (got[0].get() < before + beside + 20_000_000) delay(5)
            bulk.cancel()
            beside
        }
        val equal = besideAFastStream(StreamPriority.Normal, StreamPriority.Normal)
        val lower = besideAFastStream(StreamPriority.Low, StreamPriority.High)
        println("beside a 100 MB stream, another moved ${equal / 1_000_000} MB with equal priority and ${lower / 1_000_000} MB with a lower one")
        assertTrue(lower < equal, "$lower bytes instead of $equal")
    }
}
