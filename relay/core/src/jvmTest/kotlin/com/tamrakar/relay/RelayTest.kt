package com.tamrakar.relay

import com.tamrakar.relay.protocol.FrameType
import com.tamrakar.relay.protocol.Hello
import com.tamrakar.relay.protocol.PairNonce
import com.tamrakar.relay.protocol.PairRequest
import com.tamrakar.relay.protocol.PairResponse
import com.tamrakar.relay.protocol.expect
import com.tamrakar.relay.protocol.send
import com.tamrakar.relay.protocol.Wire
import com.tamrakar.relay.testing.SimulatedNetwork
import com.tamrakar.relay.testing.pair
import com.tamrakar.relay.testing.testRelay
import com.tamrakar.relay.transport.use
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class RelayTest {
    private val echo = Permission("echo")
    private val net = SimulatedNetwork()

    private fun test(block: suspend () -> Unit) = runBlocking(Dispatchers.Default) { withTimeout(30.seconds) { block() } }

    private suspend fun two(permissions: Set<Permission> = setOf(echo), block: suspend (Relay, Relay) -> Unit) {
        val a = testRelay("Desktop", net, permissions)
        val b = testRelay("Phone", net, permissions)
        a.start(); b.start()
        try {
            block(a, b)
        } finally {
            a.stop(); b.stop()
        }
    }

    private fun Relay.serveEcho() = serve("echo", echo) { s ->
        val buf = ByteArray(100)
        while (true) {
            val n = s.stream.read(buf)
            if (n < 0) break
            s.stream.write(buf, 0, n)
        }
        s.stream.finish()
    }

    private suspend fun Relay.echo(to: Relay, text: String): String = openStream(to.deviceId!!, "echo").use { s ->
        s.write(text.encodeToByteArray())
        s.finish()
        var out = byteArrayOf()
        val buf = ByteArray(64)
        while (true) {
            val n = s.read(buf)
            if (n < 0) break
            out += buf.copyOf(n)
        }
        out.decodeToString()
    }

    private suspend fun error(expected: RelayError, block: suspend () -> Unit) =
        assertEquals(expected, assertFailsWith<RelayException> { block() }.error)

    @Test
    fun pairsAndTalks() = test {
        var seen: PairingRequest? = null
        val a = testRelay("Desktop", net, setOf(echo)) { approvePairing = { seen = it; true } }
        val b = testRelay("Phone", net)
        a.start(); b.start()
        a.serveEcho()
        val invite = a.pairing.createInvite()
        assertFalse(invite.code in invite.toString())
        val result = b.pairing.accept(invite.code)
        assertEquals("Phone", seen?.name)
        assertEquals(seen?.verificationCode, result.verificationCode)
        assertEquals("hi there", b.echo(a, "hi there"))
        assertEquals(ConnectionState.Connected, b.devices.value.single().state)
        assertEquals("Desktop", b.devices.value.single().name)
        assertFalse(a.pairing.isOpen.value)
        // Recorded once the link is set up, which can be after the first stream.
        a.diagnostics.events.first { it.name == "accept" }
        a.stop(); b.stop()
        assertEquals(ConnectionState.Disconnected, b.devices.value.single().state)
    }

    @Test
    fun invitationsWorkOnce() = test {
        two { a, b ->
            val c = testRelay("Other", net)
            c.start()
            val invite = a.pairing.createInvite()
            a.pairing.createInvite() // keeps pairing open, so the secret is what's checked
            b.pairing.accept(invite)
            error(RelayError.InvitationInvalid) { c.pairing.accept(invite) }
            error(RelayError.InvitationInvalid) { c.pairing.accept("relay://pair/nonsense") }
            error(RelayError.InvitationInvalid) { a.pairing.accept(a.pairing.createInvite()) }
            assertEquals(1, a.devices.value.size)
            c.stop()
        }
    }

    @Test
    fun invitationsExpire() = test {
        two { a, b ->
            val invite = a.pairing.createInvite(1.seconds)
            a.pairing.createInvite()
            delay(1200)
            error(RelayError.InvitationInvalid) { b.pairing.accept(invite) }
        }
    }

    @Test
    fun declinedPairingLeavesNothing() = test {
        val a = testRelay("Desktop", net) { approvePairing = { false } }
        val b = testRelay("Phone", net)
        a.start(); b.start()
        error(RelayError.PairingRejected) { b.pairing.accept(a.pairing.createInvite()) }
        assertTrue(a.devices.value.isEmpty() && b.devices.value.isEmpty())
        a.stop(); b.stop()
    }

    private suspend fun visible(relay: Relay, approve: suspend (PairingRequest) -> Boolean, block: suspend () -> Unit) = kotlinx.coroutines.coroutineScope {
        val job = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { relay.pairing.beVisible(approve) } // visible from here on
        block()
        job.cancel()
        job.join()
    }

    @Test
    fun nearbyDevicesPairWhenBothPeopleAgree() = test {
        two { a, b ->
            b.serveEcho()
            // Not visible, so not found and not to be paired with.
            assertNull(kotlinx.coroutines.withTimeoutOrNull(300) { a.pairing.nearby().first { it.isNotEmpty() } })
            error(RelayError.NotPaired) { a.pairing.pairNearby(b.deviceId!!) { true } }
            b.pairing.createInvite() // lets strangers connect, but doesn't make it visible
            error(RelayError.PairingRejected) { a.pairing.pairNearby(b.deviceId!!) { true } }

            var there: PairingRequest? = null
            var here: PairingRequest? = null
            visible(b, { there = it; delay(100); assertTrue(a.devices.value.isEmpty() && b.devices.value.isEmpty()); true }) {
                val d = a.pairing.nearby().first { it.isNotEmpty() }.single()
                assertEquals(b.deviceId to "Phone", d.id to d.name)
                val r = a.pairing.pairNearby(d.id) { here = it; true }
                assertEquals(r.verificationCode, there!!.verificationCode)
            }
            assertEquals(here!!.verificationCode, there!!.verificationCode)
            assertEquals("Desktop" to "Phone", there!!.name to here!!.name)
            assertEquals("hi", a.echo(b, "hi"))
        }
    }

    @Test
    fun nearbyPairingNeedsBothToAgree() = test {
        two { a, b ->
            fun nothing() = assertTrue(a.devices.value.isEmpty() && b.devices.value.isEmpty())
            visible(b, { false }) { error(RelayError.PairingRejected) { a.pairing.pairNearby(b.deviceId!!) { delay(20_000); true } } } // ends the question here
            nothing()
            val shown = kotlinx.coroutines.CompletableDeferred<Unit>()
            val ended = kotlinx.coroutines.CompletableDeferred<Unit>()
            val waits: suspend (PairingRequest) -> Boolean = { shown.complete(Unit); try { delay(20_000); true } finally { ended.complete(Unit) } }
            visible(b, waits) {
                error(RelayError.PairingRejected) { a.pairing.pairNearby(b.deviceId!!) { shown.await(); false } }
                ended.await()
            }
            nothing()
            // One question at a time.
            val c = testRelay("Other", net)
            c.start()
            val asked = kotlinx.coroutines.CompletableDeferred<Unit>()
            visible(b, { asked.complete(Unit); delay(20_000); true }) {
                kotlinx.coroutines.coroutineScope {
                    val first = launch { a.pairing.pairNearby(b.deviceId!!) { true } }
                    asked.await()
                    error(RelayError.PairingRejected) { c.pairing.pairNearby(b.deviceId!!) { true } }
                    first.cancel()
                }
            }
            nothing()
            c.stop()
        }
    }

    /** Someone in between must not be able to choose a nonce after seeing the other. */
    @Test
    fun nearbyPairingRefusesAChangedNonce() = test {
        val b = testRelay("Phone", net)
        b.start()
        var asked = false
        val stranger = net.transport().start(ByteArray(32) { 5 }, object : com.tamrakar.relay.transport.TransportHost {
            override val scope = b.scope
            override val store = InMemoryStore()
            override val trusted = kotlinx.coroutines.flow.MutableStateFlow(emptySet<DeviceId>())
            override val pairing = kotlinx.coroutines.flow.MutableStateFlow(false)
            override fun onIncoming(link: com.tamrakar.relay.transport.Link) = Unit
        })
        visible(b, { asked = true; true }) {
            b.pairing.strangers.first { it }
            var dialed: com.tamrakar.relay.transport.Link? = null
            while (dialed == null) dialed = runCatching { stranger.dial(b.deviceId!!, emptyList()) }.getOrNull() ?: null.also { delay(20) }
            val link = dialed
            val s = link.open()
            s.send(FrameType.HELLO, Hello(1, 1, "Evil", "Desktop", b.namespace))
            assertTrue(s.expect<Hello>(FrameType.HELLO_ACK).visible)
            s.send(FrameType.PAIR_REQUEST, PairRequest(commitment = Pairing.commitment(stranger.deviceId, b.deviceId!!, ByteArray(16))))
            s.expect<PairNonce>(FrameType.PAIR_NONCE)
            s.send(FrameType.PAIR_NONCE, PairNonce(ByteArray(16) { 1 }))
            assertEquals(PairResponse(false, "MalformedData"), s.expect<PairResponse>(FrameType.PAIR_RESPONSE))
        }
        assertFalse(asked)
        assertTrue(b.devices.value.isEmpty())
        b.stop()
    }

    @Test
    fun permissionsAndServicesAreEnforced() = test {
        two(emptySet()) { a, b ->
            a.serveEcho()
            pair(a, b)
            error(RelayError.PermissionDenied) { b.echo(a, "x") }
            a.setPermissions(b.deviceId!!, setOf(echo))
            assertEquals("x", b.echo(a, "x"))
            error(RelayError.ServiceUnavailable) { a.echo(b, "x") }
        }
    }

    @Test
    fun removedDevicesStayOut() = test {
        two { a, b ->
            a.serveEcho()
            pair(a, b)
            a.remove(b.deviceId!!)
            b.devices.first { it.single().state != ConnectionState.Connected }
            error(RelayError.NotPaired) { b.echo(a, "x") }
            error(RelayError.NotPaired) { a.connect(b.deviceId!!) }
            pair(a, b) // and can pair again
            assertEquals("x", b.echo(a, "x"))
        }
    }

    @Test
    fun reconnectsAfterLosingTheLink() = test {
        two { a, b ->
            a.serveEcho()
            pair(a, b)
            repeat(3) {
                net.dropLinks()
                assertEquals("again", b.echo(a, "again"))
            }
            net.dropLinks()
            // Without being asked, too.
            a.devices.first { it.single().state == ConnectionState.Connected }
        }
    }

    /** Pairing used to finish before the transport let the device in. */
    @Test
    fun newDevicesCanDialAtOnce() = test {
        repeat(200) {
            two { a, b ->
                pair(a, b)
                net.dropLinks()
                awaitAll(async0 { a.connect(b.deviceId!!) }, async0 { b.connect(a.deviceId!!) })
            }
        }
    }

    @Test
    fun simultaneousDialsSettle() = test {
        two { a, b ->
            a.serveEcho(); b.serveEcho()
            pair(a, b)
            repeat(10) {
                net.dropLinks()
                awaitAll(async0 { b.echo(a, "1") }, async0 { a.echo(b, "2") })
            }
        }
    }

    private suspend fun <T> async0(block: suspend () -> T) = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.currentCoroutineContext()).async { block() }

    @Test
    fun pausedLinksHoldData() = test {
        two { a, b ->
            a.serveEcho()
            pair(a, b)
            net.pause()
            b.devices.first { it.single().state == ConnectionState.Paused }
            val before = net.deliveredBytes
            val reply = async0 { b.echo(a, "later") }
            delay(200)
            assertEquals(before, net.deliveredBytes)
            net.resume()
            assertEquals("later", reply.await())
        }
    }

    @Test
    fun restartKeepsIdentityAndPairing() = test {
        val dir = Files.createTempDirectory("relay").toFile()
        val a = testRelay("Desktop", net, setOf(echo)) { store = FileStore(dir) }
        val b = testRelay("Phone", net)
        a.start(); b.start(); a.serveEcho()
        pair(a, b)
        a.rename(b.deviceId!!, "My phone")
        val id = a.deviceId
        a.stop()
        error(RelayError.NotRunning) { a.connect(b.deviceId!!) }
        val again = testRelay("Desktop", net) { store = FileStore(dir) }
        again.start(); again.serveEcho()
        assertEquals(id, again.deviceId)
        assertEquals("My phone", again.devices.value.single().name)
        assertEquals("still paired", b.echo(again, "still paired"))
        assertEquals("rw-------", java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(dir.toPath().resolve("identity"))))
        again.stop(); b.stop()
        dir.deleteRecursively()
    }

    @Test
    fun differentApplicationsCantPair() = test {
        two { a, _ ->
            val c = testRelay("Other", net) { namespace = "org.example" }
            c.start()
            error(RelayError.ProtocolIncompatible) { c.pairing.accept(a.pairing.createInvite()) }
            c.stop()
        }
    }

    @Test
    fun wireSkipsUnknownFieldsAndRejectsGarbage() {
        val h = Hello(1, 1, "n", "Android", "ns", listOf("a"), true)
        val bytes = Wire.encode(h)
        assertEquals(h, Wire.decode<Hello>(bytes + byteArrayOf(0x7a, 2, 1, 2))) // field 15, two bytes
        assertFailsWith<RelayException> { Wire.decode<Hello>(byteArrayOf(0x1a, 100, 1)) }
        val r = java.util.Random(1)
        repeat(20_000) {
            val junk = ByteArray(r.nextInt(40)).also(r::nextBytes)
            try {
                Wire.decode<Hello>(junk)
            } catch (_: RelayException) {
            }
        }
    }

    @Test
    fun invitationSurvivesOnlyExactText() = test {
        two { a, b ->
            val code = a.pairing.createInvite().code
            error(RelayError.InvitationInvalid) { b.pairing.accept(code.dropLast(20)) }
            assertNull(b.devices.value.firstOrNull())
            b.pairing.accept(" $code\n")
        }
    }
}

class BackgroundFailureTest {
    @Test
    fun backgroundFailuresAreRecordedWithoutDetails() = runBlocking {
        val r = testRelay("A", SimulatedNetwork())
        r.start()
        r.scope.launch { error("private detail") }.join()
        val trace = r.diagnostics.export()
        assertTrue("background.failure" in trace && "IllegalStateException" in trace)
        assertFalse("private detail" in trace)
        assertEquals(Relay.State.Running, r.state.value)
        r.stop()
    }
}
