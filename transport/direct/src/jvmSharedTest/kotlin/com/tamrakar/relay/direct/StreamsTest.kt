package com.tamrakar.relay.direct

import com.tamrakar.relay.InMemoryStore
import com.tamrakar.relay.Relay
import com.tamrakar.relay.RelayError
import com.tamrakar.relay.RelayException
import com.tamrakar.relay.messaging.Messaging
import com.tamrakar.relay.messaging.messaging
import com.tamrakar.relay.messaging.send
import com.tamrakar.relay.services.registerService
import com.tamrakar.relay.services.service
import com.tamrakar.relay.services.servicePermission
import com.tamrakar.relay.services.serviceVersions
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assume.assumeTrue
import org.junit.Before
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Streams and services over the native engine, where closing at the wrong time loses data. */
class StreamsTest {
    @Before
    fun needsDirectSockets() = assumeTrue("a VPN forbids direct sockets", directAllowed())

    private val name = "com.example.glyph"

    private fun test(block: suspend CoroutineScope.(Relay, Relay) -> Unit) = runBlocking(Dispatchers.Default) {
        fun device(n: String) = Relay.create {
            namespace = "com.tamrakar.relay.streams"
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
        // Repeated, since a lost ending would show only sometimes.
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
}
