package com.tamrakar.relay.messaging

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

    @Test
    fun broadcastReportsEachDevice() = test { a, b ->
        b.messaging.on<Int>("n") { }
        val r = a.messaging.broadcast("n", 5)
        assertEquals(setOf(b.deviceId), r.keys)
        assertTrue(r.values.single().getOrThrow().processed)
    }
}
