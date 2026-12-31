package np.com.manjultamrakar.relay.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import java.awt.GradientPaint
import java.awt.RenderingHints
import java.awt.geom.Rectangle2D
import java.awt.image.BufferedImage
import java.awt.image.ConvolveOp
import java.awt.image.DataBufferByte
import java.awt.image.Kernel
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Base64
import javax.imageio.ImageIO
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import np.com.manjultamrakar.relay.ConnectionState
import np.com.manjultamrakar.relay.ConnectionStatistics
import np.com.manjultamrakar.relay.InMemoryStore
import np.com.manjultamrakar.relay.RelayConfig
import np.com.manjultamrakar.relay.app.ui.App
import np.com.manjultamrakar.relay.app.ui.Licenses
import np.com.manjultamrakar.relay.app.ui.RelayTheme
import np.com.manjultamrakar.relay.app.ui.Scanner
import np.com.manjultamrakar.relay.app.ui.Shell
import np.com.manjultamrakar.relay.app.ui.Tab
import np.com.manjultamrakar.relay.app.ui.customSeed
import np.com.manjultamrakar.relay.app.ui.isWebAddress
import np.com.manjultamrakar.relay.app.ui.matches
import np.com.manjultamrakar.relay.app.ui.namedSeeds
import np.com.manjultamrakar.relay.clipboard.ClipContent
import np.com.manjultamrakar.relay.clipboard.SystemClipboard
import np.com.manjultamrakar.relay.testing.SimulatedNetwork
import np.com.manjultamrakar.relay.transfer.FileSource
import np.com.manjultamrakar.relay.transfer.FolderDestination
import np.com.manjultamrakar.relay.transfer.TransferStatus.Phase
import np.com.manjultamrakar.relay.transfer.asSources
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image

private class FakeQuickShare : QuickShare {
    val scanned = CompletableDeferred<QuickShareDevice>()
    val texts = MutableStateFlow<List<Pair<String, String>>>(emptyList())
    override val devices = MutableStateFlow(listOf(QuickShareDevice("abcd", "Hall Tablet", true, "192.168.1.9", 5000)))
    override val parcels = MutableStateFlow<List<Parcel>>(emptyList())
    override suspend fun run(host: NearbyHost) = awaitCancellation()
    override suspend fun awaitScan(show: (String) -> Unit): QuickShareDevice {
        show("https://quickshare.google/qrcode#key=AAACabcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQ")
        return scanned.await()
    }
    override fun send(to: QuickShareDevice, files: List<FileSource>) = error("only text is sent here")
    override suspend fun sendText(to: QuickShareDevice, text: String) = texts.update { it + (to.name to text) }
}

private class Fake(val name: String, val net: SimulatedNetwork, val folder: File, override val quickShare: FakeQuickShare? = null, used: Boolean = true) : AppPlatform {
    val saved = InMemoryStore().also { if (used) runBlocking { it.put("app-settings", "{}".encodeToByteArray()) } }
    @Volatile var copied: ClipContent? = null
    override val clipboard = object : SystemClipboard {
        override val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
        override suspend fun read() = copied
        override suspend fun write(content: ClipContent) { copied = content; changes.emit(Unit) }
    }
    override val clipboardLimit: String? = null
    override val destination = FolderDestination(folder)
    override suspend fun canSaveIn(place: String) = File(place).isDirectory
    override fun destinationIn(place: String) = FolderDestination(File(place))
    override fun nameOfPlace(place: String) = place.ifEmpty { folder.path }
    override val tailnet = MutableStateFlow<TailnetStatus>(TailnetStatus.Off)
    override fun configure(builder: RelayConfig.Builder) {
        builder.device { name = this@Fake.name }
        builder.applyName(runBlocking { AppModel.savedSettings(saved) })
        builder.store = saved
        builder.transport = net.transport()
    }
    override suspend fun folderOf(location: String): String? = File(location).parent
    override fun open(location: String) = Unit
    override suspend fun preview(file: FileSource, side: Int) = Image.makeFromEncoded(file.bytes(20_000_000)!!).toComposeImageBitmap()
}

private val HISTORY = Offset(710f, 80f)

class AppTest {
    private val dir = File("build/app-test").apply { deleteRecursively(); mkdirs() }
    private val net = SimulatedNetwork()

    private class Device(val model: AppModel, val platform: Fake) { val id get() = model.relay.deviceId!! }

    private suspend fun device(name: String) = Fake(name, net, File(dir, name)).let { Device(AppModel(it).apply { start() }, it) }.also { d -> d.model.ready.first { it } }

    private suspend fun Parcel.await() = assertEquals(Phase.Completed, status.first { it.phase.isFinal }.phase)

    private suspend fun AppModel.answerNext(yes: Boolean) = questions.first { it.isNotEmpty() }.first().also { answer(it, yes) }

    private fun test(block: suspend CoroutineScope.(Device, Device) -> Unit) = runBlocking(Dispatchers.Default) {
        withTimeout(50.seconds) {
            val mac = device("Studio Mac")
            val phone = device("Pocket Phone")
            mac.model.invite()
            phone.model.accept(mac.model.invitation.first { it != null }!!.code)
            mac.model.answerNext(true)
            for (d in listOf(mac, phone)) d.model.devices.first { it.singleOrNull()?.state == ConnectionState.Connected }
            block(mac, phone)
            mac.model.stop(); phone.model.stop()
        }
    }

    @Test
    fun filesAreAcceptedUnlessToldToAsk() = test { mac, phone ->
        val file = File(dir, "photo.jpg").apply { writeBytes(ByteArray(300_000) { it.toByte() }) }
        mac.model.change { it.copy(acceptFiles = false) }
        mac.model.settings.first { !it.acceptFiles }
        phone.model.send(mac.id) { file.asSources() }
        mac.model.answerNext(false)
        phone.model.transfers.first { it.isNotEmpty() }.single().status.first { it.phase.isFinal }.let { assertTrue(it.phase != Phase.Completed) }
        mac.model.change { it.copy(acceptFiles = true) }
        mac.model.settings.first { it.acceptFiles }
        phone.model.send(mac.id) { file.asSources() }
        val news = async(start = CoroutineStart.UNDISPATCHED) { mac.model.received.first() }
        phone.model.transfers.first { it.size == 2 }.last().await()
        news.await().let { assertEquals("photo.jpg from Pocket Phone", "${it.what} from ${it.from}"); assertTrue(File(it.location).exists()) }
        assertContentEquals(file.readBytes(), File(mac.platform.folder, "photo.jpg").readBytes())
    }

    @Test
    fun peopleNearbySendWithoutPairing(): Unit = runBlocking(Dispatchers.Default) {
        withTimeout(50.seconds) {
            val mac = device("Studio Mac")
            val phone = device("Pocket Phone")
            val searching = launch { phone.model.search() }
            val found = phone.model.people.first { it.isNotEmpty() }.single()
            assertEquals("Studio Mac", found.name)
            val file = File(dir, "holiday.jpg").apply { writeBytes(Random(2).nextBytes(700_000)) }
            draw("nobody", mac.model, 400, 820)

            phone.model.select { file.asSources() }
            phone.model.selection.first { it != null }
            draw("nearby-phone", phone.model, 400, 820)
            draw("nearby-wide", phone.model)
            phone.model.sendSelection(found)
            val asked = mac.model.questions.first { it.isNotEmpty() }.single()
            (asked.ask as Ask.Files).let { assertEquals(listOf("Pocket Phone", false, "holiday.jpg"), listOf(it.from, it.favorite, it.files.single().path)) }
            draw("ask-files", mac.model, 400, 820)
            phone.model.sendSelection(found)
            phone.model.transfers.first { it.size == 2 }.last().status.first { it.phase == Phase.Failed }
            assertEquals(1, mac.model.questions.value.size)
            mac.model.answer(asked, true)
            phone.model.transfers.value.first().await()
            assertContentEquals(file.readBytes(), File(mac.platform.folder, "holiday.jpg").readBytes())
            mac.model.history.first { l -> l.any { it.device == "Pocket Phone" && it.outcome == Outcome.Done } }

            phone.model.sendText(found, "Meet at 6?")
            val note = mac.model.questions.first { it.isNotEmpty() }.single()
            assertEquals("Meet at 6?", (note.ask as Ask.Text).text)
            draw("ask-text", mac.model, 400, 820)
            mac.model.copy(note, "Meet at 6?")
            mac.model.questions.first { it.isEmpty() }
            while (mac.platform.copied?.text != "Meet at 6?") delay(5)
            assertTrue(mac.model.devices.value.isEmpty() && phone.model.devices.value.isEmpty())

            mac.model.change { it.copy(quickSave = QuickSave.Everyone) }
            mac.model.settings.first { it.saves == QuickSave.Everyone }
            phone.model.send(found) { file.asSources() }
            phone.model.transfers.first { it.size == 3 }.last().await()

            mac.model.change { it.copy(visible = false) }
            mac.model.settings.first { !it.visible }
            phone.model.send(found) { file.asSources() }
            phone.model.transfers.first { it.size == 4 }.last().status.first { it.phase == Phase.Failed }
            draw("hidden", mac.model, 400, 820, tab = Tab.Receive)
            searching.cancel()
            mac.model.stop(); phone.model.stop()
        }
    }

    @Test
    fun aPhoneThatScansTheCodeGetsTheSelection(): Unit = runBlocking(Dispatchers.Default) {
        withTimeout(30.seconds) {
            val sharing = FakeQuickShare()
            val mac = AppModel(Fake("Studio Mac", net, File(dir, "scan"), sharing)).apply { start(); ready.first { it } }
            assertEquals("Hall Tablet", mac.people.first { it.isNotEmpty() }.single().name)
            mac.selectText("Meet at 6?")
            draw("quickshare-selected", mac)
            mac.showScanLink()
            mac.scanLink.first { it != null }
            draw("quickshare-code", mac)
            mac.hideScanLink()
            mac.scanLink.first { it == null }
            assertTrue(sharing.texts.value.isEmpty())
            while (mac.scanLink.value == null) { mac.showScanLink(); delay(10) }
            sharing.scanned.complete(QuickShareDevice("efgh", "Pocket Phone", true, "192.168.1.8", 5000))
            assertEquals("Pocket Phone" to "Meet at 6?", sharing.texts.first { it.isNotEmpty() }.single())
            mac.scanLink.first { it == null }
            draw("quickshare-settings", mac, 400, 2300, tab = Tab.Settings)
            mac.stop()
        }
    }

    @Test
    fun eachDeviceShowsWhatWasSentToIt() = test { mac, phone ->
        net.bandwidth = 1_500_000
        val to = Recipient.Favorite(mac.model.devices.value.single())
        val files = listOf("Harbour at dawn.jpg" to 4_100_000, "Trip plan.pdf" to 840_000, "Notes from the call.txt" to 2_000)
            .map { (name, size) -> File(dir, name).apply { writeBytes(ByteArray(size)) } }
        mac.model.select { files.flatMap { it.asSources() } }
        val chosen = mac.model.selection.first { it != null } as Selection.Files
        for ((kind, w, h) in listOf(Triple("wide", 980, 680), Triple("phone", 400, 820))) draw("chosen-$kind", mac.model, w, h)
        mac.model.unselect(chosen.files.last())
        assertEquals(listOf("Harbour at dawn.jpg", "Trip plan.pdf"), (mac.model.selection.value as Selection.Files).files.map { it.path })
        phone.model.change { it.copy(quickSave = QuickSave.Everyone) }
        phone.model.settings.first { it.saves == QuickSave.Everyone }
        mac.model.sendSelection(to)
        val parcel = mac.model.transfers.first { it.isNotEmpty() }.single()
        assertTrue(parcel.peer in to.keys)
        parcel.status.first { it.bytesDone > 1_000_000 }
        for ((kind, w, h) in listOf(Triple("wide", 980, 680), Triple("phone", 400, 820))) draw("sending-$kind", mac.model, w, h, settings = Settings(if (kind == "wide") Theme.Light else Theme.Dark))
        parcel.await()
        assertTrue(mac.model.reaching.value.isEmpty())
        draw("sent-wide", mac.model)
        draw("sent-phone", mac.model, 400, 820)

        mac.model.clearSelection()
        mac.model.selectText("Meet at 6?")
        mac.model.sendSelection(to)
        mac.model.texted.first { it == setOf(to.key) }
        mac.model.selectText("Or at 7?")
        assertTrue(mac.model.texted.value.isEmpty())
    }

    private fun picture(name: String, w: Int, h: Int) = File(dir, name).apply {
        val image = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        image.createGraphics().apply {
            paint = GradientPaint(0f, 0f, java.awt.Color(250, 170, 90), 0f, h.toFloat(), java.awt.Color(40, 70, 130))
            fillRect(0, 0, w, h)
        }.dispose()
        ImageIO.write(image, extension, this)
    }

    @Test
    fun chosenMediaShowsPreviews(): Unit = test { mac, _ ->
        val wide = picture("Harbour at dawn.jpg", 1600, 900)
        mac.model.select { wide.asSources() }
        mac.model.selection.first { it != null }
        draw("preview-one", mac.model, 400, 820)
        draw("preview-one-wide", mac.model)
        val rest = listOf(picture("Tall.png", 600, 1400), File(dir, "Broken.jpg").apply { writeText("no picture") }, File(dir, "Trip plan.pdf").apply { writeBytes(ByteArray(9_000)) })
        mac.model.select { rest.flatMap { it.asSources() } }
        mac.model.selection.first { (it as Selection.Files).files.size == 4 }
        assertEquals(null, mac.model.preview(rest[1].asSources().single(), 200))
        draw("preview-many", mac.model, 400, 820)
        draw("preview-many-wide", mac.model, settings = Settings(Theme.Dark))
    }

    @Test
    fun screensMoveWhenChanging(): Unit = test { mac, phone ->
        val files = List(2) { File(dir, "Report $it.pdf").apply { writeBytes(ByteArray(9_000)) } }
        for (f in files) { phone.model.send(mac.id) { f.asSources() }; mac.model.history.first { l -> l.any { it.name == f.name } } }
        val scene = ImageComposeScene(800, 1640, Density(2f)) { RelayTheme(Settings(Theme.Light)) { App(mac.model, Shell({}), Tab.Receive) } }
        var t = 0L
        suspend fun frame() = scene.render(t).encodeToData(EncodedImageFormat.PNG)!!.bytes.also { t += 16_000_000; delay(4) }
        try {
            repeat(60) { frame() }
            for ((name, at) in listOf("page" to HISTORY, "back" to Offset(70f, 70f), "tab" to Offset(100f, 1560f))) {
                scene.click(at)
                val steps = List(60) { frame() }
                File("build/screens/moving-$name.png").writeBytes(steps[5])
                assertTrue(steps.take(20).distinctBy { it.contentHashCode() }.size > 5, name)
                assertTrue(!steps.first().contentEquals(steps.last()), name)
            }
        } finally {
            scene.close()
        }
    }

    @Test
    fun pairingFromALinkNeverStartsTheCamera(): Unit = runBlocking(Dispatchers.Default) {
        withTimeout(30.seconds) {
            val mac = device("Studio Mac")
            val phone = device("Pocket Phone")
            var scans = 0
            val scene = ImageComposeScene(800, 1640, Density(2f)) { RelayTheme(Settings(Theme.Light)) { App(phone.model, Shell({}, { m, _ -> scans++; Box(m) })) } }
            var t = 0L
            suspend fun frames(count: Int) = repeat(count) { scene.render(t); t += 16_000_000; delay(4) }
            try {
                frames(30)
                mac.model.invite()
                phone.model.accept(mac.model.invitation.first { it != null }!!.code)
                while (phone.model.joining.value?.code == null) frames(1)
                frames(30)
                mac.model.answerNext(true)
                while (phone.model.joining.value != null) frames(1)
                frames(60)
                assertEquals(1, phone.model.devices.value.size)
                assertEquals(0, scans)
            } finally {
                scene.close()
            }
            mac.model.stop(); phone.model.stop()
        }
    }

    @Test
    fun titlesShrinkAndSettingsHavePages(): Unit = test { mac, _ ->
        for ((i, y) in listOf(364f, 488f, 612f, 736f, 888f).withIndex()) draw("settings-page-$i", mac.model, 400, 820, settings = Settings(Theme.Dark), tab = Tab.Settings) { click(Offset(300f, y)) }
        draw("settings-short", mac.model, 400, 820, tab = Tab.Settings)
        draw("scrolled-settings", mac.model, 400, 380, settings = Settings(Theme.Dark), tab = Tab.Settings) { scroll(1f) }
        draw("scrolled-page", mac.model, 400, 820, settings = Settings(Theme.Dark), tab = Tab.Settings, thenScroll = 8f) { click(Offset(300f, 1003f)) }
        draw("menu", mac.model, 400, 820, settings = Settings(Theme.Dark)) { click(Offset(694f, 724f)) }
    }

    @Test
    fun historyCanBeSearched(): Unit = test { mac, phone ->
        val folder = File(dir, "Trip").apply { mkdirs(); for (n in listOf("beach", "harbour")) File(this, "$n.jpg").writeBytes(ByteArray(4_000)) }
        val note = File(dir, "note.txt").apply { writeText("hi") }
        phone.model.send(mac.id) { folder.asSources() }
        mac.model.history.first { it.size == 1 }
        phone.model.send(mac.id) { note.asSources() }
        mac.model.history.first { it.size == 2 }
        val platform = mac.platform
        while (platform.saved.get("app-history")?.decodeToString()?.contains("note.txt") != true) delay(5)
        val again = AppModel(platform).apply { start(); ready.first { it } }
        draw("history-search", again, 400, 820, tab = Tab.Receive, then = Offset(628f, 64f)) { click(HISTORY) }
        val everything = again.history.value.map { p -> p to again.filesOf(p)!!.map { it.path } }
        assertEquals(listOf("Trip/beach.jpg", "Trip/harbour.jpg"), everything.filter { (p, paths) -> matches("HARBOUR", p.device, paths) }.single().second.sorted())
        assertEquals(2, everything.count { (p, paths) -> matches("pocket", p.device, paths) })
        assertEquals(0, everything.count { (p, paths) -> matches("invoice", p.device, paths) })
        again.stop()
    }

    @Test
    fun welcomesOnlyTheFirstTime(): Unit = runBlocking(Dispatchers.Default) {
        withTimeout(30.seconds) {
            val platform = Fake("Studio Mac", net, File(dir, "new"), FakeQuickShare(), used = false)
            val first = AppModel(platform).apply { start(); ready.first { it } }
            assertTrue(first.welcome.value)
            draw("welcome", first, 400, 820)
            draw("welcome-wide", first, settings = Settings(Theme.Dark))
            draw("welcome-awkward", first, 320, 640, textSize = 1.3f)
            draw("welcome-done", first, 400, 820) { click(Offset(400f, 1560f)) }
            assertTrue(!first.welcome.value)
            while (platform.saved.get("app-settings") == null) delay(5)
            first.stop()
            val again = AppModel(platform).apply { start(); ready.first { it } }
            assertTrue(!again.welcome.value)
            again.stop()
            val busy = AppModel(Fake("Busy Mac", net, File(dir, "busy"), used = false)).apply { start(); ready.first { it } }
            busy.selectText("Meet at 6?")
            draw("welcome-skipped", busy, 400, 820)
            assertTrue(!busy.welcome.value)
            busy.stop()
        }
    }

    @Test
    fun awkwardContentFits(): Unit = runBlocking(Dispatchers.Default) {
        withTimeout(40.seconds) {
            val near = List(12) { QuickShareDevice("d$it", if (it == 0) "Bartholomew Fitzgerald-Montgomery's Work Tablet in the Kitchen" else "Tablet $it", it % 2 == 0, "192.168.1.$it", 5000) }
            val mac = AppModel(Fake("Studio Mac", net, File(dir, "awkward"), FakeQuickShare().apply { devices.value = near })).apply { start(); ready.first { it } }
            mac.people.first { it.size == 12 }
            draw("awkward-none", mac, 320, 640, textSize = 1.3f)
            for (tab in listOf(Tab.Receive, Tab.Settings)) draw("awkward-$tab", mac, 320, 640, tab = tab, textSize = 1.3f)
            val files = List(1200) { File(dir, "Quarterly report for the northern region, version $it final.pdf").apply { writeBytes(ByteArray(3)) } }
            mac.select { files.flatMap { it.asSources() } }
            mac.selection.first { it != null }
            draw("awkward-phone", mac, 320, 640, textSize = 1.3f)
            draw("awkward-wide", mac, 860, 560)
            mac.stop()
        }
    }

    @Test
    fun clipboardIsSharedOnlyWhenOn() = test { mac, phone ->
        for (d in listOf(mac, phone)) d.model.change { it.copy(syncClipboard = true) }
        for (d in listOf(mac, phone)) d.model.settings.first { it.syncClipboard }
        delay(200)
        mac.platform.clipboard.write(ClipContent("hello"))
        while (phone.platform.copied?.text != "hello") delay(10)
        mac.model.change { it.copy(syncClipboard = false) }
        delay(200)
        mac.platform.clipboard.write(ClipContent("later"))
        delay(300)
        assertEquals("hello", phone.platform.copied?.text)
        phone.model.sendClipboard(mac.id)
        mac.model.clips.first { l -> l.any { it.content.text == "hello" } }
    }

    @Test
    fun filesGoToTheChosenFolder() = test { mac, phone ->
        val chosen = File(dir, "chosen").apply { mkdirs() }
        suspend fun send(name: String): File {
            phone.model.send(mac.id) { File(dir, name).apply { writeText(name) }.asSources() }
            val sent = phone.model.transfers.first { l -> l.any { it.files.single().path == name } }.first { it.files.single().path == name }
            sent.await()
            return File(mac.model.history.first { l -> l.any { it.name == name } }.first { it.name == name }.location!!)
        }
        mac.model.change { it.copy(saveIn = chosen.absolutePath) }
        mac.model.settings.first { it.saveIn.isNotEmpty() }
        draw("receive-chosen", mac.model, 400, 820, tab = Tab.Receive)
        assertEquals(chosen.canonicalFile, send("one.txt").parentFile.canonicalFile)
        chosen.deleteRecursively()
        val told = async(start = CoroutineStart.UNDISPATCHED) { mac.model.messages.first { "Can't save" in it } }
        assertEquals(mac.platform.folder.canonicalFile, send("two.txt").parentFile.canonicalFile)
        told.await()
        assertTrue(!chosen.exists())
    }

    @Test
    fun unfinishedFilesStayInTheFolderTheyStartedIn(): Unit = runBlocking(Dispatchers.Default) {
        val p = Fake("Mac", net, File(dir, "usual"))
        val chosen = File(dir, "later").apply { mkdirs() }
        var place = ""
        val destination = ChosenDestination(p, { p.saved }, { place }) { error("usable") }
        destination.open("a-1", "a.txt", 2).use { it.write(0, "h".encodeToByteArray(), 0, 1); it.flush() }
        place = chosen.absolutePath
        val saved = destination.open("a-1", "a.txt", 2).use {
            assertEquals(1, it.length)
            it.write(1, "i".encodeToByteArray(), 0, 1)
            it.commit()
        }
        assertEquals(p.folder.canonicalFile, File(saved).parentFile.canonicalFile)
        assertEquals("hi", File(saved).readText())
        assertEquals(null, p.saved.get("app-partial-a-1"))
        val next = destination.open("a-1", "a.txt", 2).use { it.commit() }
        assertEquals(chosen.canonicalFile, File(next).parentFile.canonicalFile)
    }

    @Test
    fun settingsSurviveARestart(): Unit = runBlocking(Dispatchers.Default) {
        val p = Fake("Mac", net, File(dir, "x"))
        AppModel(p).apply { start(); ready.first { it }; change { it.copy(theme = Theme.Black) }; while (AppModel.savedSettings(p.saved).theme != Theme.Black) delay(5); stop() }
        AppModel(p).apply { start(); ready.first { it }; assertEquals(Theme.Black, settings.value.theme); stop() }
    }

    @Test
    fun tailscaleAppliesAfterARestart(): Unit = runBlocking(Dispatchers.Default) {
        withTimeout(30.seconds) {
            val p = Fake("Mac", net, File(dir, "tailnet"))
            val first = AppModel(p).apply { start(); ready.first { it } }
            first.change { it.copy(tailscale = true) }
            first.restartNeeded.first { it }
            draw("tailnet-restart", first, 400, 1700, tab = Tab.Settings)
            first.change { it.copy(tailscale = false) }
            first.restartNeeded.first { !it }
            first.change { it.copy(tailscale = true, tailscaleServer = "https://headscale.example.com") }
            first.restartNeeded.first { it }
            while (AppModel.savedSettings(p.saved).tailscaleServer.isEmpty()) delay(5)
            first.stop()

            val again = AppModel(p).apply { start(); ready.first { it } }
            assertTrue(!again.restartNeeded.value && again.settings.value.tailscale)
            for ((name, status) in listOf("login" to TailnetStatus.NeedsLogin("https://login.example/a"), "failed" to TailnetStatus.Failed, "connected" to TailnetStatus.Connected)) {
                p.tailnet.value = status
                draw("tailnet-$name", again, 400, 1700, tab = Tab.Settings)
            }
            again.stop()
        }
    }

    @Test
    fun aNewNameReachesPairedDevicesAfterARestart() = test { mac, phone ->
        phone.model.change { it.copy(deviceName = "Kitchen Phone") }
        while (AppModel.savedSettings(phone.platform.saved).deviceName.isEmpty()) delay(5)
        assertEquals("Pocket Phone", phone.model.relay.deviceName)
        draw("rename-restart", phone.model, 400, 2300, tab = Tab.Settings)
        phone.model.stop()
        val again = AppModel(phone.platform).apply { start(); ready.first { it } }
        assertEquals("Kitchen Phone", again.relay.deviceName)
        mac.model.devices.first { it.single().name == "Kitchen Phone" }
        while ("Kitchen Phone" !in mac.platform.saved.get("peers")!!.decodeToString()) delay(5)
        again.stop()
    }

    @Test
    fun trafficIsMeasuredPerConnection() {
        fun totals(sent: Long, received: Long, packets: Long = 0, lost: Long = 0) = ConnectionStatistics(sent, received, packets, lost)
        fun rates(before: ConnectionStatistics?, now: ConnectionStatistics) = trafficBetween(before, now, 2.seconds).let { it.sentPerSecond to it.receivedPerSecond }
        assertEquals(0L to 0L, rates(null, totals(5000, 5000)))
        assertEquals(2000L to 500L, rates(totals(1000, 0), totals(5000, 1000)))
        assertEquals(0L to 0L, rates(totals(9000, 9000), totals(100, 100)))
        for ((lost, text) in listOf(0L to "0%", 1L to "under 0.01%", 500L to "0.50%", 6_123L to "6.12%", 100_000L to "100.00%")) {
            assertEquals(text, lossPercent(totals(0, 0, 100_000, lost)))
        }
    }

    @Test
    fun namesBecomeValidHostnames() {
        for ((name, host) in listOf(
            "Manjul's Phone" to "manjuls-phone", "Manjul\u2019s Phone" to "manjuls-phone", "CPH2487" to "cph2487",
            "  Caf\u00e9 (Mac)! " to "cafe-mac", "\u0928\u092e\u0938\u094d\u0924\u0947" to "relay", "a".repeat(62) + " b" to "a".repeat(62),
        )) assertEquals(host, hostnameFor(name))
    }

    @Test
    fun onlyWebAddressesAreOpened() {
        for (good in listOf("https://login.tailscale.com/a/1", "http://10.0.0.2:8080")) assertTrue(isWebAddress(good), good)
        for (bad in listOf("", "https://", "file:///etc/hosts", "javascript:alert(1)", "https://a b", "headscale.example.com")) assertTrue(!isWebAddress(bad), bad)
    }

    @Test
    fun nearbyDevicesPairWithoutACode(): Unit = runBlocking(Dispatchers.Default) {
        val mac = AppModel(Fake("Studio Mac", net, File(dir, "near-mac")))
        val phone = AppModel(Fake("Pocket Phone", net, File(dir, "near-phone")))
        withTimeout(30.seconds) {
            mac.start(); phone.start()
            val seeking = listOf(launch { mac.seekNearby() }, launch { phone.seekNearby() })
            val found = mac.nearby.first { it.isNotEmpty() }.single()
            assertEquals("Pocket Phone", found.name)
            draw("nearby", mac, act = { click(Offset(1800f, 104f)) })
            mac.pairNearby(found)
            val here = mac.questions.first { it.isNotEmpty() }.single()
            val there = phone.questions.first { it.isNotEmpty() }.single()
            assertEquals((here.ask as Ask.Pair).request.verificationCode, (there.ask as Ask.Pair).request.verificationCode)
            mac.answer(here, false)
            phone.questions.first { it.isEmpty() }
            assertTrue(mac.devices.value.isEmpty() && phone.devices.value.isEmpty())

            mac.joining.first { it == null }
            while (mac.questions.value.isEmpty()) { mac.pairNearby(found); delay(20) }
            mac.answer(mac.questions.value.single(), true)
            phone.answer(phone.questions.first { it.isNotEmpty() }.single(), true)
            mac.devices.first { it.size == 1 }; phone.devices.first { it.size == 1 }
            mac.nearby.first { it.isEmpty() }
            seeking.forEach { it.cancel() }
        }
        mac.stop(); phone.stop()
    }

    @Test
    fun historySurvivesARestart(): Unit = test { mac, phone ->
        val file = File(dir, "note.txt").apply { writeText("hi") }
        phone.model.send(mac.id) { file.asSources() }
        mac.model.history.first { it.isNotEmpty() }
        while (mac.platform.saved.get("app-history") == null) delay(5)
        mac.model.stop()
        val again = AppModel(mac.platform).apply { start(); ready.first { it } }
        val p = again.history.value.single()
        assertEquals(listOf("note.txt", "Pocket Phone", false, Outcome.Done), listOf(p.name, p.device, p.outgoing, p.outcome))
        assertEquals("hi", File(p.location!!).readText())
        assertTrue(p.startedAtMillis!! in 1..p.atMillis)
        assertEquals(listOf(PastFile("note.txt", 2)), again.filesOf(p))
        assertEquals(listOf(File(p.location).parent), p.savedIn)
        draw("receive-idle", again, 400, 820, tab = Tab.Receive)
        draw("history", again, 400, 820, tab = Tab.Receive) { click(HISTORY) }
        draw("details", again, 400, 820, tab = Tab.Receive, then = Offset(300f, 320f)) { click(HISTORY) }
        val folder = File(dir, "Trip").apply { mkdirs(); for (i in 1..3) File(this, "photo $i.jpg").writeBytes(ByteArray(40_000 * i)) }
        phone.model.send(again.relay.deviceId!!) { folder.asSources() }
        val sent = phone.model.history.first { it.size == 2 }.first()
        assertEquals(3, phone.model.filesOf(sent)!!.size)
        draw("details-sent", phone.model, 400, 820, then = Offset(300f, 320f)) { click(HISTORY) }
        again.clearFinished(outgoing = false)
        again.history.first { it.isEmpty() }
        while (mac.platform.saved.get(p.listKey!!) != null) delay(5)
        again.stop()
    }

    @Test
    fun timesReadNaturally() {
        fun at(text: String) = LocalDateTime.parse(text).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val now = at("2027-01-01T08:00:00")
        assertEquals("Today 07:05", dateAndTime(at("2027-01-01T07:05:09"), now))
        assertEquals("Yesterday 23:59:58", dateAndTime(at("2026-12-31T23:59:58"), now, seconds = true))
        assertEquals("28 Dec 2026 14:05", dateAndTime(at("2026-12-28T14:05:00"), now))
        assertEquals("3 min 5 s", lasting(185.seconds))
    }

    @Test
    fun oldHistoryStillLoads() {
        val old = """[{"id":"a","device":"Mac","outgoing":true,"name":"x","count":3,"bytes":5,"outcome":"Done","atMillis":7}]"""
        assertEquals(null, Json.decodeFromString<List<Past>>(old).single().startedAtMillis)
    }

    @Test
    fun aCameraCanReadTheCode() {
        val text = "relay://pair/" + "Ab3_".repeat(120)
        val q = qr(text)
        val s = 4
        val n = (q.size + 8) * s
        val stride = n + 7
        val luma = ByteArray(stride * n) { i ->
            val (x, y) = i % stride to i / stride
            if (q.getOrNull(y / s - 4)?.getOrNull(x / s - 4) == true) 20 else 220.toByte()
        }
        assertEquals(text, readQr(luma, stride, n, n))
        assertEquals(null, readQr(ByteArray(stride * n), stride, n, n))
    }

    @Test
    fun aLongCodeReadsInARoughPicture() {
        val text = "relay://pair/" + Random(1).nextBytes(551).let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
        val q = qr(text)
        val unreadable = mutableListOf<String>()
        for (part in listOf(0.9, 0.7, 0.55, 0.45)) for (angle in listOf(0.0, 8.0, 90.0, 187.0)) {
            val image = BufferedImage(1920, 1080, BufferedImage.TYPE_BYTE_GRAY)
            val s = 1080 * part * (if (angle % 90 == 0.0) 1.0 else 0.88) / (q.size + 8)
            image.createGraphics().apply {
                setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                color = java.awt.Color(200, 200, 200)
                fillRect(0, 0, 1920, 1080)
                translate(960, 540)
                rotate(Math.toRadians(angle))
                color = java.awt.Color(70, 70, 70)
                val o = -q.size * s / 2
                q.forEachIndexed { y, row -> row.forEachIndexed { x, on -> if (on) fill(Rectangle2D.Double(o + x * s, o + y * s, s, s)) } }
            }.dispose()
            val soft = ConvolveOp(Kernel(3, 3, FloatArray(9) { 1 / 9f }), ConvolveOp.EDGE_NO_OP, null).filter(image, null)
            val luma = (soft.raster.dataBuffer as DataBufferByte).data
            if (readQr(luma, 1920, 1920, 1080) != text) unreadable += "$part of the height at $angle degrees"
        }
        assertEquals(emptyList(), unreadable)
    }

    @Test
    fun bothDevicesShowTheCodeBeforeApproval() = runBlocking(Dispatchers.Default) {
        withTimeout(20.seconds) {
            val mac = device("Mac")
            val phone = device("Phone")
            mac.model.invite()
            phone.model.accept(mac.model.invitation.first { it != null }!!.code)
            val asked = mac.model.questions.first { it.isNotEmpty() }.first()
            val shown = phone.model.joining.first { it?.code != null }!!
            assertEquals((asked.ask as Ask.Pair).request.verificationCode, shown.code)
            assertEquals("Mac", shown.name)
            draw("joining", phone.model)
            mac.model.answer(asked, true)
            phone.model.joining.first { it == null }
            assertEquals(1, phone.model.devices.value.size)

            for ((i, st) in listOf(Settings(Theme.Dark), Settings(Theme.Light, color = "matcha"), Settings(Theme.Dark, hue = 185), Settings(Theme.Light, hue = 295, vivid = false, roundLetters = false), Settings(Theme.Black, hue = 130)).withIndex()) {
                mac.model.change { st }
                mac.model.settings.first { it == st }
                draw("look-$i", mac.model, 400, 1500, settings = st, tab = Tab.Settings)
            }

            phone.model.accept("relay://pair/nonsense")
            assertTrue("expired" in phone.model.joining.first { it?.problem != null }!!.problem!!)
            draw("failed", phone.model)
            phone.model.stopJoining()
            assertEquals(null, phone.model.joining.value)

            mac.model.invite()
            mac.model.invitation.first { it != null }
            mac.model.stopInviting()
            mac.model.relay.pairing.isOpen.first { !it }
            draw("pairing", mac.model) { click(Offset(1820f, 104f)) }
            draw("pairing-phone", mac.model, 400, 820, { m, _ -> Box(m.background(Color.DarkGray)) }) { click(Offset(671f, 376f)) }
            mac.model.stop(); phone.model.stop()
        }
    }

    @Test
    fun everyColorIsReadable() {
        val poor = mutableListOf<String>()
        val seeds = namedSeeds.associate { it.id to it.seed } + (0..359 step 9).flatMap { hue -> listOf(true, false).map { "hue $hue, vivid $it" to customSeed(hue, it) } }
        for ((id, seed) in seeds) for ((dark, black) in listOf(false to false, true to false, true to true)) seed.scheme(dark, black).run {
            for ((name, text, behind) in listOf(
                Triple("primary", onPrimary, primary), Triple("primaryContainer", onPrimaryContainer, primaryContainer),
                Triple("secondaryContainer", onSecondaryContainer, secondaryContainer), Triple("surface", onSurface, surface),
                Triple("progress", onSurface, primaryContainer), Triple("card", onSurfaceVariant, surfaceBright), Triple("link", primary, surfaceBright), Triple("problem", error, surfaceBright), Triple("page", onSurfaceVariant, surfaceContainer), Triple("page link", primary, surfaceContainer), Triple("dialog", onSurfaceVariant, surfaceContainerHigh),
            )) {
                val (a, b) = listOf(text.luminance(), behind.luminance()).sortedDescending()
                if ((a + 0.05) / (b + 0.05) < 4.5) poor += "$name at $id, dark $dark, black $black: ${(a + 0.05) / (b + 0.05)}"
            }
        }
        assertEquals(emptyList(), poor)
    }

    @Test
    fun everyLicenseHasItsText() = runBlocking<Unit> {
        val all = Licenses.load()
        assertTrue(all.libraries.size > 50)
        for (l in all.libraries) assertTrue(l.license.isNotEmpty() && all.texts[l.text].length > 200, l.name)
        for (name in listOf("tailscale.com", "github.com/quic-go/quic-go", "Google Sans Flex", "Go standard library")) assertTrue(all.libraries.any { it.name == name }, name)
    }

    private fun ImageComposeScene.click(at: Offset) {
        sendPointerEvent(PointerEventType.Press, at)
        sendPointerEvent(PointerEventType.Release, at)
    }

    private fun ImageComposeScene.scroll(by: Float) {
        sendPointerEvent(PointerEventType.Scroll, Offset(400f, 500f), scrollDelta = Offset(0f, by))
    }

    private suspend fun draw(name: String, model: AppModel, w: Int = 980, h: Int = 680, scanner: Scanner? = null, settings: Settings = Settings(theme = Theme.Light), tab: Tab = Tab.Send, then: Offset? = null, thenScroll: Float? = null, textSize: Float = 1f, act: ImageComposeScene.() -> Unit = {}) {
        val scene = ImageComposeScene(w * 2, h * 2, Density(2f, textSize)) { RelayTheme(settings) { App(model, Shell({}, scanner, dropped = if (w > 640) ({ null }) else null, pickPhotos = if (w > 640) null else ({}), pickFolder = {}, pickSaveFolder = {}), tab) } }
        try {
            var t = 0L
            repeat(60) { if (it == 20) scene.act(); if (it == 35 && then != null) scene.click(then); if (it == 35 && thenScroll != null) scene.scroll(thenScroll); scene.render(t); t += 33_000_000; delay(8) }
            File("build/screens").mkdirs()
            File("build/screens/$name.png").writeBytes(scene.render(t).encodeToData(EncodedImageFormat.PNG)!!.bytes)
        } finally {
            scene.close()
        }
    }

    @Test
    fun screensRender() = test { mac, phone ->
        net.bandwidth = 1_500_000
        mac.model.change { it.copy(acceptFiles = true) }
        val video = File(dir, "Holiday video.mp4").apply { writeBytes(ByteArray(8_000_000)) }
        val note = File(dir, "Notes.pdf").apply { writeBytes(ByteArray(40_000)) }
        phone.model.send(mac.id) { note.asSources() }
        phone.model.transfers.first { it.isNotEmpty() }.single().await()
        phone.model.send(mac.id) { video.asSources() }
        phone.model.sendText(mac.id, "https://kotlinlang.org/docs/multiplatform.html")
        mac.model.sendText(phone.id, "val relay = Relay.create {\n    namespace = \"com.example.app\"\n}")
        mac.model.clips.first { it.size == 2 }
        mac.model.pin(mac.model.clips.value.last())
        mac.model.transfers.first { it.size == 2 }.last().status.first { it.bytesDone > 1_500_000 }
        val out = File("build/screens").apply { mkdirs() }
        draw("connection", mac.model, 400, 820, then = Offset(583f, 1236f)) { click(Offset(694f, 724f)) }
        mac.model.copyReport(mac.model.devices.value.single())
        while (mac.platform.copied?.text?.startsWith("state: Connected") != true) delay(5)
        assertTrue("packets lost: 0 of " in mac.platform.copied!!.text!!)
        for (secret in listOf("Holiday", "Notes", "Pocket", "Studio", "kotlinlang")) assertTrue(secret !in mac.platform.copied!!.text!!, secret)
        for ((kind, w, h) in listOf(Triple("wide", 980, 680), Triple("phone", 400, 820))) for (tab in Tab.entries) {
            val theme = if (kind == "wide") Theme.Light else Theme.Dark
            val scene = ImageComposeScene(w * 2, h * 2, Density(2f)) { RelayTheme(Settings(theme)) { App(mac.model, Shell({}, dropped = { null }), tab) } }
            try {
                var t = 0L
                repeat(30) { scene.render(t); t += 33_000_000; delay(5) }
                File(out, "$kind-$tab.png").writeBytes(scene.render(t).encodeToData(EncodedImageFormat.PNG)!!.bytes)
            } finally {
                scene.close()
            }
        }
    }
}
