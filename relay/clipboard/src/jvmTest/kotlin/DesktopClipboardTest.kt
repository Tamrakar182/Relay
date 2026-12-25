package com.tamrakar.relay.clipboard

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.UUID
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** Uses clipboards of its own, never the one of whoever runs the tests. */
class DesktopClipboardTest {
    private val board = "relay-test-${UUID.randomUUID()}"
    private val clipboard = DesktopClipboard({ java.awt.datatransfer.Clipboard(board) }, board)

    @Test
    fun keepsTextHtmlAndImages() = runBlocking {
        assertNull(clipboard.read())
        clipboard.write(ClipContent("plain"))
        assertEquals("plain", clipboard.read()?.text)
        clipboard.write(ClipContent("rich", "<b>rich</b>"))
        assertEquals("rich", clipboard.read()?.text)
        assertEquals("<b>rich</b>", clipboard.read()?.html)
        val png = ByteArrayOutputStream().also { o -> ImageIO.write(BufferedImage(3, 2, BufferedImage.TYPE_INT_ARGB).apply { setRGB(1, 1, 0xff336699.toInt()) }, "png", o) }
        clipboard.write(ClipContent(image = png.toByteArray()))
        val back = ImageIO.read(ByteArrayInputStream(clipboard.read()!!.image))
        assertEquals(0xff336699.toInt(), back.getRGB(1, 1))
    }

    /** Adds the types one at a time, as slowly as the watcher may ever see it. */
    private fun copySlowly(vararg types: String) = ProcessBuilder(
        "/usr/bin/osascript", "-l", "JavaScript", "-e",
        """ObjC.import('AppKit'); function run(a) { const b = $.NSPasteboard.pasteboardWithName(a[0]); b.clearContents;
           for (const t of a.slice(1)) { $.NSThread.sleepForTimeInterval(0.7); b.addTypesOwner($([t]), $()); b.setStringForType('x', t); } }""",
        board, *types,
    ).start().waitFor().also { assertEquals(0, it) }

    @Test
    fun macNoticesAMarkerThatComesLast() = runBlocking(Dispatchers.Default) {
        assumeTrue(System.getProperty("os.name").startsWith("Mac"))
        clipboard.write(ClipContent("x"))
        val marked = MutableStateFlow<Boolean?>(null)
        val job = launch { clipboard.changes.collect { marked.value = clipboard.read()!!.sensitive } }
        delay(2000)
        copySlowly("public.utf8-plain-text", "org.nspasteboard.ConcealedType")
        withTimeout(10.seconds) { marked.first { it == true } }
        job.cancel()
    }

    private fun copy(type: String) = ProcessBuilder(
        "/usr/bin/osascript", "-l", "JavaScript", "-e",
        """ObjC.import('AppKit'); function run(a) { const b = $.NSPasteboard.pasteboardWithName(a[0]); b.clearContents; b.setStringForType('x', a[1]); }""",
        board, type,
    ).start().waitFor().also { assertEquals(0, it) }

    @Test
    fun macReportsChangesAndSecrets() = runBlocking(Dispatchers.Default) {
        assumeTrue(System.getProperty("os.name").startsWith("Mac"))
        clipboard.write(ClipContent("x")) // what read() returns; only the marker is under test
        copy("public.utf8-plain-text")
        val events = MutableStateFlow(0)
        val job = launch { clipboard.changes.collect { events.value++ } }
        delay(2000)
        assertEquals(0, events.value, "reported what was there before")
        withTimeout(10.seconds) {
            copy("org.nspasteboard.ConcealedType")
            events.first { it > 0 }
            assertTrue(clipboard.read()!!.sensitive)
            val n = events.value
            copy("public.utf8-plain-text")
            events.first { it > n }
            delay(500)
            assertTrue(!clipboard.read()!!.sensitive)
        }
        job.cancel()
        job.join()
        delay(300)
        val left = ProcessHandle.current().children().filter { it.info().command().orElse("").contains("osascript") }.count()
        assertEquals(0, left)
    }
}
