package np.com.manjultamrakar.relay.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.WideNavigationRail
import androidx.compose.material3.WideNavigationRailDefaults
import androidx.compose.material3.WideNavigationRailItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import np.com.manjultamrakar.relay.app.AppModel
import np.com.manjultamrakar.relay.app.Ask
import np.com.manjultamrakar.relay.app.summary

enum class Tab(val icon: Icon) {
    Send(Icon.Send), Receive(Icon.Receive), Clipboard(Icon.Clipboard), Settings(
        Icon.Settings
    )
}

private enum class Page { Pair, Licenses, Connection, Transfer, History, Topic, Welcome }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun App(model: AppModel, shell: Shell, start: Tab = Tab.Send) {
    var tab by rememberSaveable { mutableStateOf(start) }
    var page by rememberSaveable { mutableStateOf<Page?>(null) }
    var under by rememberSaveable { mutableStateOf<Page?>(null) }
    var about by rememberSaveable { mutableStateOf("") }
    var sentFirst by rememberSaveable { mutableStateOf(true) }
    val devices by model.devices.collectAsState()
    val welcome by model.welcome.collectAsState()
    LaunchedEffect(welcome, devices.isEmpty()) { if (devices.isNotEmpty()) model.endWelcome() }
    val selected by model.selected.collectAsState()
    var seen by rememberSaveable { mutableStateOf(0) }
    LaunchedEffect(selected) {
        if (selected != seen && selected > 0) {
            model.endWelcome()
            tab = Tab.Send
            page = null
            under = null
        }
        seen = selected
    }
    val snacks = remember { SnackbarHostState() }
    LaunchedEffect(model) { model.messages.collect { snacks.showSnackbar(it) } }
    LaunchedEffect(model) {
        model.received.collect { r ->
            launch {
                if (snacks.showSnackbar(
                        "Received ${r.what}", "Open", duration = SnackbarDuration.Long
                    ) == SnackbarResult.ActionPerformed
                ) model.open(r.location)
            }
        }
    }
    val joining by model.joining.collectAsState()
    val questions by model.questions.collectAsState()
    fun pairQuestion() = questions.firstOrNull { it.ask is Ask.Pair }
    fun isPairing() = page == Page.Pair || joining != null || pairQuestion() != null
    val pairing = isPairing()
    val shown = if (pairing) Page.Pair else page ?: if (welcome) Page.Welcome else null
    val latest by rememberUpdatedState(shown)
    val tabs = rememberSaveableStateHolder()
    fun close() {
        if (pairing) model.stopPairing()
        if (page == Page.History) tabs.removeState(Page.History)
        page = under
        under = null
    }

    fun closeFrom(from: Page) {
        if (latest == from) close()
    }

    fun showTransfer(id: String) {
        about = id
        under = page
        page = Page.Transfer
    }

    fun showHistory(sent: Boolean) {
        sentFirst = sent
        page = Page.History
    }

    val colors = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    Surface(
        Modifier.fillMaxSize()
            .takesFiles(shell, RoundedCornerShape(12.dp), colors.primary) { files ->
                model.select(files)
            },
        color = colors.surfaceContainer,
    ) {
        BoxWithConstraints(Modifier.safeDrawingPadding()) {
            val wide = maxWidth > 640.dp
            val twoPanes = maxWidth > 840.dp
            shell.back(shown != null && shown != Page.Welcome, ::close)
            AnimatedContent(shown, Modifier.fillMaxSize(), { pageMotion(motion) }) { on ->
                when (on) {
                    Page.Welcome -> WelcomeScreen(model, shell)
                    Page.Pair -> PairScreen(
                        model, shell, joining, pairQuestion(), ::isPairing
                    ) { closeFrom(Page.Pair) }

                    Page.Licenses -> LicensesScreen(shell) { closeFrom(Page.Licenses) }
                    Page.Connection -> ConnectionScreen(
                        model, about, shell
                    ) { closeFrom(Page.Connection) }

                    Page.Transfer -> TransferScreen(
                        model, about, shell
                    ) { closeFrom(Page.Transfer) }

                    Page.Topic -> TopicScreen(
                        model, Topic.valueOf(about), shell
                    ) { closeFrom(Page.Topic) }

                    Page.History -> tabs.SaveableStateProvider(Page.History) {
                        HistoryScreen(
                            model, sentFirst, shell, ::showTransfer
                        ) { closeFrom(Page.History) }
                    }

                    null -> Row {
                        if (wide) WideNavigationRail(
                            colors = WideNavigationRailDefaults.colors(containerColor = colors.surfaceContainer),
                            header = { Spacer(Modifier.height(shell.titleBar)) },
                        ) {
                            for (t in Tab.entries) WideNavigationRailItem(
                                tab == t,
                                { tab = t },
                                { TabIcon(t, tab == t) },
                                { Text(t.name) },
                                railExpanded = false
                            )
                        }
                        Column(
                            Modifier.weight(1f).padding(top = if (wide) 0.dp else shell.titleBar)
                        ) {
                            Box(
                                Modifier.weight(1f).fillMaxWidth(),
                                contentAlignment = Alignment.TopCenter
                            ) {
                                val m =
                                    Modifier.widthIn(max = if (twoPanes && tab == Tab.Send) 1200.dp else 720.dp)
                                        .fillMaxSize()
                                AnimatedContent(tab, m, { tabMotion(motion) }) { t ->
                                    tabs.SaveableStateProvider(t) {
                                        when (t) {
                                            Tab.Send -> SendScreen(
                                                model,
                                                shell,
                                                twoPanes,
                                                { page = Page.Pair },
                                                { about = it.id.value; page = Page.Connection },
                                                ::showTransfer,
                                                { showHistory(true) },
                                                Modifier.fillMaxSize()
                                            )

                                            Tab.Receive -> ReceiveScreen(
                                                model,
                                                shell,
                                                ::showTransfer,
                                                { showHistory(false) },
                                                Modifier.fillMaxSize()
                                            )

                                            Tab.Clipboard -> ClipboardScreen(
                                                model, shell, Modifier.fillMaxSize()
                                            )

                                            Tab.Settings -> SettingsScreen(
                                                model,
                                                shell,
                                                { about = it.name; page = Page.Topic },
                                                { page = Page.Licenses },
                                                Modifier.fillMaxSize()
                                            )
                                        }
                                    }
                                }
                            }
                            if (!wide) ShortNavigationBar(containerColor = colors.surfaceContainer) {
                                for (t in Tab.entries) ShortNavigationBarItem(
                                    tab == t,
                                    { tab = t },
                                    { TabIcon(t, tab == t) },
                                    { Text(t.name) })
                            }
                        }
                    }
                }
            }
            SnackbarHost(
                snacks,
                Modifier.widthIn(max = 480.dp).align(Alignment.BottomCenter)
                    .padding(bottom = if (wide || shown != null) 0.dp else 80.dp)
            )
        }
    }
    Question(model)
}

@Composable
private fun TabIcon(tab: Tab, on: Boolean) =
    Icon(if (on) tab.icon.filled else tab.icon.vector, null)

private val Page?.depth
    get() = when (this) {
        Page.Welcome -> -1
        null -> 0
        Page.Transfer, Page.Connection -> 2
        else -> 1
    }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private fun AnimatedContentTransitionScope<Page?>.pageMotion(motion: MotionScheme): ContentTransform {
    val deeper = targetState.depth >= initialState.depth
    val towards = if (deeper) 1 else -1
    return ContentTransform(
        slideInHorizontally(motion.fastSpatialSpec()) { towards * it / 10 } + fadeIn(motion.fastEffectsSpec()),
        slideOutHorizontally(motion.fastSpatialSpec()) { -towards * it / 16 } + fadeOut(motion.fastEffectsSpec()),
        targetContentZIndex = if (deeper) 1f else 0f,
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private fun AnimatedContentTransitionScope<Tab>.tabMotion(motion: MotionScheme): ContentTransform {
    val towards = if (targetState > initialState) 1 else -1
    return (slideInHorizontally(motion.fastSpatialSpec()) { towards * it / 20 } + fadeIn(motion.fastEffectsSpec())) togetherWith fadeOut(
        motion.fastEffectsSpec()
    )
}

@Composable
private fun Question(model: AppModel) {
    val q = model.questions.collectAsState().value.firstOrNull { it.ask !is Ask.Pair } ?: return
    key(q) {
        when (val a = q.ask) {
            is Ask.Files -> Files(model, q, a)
            is Ask.Text -> Message(model, q, a)
            is Ask.Pin -> Pin(model, q, a)
            is Ask.Pair -> Unit
        }
    }
}

@Composable
private fun Sender(favorite: Boolean) {
    if (!favorite) Detail("Not one of your favorites. Anyone nearby can choose this name.")
}

@Composable
private fun Files(model: AppModel, q: AppModel.Question, a: Ask.Files) = AlertDialog(
    onDismissRequest = {},
    title = { Text(summary(a)) },
    text = {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (a.files.size > 1) Detail("${size(a.files.sumOf { it.size })} in total")
            for (f in a.files.take(5)) Row(
                Modifier.padding(vertical = 4.dp),
                Arrangement.spacedBy(12.dp),
                Alignment.CenterVertically
            ) {
                Icon(iconFor(f.path).vector, null)
                Text(
                    f.path,
                    Modifier.weight(1f),
                    MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.MiddleEllipsis
                )
                Detail(size(f.size))
            }
            if (a.files.size > 5) Detail("and ${a.files.size - 5} more")
            a.code?.let { Text("Code $it. The other device shows the same one.") }
            Sender(a.favorite)
        }
    },
    confirmButton = { MainButton({ model.answer(q, true) }) { Text("Accept") } },
    dismissButton = { QuietButton({ model.answer(q, false) }) { Text("Decline") } },
)

@Composable
private fun Message(model: AppModel, q: AppModel.Question, a: Ask.Text) = AlertDialog(
    onDismissRequest = {},
    title = { Text(summary(a)) },
    text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SelectionContainer(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())
            ) { Text(a.text, style = MaterialTheme.typography.bodyLarge) }
            Sender(a.favorite)
        }
    },
    confirmButton = { MainButton({ model.copy(q, a.text) }) { Text("Copy") } },
    dismissButton = { QuietButton({ model.close(q) }) { Text("Close") } },
)

@Composable
private fun Pin(model: AppModel, q: AppModel.Question, a: Ask.Pin) {
    var typed by remember { mutableStateOf("") }
    AlertDialog(
        { model.answer(q, false) },
        {
            MainButton(
                { model.answer(q, typed.trim()) }, enabled = typed.isNotBlank()
            ) { Text("Send") }
        },
        dismissButton = { QuietButton({ model.answer(q, false) }) { Text("Cancel") } },
        title = { Text(summary(a)) },
        text = {
            OutlinedTextField(
                typed,
                { typed = it.take(50) },
                Modifier.fillMaxWidth(),
                label = { Text("PIN") },
                singleLine = true,
                shape = CircleShape,
                isError = a.wrong,
                supportingText = { Text(if (a.wrong) "That PIN was wrong." else "It's set on the other device.") },
            )
        },
    )
}

@Composable
internal fun Nothing(icon: Icon, title: String, text: String) {
    Column(
        Modifier.fillMaxWidth().padding(32.dp, 56.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Badge(icon, true, Modifier.padding(bottom = 4.dp), 72.dp, tonal = true)
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(
            text,
            Modifier.widthIn(max = 360.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

internal fun size(bytes: Long): String {
    if (bytes < 1000) return "$bytes B"
    var v = bytes / 1000.0
    for (u in listOf("kB", "MB", "GB")) {
        if (v < 999.5 || u == "GB") return (if (v < 10) "${(v * 10).toLong() / 10.0}" else "${v.toLong()}") + " $u"
        v /= 1000
    }
    error("unreachable")
}
