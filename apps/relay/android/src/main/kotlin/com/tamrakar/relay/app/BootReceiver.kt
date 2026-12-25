package com.tamrakar.relay.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.tamrakar.relay.AndroidStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Starts Relay with the phone, if the person asked for that. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val app = context.applicationContext
        val pending = goAsync()
        MainScope().launch {
            try {
                val s = withContext(Dispatchers.IO) { AppModel.savedSettings(AndroidStore(app)) }
                if (s.autostart && s.background) ContextCompat.startForegroundService(app, Intent(app, RelayService::class.java))
            } finally {
                pending.finish()
            }
        }
    }
}
