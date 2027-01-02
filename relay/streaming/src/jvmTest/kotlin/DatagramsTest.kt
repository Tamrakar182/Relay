package np.com.manjultamrakar.relay.streaming

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import np.com.manjultamrakar.relay.ConnectionState
import np.com.manjultamrakar.relay.DatagramResult
import np.com.manjultamrakar.relay.Relay
import np.com.manjultamrakar.relay.RelayError
import np.com.manjultamrakar.relay.RelayException
import np.com.manjultamrakar.relay.protocol.MAX_DATAGRAM
import np.com.manjultamrakar.relay.testing.SimulatedNetwork
import np.com.manjultamrakar.relay.testing.pair
import np.com.manjultamrakar.relay.testing.testRelay
import np.com.manjultamrakar.relay.transport.StreamPriority
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class DatagramsTest {
    private val net = SimulatedNetwork()

    private fun test(aSupports: Boolean = true, bSupports: Boolean = true, block: suspend CoroutineScope.(Relay, Relay) -> Unit) = runBlocking(Dispatchers.Default) {
        val a = testRelay("Desktop", net, setOf(OpenStreams)) { transport = net.transport(aSupports) }
        val b = testRelay("Phone", net) { transport = net.transport(bSupports) }
        a.start(); b.start()
        pair(a, b)
        withTimeout(20.seconds) { block(a, b) }
        a.stop(); b.stop()
    }

    private suspend fun error(expected: RelayError, block: suspend () -> Unit) =
        assertEquals(expected, assertFailsWith<RelayException> { block() }.error)

    private fun bytes(text: String) = text.encodeToByteArray()

    private suspend fun DatagramChannel.ask(text: String): String {
        assertEquals(DatagramResult.Sent, send(bytes(text)))
        return incoming.first().decodeToString()
    }

    @Test
    fun datagramsGoBothWaysAndExchangesStayApart() = test { a, b ->
        a.onDatagrams("upper") { incoming.collect { send(bytes(it.decodeToString().uppercase())) } }
        a.onDatagrams("twice") { incoming.collect { send(it + it) } }
        b.datagrams(a.deviceId!!, "upper") {
            val upper = this
            b.datagrams(a.deviceId!!, "twice") {
                repeat(200) {
                    assertEquals("A$it", upper.ask("a$it"))
                    assertEquals("b$it".repeat(2), ask("b$it"))
                }
            }
            assertEquals("END", ask("end"))
        }
    }

    @Test
    fun theLimitIsExactAndReported() = test { a, b ->
        a.onDatagrams("echo") { incoming.collect { send(it) } }
        b.datagrams(a.deviceId!!, "echo") {
            assertEquals(DatagramResult.TooLarge, send(ByteArray(MAX_DATAGRAM + 1)))
            val largest = ByteArray(MAX_DATAGRAM) { it.toByte() }
            assertEquals(DatagramResult.Sent, send(largest))
            assertContentEquals(largest, incoming.first())
            assertEquals(DatagramResult.Sent, send(ByteArray(0)))
            assertEquals(0, incoming.first().size)
        }
    }

    @Test
    fun anOlderDeviceIsReportedAsUnsupportedAndEverythingElseWorks() = test(aSupports = false) { a, b ->
        a.onDatagrams("x") { }
        b.onDatagrams("x") { }
        error(RelayError.Unsupported) { b.datagrams(a.deviceId!!, "x") { } }
        error(RelayError.Unsupported) { a.datagrams(b.deviceId!!, "x") { } }
        a.onStream<Int, Int>("double") { incoming.collect { send(it * 2) } }
        assertEquals(4, b.stream<Int, Int, _>(a.deviceId!!, "double") { send(2); incoming.first() })
    }

    @Test
    fun permissionIsNeededToOpenAndLosingItStopsDeliveryAtOnce() = test { a, b ->
        val got = AtomicInteger()
        a.onDatagrams("open") { incoming.collect { got.incrementAndGet(); send(it) } }
        b.onDatagrams("closed") { }
        error(RelayError.PermissionDenied) { a.datagrams(b.deviceId!!, "closed") { } }
        error(RelayError.ServiceUnavailable) { b.datagrams(a.deviceId!!, "missing") { } }
        b.datagrams(a.deviceId!!, "open") {
            ask("1")
            a.setPermissions(b.deviceId!!, emptySet())
            assertEquals(DatagramResult.Sent, send(bytes("2")))
            assertNull(withTimeoutOrNull(300.milliseconds) { incoming.first() })
            a.setPermissions(b.deviceId!!, setOf(OpenStreams))
            ask("3")
        }
        assertEquals(2, got.get())
    }

    @Test
    fun endingOnEitherSideReachesTheOther() = test { a, b ->
        val stopped = CompletableDeferred<Unit>()
        a.onDatagrams("idle") {
            try {
                send(bytes("ready"))
                awaitCancellation()
            } finally {
                stopped.complete(Unit)
            }
        }
        a.onDatagrams("brief") { send(bytes("only")); incoming.first() }
        a.onDatagrams("boom") { error("detail") }
        b.datagrams(a.deviceId!!, "idle") { incoming.first() }
        stopped.await()
        b.datagrams(a.deviceId!!, "brief") {
            assertEquals("only", incoming.first().decodeToString())
            send(bytes("seen"))
            assertEquals(emptyList(), incoming.toList())
            assertEquals(DatagramResult.Closed, send(bytes("late")))
        }
        error(RelayError.HandlerFailed) { b.datagrams(a.deviceId!!, "boom") { incoming.collect {} } }
        val r = a.onDatagrams("withdrawn") { send(bytes("ready")); awaitCancellation() }
        error(RelayError.ServiceUnavailable) {
            b.datagrams(a.deviceId!!, "withdrawn") { incoming.first(); r.cancel(); incoming.collect {} }
        }
    }

    @Test
    fun aPausedLinkDropsAndALostOneEnds() = test { a, b ->
        a.onDatagrams("echo") { incoming.collect { send(it) } }
        error(RelayError.ConnectionLost) {
            b.datagrams(a.deviceId!!, "echo") {
                ask("1")
                net.pause()
                assertEquals(DatagramResult.Dropped, send(bytes("2")))
                net.resume()
                ask("3")
                net.dropLinks()
                assertEquals(DatagramResult.Closed, send(bytes("4")))
                incoming.collect {}
            }
        }
        b.devices.first { it.single().state == ConnectionState.Connected }
        b.datagrams(a.deviceId!!, "echo") { ask("5") }
    }

    @Test
    fun lostDatagramsStayLost() = test { a, b ->
        val got = AtomicInteger()
        a.onDatagrams("count") { incoming.collect { got.incrementAndGet() } }
        net.datagramLoss = 0.5
        b.datagrams(a.deviceId!!, "count") {
            repeat(1000) { assertEquals(DatagramResult.Sent, send(bytes("x"))); if (it % 20 == 0) delay(1) }
            delay(200)
        }
        assertTrue(got.get() in 300..700, "${got.get()} arrived")
    }

    @Test
    fun aHigherPriorityGoesFirst() = test { a, b ->
        net.bandwidth = 4_000_000
        val low = AtomicInteger()
        val high = AtomicInteger()
        a.onByteStream("low") { incoming.collect { low.addAndGet(it.size) } }
        a.onByteStream("high") { incoming.collect { high.addAndGet(it.size) } }
        val chunk = ByteArray(60_000)
        val bulk = launch { b.byteStream(a.deviceId!!, "low", StreamOptions(priority = StreamPriority.Low)) { while (true) send(chunk) } }
        while (low.get() == 0) delay(5)
        val before = low.get()
        b.byteStream(a.deviceId!!, "high", StreamOptions(priority = StreamPriority.High)) {
            repeat(30) { send(chunk) }
            finishAndWait()
        }
        val beside = low.get() - before
        assertEquals(30 * chunk.size, high.get())
        assertTrue(beside < high.get() / 2, "$beside bytes went beside ${high.get()}")
        while (low.get() < before + beside + 5 * chunk.size) delay(5)
        bulk.cancel()
    }
}
