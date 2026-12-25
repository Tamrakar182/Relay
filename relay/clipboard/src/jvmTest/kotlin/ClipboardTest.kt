package com.tamrakar.relay.clipboard

import com.tamrakar.relay.InMemoryStore
import com.tamrakar.relay.Relay
import com.tamrakar.relay.RelayError
import com.tamrakar.relay.RelayException
import com.tamrakar.relay.testing.SimulatedNetwork
import com.tamrakar.relay.testing.pair
import com.tamrakar.relay.testing.testRelay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private class FakeClipboard(override val reportedWithin: Duration = Duration.ZERO, val convert: (ClipContent) -> ClipContent = { it }) : SystemClipboard {
    private val events = Channel<Unit>(Channel.UNLIMITED)
    @Volatile var now: ClipContent? = null
    @Volatile var writes = 0
    override val changes = events.receiveAsFlow()
    override suspend fun read() = now
    override suspend fun write(content: ClipContent) {
        writes++
        set(convert(content))
    }

    fun set(c: ClipContent) {
        now = c
        events.trySend(Unit)
    }

    suspend fun shows(text: String) {
        while (now?.text != text) delay(5)
    }
}

class ClipboardTest {
    private val net = SimulatedNetwork()

    private fun test(block: suspend CoroutineScope.(Relay, Relay) -> Unit) = runBlocking(Dispatchers.Default) {
        val a = testRelay("Desktop", net, setOf(Clipboard.SEND))
        val b = testRelay("Phone", net, setOf(Clipboard.SEND))
        a.start(); b.start()
        a.clipboard; b.clipboard
        pair(a, b)
        withTimeout(20.seconds) { block(a, b) }
        a.stop(); b.stop()
    }

    private suspend fun quiet() = delay(200)

    @Test
    fun allFormsArrive() = test { a, b ->
        val image = Random(1).nextBytes(3_000_000)
        val clip = a.clipboard.add(ClipContent("hi", "<b>hi</b>", image, "image/webp"))
        a.clipboard.send(b.deviceId!!, clip)
        a.clipboard.send(b.deviceId!!, clip) // a repeat changes nothing
        val got = b.clipboard.history.value.single()
        assertEquals(clip.id, got.id)
        assertEquals(a.deviceId, got.origin)
        assertEquals("hi", got.content.text)
        assertEquals("<b>hi</b>", got.content.html)
        assertContentEquals(image, got.content.image)
        assertEquals("image/webp", got.content.mimeType)
    }

    @Test
    fun copiesMoveBothWaysWithoutEchoes() = test { a, b ->
        val ca = FakeClipboard()
        // Converts what it's given, as real systems do.
        val cb = FakeClipboard { c -> c.image?.let { ClipContent(image = it + 1) } ?: ClipContent(c.text!! + "\u0000") }
        a.clipboard.sync(ca); b.clipboard.sync(cb)
        ca.set(ClipContent("one"))
        cb.shows("one\u0000")
        ca.set(ClipContent(image = byteArrayOf(1, 2)))
        while (cb.now?.image?.size != 3) delay(5)
        quiet()
        assertEquals(0, ca.writes)
        assertEquals(2, cb.writes)
        cb.set(ClipContent("two"))
        ca.shows("two")
        quiet()
        assertEquals(1, ca.writes)
        assertEquals(listOf("two", null, "one"), a.clipboard.history.value.map { it.content.text })
        assertEquals(a.clipboard.history.value.map { it.id }, b.clipboard.history.value.map { it.id })
    }

    @Test
    fun simultaneousCopiesSettleOnOne() = test { a, b ->
        net.latency = 30.milliseconds
        val ca = FakeClipboard()
        val cb = FakeClipboard()
        a.clipboard.sync(ca); b.clipboard.sync(cb)
        repeat(5) { i ->
            ca.set(ClipContent("a$i"))
            cb.set(ClipContent("b$i"))
            while (ca.now?.text != cb.now?.text) delay(5)
            quiet() // and it stays that way
            assertEquals(ca.now?.text, cb.now?.text)
        }
    }

    /** One device's clip arrives just as something is copied on the other. */
    @Test
    fun aClipArrivingDuringACopySettles() = test { a, b ->
        val ca = FakeClipboard()
        val cb = FakeClipboard()
        a.clipboard.sync(ca); b.clipboard.sync(cb)
        var apart = 0
        repeat(400) { i ->
            ca.set(ClipContent("a$i"))
            val until = System.nanoTime() + Random.nextLong(1_500_000)
            while (System.nanoTime() < until) Thread.onSpinWait()
            cb.set(ClipContent("b$i"))
            if (kotlinx.coroutines.withTimeoutOrNull(1.seconds) { while (ca.now?.text != cb.now?.text) delay(1) } == null) apart++
        }
        assertEquals(0, apart, "rounds that never settled")
    }

    @Test
    fun secretsAndPrivateModeStayHere() = test { a, b ->
        val ca = FakeClipboard()
        a.clipboard.sync(ca)
        ca.set(ClipContent("password", sensitive = true))
        quiet()
        a.clipboard.setPrivateMode(true)
        ca.set(ClipContent("private"))
        quiet()
        a.clipboard.setPrivateMode(false)
        ca.set(ClipContent("open"))
        b.clipboard.history.first { it.isNotEmpty() }
        assertEquals(listOf("open"), a.clipboard.history.value.map { it.content.text })
        assertEquals(listOf("open"), b.clipboard.history.value.map { it.content.text })
        for (r in listOf(a, b)) assertTrue("open" !in r.diagnostics.export().replace("stream.open", ""))
        assertTrue("open" !in a.clipboard.history.value.toString())
    }

    /** The secret is read before the system says that it is one. */
    @Test
    fun aSecretCopiedRightAfterSomethingElseStaysHere() = test { a, b ->
        val ca = FakeClipboard(reportedWithin = 300.milliseconds)
        a.clipboard.sync(ca)
        ca.set(ClipContent("password"))
        delay(100)
        ca.set(ClipContent("password", sensitive = true))
        delay(700)
        assertTrue(a.clipboard.history.value.isEmpty() && b.clipboard.history.value.isEmpty())
        ca.set(ClipContent("open"))
        b.clipboard.history.first { it.isNotEmpty() }
    }

    @Test
    fun aSecretCopiedByTheAppStaysHere() = test { a, b ->
        // Systems may not keep the marker.
        val ca = FakeClipboard { ClipContent(it.text) }
        a.clipboard.sync(ca)
        a.clipboard.copySecret(ca, "invitation")
        assertEquals("invitation", ca.now?.text)
        quiet()
        assertTrue(a.clipboard.history.value.isEmpty() && b.clipboard.history.value.isEmpty())
    }

    @Test
    fun permissionAndSelectionAreRespected() = test { a, b ->
        b.setPermissions(a.deviceId!!, emptySet())
        val clip = a.clipboard.add(ClipContent("x"))
        assertEquals(RelayError.PermissionDenied, assertFailsWith<RelayException> { a.clipboard.send(b.deviceId!!, clip) }.error)
        b.setPermissions(a.deviceId!!, setOf(Clipboard.SEND))
        val ca = FakeClipboard()
        val r = a.clipboard.sync(ca) { false }
        ca.set(ClipContent("y"))
        quiet()
        assertTrue(b.clipboard.history.value.isEmpty())
        r.cancel()
        a.clipboard.sync(ca).cancel() // can start again
    }

    @Test
    fun clipsExpireUnlessPinned() = test { a, b ->
        a.clipboard.expiresIn = 300.milliseconds
        val keep = a.clipboard.add(ClipContent("keep"))
        val drop = a.clipboard.add(ClipContent("drop"))
        a.clipboard.pin(keep.id)
        a.clipboard.send(b.deviceId!!, drop)
        assertEquals(1, b.clipboard.history.value.size)
        a.clipboard.history.first { it.size == 1 }
        b.clipboard.history.first { it.isEmpty() }
        assertEquals("keep", a.clipboard.history.value.single().content.text)
        a.clipboard.pin(keep.id, false)
        a.clipboard.history.first { it.isEmpty() }
    }

    @Test
    fun onlyPinnedClipsSurviveARestart() = runBlocking {
        val saved = InMemoryStore()
        fun device() = testRelay("Desktop", net) { store = saved }
        val first = device()
        first.start()
        val pin = first.clipboard.add(ClipContent("pinned", "<i>pinned</i>"))
        first.clipboard.add(ClipContent("other"))
        first.clipboard.pin(pin.id)
        first.stop()
        val second = device()
        second.start()
        second.clipboard.loadPinned()
        assertEquals("<i>pinned</i>", second.clipboard.history.value.single().content.html)
        val next = second.clipboard.add(ClipContent("new"))
        assertTrue(next.sequence > pin.sequence)
        second.stop()
    }

    @Test
    fun historyIsBoundedAndHasNoRepeats() = test { a, _ ->
        repeat(120) { a.clipboard.add(ClipContent("$it")) }
        a.clipboard.add(ClipContent("119"))
        val h = a.clipboard.history.value
        assertEquals(100, h.size)
        assertEquals(listOf("119", "118"), h.take(2).map { it.content.text })
    }
}
