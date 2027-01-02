package np.com.manjultamrakar.relay.app

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import np.com.manjultamrakar.relay.DeviceId
import np.com.manjultamrakar.relay.InMemoryStore
import np.com.manjultamrakar.relay.app.localsend.LocalSendLan
import np.com.manjultamrakar.relay.app.net.CryptoException
import np.com.manjultamrakar.relay.app.net.Digest
import np.com.manjultamrakar.relay.app.net.P256Pair
import np.com.manjultamrakar.relay.app.net.Point
import np.com.manjultamrakar.relay.app.net.composed
import np.com.manjultamrakar.relay.app.net.decryptCbc
import np.com.manjultamrakar.relay.app.net.encryptCbc
import np.com.manjultamrakar.relay.app.net.hmac
import np.com.manjultamrakar.relay.app.net.localNetworks
import np.com.manjultamrakar.relay.app.net.openGcm
import np.com.manjultamrakar.relay.app.net.sha512
import np.com.manjultamrakar.relay.app.quickshare.Endpoint
import np.com.manjultamrakar.relay.app.quickshare.QuickShareLan
import np.com.manjultamrakar.relay.app.quickshare.ScanCode
import np.com.manjultamrakar.relay.app.quickshare.ServiceName
import np.com.manjultamrakar.relay.app.quickshare.announce
import np.com.manjultamrakar.relay.app.quickshare.base64
import np.com.manjultamrakar.relay.app.quickshare.lookUp
import np.com.manjultamrakar.relay.secureRandomBytes
import np.com.manjultamrakar.relay.transfer.FolderDestination
import np.com.manjultamrakar.relay.transfer.OfferedFile
import np.com.manjultamrakar.relay.transfer.TransferStatus.Phase
import np.com.manjultamrakar.relay.transfer.asSources
import platform.Foundation.NSData
import platform.Foundation.NSDate
import platform.Foundation.NSFileManager
import platform.Foundation.NSRunLoop
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSUUID
import platform.Foundation.create
import platform.Foundation.dataWithContentsOfURL
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.runUntilDate
import platform.Foundation.writeToURL
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class, DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)
class OtherAppsOnIosTest {
    private val dir = NSURL.fileURLWithPath(NSTemporaryDirectory() + NSUUID().UUIDString, true)

    @AfterTest
    fun cleanUp() {
        NSFileManager.defaultManager.removeItemAtURL(dir, null)
    }

    private fun inside(path: String) = dir.URLByAppendingPathComponent(path)!!

    private fun test(block: suspend CoroutineScope.() -> Unit) {
        val running = GlobalScope.async(Dispatchers.Default) { withTimeout(40.seconds) { block() } }
        while (!running.isCompleted) NSRunLoop.mainRunLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.01))
        running.getCompletionExceptionOrNull()?.let { throw it }
    }

    private inner class Person(override val name: String) : NearbyHost {
        val codes = MutableStateFlow<List<String?>>(emptyList())
        val messages = MutableStateFlow<List<Pair<String, String>>>(emptyList())
        override val relay = DeviceId("relay-of-$name")
        override val store = InMemoryStore()
        override val destination = FolderDestination(inside(name))
        override suspend fun accept(sender: String, from: String, files: List<OfferedFile>, code: String?): Boolean {
            codes.update { it + code }
            return true
        }
        override fun message(sender: String, from: String, text: String) = messages.update { it + (from to text) }
        fun got(path: String) = NSData.dataWithContentsOfURL(inside("$name/$path"))
    }

    private fun write(path: String, size: Int): NSURL = inside(path).also { url ->
        NSFileManager.defaultManager.createDirectoryAtURL(url.URLByDeletingLastPathComponent!!, true, null, null)
        assertTrue(secureRandomBytes(size).usePinned { NSData.create(bytes = it.addressOf(0), length = size.convert()) }.writeToURL(url, true))
    }

    private suspend fun Parcel.end() = status.first { it.phase.isFinal }.phase

    @Test
    fun localSendExchangesFilesAndText() = test {
        val (ann, bob) = Person("Ann") to Person("Bob")
        val a = LocalSendLan(phone = true, port = 53941)
        val b = LocalSendLan(phone = true, port = 53942)
        val running = listOf(launch { a.run(ann) }, launch { b.run(bob) })
        val address = localNetworks().first().address
        var to: LocalSendDevice? = null
        while (to == null) to = a.find("$address:53942")
        assertEquals("Bob" to bob.relay, to.name to to.relay)
        write("trip/one é.jpg", 20_000_000); write("trip/deep/two.txt", 10)
        assertEquals(Phase.Completed, a.send(to, inside("trip").asSources()) { null }.end())
        for (f in listOf("trip/one é.jpg", "trip/deep/two.txt")) assertEquals(NSData.dataWithContentsOfURL(inside(f)), bob.got(f), f)
        a.sendText(to, "hello") { null }
        assertEquals("Ann" to "hello", bob.messages.first { it.isNotEmpty() }.single())
        running.forEach { it.cancelAndJoin() }
    }

    @Test
    fun quickShareExchangesFilesAndText() = test {
        val (ann, bob) = Person("Ann") to Person("Bob")
        val a = QuickShareLan(phone = true)
        val b = QuickShareLan(phone = true)
        val running = listOf(launch { a.run(ann) }, launch { b.run(bob) })
        val network = localNetworks().first()
        val found = MutableStateFlow<QuickShareDevice?>(null)
        val looking = launch {
            lookUp(network, MutableStateFlow(true)) { ip, all ->
                all.firstOrNull { it.texts["relay"] == bob.relay.value }?.let { found.value = QuickShareDevice(ServiceName.idIn(it.name)!!, "Bob", true, ip.toString(), it.port) }
            }
        }
        val to = found.first { it != null }!!
        looking.cancelAndJoin()
        val photo = write("photo.jpg", 20_000_000)
        val sent = a.send(to, photo.asSources())
        assertEquals(Phase.Completed, sent.end())
        assertEquals(sent.code.value, bob.codes.value.single())
        assertEquals(NSData.dataWithContentsOfURL(photo), bob.got("photo.jpg"))
        a.sendText(to, "hello")
        assertEquals("Ann" to "hello", bob.messages.first { it.isNotEmpty() }.single())
        running.forEach { it.cancelAndJoin() }
    }

    @Test
    fun aQuickSharePhoneIsListed() = test {
        val a = QuickShareLan(phone = false)
        val running = launch { a.run(Person("Ann")) }
        val about = mapOf("n" to base64(Endpoint("Test Phone", Endpoint.PHONE).encode()))
        val announcing = launch { announce(localNetworks().first(), ServiceName.of("tEsI"), 4321, about, true) }
        assertEquals("Test Phone", a.devices.first { l -> l.any { it.id == "tEsI" } }.first { it.id == "tEsI" }.name)
        announcing.cancelAndJoin()
        running.cancelAndJoin()
    }

    @Test
    fun encryptionGivesTheKnownAnswers() {
        fun hex(text: String) = text.hexToByteArray()
        assertEquals("ddaf35a193617abacc417349ae20413112e6fa4e89a97ea20a9eeee64b55d39a2192992a274fc1a836ba3c23a3feebbd454d4423643ce80e2a9ac94fa54ca49f", sha512("abc".encodeToByteArray()).toHexString())
        assertEquals("5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843", hmac("Jefe".encodeToByteArray(), "what do ya want ".encodeToByteArray(), "for nothing?".encodeToByteArray()).toHexString())
        val digest = Digest().apply { update("abcd".encodeToByteArray(), 3) }
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", digest.finish().toHexString())
        val key = hex("603deb1015ca71be2b73aef0857d77811f352c073b6108d72d9810a30914dff4")
        val iv = hex("000102030405060708090a0b0c0d0e0f")
        val plain = hex("6bc1bee22e409f96e93d7e117393172a")
        val sealed = encryptCbc(key, iv, plain)
        assertEquals("f58c4c04d6e5f1ba779eabfb5f7bfbd6", sealed.copyOf(16).toHexString())
        assertContentEquals(plain, decryptCbc(key, iv, sealed))
        assertContentEquals(ByteArray(0), openGcm(ByteArray(16), ByteArray(12), hex("58e2fccefa7e3061367f1d57a4e7455a"), ByteArray(0)))
        assertFailsWith<CryptoException> { openGcm(ByteArray(16), ByteArray(12), hex("58e2fccefa7e3061367f1d57a4e7455b"), ByteArray(0)) }
        val (one, two) = P256Pair() to P256Pair()
        assertContentEquals(one.agree(two.public), two.agree(one.public))
        assertFailsWith<CryptoException> { one.agree(Point(ByteArray(32), ByteArray(32))) }
        assertEquals(64, ScanCode().prove(ByteArray(32)).size)
        assertNull(ScanCode().nameOf(Endpoint("Someone", Endpoint.PHONE)))
    }

    @Test
    fun textAndDatesReadAsOnOtherDevices() {
        assertEquals("\u00e9", composed("e\u0301"))
        assertEquals("ann-s-iphone-e", hostnameFor("Ann s iPhone é"))
        val noon = 1_750_000_000_000L
        assertTrue(Regex("Today \\d\\d:\\d\\d").matches(dateAndTime(noon, noon)))
        assertTrue(Regex("Yesterday \\d\\d:\\d\\d:\\d\\d").matches(dateAndTime(noon - 86_400_000, noon, true)))
        assertTrue(Regex("\\d+ [A-Z][a-z]+ 2024 .*").matches(dateAndTime(noon - 365 * 86_400_000L, noon)), dateAndTime(noon - 365 * 86_400_000L, noon))
    }
}
