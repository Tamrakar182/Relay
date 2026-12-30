package np.com.manjultamrakar.relay.app

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.webkit.MimeTypeMap
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.foundation.layout.Column
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import androidx.core.view.WindowCompat
import np.com.manjultamrakar.relay.AndroidStore
import np.com.manjultamrakar.relay.DeviceId
import np.com.manjultamrakar.relay.RelayConfig
import np.com.manjultamrakar.relay.app.ui.App
import np.com.manjultamrakar.relay.app.ui.RelayTheme
import np.com.manjultamrakar.relay.app.ui.Shell
import np.com.manjultamrakar.relay.clipboard.AndroidClipboard
import np.com.manjultamrakar.relay.direct.direct
import np.com.manjultamrakar.relay.transfer.FolderDestination
import np.com.manjultamrakar.relay.transfer.SharedStorage
import np.com.manjultamrakar.relay.transfer.asSource
import np.com.manjultamrakar.relay.transfer.asSources
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File

private class AndroidPlatform(private val context: Context) : AppPlatform {
    override val clipboard = AndroidClipboard(context) { c ->
        val dir = File(context.cacheDir, "clips").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val f = File(dir, "clip.${c.imageType.substringAfter('/').filter { it.isLetterOrDigit() }}").apply { writeBytes(c.image!!) }
        address(f)
    }
    override val clipboardLimit = "Android shows Relay what you copy only while Relay is on screen."
    override val destination = if (Build.VERSION.SDK_INT >= 29) SharedStorage(context) else FolderDestination(File(context.getExternalFilesDir(null) ?: context.filesDir, "received"))

    override val shelf = FolderShelf(File(context.noBackupFilesDir, "shelf"))

    private val store = AndroidStore(context)
    private val embedded = EmbeddedTailnet()
    override val tailnet get() = embedded.status

    override fun configure(builder: RelayConfig.Builder) {
        builder.store = store
        val settings = runBlocking { AppModel.savedSettings(store) }
        val name = builder.applyName(settings)
        builder.direct(context) { lan(); tailcat(); embedded.joinIfWanted(this, settings, name) }
    }

    override fun open(location: String) = context.startActivity(viewer(location))

    fun viewer(location: String): Intent {
        if (location.startsWith("content:")) {
            val uri = Uri.parse(location)
            val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, context.contentResolver.getType(uri)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            return Intent.createChooser(view, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val f = File(location)
        val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "*/*"
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(address(f), type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return Intent.createChooser(view, f.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private fun address(f: File): Uri = FileProvider.getUriForFile(context, "${context.packageName}.files", f)
}

class RelayApplication : Application() {
    private val platform by lazy { AndroidPlatform(this) }
    private val scope = MainScope()
    private var open = 0
    val model by lazy {
        AppModel(platform).also { m ->
            m.start()
            scope.launch { m.received.collect { if (open == 0) RelayService.announce(this@RelayApplication, it, platform.viewer(it.location)) } }
        }
    }

    override fun onCreate() {
        super.onCreate()
        RelayService.createChannels(this)
    }

    fun shown(on: Boolean) {
        open += if (on) 1 else -1
    }
}

class MainActivity : ComponentActivity() {
    private var shared by mutableStateOf<Intent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) take(intent)
        val model = (application as RelayApplication).model
        setContent {
            val s by model.settings.collectAsState()
            var target by rememberSaveable { mutableStateOf<String?>(null) }
            val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
                val to = target
                val read = suspend { uris.map { it.asSource(applicationContext) } }
                if (uris.isNotEmpty()) if (to == null) model.shelveFiles(read) else model.send(DeviceId(to), read)
            }
            val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
                val to = target
                if (to != null && uri != null) model.send(DeviceId(to)) { uri.asSources(applicationContext) }
            }
            Background(model)
            val shell = remember {
                Shell(
                    pickFiles = { target = it?.value; pick.launch(arrayOf("*/*")) },
                    pickFolder = { target = it.value; pickFolder.launch(null) },
                    scanner = { m, found -> CameraScanner(m, found) },
                    systemColors = Build.VERSION.SDK_INT >= 31,
                    back = { on, action -> BackHandler(on, action) },
                    background = "Receives files and clips while the app is closed. Android shows a notification for as long as it runs.",
                    autostart = "Starts after the phone restarts. Needs running in the background.",
                    quit = { RelayService.quit(applicationContext) },
                )
            }
            RelayTheme(s, if (Build.VERSION.SDK_INT >= 31) ({ systemColors(it) }) else null) {
                BarIcons()
                App(model, shell)
                shared?.let { Share(model, it) { shared = null } }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        (application as RelayApplication).shown(true)
    }

    override fun onPause() {
        (application as RelayApplication).shown(false)
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    private fun take(i: Intent) {
        if (i.action in setOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE, Intent.ACTION_VIEW)) shared = i
    }
}

@Composable
private fun systemColors(dark: Boolean): ColorScheme {
    val c = LocalContext.current
    return if (dark) dynamicDarkColorScheme(c) else dynamicLightColorScheme(c)
}

@Composable
private fun BarIcons() {
    val view = LocalView.current
    val light = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    SideEffect {
        val window = (view.context as? Activity)?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = light
            isAppearanceLightNavigationBars = light
        }
    }
}

@Composable
private fun Background(model: AppModel) {
    val context = LocalContext.current
    val ready by model.ready.collectAsState()
    val on = model.settings.collectAsState().value.background
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(ready, on) {
        if (!ready) return@LaunchedEffect
        val service = Intent(context, RelayService::class.java)
        if (!on) context.stopService(service) else {
            ContextCompat.startForegroundService(context, service)
            if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                ask.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Share(model: AppModel, i: Intent, close: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val ready by model.ready.collectAsState()
    if (!ready) return
    if (i.action == Intent.ACTION_VIEW) {
        AlertDialog(
            close, { Button({ close(); model.accept(i.dataString.orEmpty()) }, ButtonDefaults.shapes()) { Text("Pair") } },
            dismissButton = { TextButton(close, ButtonDefaults.shapes()) { Text("Cancel") } },
            title = { Text("Pair with this device?") },
            text = { Text("Only continue if you just scanned an invitation from your own device.") },
        )
        return
    }
    val files = IntentCompat.getParcelableArrayListExtra(i, Intent.EXTRA_STREAM, Uri::class.java)
        ?: listOfNotNull(IntentCompat.getParcelableExtra(i, Intent.EXTRA_STREAM, Uri::class.java))
    val text = i.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
    val devices by model.devices.collectAsState()
    AlertDialog(
        close, { TextButton(close, ButtonDefaults.shapes()) { Text("Cancel") } },
        title = { Text(if (files.isEmpty()) "Send text to" else "Send ${files.size} file(s) to") },
        text = {
            Column {
                val safe = files.filter { it.scheme == "content" && it.authority != "${context.packageName}.files" }
                TextButton({
                    close()
                    if (files.isNotEmpty()) model.shelveFiles { safe.map { it.asSource(context) } } else if (text != null) model.shelveText(text)
                }, ButtonDefaults.shapes()) { Text("The shelf") }
                for (d in devices) TextButton({
                    close()
                    if (files.isNotEmpty()) model.send(d.id) { safe.map { it.asSource(context) } } else if (text != null) model.sendText(d.id, text)
                }, ButtonDefaults.shapes()) { Text(d.name) }
            }
        },
    )
}
