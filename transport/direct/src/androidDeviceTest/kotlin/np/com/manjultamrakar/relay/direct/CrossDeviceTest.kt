package np.com.manjultamrakar.relay.direct

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import np.com.manjultamrakar.relay.ConnectionState
import np.com.manjultamrakar.relay.InMemoryStore
import np.com.manjultamrakar.relay.Relay
import np.com.manjultamrakar.relay.messaging.send
import np.com.manjultamrakar.relay.transfer.TransferStatus
import np.com.manjultamrakar.relay.transfer.asSources
import np.com.manjultamrakar.relay.transfer.transfers
import org.junit.Assume.assumeTrue
import java.io.File
import java.security.MessageDigest
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class CrossDeviceTest {
    private val args = InstrumentationRegistry.getArguments()

    private fun shell(command: String) =
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command).close()

    @Test
    fun pairMessageAndTransfer() = runBlocking(Dispatchers.Default) {
        val invite = args.getString("invite")
        assumeTrue("needs an invitation", invite != null)
        val name = args.getString("name")!!
        val relay = Relay.create {
            namespace = "np.com.manjultamrakar.relay.app"
            device { this.name = name }
            store = InMemoryStore()
            directForTest {
                val via = args.getString("via")
                if (via != "tailcat") lan(discovery = via != "tailscale")
                if (via == "tailcat" || via == "any") tailcat()
            }
        }
        val file = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "$name.bin")
        try {
            val random = Random(7)
            file.outputStream().use { o -> repeat(args.getString("megabytes")!!.toInt()) { o.write(ByteArray(1_000_000).also(random::nextBytes)) } }
            val digest = MessageDigest.getInstance("SHA-256")
            file.forEachBlock(65536) { b, n -> digest.update(b, 0, n) }
            println("relay-test: sha256 ${digest.digest().joinToString("") { "%02x".format(it) }}")
            relay.start()
            withTimeout(75.seconds) {
                val mac = relay.pairing.accept(invite!!).device
                launch { relay.devices.collect { l -> l.forEach { println("relay-test: ${it.state} ${it.path} ${it.lastError}") } } }.also { watcher ->
                    relay.devices.first { it.single().state == ConnectionState.Connected }
                    println("relay-test: receipt ${relay.send(mac, "text", "hello from $name")}")
                    val t = relay.transfers.send(mac, file.asSources())
                    t.status.first { it.bytesDone > t.status.value.bytesTotal / 5 }
                    t.pause()
                    t.status.first { it.phase == TransferStatus.Phase.Paused }
                    delay(300)
                    t.resume()
                    if (args.getString("handover") != null) {
                        t.status.first { it.bytesDone > it.bytesTotal * 2 / 5 }
                        shell("svc wifi disable")
                        println("relay-test: wifi off at ${t.status.value.bytesDone}")
                        relay.devices.first { it.single().state != ConnectionState.Connected }
                        relay.devices.first { it.single().state == ConnectionState.Connected }
                        println("relay-test: reconnected at ${t.status.value.bytesDone}")
                    }
                    t.await()
                    println("relay-test: transfer ${t.status.value}")
                    watcher.cancel()
                    if (args.getString("via") == "tailscale") assertEquals("system-tailscale", relay.devices.value.single().path?.coordination)
                }
            }
            val trace = relay.diagnostics.export()
            assertTrue("hello" !in trace && file.name !in trace && "192.168" !in trace)
        } finally {
            relay.stop()
            file.delete()
            if (args.getString("handover") != null) shell("svc wifi enable")
        }
    }
}
