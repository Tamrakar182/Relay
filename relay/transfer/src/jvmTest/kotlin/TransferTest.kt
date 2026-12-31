package np.com.manjultamrakar.relay.transfer

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import np.com.manjultamrakar.relay.DeviceId
import np.com.manjultamrakar.relay.FileStore
import np.com.manjultamrakar.relay.Relay
import np.com.manjultamrakar.relay.RelayError
import np.com.manjultamrakar.relay.RelayException
import np.com.manjultamrakar.relay.testing.SimulatedNetwork
import np.com.manjultamrakar.relay.testing.pair
import np.com.manjultamrakar.relay.testing.testRelay
import np.com.manjultamrakar.relay.transport.ActiveTransport
import np.com.manjultamrakar.relay.transport.Link
import np.com.manjultamrakar.relay.transport.RelayStream
import np.com.manjultamrakar.relay.transport.RelayTransport
import np.com.manjultamrakar.relay.transport.TransportHost
import java.io.File
import java.nio.file.Files
import java.util.Random
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class TransferTest {
    private val net = SimulatedNetwork()
    private val dir = Files.createTempDirectory("relay-transfer").toFile()
    private val inbox = File(dir, "inbox")

    @AfterTest
    fun clean() {
        dir.deleteRecursively()
    }

    private fun file(name: String, size: Int, seed: Long = 1) = File(dir, name).apply {
        parentFile.mkdirs()
        writeBytes(ByteArray(size).also { Random(seed).nextBytes(it) })
    }

    private fun relay(name: String, block: np.com.manjultamrakar.relay.RelayConfig.Builder.() -> Unit = {}) =
        testRelay(name, net, setOf(Transfers.SEND), block)

    private fun test(block: suspend CoroutineScope.(Relay, Relay) -> Unit) = runBlocking(Dispatchers.Default) {
        val a = relay("Desktop")
        val b = relay("Phone") { store = FileStore(File(dir, "store")) }
        a.start(); b.start()
        a.transfers
        b.transfers.receiveInto(FolderDestination(inbox)) { true }
        pair(a, b)
        withTimeout(40.seconds) { block(a, b) }
        a.stop(); b.stop()
    }

    private suspend fun failure(t: Transfer) = assertFailsWith<RelayException> { t.await() }.error
    private fun partials() = File(inbox, ".relay-partial").list()?.toList().orEmpty()

    @Test
    fun sendsFilesAndFolders() = test { a, b ->
        val one = file("photo.jpg", 3_000_001)
        val folder = File(dir, "src")
        file("src/a.txt", 10); file("src/sub/b.bin", 256 * 1024 * 2); file("src/empty", 0)
        Files.createSymbolicLink(File(folder, "link").toPath(), one.toPath())
        inbox.mkdirs(); File(inbox, "photo.jpg").writeText("already here")
        a.transfers.send(b.deviceId!!, one.asSources() + folder.asSources()).await()
        assertEquals("already here", File(inbox, "photo.jpg").readText())
        assertContentEquals(one.readBytes(), File(inbox, "photo (1).jpg").readBytes())
        assertContentEquals(File(folder, "sub/b.bin").readBytes(), File(inbox, "src/sub/b.bin").readBytes())
        assertEquals(0, File(inbox, "src/empty").length())
        assertFalse(File(inbox, "src/link").exists())
        val got = b.transfers.all.value.single()
        got.await()
        assertEquals(4, got.savedTo.value.size)
        assertTrue(partials().isEmpty())
        assertFalse("photo" in a.diagnostics.export() + b.diagnostics.export())
    }

    @Test
    fun resumesAfterDrops() = test { a, b ->
        val f = file("video.mp4", 24_000_000)
        net.bandwidth = 60_000_000
        val before = net.deliveredBytes
        val t = a.transfers.send(b.deviceId!!, f.asSources())
        repeat(3) { i ->
            t.status.first { it.bytesDone > (i + 1) * 5_000_000L }
            net.dropLinks()
        }
        t.await()
        assertContentEquals(f.readBytes(), File(inbox, "video.mp4").readBytes())
        val sent = net.deliveredBytes - before
        assertTrue(sent < 34_000_000, "sent $sent bytes for a 24 MB file")
    }

    private class Faulty(private val real: RelayTransport, private val failure: (String) -> Boolean) : RelayTransport {
        override suspend fun start(seed: ByteArray, host: TransportHost): ActiveTransport {
            val active = real.start(seed, host)
            return object : ActiveTransport by active {
                override suspend fun dial(peer: DeviceId, hints: List<String>): Link {
                    val link = active.dial(peer, hints)
                    return object : Link by link {
                        override suspend fun accept(): RelayStream? = link.accept()?.let(::FaultyStream)
                    }
                }
            }
        }

        private inner class FaultyStream(private val stream: RelayStream) : RelayStream by stream {
            override suspend fun write(from: ByteArray, offset: Int, length: Int) {
                if (failure("write")) throw RelayException(RelayError.ConnectionLost)
                stream.write(from, offset, length)
            }

            override suspend fun finish() {
                if (failure("finish")) throw RelayException(RelayError.ConnectionLost)
                stream.finish()
            }
        }
    }

    private fun whenTheEndFails(at: String, dropLinks: Boolean) = runBlocking(Dispatchers.Default) {
        val saved = File(inbox, "photo.jpg")
        val failed = AtomicBoolean()
        val a = relay("Desktop")
        val b = relay("Phone") {
            transport = Faulty(net.transport()) { step ->
                (step == at && saved.exists() && failed.compareAndSet(false, true)).also { if (it && dropLinks) net.dropLinks() }
            }
        }
        a.start(); b.start()
        a.transfers
        val asked = AtomicInteger()
        b.transfers.receiveInto(FolderDestination(inbox)) { asked.incrementAndGet(); true }
        pair(a, b)
        withTimeout(20.seconds) {
            a.transfers.send(b.deviceId!!, file("photo.jpg", 600_000).asSources()).await()
            b.transfers.all.first { it.isNotEmpty() }.first().await()
            delay(300)
            assertTrue(failed.get())
            assertEquals(1, asked.get())
            assertEquals(listOf(TransferStatus.Phase.Completed), b.transfers.all.value.map { it.status.value.phase })
            assertEquals(listOf(saved.path), inbox.listFiles()!!.filter { it.isFile }.map { it.path })
        }
        a.stop(); b.stop()
    }

    @Test
    fun aSavedFileIsCompleteWhenTheSenderClosesFirst() = whenTheEndFails("finish", dropLinks = false)

    @Test
    fun aSavedFileIsNotReceivedTwiceWhenTheConnectionDropsAtTheEnd() = whenTheEndFails("write", dropLinks = true)

    @Test
    fun guestsResumeAfterDropsToo() = runBlocking(Dispatchers.Default) {
        val a = relay("Desktop")
        val b = relay("Phone") { guestPermissions = setOf(Transfers.SEND) }
        a.start(); b.start()
        a.transfers
        var asked = 0
        b.transfers.receiveInto(FolderDestination(inbox)) { asked++; "secret" !in it.files.single().path }
        val visible = launch { b.pairing.beVisible { false } }
        withTimeout(40.seconds) {
            a.pairing.nearby().first { it.isNotEmpty() }
            a.connectNearby(b.deviceId!!)
            val f = file("guest.mp4", 12_000_000)
            net.bandwidth = 60_000_000
            val t = a.transfers.send(b.deviceId!!, f.asSources())
            t.status.first { it.bytesDone > 5_000_000L }
            net.dropLinks()
            t.await()
            assertEquals(1, asked)
            assertContentEquals(f.readBytes(), File(inbox, "guest.mp4").readBytes())
            assertEquals(RelayError.TransferRejected, failure(a.transfers.send(b.deviceId!!, file("secret.txt", 10).asSources())))
        }
        visible.cancel()
        a.stop(); b.stop()
    }

    @Test
    fun resumingDoesNotReadTheSentPartAgain() = test { a, b ->
        val f = file("again.bin", 24_000_000)
        val read = AtomicLong()
        val source = object : FileSource by f.asSources().single() {
            override suspend fun open(offset: Long): FileSource.Reader {
                val r = f.asSources().single().open(offset)
                return object : FileSource.Reader by r {
                    override suspend fun read(into: ByteArray, offset: Int, length: Int) = r.read(into, offset, length).also { read.addAndGet(it.toLong()) }
                }
            }
        }
        net.bandwidth = 60_000_000
        val t = a.transfers.send(b.deviceId!!, listOf(source))
        repeat(3) { i ->
            t.status.first { it.bytesDone > (i + 1) * 5_000_000L }
            net.dropLinks()
        }
        t.await()
        assertContentEquals(f.readBytes(), File(inbox, "again.bin").readBytes())
        assertTrue(read.get() < 34_000_000, "read ${read.get()} bytes of a 24 MB file")
    }

    @Test
    fun resumesAfterBothAppsRestart() = test { a, b ->
        val f = file("big.bin", 40_000_000)
        net.bandwidth = 80_000_000
        val t = a.transfers.send(b.deviceId!!, f.asSources())
        t.status.first { it.bytesDone > 20_000_000 }
        val id = b.deviceId!!
        a.stop(); b.stop()
        assertEquals(1, partials().size)
        val b2 = relay("Phone") { store = FileStore(File(dir, "store")) }
        var asked = false
        b2.transfers.receiveInto(FolderDestination(inbox)) { asked = true; true }
        b2.start(); a.start()
        val before = net.deliveredBytes
        a.transfers.send(id, f.asSources(), transferId = t.id).await()
        assertFalse(asked)
        assertTrue(net.deliveredBytes - before < 30_000_000, "resent ${net.deliveredBytes - before}")
        assertContentEquals(f.readBytes(), File(inbox, "big.bin").readBytes())
        b2.stop()
    }

    @Test
    fun pauseHoldsAndResumeContinues() = test { a, b ->
        val f = file("p.bin", 12_000_000)
        net.bandwidth = 30_000_000
        val t = a.transfers.send(b.deviceId!!, f.asSources())
        t.status.first { it.bytesDone > 3_000_000 }
        t.pause()
        t.status.first { it.phase == TransferStatus.Phase.Paused }
        delay(200)
        val held = net.deliveredBytes
        delay(300)
        assertTrue(net.deliveredBytes - held < 10_000)
        t.resume()
        t.await()
        assertContentEquals(f.readBytes(), File(inbox, "p.bin").readBytes())
    }

    @Test
    fun changedSourceStartsOverInsteadOfMixing() = test { a, b ->
        val f = file("doc.bin", 10_000_000)
        net.bandwidth = 30_000_000
        val t = a.transfers.send(b.deviceId!!, f.asSources())
        t.status.first { it.bytesDone > 3_000_000 }
        net.dropLinks()
        file("doc.bin", 10_000_000, seed = 2).setLastModified(1_000_000)
        assertEquals(RelayError.SourceChanged, failure(t))
        a.transfers.send(b.deviceId!!, f.asSources(), t.id).await()
        assertContentEquals(f.readBytes(), File(inbox, "doc.bin").readBytes())
    }

    @Test
    fun aFileEditedWhileItIsSentIsRefused() = test { a, b ->
        val f = file("live.bin", 10_000_000)
        net.bandwidth = 20_000_000
        val t = a.transfers.send(b.deviceId!!, f.asSources())
        t.status.first { it.bytesDone > 3_000_000 }
        file("live.bin", 10_000_000, seed = 2).setLastModified(1_000_000)
        assertEquals(RelayError.SourceChanged, failure(t))
        assertFalse(File(inbox, "live.bin").exists())
    }

    @Test
    fun sameSizeEditWithoutTimestampIsCaughtByHashes() = test { a, b ->
        var content = ByteArray(8_000_000).also { Random(1).nextBytes(it) }
        val source = object : FileSource {
            override val path = "x.bin"
            override val size = 8_000_000L
            override val mimeType: String? = null
            override val modifiedMillis = 0L
            override suspend fun open(offset: Long): FileSource.Reader {
                val s = content.inputStream().apply { skip(offset) }
                return object : FileSource.Reader {
                    override suspend fun read(into: ByteArray, offset: Int, length: Int) = s.read(into, offset, length)
                    override fun close() = Unit
                }
            }
        }
        net.bandwidth = 30_000_000
        val t = a.transfers.send(b.deviceId!!, listOf(source))
        t.status.first { it.bytesDone > 3_000_000 }
        t.pause()
        t.status.first { it.phase == TransferStatus.Phase.Paused }
        content = ByteArray(8_000_000).also { Random(2).nextBytes(it) }
        t.resume()
        t.await()
        assertContentEquals(content, File(inbox, "x.bin").readBytes())
    }

    @Test
    fun refusalsAndCancels() = test { a, b ->
        val f = file("c.bin", 20_000_000)
        val to = b.deviceId!!
        b.transfers.receiveInto(FolderDestination(inbox)) { false }
        assertEquals(RelayError.TransferRejected, failure(a.transfers.send(to, f.asSources())))
        b.setPermissions(a.deviceId!!, emptySet())
        assertEquals(RelayError.PermissionDenied, failure(a.transfers.send(to, f.asSources())))
        b.setPermissions(a.deviceId!!, setOf(Transfers.SEND))
        b.transfers.receiveInto(FolderDestination(inbox)) { true }
        net.bandwidth = 20_000_000

        val bySender = a.transfers.send(to, f.asSources())
        bySender.status.first { it.bytesDone > 2_000_000 }
        bySender.cancel()
        b.transfers.all.first { l -> l.any { it.id == bySender.id } }.last { it.id == bySender.id }
            .status.first { it.phase == TransferStatus.Phase.Cancelled }
        assertEquals(RelayError.TransferCancelled, failure(bySender))

        val byReceiver = a.transfers.send(to, f.asSources())
        byReceiver.status.first { it.bytesDone > 2_000_000 }
        b.transfers.all.value.last { it.id == byReceiver.id }.cancel()
        assertEquals(RelayError.TransferCancelled, failure(byReceiver))
        for (i in 1..150) if (partials().isNotEmpty()) delay(20)
        assertEquals(emptyList(), partials().map { "$it sender=${bySender.id} receiver=${byReceiver.id} ${File(dir, "store").list()?.toList()}" })
        assertFalse(File(inbox, "c.bin").exists())
    }

    @Test
    fun receiverCanCancelWhileTheSenderIsAway() = test { a, b ->
        net.bandwidth = 20_000_000
        val f = file("c.bin", 20_000_000)
        val t = a.transfers.send(b.deviceId!!, f.asSources())
        t.status.first { it.bytesDone > 4_000_000 }
        val id = b.deviceId!!
        a.stop()
        val incoming = b.transfers.all.value.single()
        incoming.status.first { it.phase == TransferStatus.Phase.Waiting }
        assertEquals(1, partials().size)
        incoming.cancel()
        withTimeout(3.seconds) { while (partials().isNotEmpty()) delay(20) }
        a.start()
        assertEquals(RelayError.TransferCancelled, failure(a.transfers.send(id, f.asSources(), t.id)))
        assertTrue(partials().isEmpty())
    }

    @Test
    fun manyFilesCanEndAndBeginAtOnce() = runBlocking(Dispatchers.IO) {
        val destination = FolderDestination(inbox)
        withTimeout(30.seconds) {
            (0 until 16).map { worker ->
                launch {
                    repeat(200) { n ->
                        destination.open("$worker-$n", "$worker/$n.bin", 1).use { out ->
                            out.write(0, byteArrayOf(1), 0, 1)
                            if (n % 2 == 0) out.commit() else out.discard()
                        }
                    }
                }
            }.joinAll()
        }
        assertEquals(16 * 100, inbox.walk().count { it.isFile })
        assertFalse(File(inbox, ".relay-partial").exists())
    }

    @Test
    fun fullDiskIsReported() = test { a, b ->
        val real = FolderDestination(inbox)
        b.transfers.receiveInto(object : FileDestination by real {
            override suspend fun freeSpace() = 10L
        }) { true }
        assertEquals(RelayError.InsufficientStorage, failure(a.transfers.send(b.deviceId!!, file("d", 100).asSources())))
    }

    @Test
    fun waitsWhileOffline() = test { a, b ->
        val id = b.deviceId!!
        b.stop()
        val t = a.transfers.send(id, file("later.bin", 1000).asSources())
        t.status.first { it.error == RelayError.DeviceOffline && it.phase == TransferStatus.Phase.Waiting }
        launch { b.start() }
        t.await()
        assertEquals(1000, File(inbox, "later.bin").length())
    }

    @Test
    fun pathsAreMadeSafe() {
        for (bad in listOf("../x", "a/../../x", "", "/", "..\\x", "a/.. /b")) {
            assertFailsWith<RelayException>(bad) { safePath(bad) }
        }
        assertEquals("etc/passwd", safePath("/etc/passwd"))
        assertEquals("C_/x", safePath("C:\\x"))
        assertEquals("_CON.txt", safePath("CON.txt"))
        assertEquals("exe.txt", safePath("\u202eexe.txt. "))
        assertEquals("a_b", safePath("a\u0000\u0007?b".replace("\u0000", "")))
        assertTrue(safePath("é".repeat(500) + ".jpeg").let { it.endsWith(".jpeg") && it.encodeToByteArray().size <= 200 })
    }
}
