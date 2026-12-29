package np.com.manjultamrakar.relay.services

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import np.com.manjultamrakar.relay.Relay
import np.com.manjultamrakar.relay.RelayError
import np.com.manjultamrakar.relay.RelayException
import np.com.manjultamrakar.relay.messaging.Messaging
import np.com.manjultamrakar.relay.messaging.send
import np.com.manjultamrakar.relay.testing.SimulatedNetwork
import np.com.manjultamrakar.relay.testing.pair
import np.com.manjultamrakar.relay.testing.testRelay
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

private const val GLYPH = "com.example.glyph"

class ServicesTest {
    private val net = SimulatedNetwork()

    private fun test(block: suspend CoroutineScope.(Relay, Relay) -> Unit) = runBlocking(Dispatchers.Default) {
        val a = testRelay("Desktop", net, setOf(Messaging.SEND, servicePermission(GLYPH)))
        val b = testRelay("Phone", net)
        a.start(); b.start()
        pair(a, b)
        withTimeout(20.seconds) { block(a, b) }
        a.stop(); b.stop()
    }

    private suspend fun Relay.sees(other: Relay, versions: Set<Int>) {
        devices.first { serviceVersions(other.deviceId!!, GLYPH) == versions }
    }

    private suspend fun error(expected: RelayError, block: suspend () -> Unit) =
        assertEquals(expected, assertFailsWith<RelayException> { block() }.error)

    @Test
    fun aServiceRegisteredWhileConnectedIsFoundUsedAndWithdrawn() = test { a, b ->
        val to = a.deviceId!!
        error(RelayError.ServiceUnavailable) { b.service(to, GLYPH) }
        val built = CompletableDeferred<String>()
        val r = a.registerService(GLYPH) {
            event<String>("build.completed") { built.complete(it.payload) }
            request<Unit, Int>("battery") { 80 }
            stream<Unit, Int>("count") { for (i in 1..3) send(i) }
            datagrams("echo") { incoming.collect { send(it) } }
        }
        b.sees(a, setOf(1))
        val glyph = b.service(to, GLYPH)
        assertTrue(glyph.send("build.completed", "Collector").processed)
        assertEquals("Collector", built.await())
        assertEquals(80, glyph.request<Int>("battery"))
        assertEquals(listOf(1, 2, 3), glyph.stream<Int, Unit, _>("count") { incoming.toList() })
        assertEquals(7, glyph.datagrams("echo") { send(byteArrayOf(7)); incoming.first().single() })

        r.cancel()
        b.sees(a, emptySet())
        error(RelayError.ServiceUnavailable) { glyph.request<Int>("battery") }
        error(RelayError.ServiceUnavailable) { glyph.send("build.completed", "x") }
        a.registerService(GLYPH) {}
    }

    @Test
    fun theHighestCommonVersionIsUsed() = test { a, b ->
        for (v in 1..3) a.registerService(GLYPH, v) { request<Unit, Int>("version") { v } }
        b.sees(a, setOf(1, 2, 3))
        val s = b.service(a.deviceId!!, GLYPH, setOf(1, 2, 9))
        assertEquals(2, s.version)
        assertEquals(2, s.request<Int>("version"))
        error(RelayError.ProtocolIncompatible) { b.service(a.deviceId!!, GLYPH, setOf(9)) }
    }

    @Test
    fun everyHandlerNeedsTheServicesPermission() = test { a, b ->
        a.registerService(GLYPH) {
            event<Int>("e") {}
            request<Int, Int>("r") { it }
            stream<Int, Int>("s") {}
            datagrams("d") {}
        }
        b.sees(a, setOf(1))
        a.setPermissions(b.deviceId!!, setOf(Messaging.SEND))
        val s = b.service(a.deviceId!!, GLYPH)
        error(RelayError.PermissionDenied) { s.send("e", 1) }
        error(RelayError.PermissionDenied) { s.request<Int, Int>("r", 1) }
        error(RelayError.PermissionDenied) { s.stream<Int, Int, _>("s") {} }
        error(RelayError.PermissionDenied) { s.datagrams("d") {} }
    }

    @Test
    fun aFailedRegistrationLeavesNothing() = test { a, b ->
        assertFailsWith<IllegalArgumentException> {
            a.registerService(GLYPH) {
                request<Int, Int>("same") { it }
                request<Int, Int>("same") { it }
            }
        }
        a.registerService(GLYPH) { request<Int, Int>("same") { it } }
        assertFailsWith<IllegalArgumentException> { a.registerService(GLYPH) {} }
        b.sees(a, setOf(1))
        assertEquals(4, b.service(a.deviceId!!, GLYPH).request<Int, Int>("same", 4))
    }
}
