package np.com.manjultamrakar.relay.app

import android.Manifest
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.Process
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import np.com.manjultamrakar.relay.ConnectionState
import np.com.manjultamrakar.relay.transfer.TransferStatus
import kotlin.time.Duration.Companion.seconds

class RelayService : Service() {
    private val scope: CoroutineScope = MainScope()
    private val model get() = (application as RelayApplication).model
    private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {
        if (intent?.action == QUIT) {
            quit()
            return START_NOT_STICKY
        }
        try {
            ServiceCompat.startForeground(this, ONGOING, status(), if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0)
        } catch (_: IllegalStateException) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!running) {
            running = true
            scope.launch {
                combine(model.devices, model.transfers) { _, _ -> }.collectLatest {
                    do {
                        getSystemService(NotificationManager::class.java).notify(ONGOING, status())
                        delay(1.seconds)
                    } while (active() != null)
                }
            }
        }
        return START_STICKY
    }

    private fun active() = model.transfers.value.lastOrNull { it.status.value.phase == TransferStatus.Phase.Active }

    private fun status(): Notification {
        val connected = model.devices.value.filter { it.state == ConnectionState.Connected }
        val t = active()
        val title = when {
            t != null -> (if (t.outgoing) "Sending to " else "Receiving from ") + t.device
            connected.isEmpty() -> "Ready"
            else -> "Connected to ${connected.joinToString { it.name }}"
        }
        return NotificationCompat.Builder(this, CHANNEL_RUNNING)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(title)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .setOngoing(true).setSilent(true).setShowWhen(false)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .apply {
                if (t != null) t.status.value.let { if (it.bytesTotal > 0) setProgress(100, (it.bytesDone * 100 / it.bytesTotal).toInt(), false) }
                if (connected.isNotEmpty()) addAction(0, "Send clipboard", PendingIntent.getActivity(context(), 1, Intent(context(), SendClipboardActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE))
                addAction(0, "Quit", PendingIntent.getService(context(), 2, Intent(context(), RelayService::class.java).setAction(QUIT), PendingIntent.FLAG_IMMUTABLE))
            }
            .build()
    }

    private fun context(): Context = this

    private fun quit() {
        for (t in getSystemService(ActivityManager::class.java).appTasks) t.finishAndRemoveTask()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
        CoroutineScope(Dispatchers.Default).launch {
            withTimeoutOrNull(3.seconds) { model.stop() }
            Process.killProcess(Process.myPid())
        }
    }

    override fun onDestroy() = scope.cancel()

    companion object {
        private const val QUIT = "quit"
        private const val ONGOING = 1
        private const val CHANNEL_RUNNING = "running"
        private const val CHANNEL_RECEIVED = "received"
        private const val CHANNEL_REQUESTS = "requests"
        private const val REQUEST = 2
        private var next = 100

        fun createChannels(c: Context) {
            val m = c.getSystemService(NotificationManager::class.java)
            m.createNotificationChannel(NotificationChannel(CHANNEL_RUNNING, "Running in the background", NotificationManager.IMPORTANCE_LOW))
            m.createNotificationChannel(NotificationChannel(CHANNEL_RECEIVED, "Received files", NotificationManager.IMPORTANCE_DEFAULT))
            m.createNotificationChannel(NotificationChannel(CHANNEL_REQUESTS, "Requests from other devices", NotificationManager.IMPORTANCE_HIGH))
        }

        fun quit(c: Context) {
            c.startService(Intent(c, RelayService::class.java).setAction(QUIT))
        }

        private fun mayNotify(c: Context) = Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

        fun ask(c: Context, questions: List<AppModel.Question>) {
            val m = c.getSystemService(NotificationManager::class.java)
            val q = questions.firstOrNull() ?: return m.cancel(REQUEST)
            if (!mayNotify(c)) return
            m.notify(
                REQUEST,
                NotificationCompat.Builder(c, CHANNEL_REQUESTS).setSmallIcon(R.drawable.ic_notify)
                    .setContentTitle(summary(q.ask)).setContentText("Tap to answer").setPriority(NotificationCompat.PRIORITY_HIGH).setAutoCancel(true)
                    .setContentIntent(PendingIntent.getActivity(c, REQUEST, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)).build(),
            )
        }

        fun announce(c: Context, r: Received, open: Intent) {
            if (!mayNotify(c)) return
            val id = next++
            c.getSystemService(NotificationManager::class.java).notify(
                id,
                NotificationCompat.Builder(c, CHANNEL_RECEIVED).setSmallIcon(R.drawable.ic_notify)
                    .setContentTitle(r.what).setContentText("From ${r.from}").setAutoCancel(true)
                    .setContentIntent(PendingIntent.getActivity(c, id, open, PendingIntent.FLAG_IMMUTABLE)).build(),
            )
        }
    }
}
