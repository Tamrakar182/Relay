package com.tamrakar.relay.app

import android.app.Activity
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

/**
 * Sends the clipboard from the notification or Quick Settings. Android lets an app read it only
 * while one of its windows has focus, so this opens an invisible one.
 */
class SendClipboardActivity : Activity() {
    private val scope = MainScope()
    private var started = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        // Nothing to touch here, so what's behind stays usable.
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        if (!hasFocus || started) return
        started = true
        scope.launch {
            val text = withTimeoutOrNull(20.seconds) { (application as RelayApplication).model.shareClipboard(wait = 8.seconds) } ?: "Couldn't send the clipboard"
            Toast.makeText(applicationContext, text, Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
