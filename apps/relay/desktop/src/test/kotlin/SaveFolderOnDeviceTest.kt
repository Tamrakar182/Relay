package np.com.manjultamrakar.relay.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import np.com.manjultamrakar.relay.InMemoryStore
import np.com.manjultamrakar.relay.Relay
import np.com.manjultamrakar.relay.direct.direct
import np.com.manjultamrakar.relay.transfer.Transfers
import np.com.manjultamrakar.relay.transfer.asSources
import np.com.manjultamrakar.relay.transfer.transfers
import org.junit.Assume.assumeTrue
import java.io.File
import java.security.MessageDigest
import kotlin.io.path.createTempDirectory
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

class SaveFolderOnDeviceTest : PhoneTest() {
    private val app = "np.com.manjultamrakar.relay.app"
    private val picked = "Relay picked ${Random.nextInt(100_000)}"

    private fun assertSaved(file: File, at: String) {
        val got = adb("shell", "sha256sum '/sdcard/$at'").substringBefore(' ')
        assertEquals(MessageDigest.getInstance("SHA-256").digest(file.readBytes()).toHexString(), got, at)
    }

    private fun openApp() = adb("shell", "am start -W -n $app/.MainActivity")

    @Test
    fun savesInTheChosenFolder() = runBlocking(Dispatchers.Default) {
        assumeTrue("set RELAY_APP_DEVICE", serial != null)
        val dir = createTempDirectory().toFile()
        fun file(path: String, size: Int) = File(dir, path).apply { parentFile.mkdirs(); writeBytes(Random(size).nextBytes(size)) }
        val relay = Relay.create {
            namespace = app
            device { name = "Test computer" }
            store = InMemoryStore()
            defaultPermissions = setOf(Transfers.SEND)
            direct { lan(discovery = false) }
            approvePairing = { true }
        }
        relay.start()
        try {
            withTimeout(170.seconds) {
                adb("shell", "pm grant $app android.permission.POST_NOTIFICATIONS; mkdir '/sdcard/$picked'")
                adb("shell", "am start -W -a android.intent.action.VIEW -d '${relay.pairing.createInvite().code}' $app")
                tap("Pair")
                val phone = relay.devices.first { it.singleOrNull()?.path != null }.single().id
                tap("Receive")
                tap("Save files in")
                tap(picked)
                val android10 = "ALLOW ACCESS TO \"${picked.uppercase()}\""
                repeat(10) { if (find("USE THIS FOLDER") == null && find(android10) == null) delay(300) }
                tap(if (find(android10) != null) android10 else "USE THIS FOLDER")
                tap("ALLOW")
                waitFor(picked)

                val photo = file("photo.jpg", 300_000)
                relay.transfers.send(phone, photo.asSources()).await()
                relay.transfers.send(phone, photo.asSources()).await()
                assertSaved(photo, "$picked/photo.jpg")
                assertSaved(photo, "$picked/photo (1).jpg")

                val inner = file("Trip/day 1/été.txt", 1_000)
                val outer = file("Trip/notes", 2_000)
                relay.transfers.send(phone, File(dir, "Trip").asSources()).await()
                assertSaved(inner, "$picked/Trip/day 1/été.txt")
                assertSaved(outer, "$picked/Trip/notes")

                val large = file("large.bin", 150_000_000)
                val t = relay.transfers.send(phone, large.asSources())
                t.status.first { it.bytesDone > 40_000_000 }
                adb("shell", "am force-stop $app")
                openApp()
                t.await()
                assertSaved(large, "$picked/large.bin")
                assertEquals("", adb("shell", "find '/sdcard/$picked' -name '*relay-partial*'").trim())

                adb("shell", "rm -r '/sdcard/$picked'")
                val late = file("late ${picked}.bin", 5_000)
                relay.transfers.send(phone, late.asSources()).await()
                assertSaved(late, "Download/Relay/${late.name}")
                adb("shell", "rm '/sdcard/Download/Relay/${late.name}'")
                assertEquals("", adb("logcat", "-d", "-s", "AndroidRuntime:E").lines().filter { "FATAL" in it }.joinToString())
            }
        } finally {
            relay.stop()
            adb("shell", "rm -rf '/sdcard/$picked'")
            dir.deleteRecursively()
        }
    }
}
