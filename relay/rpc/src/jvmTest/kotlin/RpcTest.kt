package np.com.manjultamrakar.relay.rpc

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import np.com.manjultamrakar.relay.Relay
import np.com.manjultamrakar.relay.RelayError
import np.com.manjultamrakar.relay.RelayException
import np.com.manjultamrakar.relay.testing.SimulatedNetwork
import np.com.manjultamrakar.relay.testing.pair
import np.com.manjultamrakar.relay.testing.testRelay
import np.com.manjultamrakar.relay.transport.use
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class RpcTest {
    private val net = SimulatedNetwork()

    private fun test(block: suspend CoroutineScope.(Relay, Relay) -> Unit) = runBlocking(Dispatchers.Default) {
        val a = testRelay("Desktop", net, setOf(CallMethods))
        val b = testRelay("Phone", net)
        a.start(); b.start()
        pair(a, b)
        withTimeout(20.seconds) { block(a, b) }
        a.stop(); b.stop()
    }

    private suspend fun error(expected: RelayError, block: suspend () -> Unit) =
        assertEquals(expected, assertFailsWith<RelayException> { block() }.error)

    @Test
    fun concurrentCalls() = test { a, b ->
        a.handle<Int, String>("twice") { "${it * 2}" }
        a.handle<Unit, String>("status") { "ok" }
        assertEquals("ok", b.request<String>(a.deviceId!!, "status"))
        val all = (1..200).map { i -> async { b.request<Int, String>(a.deviceId!!, "twice", i) } }.awaitAll()
        assertEquals((1..200).map { "${it * 2}" }, all)
    }

    @Test
    fun failuresAreTyped() = test { a, b ->
        val to = a.deviceId!!
        a.handle<Int, Int>("boom") { error("detail") }
        a.handle<Int, Int>("private", np.com.manjultamrakar.relay.Permission("other")) { it }
        b.handle<Int, Int>("m") { it }
        error(RelayError.HandlerFailed) { b.request<Int, Int>(to, "boom", 1) }
        error(RelayError.MalformedData) { b.request<String, Int>(to, "boom", "x") }
        error(RelayError.PermissionDenied) { b.request<Int, Int>(to, "private", 1) }
        error(RelayError.ServiceUnavailable) { b.request<Int, Int>(to, "missing", 1) }
        error(RelayError.PermissionDenied) { a.request<Int, Int>(b.deviceId!!, "m", 1) }
    }

    @Test
    fun aRefusalIsHeardBeforeTheRequestIsSent() = test { a, b ->
        a.handle<Int, Int>("private", np.com.manjultamrakar.relay.Permission("other")) { it }
        for ((method, error) in listOf("private" to RelayError.PermissionDenied, "missing" to RelayError.ServiceUnavailable)) error(error) {
            b.openStream(a.deviceId!!, "rpc:$method").use { s ->
                kotlinx.coroutines.delay(100)
                s.write(ByteArray(10))
            }
        }
    }

    @Test
    fun timeoutAndCancellationStopTheHandler() = test { a, b ->
        val stopped = List(2) { CompletableDeferred<Unit>() }
        val started = CompletableDeferred<Unit>()
        a.handle<Int, Int>("hang") {
            started.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                stopped[it].complete(Unit)
            }
        }
        error(RelayError.Timeout) { b.request<Int, Int>(a.deviceId!!, "hang", 0, timeout = 200.milliseconds) }
        stopped[0].await()
        val job = launch { b.request<Int, Int>(a.deviceId!!, "hang", 1) }
        started.await()
        kotlinx.coroutines.delay(50)
        job.cancel()
        stopped[1].await()
    }
}
