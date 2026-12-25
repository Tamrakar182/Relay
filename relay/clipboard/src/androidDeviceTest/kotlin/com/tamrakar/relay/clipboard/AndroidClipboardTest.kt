package com.tamrakar.relay.clipboard

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.PersistableBundle
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class BlankActivity : Activity()

/** Replaces what's on the device's clipboard, so it runs on emulators only. */
class AndroidClipboardTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun readsWritesAndReportsWhileFocused() = runBlocking(Dispatchers.Default) {
        assumeTrue("not an emulator", android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
        val context = instrumentation.targetContext
        val activity = instrumentation.startActivitySync(
            Intent(context, BlankActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        val clipboard = AndroidClipboard(context)
        val events = MutableStateFlow(0)
        val job = launch { clipboard.changes.collect { events.value++ } }
        try {
            withTimeout(20.seconds) {
                while (!activity.hasWindowFocus()) delay(20)
                delay(300)
                clipboard.write(ClipContent("plain"))
                events.first { it > 0 }
                assertEquals("plain", clipboard.read()?.text)
                clipboard.write(ClipContent("rich", "<b>rich</b>"))
                assertEquals("<b>rich</b>", clipboard.read()?.html)
                assertFailsWith<IOException> { clipboard.write(ClipContent(image = byteArrayOf(1))) }

                val secret = ClipData.newPlainText("", "secret").apply {
                    description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                }
                instrumentation.runOnMainSync { context.getSystemService(ClipboardManager::class.java).setPrimaryClip(secret) }
                assertTrue(assertNotNull(clipboard.read()).sensitive)
            }
        } finally {
            job.cancel()
            activity.finish()
        }
    }
}
