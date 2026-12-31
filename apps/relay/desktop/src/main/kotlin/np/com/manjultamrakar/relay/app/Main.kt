package np.com.manjultamrakar.relay.app

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragData
import androidx.compose.ui.draganddrop.dragData
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Notification
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.isTraySupported
import androidx.compose.ui.window.rememberTrayState
import androidx.compose.ui.window.rememberWindowState
import np.com.manjultamrakar.relay.ConnectionState
import np.com.manjultamrakar.relay.FileStore
import np.com.manjultamrakar.relay.RelayConfig
import np.com.manjultamrakar.relay.app.desktop.resources.Res
import np.com.manjultamrakar.relay.app.desktop.resources.icon
import np.com.manjultamrakar.relay.app.desktop.resources.tray
import np.com.manjultamrakar.relay.app.localsend.LocalSendLan
import np.com.manjultamrakar.relay.app.quickshare.QuickShareLan
import np.com.manjultamrakar.relay.app.ui.App
import np.com.manjultamrakar.relay.app.ui.RelayTheme
import np.com.manjultamrakar.relay.app.ui.Shell
import np.com.manjultamrakar.relay.clipboard.DesktopClipboard
import np.com.manjultamrakar.relay.direct.direct
import np.com.manjultamrakar.relay.transfer.FileSource
import np.com.manjultamrakar.relay.transfer.FolderDestination
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.painterResource
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.desktop.AppReopenedListener
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileLock
import java.net.URI
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.seconds

internal class DesktopPlatform(private val home: File, private val downloads: File) : AppPlatform {
    override val clipboard = DesktopClipboard()
    override val clipboardLimit = if (mac) null else "On this system, use Send clipboard: Relay can't tell which copies are secret, so it doesn't send any by itself."
    override val destination = FolderDestination(downloads)
    override suspend fun canSaveIn(place: String) = withContext(Dispatchers.IO) { File(place).let { it.isDirectory && it.canWrite() } }
    override fun destinationIn(place: String) = FolderDestination(File(place))
    override fun nameOfPlace(place: String): String {
        val path = place.ifEmpty { downloads.path }
        val user = System.getProperty("user.home")
        return if (path.startsWith("$user/")) "~" + path.removePrefix(user) else path
    }

    private val store = FileStore(home)
    private val embedded = EmbeddedTailnet()
    override val tailnet get() = embedded.status
    override val localSend = LocalSendLan(phone = false)
    override val quickShare = QuickShareLan(phone = false)

    override fun configure(builder: RelayConfig.Builder) {
        builder.store = store
        val settings = runBlocking { AppModel.savedSettings(store) }
        val name = builder.applyName(settings)
        builder.direct { lan(); tailcat(); embedded.joinIfWanted(this, settings, name) }
    }

    override suspend fun folderOf(location: String): String? = File(location).parent

    override suspend fun preview(file: FileSource, side: Int) = previewOf(file, side, quickLook = mac)

    override fun open(location: String) {
        val f = File(location)
        val d = Desktop.getDesktop()
        if (d.isSupported(Desktop.Action.BROWSE_FILE_DIR)) d.browseFileDirectory(f) else d.open(f.parentFile)
    }
}

private val mac = System.getProperty("os.name").startsWith("Mac")

@OptIn(ExperimentalComposeUiApi::class)
private fun filesIn(event: DragAndDropEvent): (suspend () -> List<FileSource>)? {
    val files = (event.dragData() as? DragData.FilesList)?.readFiles()?.map { File(URI(it)) }.orEmpty()
    return if (files.isEmpty()) null else ({ files.flatMap { it.asLocalSources() } })
}

private var lock: FileLock? = null

fun main(args: Array<String>) {
    val home = File(System.getenv("RELAY_APP_HOME") ?: "${System.getProperty("user.home")}/.relay-app").apply { mkdirs() }
    lock = RandomAccessFile(File(home, ".lock"), "rw").channel.tryLock()
    if (lock == null) {
        System.err.println("Relay is already running. Look for its icon in the menu bar.")
        exitProcess(1)
    }
    if (mac) {
        val theme = runBlocking { AppModel.savedSettings(FileStore(home)) }.theme
        System.setProperty(
            "apple.awt.application.appearance",
            when (theme) {
                Theme.System -> "system"
                Theme.Light -> "NSAppearanceNameAqua"
                Theme.Dark, Theme.Black -> "NSAppearanceNameDarkAqua"
            },
        )
        System.setProperty("apple.awt.enableTemplateImages", "true")
    }
    val downloads = File(System.getenv("RELAY_DOWNLOADS") ?: "${System.getProperty("user.home")}/Downloads/Relay")
    runApp(AppModel(DesktopPlatform(home, downloads)).also { it.start() }, hidden = LoginItem.HIDDEN in args)
}

internal fun runApp(model: AppModel, exitProcess: Boolean = true, hidden: Boolean = false) {
    application(exitProcess) {
        val s by model.settings.collectAsState()
        var visible by remember { mutableStateOf(!hidden || !isTraySupported) }
        var window by remember { mutableStateOf<ComposeWindow?>(null) }
        fun shown(w: ComposeWindow) { window = w }
        val scope = rememberCoroutineScope()
        fun quit() {
            runBlocking { withTimeoutOrNull(3.seconds) { model.stop() } }
            exitApplication()
        }
        fun show() {
            visible = true
            window?.toFront()
        }
        fun pick(target: String) {
            val files = FileDialog(window, "Choose files", FileDialog.LOAD).apply { isMultipleMode = true; isVisible = true }.files.toList()
            if (files.isNotEmpty()) model.picked(target) { files.flatMap { it.asLocalSources() } }
        }
        fun chooseFolder(): File? {
            val key = "apple.awt.fileDialogForDirectories"
            System.setProperty(key, "true")
            return try {
                FileDialog(window, "Choose a folder", FileDialog.LOAD).apply { isVisible = true }.files.firstOrNull()
            } finally {
                System.clearProperty(key)
            }
        }
        fun pickFolder(target: String) {
            chooseFolder()?.let { folder -> model.picked(target) { folder.asLocalSources() } }
        }
        fun pickSaveFolder() {
            chooseFolder()?.let { folder -> model.change { it.copy(saveIn = folder.path) } }
        }
        val ready by model.ready.collectAsState()
        var notify by remember { mutableStateOf<(String) -> Unit>({}) }
        if (mac && ready && s.shortcut) DisposableEffect(Unit) {
            val key = HotKey.register { scope.launch { notify(model.shareClipboard()) } }
            if (key == null) model.say("macOS didn't allow the shortcut.")
            onDispose { key?.close() }
        }
        LaunchedEffect(ready, s.autostart) { if (ready) LoginItem.set(s.autostart) }
        LaunchedEffect(Unit) {
            val d = Desktop.getDesktop()
            if (d.isSupported(Desktop.Action.APP_EVENT_REOPENED)) d.addAppEventListener(AppReopenedListener { show() })
            if (d.isSupported(Desktop.Action.APP_QUIT_HANDLER)) d.setQuitHandler { _, r ->
                runBlocking { withTimeoutOrNull(3.seconds) { model.stop() } }
                r.performQuit()
            }
        }
        if (isTraySupported) {
            val tray = rememberTrayState()
            val devices by model.devices.collectAsState()
            val connected = devices.filter { it.state == ConnectionState.Connected }
            LaunchedEffect(Unit) {
                notify = { tray.sendNotification(Notification("Relay", it)) }
                model.received.collect { if (!visible || window?.isActive != true) tray.sendNotification(Notification(it.what, "From ${it.from}")) }
            }
            val questions by model.questions.collectAsState()
            LaunchedEffect(questions.firstOrNull()) {
                val news = questions.firstOrNull()?.let { summary(it.ask) } ?: return@LaunchedEffect
                if (!visible || window?.isActive != true) tray.sendNotification(Notification("Relay", news))
                visible = true
            }
            Tray(painterResource(Res.drawable.tray), tray, "Relay", onAction = ::show) {
                Item(if (connected.isEmpty()) "No device connected" else "Connected to ${connected.joinToString { it.name }}", enabled = false) {}
                Separator()
                Item("Open Relay", onClick = ::show)
                for (d in connected) {
                    Item("Send files to ${d.name}…") { pick(d.id.value) }
                    Item("Send clipboard to ${d.name}") { model.sendClipboard(d.id) }
                }
                CheckboxItem("Share the clipboard", s.syncClipboard) { on -> model.change { it.copy(syncClipboard = on) } }
                Separator()
                Item("Quit Relay", onClick = ::quit)
            }
        }
        Window(
            { if (s.background && isTraySupported) visible = false else quit() }, rememberWindowState(size = DpSize(980.dp, 720.dp)), visible,
            title = "Relay", icon = painterResource(Res.drawable.icon),
        ) {
            remember {
                shown(this@Window.window)
                if (mac) {
                    for (p in listOf("fullWindowContent", "transparentTitleBar")) this@Window.window.rootPane.putClientProperty("apple.awt.$p", true)
                    this@Window.window.rootPane.putClientProperty("apple.awt.windowTitleVisible", false)
                    MacTitleBar.handleDoubleClicks(this@Window.window)
                }
            }
            val shell = remember {
                Shell(
                    ::pick, pickFolder = if (mac) ::pickFolder else null, pickSaveFolder = if (mac) ::pickSaveFolder else null, titleBar = if (mac) 28.dp else 0.dp, dropped = ::filesIn,
                    background = if (mac) "Closing the window leaves Relay in the menu bar, still receiving." else "Closing the window leaves Relay in the system tray, still receiving.",
                    shortcut = if (mac) "Press Control-Option-V anywhere to send what you copied to the connected devices." else null,
                    autostart = if (LoginItem.available) "Opens in the menu bar when you log in." else null,
                    quit = ::quit,
                )
            }
            RelayTheme(s) { App(model, shell) }
        }
    }
}
