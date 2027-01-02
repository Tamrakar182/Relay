package np.com.manjultamrakar.relay.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import np.com.manjultamrakar.relay.DeviceId
import np.com.manjultamrakar.relay.InMemoryStore
import np.com.manjultamrakar.relay.RelayError
import np.com.manjultamrakar.relay.RelayException
import np.com.manjultamrakar.relay.app.net.inet
import np.com.manjultamrakar.relay.app.net.localNetworks
import np.com.manjultamrakar.relay.app.quickshare.Dns
import np.com.manjultamrakar.relay.app.quickshare.Endpoint
import np.com.manjultamrakar.relay.app.quickshare.QuickShareLan
import np.com.manjultamrakar.relay.app.quickshare.ScanCode
import np.com.manjultamrakar.relay.app.quickshare.ServiceName
import np.com.manjultamrakar.relay.app.quickshare.base64
import np.com.manjultamrakar.relay.app.quickshare.fromBase64
import np.com.manjultamrakar.relay.app.quickshare.hkdf
import np.com.manjultamrakar.relay.transfer.FolderDestination
import np.com.manjultamrakar.relay.transfer.OfferedFile
import np.com.manjultamrakar.relay.transfer.TransferStatus.Phase
import np.com.manjultamrakar.relay.transfer.asSources
import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.net.InetAddress
import java.net.Socket
import java.nio.file.Files
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.ECFieldFp
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.jmdns.JmDNS
import javax.jmdns.ServiceInfo
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class QuickShareTest {
    private val dir = Files.createTempDirectory("quickshare").toFile()

    private inner class Person(override val name: String, scope: CoroutineScope) : NearbyHost {
        val inbox = File(dir, name)
        val asked = MutableStateFlow<List<Triple<String, List<OfferedFile>, String?>>>(emptyList())
        val messages = MutableStateFlow<List<Pair<String, String>>>(emptyList())
        var decide: suspend () -> Boolean = { true }
        override val relay = DeviceId("relay-of-$name")
        override val store = InMemoryStore()
        override val destination = FolderDestination(inbox)
        override suspend fun accept(sender: String, from: String, files: List<OfferedFile>, code: String?): Boolean {
            asked.update { it + Triple(from, files, code) }
            return decide()
        }
        override fun message(sender: String, from: String, text: String) = messages.update { it + (from to text) }
        val service = QuickShareLan(phone = false)
        val running = scope.launch { service.run(this@Person) }
        suspend fun leave() = running.cancelAndJoin()
    }

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun test(block: suspend CoroutineScope.() -> Unit) = runBlocking(Dispatchers.Default) { withTimeout(50.seconds) { block() } }

    private fun file(name: String, size: Int) = File(dir, name).apply { parentFile.mkdirs(); writeBytes(Random(size).nextBytes(size)) }

    private suspend fun Parcel.end() = status.first { it.phase.isFinal }

    private suspend fun addressOf(person: Person): QuickShareDevice {
        val network = localNetworks().first()
        val dns = JmDNS.create(network.address.inet)
        try {
            while (true) {
                val info = dns.list(ServiceName.TYPE, 1000).firstOrNull { i ->
                    i.getPropertyString("relay") == person.relay.value && i.inet4Addresses.any { it == network.address.inet }
                }
                if (info != null) return QuickShareDevice(ServiceName.idIn(info.name)!!, person.name, false, network.address.toString(), info.port)
            }
        } finally {
            dns.close()
        }
    }

    @Test
    fun sendsFilesAndText() = test {
        val a = Person("Ann", this)
        val b = Person("Bob", this)
        val bob = addressOf(b)
        file("trip/one é.jpg", 3_000_000); file("trip/deep/two.txt", 10); file("trip/empty", 0)
        b.decide = { delay(500); true }
        val sent = a.service.send(bob, File(dir, "trip").asSources())
        val code = sent.code.first { it != null }
        assertEquals(Phase.Completed, sent.end().phase)
        val got = b.service.parcels.first { it.isNotEmpty() }.single()
        assertEquals(Phase.Completed, got.end().phase)
        assertEquals("Ann" to 3, got.device to got.savedTo.value.size)
        assertEquals(code, b.asked.value.single().third)
        for (f in listOf("trip/one é.jpg", "trip/deep/two.txt", "trip/empty")) assertContentEquals(File(dir, f).readBytes(), File(b.inbox, f).readBytes(), f)

        a.service.sendText(bob, "hello Bob")
        assertEquals("Ann" to "hello Bob", b.messages.first { it.isNotEmpty() }.single())

        b.decide = { false }
        val refused = a.service.send(bob, file("no.bin", 10).asSources()).end()
        assertEquals(Phase.Failed to RelayError.TransferRejected, refused.phase to refused.error)
        a.leave(); b.leave()
        assertFailsWith<RelayException> { a.service.sendText(bob, "too late") }
    }

    @Test
    fun eitherSideCanStop() = test {
        val a = Person("Ann", this)
        val b = Person("Bob", this)
        val bob = addressOf(b)

        val waiting = MutableStateFlow(true)
        b.decide = { try { delay(20.seconds); true } finally { waiting.value = false } }
        val withdrawn = a.service.send(bob, file("later.bin", 10).asSources())
        b.asked.first { it.isNotEmpty() }
        withdrawn.cancel()
        waiting.first { !it }
        assertEquals(Phase.Cancelled, withdrawn.end().phase)

        b.decide = { true }
        val big = file("big.bin", 300_000_000)
        for (side in listOf("receiver", "sender")) {
            val sent = a.service.send(bob, big.asSources())
            val got = b.service.parcels.first { l -> l.any { !it.status.value.phase.isFinal } }.last()
            got.status.first { it.bytesDone > 0 }
            if (side == "receiver") got.cancel() else sent.cancel()
            assertEquals(Phase.Cancelled, (if (side == "receiver") got else sent).end().phase, side)
            assertEquals(Phase.Cancelled, (if (side == "receiver") sent else got).end().phase, side)
            while (File(b.inbox, ".relay-partial").list().orEmpty().isNotEmpty()) delay(10)
        }
        assertTrue(!File(b.inbox, "big.bin").exists())
        a.leave(); b.leave()
    }

    @Test
    fun nonsenseIsRefusedAndOthersStillGetThrough() = test {
        val a = Person("Ann", this)
        val b = Person("Bob", this)
        val bob = addressOf(b)
        for (bytes in listOf(byteArrayOf(0x7f, 0, 0, 0), ByteArray(4), byteArrayOf(0, 0, 0, 3, 1, 2, 3))) {
            val closed = async(Dispatchers.IO) {
                Socket(InetAddress.getByName(bob.address), bob.port).use { s ->
                    s.soTimeout = 8_000
                    s.getOutputStream().run { write(bytes); flush() }
                    if (bytes.size == 4 && bytes[0].toInt() == 0) s.shutdownOutput()
                    s.getInputStream().read()
                }
            }
            assertEquals(-1, closed.await())
        }
        assertTrue(b.asked.value.isEmpty())
        assertEquals(Phase.Completed, a.service.send(bob, file("fine.bin", 1000).asSources()).end().phase)
        a.leave(); b.leave()
    }

    @Test
    fun listensOnlyOnTheNetworkItIsAnnouncedOn() = test {
        val a = Person("Ann", this)
        val ann = addressOf(a)
        Socket(ann.address, ann.port).close()
        assertFailsWith<IOException> { Socket("127.0.0.1", ann.port).close() }
        a.leave()
        assertFailsWith<IOException> { Socket(ann.address, ann.port).close() }
    }

    @Test
    fun relayDevicesDoNotListEachOtherAsQuickShare() = test {
        val a = Person("Ann", this)
        val b = Person("Bob", this)
        addressOf(a); addressOf(b)
        delay(2.seconds)
        assertTrue(a.service.devices.value.none { it.name == "Bob" } && b.service.devices.value.none { it.name == "Ann" })
        a.leave(); b.leave()
    }

    @Test
    fun aPhoneThatAnnouncesItselfIsListed() = test {
        val a = Person("Ann", this)
        val dns = JmDNS.create(localNetworks().first().address.inet)
        try {
            val about = mapOf("n" to base64(Endpoint("Test Phone", Endpoint.PHONE).encode()))
            dns.registerService(ServiceInfo.create(ServiceName.TYPE, ServiceName.of("tEsT"), 4321, 0, 0, about))
            val phone = a.service.devices.first { l -> l.any { it.id == "tEsT" } }.first { it.id == "tEsT" }
            assertEquals(QuickShareDevice("tEsT", "Test Phone", true, localNetworks().first().address.toString(), 4321), phone)
        } finally {
            dns.close()
        }
        a.leave()
        assertTrue(a.service.devices.value.isEmpty())
    }

    @Test
    fun answersAreReadAndDamagedOnesIgnored() {
        fun label(text: String) = byteArrayOf(text.length.toByte()) + text.encodeToByteArray()
        fun short(value: Int) = byteArrayOf((value shr 8).toByte(), value.toByte())
        fun record(owner: ByteArray, kind: Int, data: ByteArray) = owner + short(kind) + short(1) + ByteArray(4) + short(data.size) + data
        val type = label("_FC9F5ED42C8A") + label("_tcp") + label("local") + 0
        val head = short(0) + short(0x8400) + short(0) + short(1) + short(0) + short(2)
        val pointer = record(type, 12, label("Phone") + short(0xc00c))
        val instance = short(0xc000 or (12 + type.size + 10))
        val packet = head + pointer + record(instance, 16, label("n=a=b") + label("x")) + record(instance, 33, short(0) + short(0) + short(53601) + short(0xc00c))
        val read = Dns.announcements(packet, ServiceName.TYPE).single()
        assertEquals(Triple("Phone", 53601, mapOf("n" to "a=b")), Triple(read.name, read.port, read.texts))
        for (size in packet.indices) assertTrue(Dns.announcements(packet.copyOf(size), ServiceName.TYPE).isEmpty())
        val own = Dns.announcement(ServiceName.TYPE, "Mac", "192-168-1-2.local.", 53602, mapOf("n" to "abc", "relay" to "id"), byteArrayOf(192.toByte(), 168.toByte(), 1, 2), 120)
        val mac = Dns.announcements(own, ServiceName.TYPE).single()
        assertEquals(Triple("Mac", 53602, mapOf("n" to "abc", "relay" to "id")), Triple(mac.name, mac.port, mac.texts))
        val random = Random(7)
        repeat(20_000) { Dns.announcements(packet.copyOf().also { p -> repeat(4) { p[random.nextInt(p.size)] = random.nextInt().toByte() } }, ServiceName.TYPE) }
        assertTrue(Dns.announcements(short(0) + short(0x8400) + short(0) + short(1) + ByteArray(4) + short(0xc00c), ServiceName.TYPE).isEmpty())
    }

    @Test
    fun aPhoneThatScannedTheCodeIsRecognised() {
        repeat(20) {
            val code = ScanCode()
            val key = fromBase64(code.link.substringAfter("#key="))!!
            assertEquals(35, key.size)
            fun derive(purpose: String) = hkdf(key, ByteArray(0), purpose.encodeToByteArray(), 16)
            val token = derive("advertisingContext")
            fun phone(name: ByteArray?, scanned: ByteArray) =
                Endpoint.decode(byteArrayOf(if (name == null) 0x12 else 0x02) + ByteArray(16) + (name?.let { byteArrayOf(it.size.toByte()) + it } ?: ByteArray(0)) + byteArrayOf(1, scanned.size.toByte()) + scanned)!!
            val iv = Random(it).nextBytes(12)
            val sealed = Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.ENCRYPT_MODE, SecretKeySpec(derive("encryptionKey"), "AES"), GCMParameterSpec(128, iv))
                updateAAD(token)
                iv + doFinal("Hidden Phone".encodeToByteArray())
            }
            assertEquals("Open Phone", code.nameOf(phone("Open Phone".encodeToByteArray(), token)))
            assertEquals("Hidden Phone", code.nameOf(phone(null, sealed)))
            assertNull(ScanCode().nameOf(phone(null, sealed)))
            assertNull(code.nameOf(Endpoint("Someone", Endpoint.PHONE)))

            val curve = AlgorithmParameters.getInstance("EC").run { init(ECGenParameterSpec("secp256r1")); getParameterSpec(ECParameterSpec::class.java) }
            val prime = (curve.curve.field as ECFieldFp).p
            val x = BigInteger(1, key.copyOfRange(3, 35))
            val root = x.pow(3).add(curve.curve.a.multiply(x)).add(curve.curve.b).mod(prime).modPow(prime.add(BigInteger.ONE).shiftRight(2), prime)
            val y = if (root.testBit(0) == (key[2].toInt() == 3)) root else prime.subtract(root)
            val public = KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(x, y), curve))
            val message = Random(it).nextBytes(32)
            val proof = code.prove(message)
            assertEquals(64, proof.size)
            assertTrue(Signature.getInstance("SHA256withECDSAinP1363Format").run { initVerify(public); update(message); verify(proof) })
        }
    }

    @Test
    fun namesAndKeysAreReadAsQuickShareWritesThem() {
        val id = ServiceName.newId()
        assertEquals(id, ServiceName.idIn(ServiceName.of(id)))
        assertEquals("ZLD0", ServiceName.idIn("I1pMRDD8n14AAA"))
        for (bad in listOf("", "Relay", "I01S", "!!!!")) assertNull(ServiceName.idIn(bad), bad)

        val phone = Endpoint.decode(Endpoint("Ann\u202e's Phone", Endpoint.PHONE).encode())!!
        assertEquals("Ann's Phone" to Endpoint.PHONE, phone.name to phone.kind)
        assertEquals("é".repeat(100), Endpoint.decode(Endpoint("é".repeat(200), Endpoint.LAPTOP).encode())!!.name)
        val hidden = Endpoint.decode(byteArrayOf(0x32) + ByteArray(16))!!
        assertEquals(null to Endpoint.PHONE, hidden.name to hidden.kind)
        assertNull(Endpoint.decode(ByteArray(5)))
        assertNull(Endpoint.decode(ByteArray(17) + 50.toByte() + "short".encodeToByteArray()))

        val expected = "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865"
        val made = hkdf(ByteArray(22) { 0x0b }, ByteArray(13) { it.toByte() }, ByteArray(10) { (0xf0 + it).toByte() }, 42)
        assertEquals(expected, made.joinToString("") { "%02x".format(it) })
    }
}
