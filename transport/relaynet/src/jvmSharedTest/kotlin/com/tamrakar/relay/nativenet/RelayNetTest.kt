package com.tamrakar.relay.nativenet

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.ByteBuffer
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

/** Runs two devices in one process, over real sockets on a physical interface. */
class RelayNetTest {
    private var platform: AutoCloseable? = null
    private var before = 0L

    @BeforeTest
    fun setUp() {
        platform = platformNetworks()
        before = RelayNet.liveHandles
    }

    @AfterTest
    fun noLeaks() {
        // A cancelled call frees its context just after the caller resumes.
        val end = System.nanoTime() + 5_000_000_000
        while (RelayNet.liveHandles > before && System.nanoTime() < end) Thread.sleep(20)
        assertEquals(before, RelayNet.liveHandles, "native handles leaked")
        platform?.close()
    }

    private fun test(block: suspend () -> Unit) = runBlocking(Dispatchers.Default) { withTimeout(60.seconds) { block() } }

    private suspend fun connected(block: suspend (NativeSession, NativeSession) -> Unit) = coroutineScope {
        NativeIdentity(NativeIdentity.generateSeed()).use { a ->
            NativeIdentity(NativeIdentity.generateSeed()).use { b ->
                TcpSignalingListener(b, "127.0.0.1:0").use { listener ->
                    listener.allow(listOf(a.deviceId))
                    val incoming = async { listener.accept() }
                    RelayNet.dialTcp(a, "127.0.0.1:${listener.port}", b.deviceId).use { ca ->
                        incoming.await().use { cb ->
                            assertEquals(a.deviceId, cb.authenticatedPeer)
                            val sb = async { cb.connect(b, a.deviceId, initiator = false, stunServers = emptyList()) }
                            ca.connect(a, b.deviceId, initiator = true, stunServers = emptyList()).use { x ->
                                sb.await().use { y -> block(x, y) }
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun identityIsStable() {
        val seed = NativeIdentity.generateSeed()
        val id = NativeIdentity(seed).use { it.deviceId }
        assertEquals(52, id.length)
        assertEquals(id, NativeIdentity(seed).use { it.deviceId })
        assertEquals(
            NativeError.InvalidArgument,
            assertFailsWith<NativeException> { NativeIdentity(ByteArray(5)) }.error,
        )
    }

    @Test
    fun echoAndBulkTransfer() = test {
        connected { x, y ->
            coroutineScope {
                launch {
                    y.acceptStream().use { s ->
                        val b = ByteBuffer.allocateDirect(1024)
                        do { val n = s.read(b) } while (n >= 0)
                        s.write(b.flip() as ByteBuffer)
                        s.finish()
                        s.read(ByteBuffer.allocateDirect(1)) // wait for the peer to finish reading
                    }
                }
                x.openStream().use { s ->
                    s.write(direct("héllo relay"))
                    s.finish()
                    val b = ByteBuffer.allocateDirect(1024)
                    do { val n = s.read(b) } while (n >= 0)
                    b.flip()
                    assertEquals("héllo relay", ByteArray(b.remaining()).also(b::get).decodeToString())
                }
            }
            val size = 20L shl 20
            val took = measureTime {
                coroutineScope {
                    val received = async {
                        y.acceptStream(unidirectional = true).use { s ->
                            val b = ByteBuffer.allocateDirect(256 shl 10)
                            var total = 0L
                            while (true) {
                                b.clear()
                                val n = s.read(b)
                                if (n < 0) break
                                for (i in 0 until n step 997) assertEquals(((total + i) % 251).toByte(), b.get(i))
                                total += n
                            }
                            total
                        }
                    }
                    x.openStream(unidirectional = true).use { s ->
                        val b = ByteBuffer.allocateDirect(256 shl 10)
                        var sent = 0L
                        while (sent < size) {
                            b.clear()
                            while (b.hasRemaining()) b.put(((sent + b.position()) % 251).toByte())
                            b.flip()
                            s.write(b)
                            sent += b.limit()
                        }
                        s.finish()
                        assertEquals(size, received.await())
                    }
                }
            }
            println("20 MiB in $took; ${x.info()}")
            assertTrue("\"simulated\"" !in x.info())
        }
    }

    /** Closing right after finish() must not cut off data still in flight. */
    @Test
    fun closeAfterFinishDeliversEverything() = test {
        connected { x, y ->
            repeat(20) {
                val size = 512 shl 10
                coroutineScope {
                    launch {
                        x.openStream(unidirectional = true).use { s ->
                            s.write(ByteBuffer.allocateDirect(size))
                            s.finish()
                        }
                    }
                    y.acceptStream(unidirectional = true).use { s ->
                        val b = ByteBuffer.allocateDirect(size + 1)
                        do { val n = s.read(b) } while (n >= 0)
                        assertEquals(size, b.position())
                    }
                }
            }
        }
    }

    @Test
    fun statesEndWithClosed() = test {
        connected { x, y ->
            assertEquals(NativeSessionState.Coordinating, x.states().first())
            coroutineScope {
                val rest = async { x.states().toList() }
                y.close()
                val seen = rest.await()
                assertTrue(NativeSessionState.Connected in seen, "$seen")
                assertEquals(NativeSessionState.Closed, seen.last())
            }
        }
    }

    @Test
    fun strangersAreRefused() = test {
        NativeIdentity(NativeIdentity.generateSeed()).use { a ->
            NativeIdentity(NativeIdentity.generateSeed()).use { b ->
                TcpSignalingListener(b, "127.0.0.1:0").use { l ->
                    val e = assertFailsWith<NativeException> {
                        RelayNet.dialTcp(a, "127.0.0.1:${l.port}", a.deviceId)
                    }
                    assertEquals(NativeError.AuthenticationFailed, e.error)
                    // Not on the allow list: never offered to accept().
                    try {
                        RelayNet.dialTcp(a, "127.0.0.1:${l.port}", b.deviceId).close()
                    } catch (_: NativeException) {
                    }
                    assertEquals(NativeError.Timeout, assertFailsWith<NativeException> { l.accept(300.milliseconds) }.error)
                }
            }
        }
    }

    @Test
    fun cancellationInterruptsNativeCalls() = test {
        connected { x, _ ->
            coroutineScope {
                val started = CompletableDeferred<Unit>()
                val job = launch {
                    x.openStream().use { s ->
                        s.write(direct("x"))
                        started.complete(Unit)
                        s.read(ByteBuffer.allocateDirect(1)) // nothing ever comes
                    }
                }
                val accept = launch { x.acceptStream().close() }
                started.await()
                delay(50)
                val took = measureTime {
                    job.cancel(); accept.cancel()
                    job.join(); accept.join()
                }
                assertTrue(took < 2.seconds, "took $took")
            }
        }
    }

    private fun direct(s: String): ByteBuffer {
        val bytes = s.encodeToByteArray()
        return ByteBuffer.allocateDirect(bytes.size).apply { put(bytes); flip() }
    }
}
