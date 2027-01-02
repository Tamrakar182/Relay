@file:OptIn(ExperimentalForeignApi::class)

package np.com.manjultamrakar.relay.direct

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import np.com.manjultamrakar.relay.ConnectionState
import np.com.manjultamrakar.relay.DataPath
import np.com.manjultamrakar.relay.IosStore
import np.com.manjultamrakar.relay.Relay
import np.com.manjultamrakar.relay.messaging.Messaging
import np.com.manjultamrakar.relay.messaging.messaging
import np.com.manjultamrakar.relay.messaging.send
import np.com.manjultamrakar.relay.secureRandomBytes
import np.com.manjultamrakar.relay.transfer.FolderDestination
import np.com.manjultamrakar.relay.transfer.Transfers
import np.com.manjultamrakar.relay.transfer.asSources
import np.com.manjultamrakar.relay.transfer.transfers
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSUUID
import platform.Foundation.create
import platform.Foundation.dataWithContentsOfURL
import platform.Foundation.writeToURL
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@OptIn(kotlinx.cinterop.BetaInteropApi::class)
class EndToEndOnIosTest {
    private val dir = NSURL.fileURLWithPath(NSTemporaryDirectory() + NSUUID().UUIDString, true)

    @AfterTest
    fun cleanUp() {
        NSFileManager.defaultManager.removeItemAtURL(dir, null)
    }

    private fun inside(path: String) = dir.URLByAppendingPathComponent(path)!!

    private fun device(name: String) = Relay.create {
        namespace = "np.com.manjultamrakar.relay.e2e"
        device { this.name = name }
        store = IosStore(inside("$name-store"))
        defaultPermissions = setOf(Messaging.SEND, Transfers.SEND)
        direct { lan(); stunServers() }
    }

    private fun write(path: String, size: Int) = inside(path).also { url ->
        NSFileManager.defaultManager.createDirectoryAtURL(url.URLByDeletingLastPathComponent!!, true, null, null)
        val bytes = secureRandomBytes(size)
        val data = if (size == 0) NSData() else bytes.usePinned { NSData.create(bytes = it.addressOf(0), length = size.convert()) }
        assertTrue(data.writeToURL(url, true))
    }

    @Test
    fun pairsSendsAndResumes() = runBlocking(Dispatchers.Default) {
        val a = device("Mac")
        val b = device("iPhone")
        try {
            withTimeout(50.seconds) {
                a.start(); b.start()
                a.messaging
                b.transfers.receiveInto(FolderDestination(inside("inbox"))) { true }
                var got: String? = null
                b.messaging.on<String>("greeting") { got = it.payload }
                a.pairing.accept(b.pairing.createInvite())
                val path = a.devices.first { it.singleOrNull()?.path != null }.single().path!!
                println("path: $path")
                assertEquals(DataPath.Kind.DirectLan, path.kind)
                assertTrue(a.send(b.deviceId!!, "greeting", "hello").processed)
                assertEquals("hello", got)

                write("trip/one é.jpg", 30_000_000); write("trip/deep/two.txt", 10); write("trip/empty", 0)
                val t = a.transfers.send(b.deviceId!!, inside("trip").asSources())
                t.status.first { it.bytesDone > 8_000_000 }
                a.disconnect(b.deviceId!!)
                a.devices.first { it.single().state != ConnectionState.Connected }
                t.await()
                a.transfers.send(b.deviceId!!, inside("trip/deep/two.txt").asSources()).await()
                a.transfers.send(b.deviceId!!, inside("trip/deep/two.txt").asSources()).await()
                for ((from, to) in listOf("trip/one é.jpg" to "trip/one é.jpg", "trip/deep/two.txt" to "trip/deep/two.txt", "trip/empty" to "trip/empty", "trip/deep/two.txt" to "two.txt", "trip/deep/two.txt" to "two (1).txt")) {
                    assertEquals(NSData.dataWithContentsOfURL(inside(from)), NSData.dataWithContentsOfURL(inside("inbox/$to")), to)
                }
            }
        } finally {
            a.stop(); b.stop()
        }
    }
}
