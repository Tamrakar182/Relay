package com.tamrakar.relay.clipboard

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.awt.Image
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import javax.imageio.ImageIO
import java.awt.datatransfer.Clipboard as AwtClipboard
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * The desktop's clipboard. [changes] works on macOS only. Elsewhere this can't
 * see whether a password manager marked something as secret, so nothing is
 * captured by itself, and applications can offer an explicit action instead.
 */
public class DesktopClipboard internal constructor(clipboard: () -> AwtClipboard, private val pasteboard: String?) : SystemClipboard {
    public constructor() : this({ Toolkit.getDefaultToolkit().systemClipboard }, null)

    private val awt by lazy(clipboard)

    override val reportedWithin: Duration get() = 1000.milliseconds // the watcher looks every 400

    @Volatile
    private var secret = false

    override val changes: Flow<Unit> = channelFlow {
        if (!System.getProperty("os.name").startsWith("Mac")) return@channelFlow
        while (isActive) {
            // Java offers neither the change count nor the marker for secrets.
            val p = ProcessBuilder("/usr/bin/osascript", "-l", "JavaScript", "-e", WATCHER, ProcessHandle.current().pid().toString(), pasteboard ?: "")
                .redirectError(ProcessBuilder.Redirect.DISCARD).start()
            val stop = launch {
                try {
                    kotlinx.coroutines.awaitCancellation()
                } finally {
                    p.destroy() // also ends the blocked read
                }
            }
            val lines = p.inputStream.bufferedReader()
            withContext(Dispatchers.IO) {
                while (true) {
                    val line = runCatching { runInterruptible { lines.readLine() } }.getOrNull() ?: break
                    secret = line == "secret"
                    send(Unit)
                }
            }
            stop.cancel()
            delay(5_000) // it ended unexpectedly
        }
    }.conflate()

    override suspend fun read(): ClipContent? = withContext(Dispatchers.IO) {
        val t = busy { awt.getContents(null) } ?: return@withContext null
        val text = t.get(DataFlavor.stringFlavor) as? String
        val html = t.get(DataFlavor.allHtmlFlavor) as? String
        // Text often comes with a picture of itself.
        val image = if (text == null) (t.get(DataFlavor.imageFlavor) as? Image)?.png() else null
        if (text.isNullOrEmpty() && image == null) null else ClipContent(text, html, image, sensitive = secret)
    }

    override suspend fun write(content: ClipContent): Unit = withContext(Dispatchers.IO) {
        val image = content.image?.let { ImageIO.read(ByteArrayInputStream(it)) ?: throw IOException("unsupported image") }
        val flavors = buildMap<DataFlavor, Any> {
            content.html?.let { put(DataFlavor.allHtmlFlavor, it) }
            (content.text ?: content.html)?.let { put(DataFlavor.stringFlavor, it) }
            image?.let { put(DataFlavor.imageFlavor, it) }
        }
        val simple = if (flavors.keys == setOf(DataFlavor.stringFlavor)) StringSelection(content.text) else Contents(flavors)
        busy { awt.setContents(simple, null) }
    }

    private class Contents(private val all: Map<DataFlavor, Any>) : Transferable {
        override fun getTransferDataFlavors() = all.keys.toTypedArray()
        override fun isDataFlavorSupported(f: DataFlavor) = f in all
        override fun getTransferData(f: DataFlavor) = all[f] ?: throw UnsupportedFlavorException(f)
    }

    private fun Transferable.get(f: DataFlavor): Any? = try {
        if (isDataFlavorSupported(f)) getTransferData(f) else null
    } catch (_: IOException) {
        null
    } catch (_: UnsupportedFlavorException) {
        null // changed just now
    }

    /** Another application may hold the clipboard for a moment. */
    private suspend fun <T> busy(block: () -> T): T {
        repeat(5) {
            try {
                return block()
            } catch (_: IllegalStateException) {
                delay(50)
            }
        }
        return block()
    }

    private fun Image.png(): ByteArray? {
        val w = getWidth(null)
        val h = getHeight(null)
        if (w <= 0 || h <= 0) return null
        val b = this as? BufferedImage ?: BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB).also { o ->
            o.createGraphics().apply { drawImage(this@png, 0, 0, null); dispose() }
        }
        return ByteArrayOutputStream().also { ImageIO.write(b, "png", it) }.toByteArray()
    }

    private companion object {
        // Prints a line per change, never the contents. Ends with its parent.
        // Applications clear the pasteboard, then add to it, and only clearing
        // counts as a change. So an empty one isn't reported yet, and the types
        // are looked at again each time in case the marker came last.
        // The types are a convention among password managers: nspasteboard.org.
        val WATCHER = """
            ObjC.import('AppKit'); ObjC.import('signal');
            function run(args) {
              const board = args[1] ? $.NSPasteboard.pasteboardWithName(args[1]) : $.NSPasteboard.generalPasteboard;
              const out = $.NSFileHandle.fileHandleWithStandardOutput;
              const secret = ['org.nspasteboard.ConcealedType', 'org.nspasteboard.TransientType', 'com.agilebits.onepassword'];
              const look = () => {
                const types = ObjC.deepUnwrap(board.types) || [];
                if (types.length === 0) return null;
                return board.changeCount + (types.some(t => secret.includes(t)) ? ' secret' : ' plain');
              };
              let last = look();
              while ($.kill(parseInt(args[0]), 0) === 0) {
                $.NSThread.sleepForTimeInterval(0.4);
                const now = look();
                if (now === null || now === last) continue;
                last = now;
                out.writeData($(now.split(' ')[1] + '\n').dataUsingEncoding($.NSUTF8StringEncoding));
              }
            }
        """.trimIndent()
    }
}
