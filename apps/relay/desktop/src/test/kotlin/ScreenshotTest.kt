package com.tamrakar.relay.app

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import com.tamrakar.relay.ConnectionState
import com.tamrakar.relay.InMemoryStore
import com.tamrakar.relay.RelayConfig
import com.tamrakar.relay.app.ui.App
import com.tamrakar.relay.app.ui.RelayTheme
import com.tamrakar.relay.app.ui.Shell
import com.tamrakar.relay.app.ui.Tab
import com.tamrakar.relay.clipboard.ClipContent
import com.tamrakar.relay.clipboard.SystemClipboard
import com.tamrakar.relay.direct.direct
import com.tamrakar.relay.transfer.FileSource
import com.tamrakar.relay.transfer.FolderDestination
import com.tamrakar.relay.transfer.asSources
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assume.assumeTrue
import java.io.File
import kotlin.random.Random
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Takes the README's pictures: the desktop app's screens and the Android app on
 * a device, connected to each other. Set RELAY_SCREENSHOTS to the folder to
 * write to and RELAY_APP_DEVICE to an emulator with the app freshly installed.
 *
 * The pairing screen is left out: its code holds this computer's addresses.
 */
class ScreenshotTest : PhoneTest() {
    private class Computer(dir: File) : AppPlatform {
        override val clipboard = object : SystemClipboard { // not this computer's own
            override val changes = MutableSharedFlow<Unit>()
            override suspend fun read(): ClipContent? = null
            override suspend fun write(content: ClipContent) = Unit
        }
        override val clipboardLimit: String? = null
        override val destination = FolderDestination(File(dir, "in"))
        override val shelf = FolderShelf(File(dir, "shelf"))
        override fun configure(builder: RelayConfig.Builder) {
            builder.device { name = "Studio Mac" }
            builder.store = InMemoryStore()
            builder.direct { lan(discovery = false) }
        }
        override fun open(location: String) = Unit
    }

    /** Read slowly, so that it's still being sent when the pictures are taken. */
    private class Slow(private val file: FileSource) : FileSource by file {
        override suspend fun open(offset: Long): FileSource.Reader {
            val reader = file.open(offset)
            return object : FileSource.Reader by reader {
                override suspend fun read(into: ByteArray, offset: Int, length: Int): Int {
                    val n = reader.read(into, offset, length)
                    delay((n / 3_000).milliseconds)
                    return n
                }
            }
        }
    }

    private suspend fun draw(to: File, model: AppModel, tab: Tab, theme: Theme) {
        val scene = ImageComposeScene(980 * 2, 560 * 2, Density(2f)) { RelayTheme(Settings(theme)) { App(model, Shell({}, dropped = { null }), tab) } }
        try {
            var t = 0L
            repeat(40) { scene.render(t); t += 33_000_000; delay(10) }
            to.writeBytes(scene.render(t).encodeToData(EncodedImageFormat.PNG)!!.bytes)
        } finally {
            scene.close()
        }
    }

    @Test
    fun takePictures() = runBlocking(Dispatchers.Default) {
        val out = System.getenv("RELAY_SCREENSHOTS")?.let(::File)
        assumeTrue("set RELAY_SCREENSHOTS and RELAY_APP_DEVICE", out != null && serial != null)
        out!!.mkdirs()
        val dir = File.createTempFile("relay-pictures", "").apply { delete(); mkdirs() }
        fun file(name: String, size: Int) = File(dir, name).apply { writeBytes(Random(size).nextBytes(size)) }
        val mac = AppModel(Computer(dir)).also { it.start() }
        try {
            withTimeout(150.seconds) {
                mac.ready.first { it }
                adb("shell", "pm grant com.tamrakar.relay.app android.permission.POST_NOTIFICATIONS")
                mac.invite()
                val code = mac.invitation.first { it != null }!!.code
                val approving = launch { mac.answer(mac.questions.first { it.isNotEmpty() }.first(), true) }
                adb("shell", "am start -W -a android.intent.action.VIEW -d '$code' com.tamrakar.relay.app")
                tap("Pair")
                // A tap can come before the window takes input.
                while (withTimeoutOrNull(4.seconds) { approving.join() } == null) find("Pair")?.let { tap("Pair") }
                val phone = mac.devices.first { it.singleOrNull()?.state == ConnectionState.Connected }.single()
                mac.rename(phone, "Pixel")

                mac.shelveFiles { file("Floor plan.pdf", 2_400_000).asSources() }
                mac.shelveText("Paint for the hall: RAL 7016, two coats")
                mac.sendText(phone.id, "https://kotlinlang.org/docs/multiplatform.html")
                mac.sendText(phone.id, "Train leaves at 9:42, platform 3")
                mac.send(phone.id) { file("Trip plan.pdf", 840_000).asSources() }
                mac.transfers.first { it.isNotEmpty() }.single().await()
                mac.send(phone.id) { file("Harbour at dawn.jpg", 4_100_000).asSources() }
                mac.transfers.first { it.size == 2 }.forEach { it.await() }
                // Found now, because reading the screen is slow once a progress bar moves.
                val tabs = Tab.entries.associateWith { waitFor(it.name) }
                // Its two notices, 10 seconds each, would cover part of the pictures.
                delay(20.seconds)
                mac.send(phone.id) { file("Weekend video.mp4", 180_000_000).asSources().map(::Slow) }
                mac.transfers.first { it.size == 3 }.first { !it.status.value.phase.isFinal }.status.first { it.bytesDone > 40_000_000 }
                withTimeoutOrNull(1.seconds) { mac.messages.collect {} }

                adb("shell", "settings put global sysui_demo_allowed 1")
                for (c in listOf("enter", "clock -e hhmm 1000", "notifications -e visible false", "battery -e level 100 -e plugged false")) adb("shell", "am broadcast -a com.android.systemui.demo -e command $c")
                for (theme in listOf(Theme.Light, Theme.Dark)) {
                    val kind = theme.name.lowercase()
                    adb("shell", "cmd uimode night ${if (theme == Theme.Dark) "yes" else "no"}")
                    draw(File(out, "mac-transfers-$kind.png"), mac, Tab.Transfers, theme)
                    for (tab in listOf(Tab.Devices, Tab.Transfers, Tab.Clipboard, Tab.Shelf)) {
                        tabs.getValue(tab).let { (x, y) -> adb("shell", "input tap $x $y") }
                        delay(700)
                        adb("shell", "screencap -p /sdcard/relay-picture.png")
                        adb("pull", "/sdcard/relay-picture.png", File(out, "android-${tab.name.lowercase()}-$kind.png").path)
                    }
                }
            }
        } finally {
            adb("shell", "am broadcast -a com.android.systemui.demo -e command exit; rm -f /sdcard/relay-picture.png")
            mac.stop()
            dir.deleteRecursively()
        }
    }
}
