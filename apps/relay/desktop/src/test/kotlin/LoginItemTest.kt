package np.com.manjultamrakar.relay.app

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LoginItemTest {
    private val home = File.createTempFile("relay-login", "").apply { delete(); mkdirs(); deleteOnExit() }
    private val file = File(home, "Library/LaunchAgents/np.com.manjultamrakar.relay.app.plist")

    @Test
    fun writesAValidFileAndRemovesIt() {
        val item = LoginItem("/Applications/A & B/Relay.app/Contents/MacOS/Relay", home)
        item.set(true)
        if (System.getProperty("os.name").startsWith("Mac")) {
            assertEquals(0, ProcessBuilder("plutil", "-lint", file.path).start().waitFor())
            val first = ProcessBuilder("plutil", "-extract", "ProgramArguments.0", "raw", file.path).start().inputReader().readText().trim()
            assertEquals("/Applications/A & B/Relay.app/Contents/MacOS/Relay", first)
        }
        item.set(false)
        assertTrue(!file.exists())
        home.deleteRecursively()
    }

    @Test
    fun replacesTheFileFromBeforeTheRename() {
        val old = File(home, "Library/LaunchAgents/com.tamrakar.relay.app.plist").apply { parentFile.mkdirs(); writeText("old") }
        LoginItem("/Applications/Relay.app/Contents/MacOS/Relay", home).set(true)
        assertTrue(file.exists() && !old.exists())
        home.deleteRecursively()
    }

    @Test
    fun doesNothingWithoutAnInstalledApp() {
        LoginItem(null, home).set(true)
        assertTrue(!file.exists())
        home.deleteRecursively()
    }
}
