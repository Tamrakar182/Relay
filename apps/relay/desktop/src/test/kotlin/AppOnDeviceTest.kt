package np.com.manjultamrakar.relay.app

import np.com.manjultamrakar.relay.InMemoryStore
import np.com.manjultamrakar.relay.Relay
import np.com.manjultamrakar.relay.clipboard.ClipContent
import np.com.manjultamrakar.relay.clipboard.Clipboard
import np.com.manjultamrakar.relay.clipboard.clipboard
import np.com.manjultamrakar.relay.direct.direct
import np.com.manjultamrakar.relay.transfer.Transfers
import np.com.manjultamrakar.relay.transfer.asSources
import np.com.manjultamrakar.relay.transfer.transfers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import java.security.MessageDigest
import javax.imageio.ImageIO
import kotlin.io.path.createTempDirectory
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class AppOnDeviceTest : PhoneTest() {
    private val camera = System.getenv("RELAY_APP_CAMERA")?.ifEmpty { null }

    private fun assertReceived(file: File) {
        val got = adb("shell", "sha256sum '/sdcard/Download/Relay/${file.name}'").substringBefore(' ')
        assertEquals(MessageDigest.getInstance("SHA-256").digest(file.readBytes()).toHexString(), got)
    }

    private fun picture(code: String, to: File) {
        val q = qr(code)
        val image = BufferedImage(1280, 960, BufferedImage.TYPE_INT_RGB)
        val s = 300 / q.size
        image.createGraphics().apply {
            color = Color.WHITE
            fillRect(0, 0, 1280, 960)
            color = Color.BLACK
            q.forEachIndexed { y, row -> row.forEachIndexed { x, on -> if (on) fillRect(210 + x * s, 330 + y * s, s, s) } }
        }.dispose()
        ImageIO.write(image, "png", to)
    }

    @Test
    fun pairsAndReceivesThroughTheApp() = runBlocking(Dispatchers.Default) {
        assumeTrue("set RELAY_APP_DEVICE", serial != null)
        val relay = Relay.create {
            namespace = "np.com.manjultamrakar.relay.app"
            device { name = "Test computer" }
            store = InMemoryStore()
            defaultPermissions = setOf(Transfers.SEND, Clipboard.SEND)
            direct { lan(discovery = false) }
            approvePairing = { waitFor(it.verificationCode.chunked(3).joinToString(" ")); true }
        }
        val file = File(createTempDirectory().toFile(), "relay app ${Random.nextInt(10_000)}.bin").apply { writeBytes(Random(3).nextBytes(20_000_000)) }
        relay.start()
        try {
            withTimeout(180.seconds) {
                adb("shell", "pm grant np.com.manjultamrakar.relay.app android.permission.POST_NOTIFICATIONS")
                val code = relay.pairing.createInvite().code
                if (camera != null) {
                    picture(code, File(camera))
                    adb("shell", "pm grant np.com.manjultamrakar.relay.app android.permission.CAMERA")
                    adb("shell", "am start -W -n np.com.manjultamrakar.relay.app/.MainActivity")
                } else {
                    adb("shell", "am start -W -a android.intent.action.VIEW -d '$code' np.com.manjultamrakar.relay.app")
                }
                if (camera != null) tap("Get started")
                tap(if (camera != null) "Add device" else "Pair")
                val again = launch {
                    while (true) {
                        delay(4.seconds)
                        for (text in listOf("Try again", if (camera != null) "Devices" else continue)) {
                            if (relay.devices.value.isEmpty() && find(text) != null) tap(if (text == "Try again") text else "Add device")
                        }
                    }
                }
                val phone = relay.devices.first { it.singleOrNull()?.path != null }.single()
                again.cancelAndJoin()
                println("paired: ${phone.path}")

                relay.clipboard.send(phone.id, relay.clipboard.add(ClipContent("hello from a computer")))
                tap("Clipboard")
                waitFor("hello from a computer")

                val t = relay.transfers.send(phone.id, file.asSources())
                t.await()
                assertReceived(file)
                tap("Receive")
                tap("History")
                while (find("Started") == null) tap(file.name)
                waitFor("Download/Relay")
                adb("shell", "input keyevent BACK")
                waitFor("Search")
                adb("shell", "input keyevent BACK")

                tap("Clipboard")
                tap("Copy")
                delay(1.seconds)
                adb("shell", "input keyevent HOME")
                delay(1.seconds)
                val tile = "np.com.manjultamrakar.relay.app/.ClipboardTile"
                adb("shell", "cmd statusbar add-tile $tile; cmd statusbar expand-settings; sleep 2; cmd statusbar click-tile $tile")
                relay.clipboard.history.first { l -> l.any { it.origin == phone.id && it.content.text == "hello from a computer" } }
                println("tile: sent")
                adb("shell", "cmd statusbar remove-tile $tile; cmd statusbar collapse")

                delay(1.seconds)
                val away = File(file.parentFile, "away ${file.name}").apply { writeBytes(Random(4).nextBytes(5_000_000)) }
                val asleep = File(file.parentFile, "asleep ${file.name}").apply { writeBytes(Random(5).nextBytes(5_000_000)) }
                try {
                    relay.transfers.send(phone.id, away.asSources()).await()
                    assertReceived(away)
                    var told = false
                    repeat(10) { if (!told) { told = away.name in adb("shell", "dumpsys notification --noredact"); delay(300) } }
                    assertTrue(told, "no notification")
                    adb("shell", "dumpsys battery unplug; input keyevent SLEEP; dumpsys deviceidle force-idle")
                    delay(3.seconds)
                    println("deviceidle: " + adb("shell", "dumpsys deviceidle get deep").trim())
                    relay.transfers.send(phone.id, asleep.asSources()).await()
                    assertReceived(asleep)
                } finally {
                    adb("shell", "dumpsys deviceidle unforce; dumpsys battery reset; input keyevent WAKEUP; wm dismiss-keyguard")
                    away.delete(); asleep.delete()
                }
                assertTrue("FATAL" !in adb("logcat", "-d", "--pid=" + adb("shell", "pidof", "np.com.manjultamrakar.relay.app").trim()))
            }
        } finally {
            relay.stop()
            file.delete()
        }
    }
}
