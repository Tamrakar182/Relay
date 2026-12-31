package np.com.manjultamrakar.relay.app

import androidx.compose.ui.awt.ComposeWindow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import np.com.manjultamrakar.relay.ConnectionState
import np.com.manjultamrakar.relay.InMemoryStore
import np.com.manjultamrakar.relay.Relay
import np.com.manjultamrakar.relay.direct.direct
import np.com.manjultamrakar.relay.transfer.FolderDestination
import np.com.manjultamrakar.relay.transfer.Transfers
import np.com.manjultamrakar.relay.transfer.asSources
import np.com.manjultamrakar.relay.transfer.transfers
import org.junit.Assume.assumeTrue
import java.awt.Component
import java.awt.Container
import java.awt.Point
import java.awt.SystemTray
import java.awt.Window
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.dnd.DnDConstants.ACTION_COPY
import java.awt.dnd.DropTarget
import java.awt.dnd.DropTargetDragEvent
import java.awt.dnd.DropTargetDropEvent
import java.awt.event.WindowEvent
import java.io.File
import javax.swing.SwingUtilities
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class WindowTest {
    private class Files(val file: File) : Transferable {
        override fun getTransferDataFlavors() = arrayOf(DataFlavor.javaFileListFlavor)
        override fun isDataFlavorSupported(f: DataFlavor) = f == DataFlavor.javaFileListFlavor
        override fun getTransferData(f: DataFlavor) = listOf(file)
    }

    private fun targets(c: Component): List<DropTarget> = listOfNotNull(c.dropTarget) + ((c as? Container)?.components?.flatMap(::targets) ?: emptyList())

    private fun drop(window: Window, file: File, at: Point) = SwingUtilities.invokeAndWait {
        val t = targets(window).first()
        val c = t.dropTargetContext
        val files = Files(file)
        val drag = { object : DropTargetDragEvent(c, at, ACTION_COPY, ACTION_COPY) {
            override fun getTransferable() = files
            override fun getCurrentDataFlavors() = files.transferDataFlavors
        } }
        t.dragEnter(drag())
        t.dragOver(drag())
        t.drop(object : DropTargetDropEvent(c, at, ACTION_COPY, ACTION_COPY) {
            override fun getTransferable() = files
            override fun getCurrentDataFlavors() = files.transferDataFlavors
        })
    }

    @Test
    fun staysInTheMenuBarAndTakesDroppedFiles() = runBlocking(Dispatchers.Default) {
        assumeTrue("set RELAY_WINDOW_TEST=1", System.getenv("RELAY_WINDOW_TEST") != null)
        val dir = File.createTempFile("relay-window", "").apply { delete(); mkdirs() }
        val model = AppModel(DesktopPlatform(File(dir, "home").apply { mkdirs() }, File(dir, "in"))).also { it.start() }
        val other = Relay.create {
            namespace = "np.com.manjultamrakar.relay.app"
            device { name = "Other" }
            store = InMemoryStore()
            defaultPermissions = setOf(Transfers.SEND)
            direct { lan(discovery = false) }
        }
        other.transfers.receiveInto(FolderDestination(File(dir, "other"))) { true }
        val ui = thread { runApp(model, exitProcess = false) }
        try {
            withTimeout(40.seconds) {
                model.ready.first { it }
                other.start()
                launch { model.answer(model.questions.first { it.isNotEmpty() }.first(), true) }
                other.pairing.accept(model.relay.pairing.createInvite())
                model.devices.first { it.singleOrNull()?.state == ConnectionState.Connected }
                lateinit var window: Window
                while (true) { window = Window.getWindows().firstOrNull { it is ComposeWindow && it.isVisible } ?: run { delay(50); continue }; break }
                delay(1.seconds)

                val dropped = File(dir, "dropped é.txt").apply { writeText("dropped") }
                drop(window, dropped, Point(700, 140))
                other.transfers.all.first { it.size == 1 }.single().await()
                assertEquals(null, model.selection.value)
                drop(window, dropped, Point(300, 160))
                model.selection.first { (it as? Selection.Files)?.files?.size == 1 }
                drop(window, dropped, Point(600, 600))
                model.selection.first { (it as? Selection.Files)?.files?.size == 2 }
                model.sendSelection(Recipient.Favorite(model.devices.value.single()))
                other.transfers.all.first { it.size == 2 }.last().await()
                assertEquals(3, File(dir, "other").listFiles()!!.count { it.readText() == "dropped" })

                assertEquals(1, SystemTray.getSystemTray().trayIcons.size)
                window.dispatchEvent(WindowEvent(window, WindowEvent.WINDOW_CLOSING))
                while (window.isVisible) delay(50)
                assertTrue(ui.isAlive)
                val late = File(dir, "late.txt").apply { writeText("still here") }
                other.transfers.send(model.relay.deviceId!!, late.asSources()).await()
                assertContentEquals(late.readBytes(), File(dir, "in/late.txt").readBytes())

                SwingUtilities.invokeAndWait { SystemTray.getSystemTray().trayIcons.single().actionListeners.forEach { it.actionPerformed(null) } }
                while (!window.isVisible) delay(50)
                model.change { it.copy(background = false) }
                model.settings.first { !it.background }
                delay(300)
                window.dispatchEvent(WindowEvent(window, WindowEvent.WINDOW_CLOSING))
                ui.join(8000)
                assertTrue(!ui.isAlive, "still running")
            }
        } finally {
            other.stop()
            dir.deleteRecursively()
        }
    }
}
