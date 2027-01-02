package np.com.manjultamrakar.relay.app

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.window.ComposeUIViewController
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import np.com.manjultamrakar.relay.app.ui.App
import np.com.manjultamrakar.relay.app.ui.PairLink
import np.com.manjultamrakar.relay.app.ui.RelayTheme
import np.com.manjultamrakar.relay.app.ui.Shell
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSURL
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.UIKit.UIBackgroundTaskInvalid
import platform.UIKit.UIUserInterfaceStyle
import platform.UIKit.UIViewController
import kotlin.time.Duration.Companion.milliseconds

private val platform by lazy { IosPlatform() }
private val model by lazy { AppModel(platform).also { it.start(); Lifecycle.follow() } }
private var link by mutableStateOf<String?>(null)

private object Lifecycle {
    private val scope = MainScope()
    private var leaving: Job? = null
    private var task = UIBackgroundTaskInvalid

    fun follow() {
        Pickers.cleanUp()
        val center = NSNotificationCenter.defaultCenter
        center.addObserverForName(UIApplicationDidEnterBackgroundNotification, null, null) { leave() }
        center.addObserverForName(UIApplicationWillEnterForegroundNotification, null, null) { comeBack() }
        scope.launch {
            model.transfers.collectLatest { all ->
                UIApplication.sharedApplication.idleTimerDisabled = true
                for (t in all) t.status.first { it.phase.isFinal }
                UIApplication.sharedApplication.idleTimerDisabled = false
            }
        }
    }

    private fun leave() {
        task = UIApplication.sharedApplication.beginBackgroundTaskWithExpirationHandler {
            platform.awake.value = false
            leaving?.cancel()
            finish()
        }
        leaving = scope.launch {
            for (t in model.transfers.value) t.status.first { it.phase.isFinal }
            platform.awake.value = false
            delay(500.milliseconds)
            finish()
        }
    }

    private fun finish() {
        if (task != UIBackgroundTaskInvalid) UIApplication.sharedApplication.endBackgroundTask(task)
        task = UIBackgroundTaskInvalid
    }

    private fun comeBack() {
        leaving?.cancel()
        finish()
        platform.awake.value = true
    }
}

fun opened(url: NSURL) {
    if (url.scheme == "relay") link = url.absoluteString
    else if (url.isFileURL()) {
        url.startAccessingSecurityScopedResource()
        model.select { url.asLocalSources() }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
fun MainViewController(): UIViewController {
    lateinit var controller: UIViewController
    controller = ComposeUIViewController {
        val s by model.settings.collectAsState()
        val shell = remember {
            Shell(
                pickFiles = { target -> Pickers.files { model.picked(target, it) } },
                pickFolder = { target -> Pickers.folder { model.picked(target, it) } },
                pickPhotos = { target -> Pickers.photos { model.picked(target, it) } },
                scanner = { modifier, found -> CameraScanner(modifier, found) },
                back = { on, action -> BackHandler(on, action) },
            )
        }
        LaunchedEffect(s.theme) {
            controller.view.window?.overrideUserInterfaceStyle = when (s.theme) {
                Theme.System -> UIUserInterfaceStyle.UIUserInterfaceStyleUnspecified
                Theme.Light -> UIUserInterfaceStyle.UIUserInterfaceStyleLight
                Theme.Dark, Theme.Black -> UIUserInterfaceStyle.UIUserInterfaceStyleDark
            }
        }
        RelayTheme(s) {
            App(model, shell)
            link?.let { PairLink(model, it) { link = null } }
        }
    }
    return controller
}
