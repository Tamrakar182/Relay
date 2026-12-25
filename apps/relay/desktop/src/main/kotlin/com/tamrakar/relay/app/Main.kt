package com.tamrakar.relay.app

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
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Notification
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.isTraySupported
import androidx.compose.ui.window.rememberTrayState
import androidx.compose.ui.window.rememberWindowState
import com.tamrakar.relay.ConnectionState
import com.tamrakar.relay.DeviceId
import com.tamrakar.relay.FileStore
import com.tamrakar.relay.RelayConfig
import com.tamrakar.relay.app.ui.App
import com.tamrakar.relay.app.ui.Icon
import com.tamrakar.relay.app.ui.RelayTheme
import com.tamrakar.relay.app.ui.Shell
import com.tamrakar.relay.clipboard.DesktopClipboard
import com.tamrakar.relay.direct.direct
import com.tamrakar.relay.transfer.FileSource
import com.tamrakar.relay.transfer.FolderDestination
import com.tamrakar.relay.transfer.asSources
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.desktop.AppReopenedListener
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileLock
import java.net.URI
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.seconds

internal class DesktopPlatform(private val home: File, downloads: File) : AppPlatform {
    override val clipboard = DesktopClipboard()
    override val clipboardLimit = if (mac) null else "On this system, use Send clipboard: Relay can't tell which copies are secret, so it doesn't send any by itself."
    override val destination = FolderDestination(downloads)

    override val shelf = FolderShelf(File(home, "shelf"))

    override fun configure(builder: RelayConfig.Builder) {
        builder.store = FileStore(home)
        builder.direct { lan(); tailcat() }
    }

    // Shows it and doesn't run it: it came from another device.
    override fun open(location: String) {
        val f = File(location)
        val d = Desktop.getDesktop()
        if (d.isSupported(Desktop.Action.BROWSE_FILE_DIR)) d.browseFileDirectory(f) else d.open(f.parentFile)
    }
}

private val mac = System.getProperty("os.name").startsWith("Mac")

/** Files dragged from the Finder or another file manager. */
@OptIn(ExperimentalComposeUiApi::class)
private fun filesIn(event: DragAndDropEvent): (suspend () -> List<FileSource>)? {
    val files = (event.dragData() as? DragData.FilesList)?.readFiles()?.map { File(URI(it)) }.orEmpty()
    return if (files.isEmpty()) null else ({ files.flatMap { it.asSources() } })
}

// Kept here because Java closes an unreachable file, which would end the lock.
private var lock: FileLock? = null

fun main(args: Array<String>) {
    val home = File(System.getenv("RELAY_APP_HOME") ?: "${System.getProperty("user.home")}/.relay-app").apply { mkdirs() }
    // Two copies with one identity would take each other's connections.
    lock = RandomAccessFile(File(home, ".lock"), "rw").channel.tryLock()
    if (lock == null) {
        System.err.println("Relay is already running. Look for its icon in the menu bar.")
        exitProcess(1)
    }
    if (mac) {
        // Java reads these once, before its first window. Without the first, the
        // system's own windows, such as the file picker, are always light.
        val theme = runBlocking { AppModel.savedSettings(FileStore(home)) }.theme
        System.setProperty(
            "apple.awt.application.appearance",
            when (theme) {
                Theme.System -> "system"
                Theme.Light -> "NSAppearanceNameAqua"
                Theme.Dark, Theme.Black -> "NSAppearanceNameDarkAqua"
            },
        )
        System.setProperty("apple.awt.enableTemplateImages", "true") // the menu bar colors the icon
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
        fun pick(device: DeviceId?) {
            val files = FileDialog(window, if (device == null) "Add to the shelf" else "Send files", FileDialog.LOAD).apply { isMultipleMode = true; isVisible = true }.files.toList()
            if (files.isEmpty()) return
            val read = suspend { files.flatMap { it.asSources() } }
            if (device == null) model.shelveFiles(read) else model.send(device, read)
        }
        fun pickFolder(device: DeviceId) {
            // Read when the dialog opens. With it on, only folders can be chosen.
            val key = "apple.awt.fileDialogForDirectories"
            System.setProperty(key, "true")
            val folders = try {
                FileDialog(window, "Send a folder", FileDialog.LOAD).apply { isVisible = true }.files.toList()
            } finally {
                System.clearProperty(key)
            }
            if (folders.isNotEmpty()) model.send(device) { folders.flatMap { it.asSources() } }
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
            Tray(rememberVectorPainter(Icon.Transfers.vector), tray, "Relay", onAction = ::show) {
                Item(if (connected.isEmpty()) "No device connected" else "Connected to ${connected.joinToString { it.name }}", enabled = false) {}
                Separator()
                Item("Open Relay", onClick = ::show)
                for (d in connected) {
                    Item("Send files to ${d.name}…") { pick(d.id) }
                    Item("Send clipboard to ${d.name}") { model.sendClipboard(d.id) }
                }
                CheckboxItem("Share the clipboard", s.syncClipboard) { on -> model.change { it.copy(syncClipboard = on) } }
                Separator()
                Item("Quit Relay", onClick = ::quit)
            }
        }
        Window(
            { if (s.background && isTraySupported) visible = false else quit() }, rememberWindowState(size = DpSize(980.dp, 720.dp)), visible,
            title = "Relay", icon = painterResource("icon.png"),
        ) {
            remember {
                shown(this@Window.window)
                // Lets the app's own background run up behind the window buttons.
                if (mac) {
                    for (p in listOf("fullWindowContent", "transparentTitleBar")) this@Window.window.rootPane.putClientProperty("apple.awt.$p", true)
                    this@Window.window.rootPane.putClientProperty("apple.awt.windowTitleVisible", false)
                }
            }
            val shell = remember {
                Shell(
                    ::pick, pickFolder = if (mac) ::pickFolder else null, titleBar = if (mac) 28.dp else 0.dp, dropped = ::filesIn,
                    background = if (mac) "Closing the window leaves Relay in the menu bar, still receiving." else "Closing the window leaves Relay in the system tray, still receiving.",
                    shortcut = if (mac) "Press Control-Option-V anywhere to send what you copied to the connected devices." else null,
                    autostart = if (LoginItem.available) "Opens in the menu bar when you log in." else null,
                )
            }
            RelayTheme(s) { App(model, shell) }
        }
    }
}
