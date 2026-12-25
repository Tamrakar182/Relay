package com.tamrakar.relay.messaging

import com.tamrakar.relay.InMemoryStore
import com.tamrakar.relay.Relay
import com.tamrakar.relay.RelayError
import com.tamrakar.relay.RelayException
import com.tamrakar.relay.testing.SimulatedNetwork
import com.tamrakar.relay.testing.pair
import com.tamrakar.relay.testing.testRelay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@Serializable
data class BuildCompleted(val project: String, val durationMs: Long)

class MessagingTest {
    private val net = SimulatedNetwork()

    private fun test(block: suspend CoroutineScope.(Relay, Relay) -> Unit) = runBlocking(Dispatchers.Default) {
        val a = testRelay("Desktop", net, setOf(Messaging.SEND))
        val b = testRelay("Phone", net, setOf(Messaging.SEND))
        a.start(); b.start()
        a.messaging; b.messaging
        pair(a, b)
        withTimeout(30.seconds) { block(a, b) }
        a.stop(); b.stop()
    }

    @Test
    fun typedMessagesAreProcessedInOrder() = test { a, b ->
        val got = Collections.synchronizedList(mutableListOf<Long>())
        b.messaging.on<BuildCompleted>("build.completed") { got += it.payload.durationMs }
        val receipt = a.send(b.deviceId!!, "build.completed", BuildCompleted("Collector", 0))
        assertTrue(receipt.processed)
        for (i in 1L..200) a.send(b.deviceId!!, "build.completed", BuildCompleted("Collector", i))
        assertEquals((0L..200).toList(), got)
        // The same trace appears on both devices.
        val sent = a.diagnostics.events.replayCache.last { it.name == "message.send" }
        assertTrue(b.diagnostics.events.replayCache.any { it.name == "message.handle" && it.traceId == sent.traceId })
        assertFalse("Collector" in a.diagnostics.export() + b.diagnostics.export())
    }

    @Test
    fun flowSubscribersReceive() = test { a, b ->
        val got = async { b.subscribe<String>("c").take(3).toList().map { it.payload } }
        // Until the collector is there, the sender is told nobody listens.
        while (runCatching { a.send(b.deviceId!!, "c", "x") }.isFailure) delay(5)
        assertFalse(a.send(b.deviceId!!, "c", "y").processed)
        a.send(b.deviceId!!, "c", "z")
        assertEquals(listOf("x", "y", "z"), got.await())
        assertEquals(RelayError.ServiceUnavailable, assertFailsWith<RelayException> { a.send(b.deviceId!!, "none", "x") }.error)
    }

    @Test
    fun survivesFlappingLinksWithoutLossOrRepeats() = test { a, b ->
        val got = Collections.synchronizedList(mutableListOf<Int>())
        b.messaging.on<Int>("n") { got += it.payload; delay(1) }
        val chaos = launch { while (true) { delay(40); net.dropLinks() } }
        (0 until 100).map { i -> launch { a.send(b.deviceId!!, "n", i) } }.forEach { it.join() }
        chaos.cancel()
        assertEquals((0 until 100).toList(), got.sorted())
    }

    @Test
    fun offlineMessagesExpire() = test { a, b ->
        val id = b.deviceId!!
        b.stop()
        assertEquals(RelayError.Expired, assertFailsWith<RelayException> { a.messaging.send(id, "n", 1, expiresIn = 300.milliseconds) }.error)
        assertEquals(
            RelayError.DeviceOffline,
            assertFailsWith<RelayException> { a.messaging.send(id, "n", 1, Delivery.BestEffort) }.error,
        )
        val got = async { a.messaging.send(id, "n", 7) }
        delay(100)
        b.messaging.on<Int>("n") { }
        b.start()
        assertTrue(got.await().processed)
    }

    @Test
    fun handlerFailuresReachTheSender() = test { a, b ->
        b.messaging.on<Int>("n") { error("secret detail") }
        val e = assertFailsWith<RelayException> { a.send(b.deviceId!!, "n", 1) }
        assertEquals(RelayError.HandlerFailed, e.error)
        assertFalse("secret" in e.message!!)
        assertEquals(RelayError.MalformedData, assertFailsWith<RelayException> { a.send(b.deviceId!!, "n", "text") }.error)
        a.setPermissions(b.deviceId!!, emptySet())
        assertEquals(RelayError.PermissionDenied, assertFailsWith<RelayException> { b.send(a.deviceId!!, "n", 1) }.error)
    }

    private fun counting(list: MutableList<Int>, r: Relay, channel: String = "n") = r.messaging.on<Int>(channel) { list += it.payload }

    @Test
    fun queuedMessagesOutlastTheApp() = runBlocking(Dispatchers.Default) {
        val store = InMemoryStore()
        fun sender() = testRelay("Desktop", net, setOf(Messaging.SEND)) { this.store = store }
        val b = testRelay("Phone", net, setOf(Messaging.SEND))
        var a = sender()
        a.start(); b.start(); a.messaging; b.messaging
        pair(a, b)
        withTimeout(30.seconds) {
            val id = b.deviceId!!
            b.stop()
            for (i in 0 until 50) a.messaging.enqueue(id, "n", i)
            val gone = a.messaging.enqueue(id, "n", 99)
            a.messaging.enqueue(id, "n", 98, expiresIn = 1.milliseconds)
            a.messaging.cancelQueued(gone)
            a.stop()

            a = sender()
            assertFailsWith<RelayException> { a.messaging.enqueue(id, "n", 1) } // not running yet
            a.start()
            a.messaging.queued.first { it.size >= 50 }
            val got = Collections.synchronizedList(mutableListOf<Int>())
            counting(got, b)
            b.start()
            a.messaging.queued.first { it.isEmpty() }
            assertEquals((0 until 50).toList(), got)
            assertEquals(RelayError.Expired, a.messaging.undelivered.first().error)
            // Nothing is left behind, and a second start sends nothing again.
            assertEquals(null, store.get("outbox-$gone"))
            a.stop(); a.start()
            a.messaging.enqueue(id, "n", 50)
            a.messaging.queued.first { it.isEmpty() }
            assertEquals((0..50).toList(), got)
        }
        a.stop(); b.stop()
    }

    @Test
    fun aChannelNobodyListensToHoldsUpNoOther() = test { a, b ->
        val id = b.deviceId!!
        val got = Collections.synchronizedList(mutableListOf<Int>())
        a.messaging.enqueue(id, "later", 1)
        a.messaging.enqueue(id, "later", 2)
        counting(got, b)
        a.messaging.enqueue(id, "n", 3)
        a.messaging.queued.first { l -> l.none { it.channel == "n" } }
        assertEquals(listOf(3), got)
        assertEquals(2, a.messaging.queued.value.size)
        counting(got, b, "later")
        a.messaging.queued.first { it.isEmpty() }
        assertEquals(listOf(3, 1, 2), got)
        // A handler that fails gives up on that message only.
        b.messaging.on<Int>("bad") { if (it.payload == 1) error("no") else got += it.payload }
        a.messaging.enqueue(id, "bad", 1); a.messaging.enqueue(id, "bad", 2)
        a.messaging.queued.first { it.isEmpty() }
        assertEquals(2, got.last())
        assertEquals(RelayError.HandlerFailed, a.messaging.undelivered.first().error)
        // Removing the device gives up on what waits for it.
        b.stop()
        a.messaging.enqueue(id, "n", 4)
        a.remove(id)
        assertEquals(RelayError.NotPaired, a.messaging.undelivered.first { it.message.channel == "n" }.error)
    }

    @Test
    fun queuedMessagesArriveOnceOverFlappingLinks() = test { a, b ->
        val got = Collections.synchronizedList(mutableListOf<Int>())
        counting(got, b)
        val chaos = launch { while (true) { delay(40); net.dropLinks() } }
        for (i in 0 until 60) a.messaging.enqueue(b.deviceId!!, "n", i)
        a.messaging.queued.first { it.isEmpty() }
        chaos.cancel()
        assertEquals((0 until 60).toList(), got)
    }

    @Test
    fun broadcastReportsEachDevice() = test { a, b ->
        b.messaging.on<Int>("n") { }
        val r = a.messaging.broadcast("n", 5)
        assertEquals(setOf(b.deviceId), r.keys)
        assertTrue(r.values.single().getOrThrow().processed)
    }
}
