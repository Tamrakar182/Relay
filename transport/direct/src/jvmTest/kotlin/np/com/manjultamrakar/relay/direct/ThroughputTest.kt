package np.com.manjultamrakar.relay.direct

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import np.com.manjultamrakar.relay.InMemoryStore
import np.com.manjultamrakar.relay.Relay
import np.com.manjultamrakar.relay.transfer.FolderDestination
import np.com.manjultamrakar.relay.transfer.Transfers
import np.com.manjultamrakar.relay.transfer.asSources
import np.com.manjultamrakar.relay.transfer.transfers
import org.junit.Assume.assumeTrue
import java.io.File
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit
import kotlin.time.measureTime

class ThroughputTest {
    @Test
    fun files() = runBlocking(Dispatchers.Default) {
        assumeTrue("set RELAY_BENCH=1", System.getenv("RELAY_BENCH") != null)
        val dir = File.createTempFile("relay-bench", "").apply { delete(); mkdirs() }
        fun device() = Relay.create {
            namespace = "np.com.manjultamrakar.relay.bench"
            store = InMemoryStore()
            defaultPermissions = setOf(Transfers.SEND)
            direct { lan(discovery = false); stunServers() }
        }
        val a = device()
        val b = device()
        try {
            withTimeout(55.seconds) {
                a.start(); b.start()
                b.transfers.receiveInto(FolderDestination(File(dir, "in"))) { true }
                a.pairing.accept(b.pairing.createInvite())
                println("path: ${a.devices.first { it.singleOrNull()?.path != null }.single().path}")
                val mb = 300
                repeat(4) { i ->
                    val file = File(dir, "$i.bin").apply {
                        val block = ByteArray(1_000_000).also(Random(1)::nextBytes)
                        outputStream().use { out -> repeat(mb) { out.write(block) } }
                    }
                    val took = measureTime { a.transfers.send(b.deviceId!!, file.asSources()).await() }
                    assertEquals(file.length(), File(dir, "in/$i.bin").length())
                    println("run $i: ${(mb / took.toDouble(DurationUnit.SECONDS)).toInt()} MB/s")
                }
            }
        } finally {
            a.stop(); b.stop()
            dir.deleteRecursively()
        }
    }
}
