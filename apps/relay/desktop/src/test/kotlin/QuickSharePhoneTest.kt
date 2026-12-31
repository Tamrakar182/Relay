package np.com.manjultamrakar.relay.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import np.com.manjultamrakar.relay.DeviceId
import np.com.manjultamrakar.relay.InMemoryStore
import np.com.manjultamrakar.relay.app.quickshare.QuickShareLan
import np.com.manjultamrakar.relay.transfer.FolderDestination
import np.com.manjultamrakar.relay.transfer.OfferedFile
import np.com.manjultamrakar.relay.transfer.TransferStatus.Phase
import np.com.manjultamrakar.relay.transfer.asSources
import org.junit.Assume.assumeTrue
import java.io.File
import java.nio.file.Files
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

class QuickSharePhoneTest : PhoneTest() {
    @Test
    fun exchangesFilesWithAndroidsOwnQuickShare() = runBlocking(Dispatchers.Default) {
        assumeTrue("set RELAY_QUICKSHARE and RELAY_APP_DEVICE", System.getenv("RELAY_QUICKSHARE") != null && serial != null)
        val dir = Files.createTempDirectory("quickshare-phone").toFile()
        val host = object : NearbyHost {
            override val name = "Relay test"
            override val relay = DeviceId("relay-quickshare-test")
            override val store = InMemoryStore()
            override val destination = FolderDestination(File(dir, "in"))
            override suspend fun accept(sender: String, from: String, files: List<OfferedFile>, code: String?): Boolean {
                println("asked by $from, code $code: ${files.map { it.path to it.size }}")
                return true
            }
            override fun message(sender: String, from: String, text: String) = println("text from $from: $text")
        }
        val service = QuickShareLan(phone = false)
        val running = launch { service.run(host) }
        val name = "relay-quickshare-${System.currentTimeMillis()}.bin"
        val file = File(dir, name).apply { writeBytes(Random(5).nextBytes(5_000_000)) }
        var onPhone: String? = null
        try {
            withTimeout(80.seconds) {
                val phone = service.awaitScan { link -> adb("shell", "am start -a android.intent.action.VIEW -d '$link' -p com.google.android.gms") }
                println("found $phone")
                val sent = service.send(phone, file.asSources())
                val end = sent.status.first { it.phase.isFinal }
                assertEquals(Phase.Completed to null, end.phase to end.error)
                while (onPhone == null) {
                    onPhone = adb("shell", "find /sdcard/Download -name $name").lines().firstOrNull { it.endsWith(name) }?.trim()
                    delay(500)
                }
                val back = File(dir, "back")
                adb("pull", onPhone, back.path)
                assertContentEquals(file.readBytes(), back.readBytes())
                println("sent to the phone: $onPhone")

                adb("shell", "am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d 'file://$onPhone'")
                val id = generateSequence { adb("shell", "content query --uri content://media/external/file --projection _id --where \"_display_name='$name'\"") }
                    .mapNotNull { Regex("_id=(\\d+)").find(it)?.groupValues?.get(1) }.first()
                adb("shell", "am start -a android.intent.action.SEND -t application/octet-stream --eu android.intent.extra.STREAM content://media/external/file/$id --grant-read-uri-permission -p com.google.android.gms")
                tap("Relay test")
                val got = service.parcels.first { l -> l.any { !it.outgoing } }.first { !it.outgoing }
                assertEquals(Phase.Completed, got.status.first { it.phase.isFinal }.phase)
                assertContentEquals(file.readBytes(), File(got.savedTo.value.single()).readBytes())
                println("received from the phone")
            }
        } finally {
            onPhone?.let { adb("shell", "rm -f '$it'") }
            running.cancelAndJoin()
            dir.deleteRecursively()
        }
    }
}
