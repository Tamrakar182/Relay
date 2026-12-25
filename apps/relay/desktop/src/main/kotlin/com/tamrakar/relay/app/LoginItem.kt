package com.tamrakar.relay.app

import java.io.File

/** Starts the installed Mac app at login, through the person's own LaunchAgents folder. */
internal class LoginItem(private val app: String?, home: File) {
    private val file = File(home, "Library/LaunchAgents/com.tamrakar.relay.app.plist")

    /** False when run from Gradle or an IDE: there is no app to start. */
    val available: Boolean get() = app != null

    /** Takes effect at the next login. */
    fun set(on: Boolean) {
        if (app == null) return
        if (!on) {
            file.delete()
            return
        }
        // Written again if the app has moved.
        val text = plist(app)
        if (file.isFile && file.readText() == text) return
        file.parentFile.mkdirs()
        file.writeText(text)
    }

    private fun plist(app: String) = """
        <?xml version="1.0" encoding="UTF-8"?>
        <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
        <plist version="1.0"><dict>
            <key>Label</key><string>com.tamrakar.relay.app</string>
            <key>ProgramArguments</key><array><string>${app.replace("&", "&amp;").replace("<", "&lt;")}</string><string>$HIDDEN</string></array>
            <key>RunAtLoad</key><true/>
            <key>ProcessType</key><string>Interactive</string>
        </dict></plist>
    """.trimIndent() + "\n"

    companion object {
        const val HIDDEN = "--hidden"
        private val here = LoginItem(
            System.getProperty("jpackage.app-path")?.takeIf { System.getProperty("os.name").startsWith("Mac") },
            File(System.getProperty("user.home")),
        )
        val available get() = here.available
        fun set(on: Boolean) = here.set(on)
    }
}
