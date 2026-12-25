package com.tamrakar.relay.streaming

import com.tamrakar.relay.Permission
import com.tamrakar.relay.Relay
import com.tamrakar.relay.RelayError
import com.tamrakar.relay.RelayException
import com.tamrakar.relay.testing.SimulatedNetwork
import com.tamrakar.relay.testing.pair
import com.tamrakar.relay.testing.testRelay
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

class StreamingTest {
    private val net = SimulatedNetwork()

    /** The second device may open streams on the first. */
    private fun test(block: suspend CoroutineScope.(Relay, Relay) -> Unit) = runBlocking(Dispatchers.Default) {
        val a = testRelay("Desktop", net, setOf(OpenStreams))
        val b = testRelay("Phone", net)
        a.start(); b.start()
        pair(a, b)
        withTimeout(20.seconds) { block(a, b) }
        a.stop(); b.stop()
    }

    private suspend fun error(expected: RelayError, block: suspend () -> Unit) =
        assertEquals(expected, assertFailsWith<RelayException> { block() }.error)

    @Test
    fun itemsFlowBothWaysInOrder() = test { a, b ->
        a.onStream<Int, String>("double") { incoming.collect { send("${it * 2}") } }
        val got = b.stream<String, Int, _>(a.deviceId!!, "double") {
            val replies = async { incoming.toList() }
            repeat(1000) { send(it) }
            finish()
            replies.await()
        }
        assertEquals(List(1000) { "${it * 2}" }, got)
    }

    @Test
    fun waitingForTheEndMeansEverythingWasHandled() = test { a, b ->
        val handled = AtomicInteger()
        a.onByteStream("upload") { incoming.collect { delay(1); handled.incrementAndGet() } }
        b.byteStream(a.deviceId!!, "upload") {
            repeat(100) { send(ByteArray(1000)) }
            finishAndWait()
        }
        assertEquals(100, handled.get())
    }

    @Test
    fun finishingThenLeavingLetsTheHandlerCatchUp() = test { a, b ->
        val all = CompletableDeferred<Int>()
        a.onStream<Int, Unit>("log") {
            var n = 0
            incoming.collect { delay(5); n++ }
            all.complete(n)
        }
        b.stream<Unit, Int, _>(a.deviceId!!, "log") { repeat(10) { send(it) }; finish() }
        assertEquals(10, all.await())
    }

    @Test
    fun hangingUpCancelsAnIdleHandler() = test { a, b ->
        val stopped = List(3) { CompletableDeferred<Unit>() }
        a.onStream<Int, Int>("events") {
            val i = incoming.first()
            send(i)
            try {
                awaitCancellation()
            } finally {
                stopped[i].complete(Unit)
            }
        }
        val to = a.deviceId!!
        // By returning, by cancellation, and by cancellation after finishing.
        b.stream<Int, Int, _>(to, "events") { send(0); incoming.first() }
        stopped[0].await()
        for (i in 1..2) {
            val ready = CompletableDeferred<Unit>()
            val job = launch {
                b.stream<Int, Int, _>(to, "events") {
                    send(i)
                    if (i == 2) finish()
                    incoming.collect { ready.complete(Unit) }
                }
            }
            ready.await()
            job.cancel()
            stopped[i].await()
        }
    }

    @Test
    fun failuresAreTyped() = test { a, b ->
        val to = a.deviceId!!
        a.onStream<Int, Int>("boom") { incoming.first(); error("detail") }
        a.onStream<Int, Int>("private", Permission("other")) {}
        error(RelayError.HandlerFailed) { b.stream<Int, Int, _>(to, "boom") { send(1); incoming.collect {} } }
        error(RelayError.HandlerFailed) { b.stream<Int, Int, _>(to, "boom") { while (true) send(1) } }
        error(RelayError.MalformedData) { b.stream<Int, String, _>(to, "boom") { send("x"); finishAndWait() } }
        error(RelayError.PermissionDenied) { b.stream<Int, Int, _>(to, "private") {} }
        error(RelayError.ServiceUnavailable) { b.stream<Int, Int, _>(to, "missing") {} }
    }

    @Test
    fun aLostLinkIsNotACleanEnd() = test { a, b ->
        val cancelled = CompletableDeferred<Unit>()
        a.onStream<Int, Int>("events") {
            send(1)
            try {
                awaitCancellation()
            } finally {
                cancelled.complete(Unit)
            }
        }
        error(RelayError.ConnectionLost) {
            b.stream<Int, Int, _>(a.deviceId!!, "events") { incoming.collect { net.dropLinks() } }
        }
        cancelled.await()
    }

    @Test
    fun removingTheHandlerEndsItsStreams() = test { a, b ->
        val r = a.onStream<Int, Int>("events") { send(1); awaitCancellation() }
        error(RelayError.ServiceUnavailable) {
            b.stream<Int, Int, _>(a.deviceId!!, "events") { incoming.collect { r.cancel() } }
        }
        error(RelayError.ServiceUnavailable) { b.stream<Int, Int, _>(a.deviceId!!, "events") {} }
    }

    @Test
    fun aSlowReceiverSlowsTheSender() = test { a, b ->
        val sent = AtomicInteger()
        a.onStream<Int, Int>("endless") { while (true) send(sent.incrementAndGet()) }
        b.stream<Int, Int, _>(a.deviceId!!, "endless", StreamOptions(buffer = 2)) {
            assertEquals(1, incoming.first())
            delay(300)
            assertTrue(sent.get() < 50, "${sent.get()} sent to a receiver that isn't reading")
            assertEquals((2..101).toList(), incoming.take(100).toList())
        }
    }

    @Test
    fun rateIsLimited() = test { a, b ->
        a.onByteStream("upload") { incoming.collect {} }
        val took = measureTime {
            b.byteStream(a.deviceId!!, "upload", StreamOptions(bytesPerSecond = 100_000)) {
                repeat(6) { send(ByteArray(10_000)) }
                finishAndWait()
            }
        }
        assertTrue(took in 490.milliseconds..2.seconds, "$took")
    }
}
