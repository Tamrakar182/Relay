package com.tamrakar.relay.app

/** Presses buttons and reads the screen on the Android device named by RELAY_APP_DEVICE, an adb serial. */
abstract class PhoneTest {
    protected val serial: String? = System.getenv("RELAY_APP_DEVICE")
    private val adb = (System.getenv("ANDROID_HOME") ?: "${System.getProperty("user.home")}/Library/Android/sdk") + "/platform-tools/adb"

    protected fun adb(vararg args: String): String {
        val p = ProcessBuilder(listOf(adb, "-s", serial) + args).redirectErrorStream(true).start()
        return p.inputStream.bufferedReader().readText().also { p.waitFor() }
    }

    @Synchronized // uiautomator runs once at a time
    protected fun find(text: String): Pair<Int, Int>? {
        adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
        val node = adb("shell", "cat", "/sdcard/ui.xml").split('>').lastOrNull { "text=\"$text\"" in it } ?: return null
        val (a, b, c, d) = Regex("bounds=\"\\[(\\d+),(\\d+)]\\[(\\d+),(\\d+)]").find(node)!!.destructured
        return (a.toInt() + c.toInt()) / 2 to (b.toInt() + d.toInt()) / 2
    }

    protected fun waitFor(text: String): Pair<Int, Int> {
        repeat(20) { find(text)?.let { return it }; Thread.sleep(300) }
        error("no \"$text\" on screen")
    }

    protected fun tap(text: String) = waitFor(text).let { (x, y) -> adb("shell", "input", "tap", "$x", "$y") }
}
