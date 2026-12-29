package np.com.manjultamrakar.relay.direct

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import np.com.manjultamrakar.relay.ConnectionState
import np.com.manjultamrakar.relay.InMemoryStore
import np.com.manjultamrakar.relay.Relay
import np.com.manjultamrakar.relay.messaging.Messaging
import np.com.manjultamrakar.relay.messaging.messaging
import np.com.manjultamrakar.relay.messaging.send
import np.com.manjultamrakar.relay.nativenet.RelayNet
import np.com.manjultamrakar.relay.transfer.FolderDestination
import np.com.manjultamrakar.relay.transfer.Transfers
import np.com.manjultamrakar.relay.transfer.asSources
import np.com.manjultamrakar.relay.transfer.transfers
import org.junit.Assume.assumeTrue
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

private const val KEY = "tskey-test"

class TailscaleTest {
    private val control = tailscaleControl()

    private fun device(name: String, store: InMemoryStore, key: String?, status: MutableStateFlow<TailscaleStatus?>) = Relay.create {
        namespace = "np.com.manjultamrakar.relay.tailscale"
        device { this.name = name }
        this.store = store
        defaultPermissions = setOf(Messaging.SEND, Transfers.SEND)
        directForTest {
            tailscale {
                authKey = key
                hostname = name.lowercase()
                controlUrl = control
                onStatus { status.value = it }
            }
            stunServers()
        }
    }

    @Test
    fun findsADeviceThroughTheTailnetAndSendsDirectly() = runBlocking(Dispatchers.Default) {
        assumeTrue("needs scripts/test-tailscale.sh", control != null && directAllowed())
        val dir = File.createTempFile("relay", "").apply { delete(); mkdirs() }
        val before = RelayNet.liveHandles
        val states = List(2) { MutableStateFlow<TailscaleStatus?>(null) }
        val storeOfA = InMemoryStore()
        val a = device("Desktop", storeOfA, KEY, states[0])
        val b = device("Phone", InMemoryStore(), KEY, states[1])
        try {
            withTimeout(60.seconds) {
                a.start(); b.start()
                states.forEach { s -> s.first { it == TailscaleStatus.Connected } }
                b.messaging.on<Int>("ping") {}
                b.transfers.receiveInto(FolderDestination(File(dir, "inbox"))) { true }
                a.pairing.accept(b.pairing.createInvite())
                val path = a.devices.first { it.singleOrNull()?.path != null }.single().path!!
                println("tailscale: $path")
                assertEquals("tailscale", path.coordination)
                assertTrue(path.networkInterface.isNotEmpty() && "tailscale" !in path.networkInterface, path.networkInterface)
                assertTrue(a.send(b.deviceId!!, "ping", 1).processed)
                val file = File(dir, "video.bin").apply { writeBytes(ByteArray(20_000_000) { (it * 31).toByte() }) }
                a.transfers.send(b.deviceId!!, file.asSources()).await()
                assertContentEquals(file.readBytes(), File(dir, "inbox/video.bin").readBytes())
                assertNotNull(storeOfA.get("tailscale"))
                val trace = a.diagnostics.export()
                for (secret in listOf(KEY, "100.64", "7411", control!!)) assertTrue(secret !in trace, "$secret leaked")

                a.disconnect(b.deviceId!!)
                a.devices.first { it.single().state != ConnectionState.Connected }
                a.devices.first { it.single().state == ConnectionState.Connected }
            }
        } finally {
            a.stop(); b.stop()
            dir.deleteRecursively()
        }
        withTimeout(10.seconds) { while (RelayNet.liveHandles > before) delay(50) }
    }

    @Test
    fun aRefusedKeyIsReported() = runBlocking(Dispatchers.Default) {
        assumeTrue("needs scripts/test-tailscale.sh", control != null && directAllowed())
        val status = MutableStateFlow<TailscaleStatus?>(null)
        val a = device("Desktop", InMemoryStore(), "tskey-wrong", status)
        a.start()
        withTimeout(20.seconds) { status.first { it == TailscaleStatus.Failed } }
        a.stop()
    }

    @Test
    fun askingNobodyToLogInIsRefused() {
        assertFailsWith<IllegalArgumentException> { Relay.create { namespace = "x"; directForTest { tailscale { } } } }
    }
}
