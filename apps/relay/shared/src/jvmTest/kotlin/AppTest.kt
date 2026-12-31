package np.com.manjultamrakar.relay.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import np.com.manjultamrakar.relay.ConnectionState
import np.com.manjultamrakar.relay.ConnectionStatistics
import np.com.manjultamrakar.relay.InMemoryStore
import np.com.manjultamrakar.relay.RelayConfig
import androidx.compose.ui.graphics.luminance
import np.com.manjultamrakar.relay.app.ui.App
import np.com.manjultamrakar.relay.app.ui.Licenses
import np.com.manjultamrakar.relay.app.ui.Shell
import np.com.manjultamrakar.relay.app.ui.customSeed
import np.com.manjultamrakar.relay.app.ui.isWebAddress
import np.com.manjultamrakar.relay.app.ui.namedSeeds
import np.com.manjultamrakar.relay.app.ui.RelayTheme
import np.com.manjultamrakar.relay.app.ui.Scanner
import np.com.manjultamrakar.relay.app.ui.Tab
import np.com.manjultamrakar.relay.clipboard.ClipContent
import np.com.manjultamrakar.relay.clipboard.SystemClipboard
import np.com.manjultamrakar.relay.testing.SimulatedNetwork
import np.com.manjultamrakar.relay.transfer.FileSource
import np.com.manjultamrakar.relay.transfer.FolderDestination
import np.com.manjultamrakar.relay.transfer.TransferStatus.Phase
import np.com.manjultamrakar.relay.transfer.asSources
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.EncodedImageFormat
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
import kotlinx.serialization.json.Json
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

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

private class Fake(val name: String, val net: SimulatedNetwork, val folder: File, override val quickShare: FakeQuickShare? = null) : AppPlatform {
    val saved = InMemoryStore()
    @Volatile var copied: ClipContent? = null
    override val clipboard = object : SystemClipboard {
        override val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
        override suspend fun read() = copied
        override suspend fun write(content: ClipContent) { copied = content; changes.emit(Unit) }
    }
    override val clipboardLimit: String? = null
    override val destination = FolderDestination(folder)
    override val tailnet = MutableStateFlow<TailnetStatus>(TailnetStatus.Off)
    override fun configure(builder: RelayConfig.Builder) {
        builder.device { name = this@Fake.name }
        builder.applyName(runBlocking { AppModel.savedSettings(saved) })
        builder.store = saved
        builder.transport = net.transport()
    }
    override suspend fun folderOf(location: String): String? = File(location).parent
    override fun open(location: String) = Unit
}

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
    fun settingsSurviveARestart(): Unit = runBlocking(Dispatchers.Default) {
        val p = Fake("Mac", net, File(dir, "x"))
        AppModel(p).apply { start(); ready.first { it }; change { it.copy(theme = Theme.Black) }; while (p.saved.get("app-settings") == null) delay(5); stop() }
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
        draw("history", again, 400, 820, tab = Tab.Receive)
        draw("details", again, 400, 820, tab = Tab.Receive) { click(Offset(300f, 890f)) }
        val folder = File(dir, "Trip").apply { mkdirs(); for (i in 1..3) File(this, "photo $i.jpg").writeBytes(ByteArray(40_000 * i)) }
        phone.model.send(again.relay.deviceId!!) { folder.asSources() }
        val sent = phone.model.history.first { it.size == 2 }.first()
        assertEquals(3, phone.model.filesOf(sent)!!.size)
        draw("details-sent", phone.model, 400, 820) { click(Offset(300f, 1000f)) }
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
            draw("pairing-phone", mac.model, 400, 820, { m, _ -> Box(m.background(Color.DarkGray)) }) { click(Offset(690f, 104f)) }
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
                Triple("card", onSurfaceVariant, surfaceContainerHigh), Triple("link", primary, surfaceContainerHigh), Triple("section", onSurfaceVariant, background), Triple("highest", onSurfaceVariant, surfaceContainerHighest),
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

    private suspend fun draw(name: String, model: AppModel, w: Int = 980, h: Int = 680, scanner: Scanner? = null, settings: Settings = Settings(theme = Theme.Light), tab: Tab = Tab.Send, then: Offset? = null, act: ImageComposeScene.() -> Unit = {}) {
        val scene = ImageComposeScene(w * 2, h * 2, Density(2f)) { RelayTheme(settings) { App(model, Shell({}, scanner, dropped = { null }), tab) } }
        try {
            var t = 0L
            repeat(60) { if (it == 20) scene.act(); if (it == 35 && then != null) scene.click(then); scene.render(t); t += 33_000_000; delay(8) }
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
        draw("connection", mac.model, 400, 820, then = Offset(500f, 530f)) { click(Offset(664f, 312f)) }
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
