package com.tamrakar.relay.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tamrakar.relay.DeviceId
import com.tamrakar.relay.app.AppModel
import com.tamrakar.relay.app.Ask
import com.tamrakar.relay.transfer.FileSource
import kotlinx.coroutines.launch

enum class Tab(val icon: Icon) { Devices(Icon.Devices), Transfers(Icon.Transfers), Clipboard(Icon.Clipboard), Shelf(Icon.Shelf), Settings(Icon.Settings) }

private enum class Page { Pair, Licenses, Connection }

@Composable
fun App(model: AppModel, shell: Shell, start: Tab = Tab.Devices) {
    var tab by rememberSaveable { mutableStateOf(start) }
    var page by rememberSaveable { mutableStateOf<Page?>(null) }
    var about by rememberSaveable { mutableStateOf("") }
    var toSend by remember { mutableStateOf<(suspend () -> List<FileSource>)?>(null) }
    val snacks = remember { SnackbarHostState() }
    LaunchedEffect(model) { model.messages.collect { snacks.showSnackbar(it) } }
    LaunchedEffect(model) {
        model.received.collect { r -> launch { if (snacks.showSnackbar("Received ${r.what}", "Open", duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) model.open(r.location) } }
    }
    // Pairing can also begin with a link, or on the other device.
    val pairing = page == Page.Pair || model.joining.collectAsState().value != null || model.questions.collectAsState().value.any { it.ask is Ask.Pair }
    val shown = if (pairing) Page.Pair else page
    fun close() {
        if (pairing) model.stopPairing()
        page = null
    }
    val colors = MaterialTheme.colorScheme
    Surface(
        Modifier.fillMaxSize().takesFiles(shell, RoundedCornerShape(12.dp), colors.primary) { files ->
            val devices = model.devices.value
            if (tab == Tab.Shelf && shown == null) model.shelveFiles(files) else when (devices.size) {
                0 -> model.say("Pair a device first")
                1 -> model.send(devices.single().id, files)
                else -> toSend = files
            }
        },
        color = colors.background,
    ) {
        BoxWithConstraints(Modifier.safeDrawingPadding()) {
            val wide = maxWidth > 640.dp
            shell.back(shown != null, ::close)
            when (shown) {
                Page.Pair -> PairScreen(model, shell, ::close)
                Page.Licenses -> LicensesScreen(shell, ::close)
                Page.Connection -> ConnectionScreen(model, about, shell, ::close)
                null -> Row {
                    if (wide) NavigationRail(containerColor = colors.surfaceContainerLow) {
                        Column(Modifier.padding(top = 24.dp + shell.titleBar), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (t in Tab.entries) NavigationRailItem(tab == t, { tab = t }, { Glyph(t.icon) }, label = { Text(t.name) })
                        }
                    }
                    Column(Modifier.weight(1f).padding(top = if (wide) 0.dp else shell.titleBar)) {
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                            val m = Modifier.widthIn(max = 880.dp).fillMaxSize()
                            when (tab) {
                                Tab.Devices -> DevicesScreen(model, shell, { page = Page.Pair }, { about = it.id.value; page = Page.Connection }, m)
                                Tab.Transfers -> TransfersScreen(model, m)
                                Tab.Clipboard -> ClipboardScreen(model, m)
                                Tab.Shelf -> ShelfScreen(model, shell, m)
                                Tab.Settings -> SettingsScreen(model, shell, { page = Page.Licenses }, m)
                            }
                        }
                        if (!wide) NavigationBar(containerColor = colors.surfaceContainerLow) {
                            for (t in Tab.entries) NavigationBarItem(tab == t, { tab = t }, { Glyph(t.icon) }, label = { Text(t.name) })
                        }
                    }
                }
            }
            SnackbarHost(snacks, Modifier.align(Alignment.BottomCenter).padding(bottom = if (wide || shown != null) 0.dp else 80.dp))
        }
    }
    Files(model)
    toSend?.let { files -> ChooseDevice(model, { toSend = null }) { model.send(it, files) } }
}

@Composable
private fun ChooseDevice(model: AppModel, close: () -> Unit, chosen: (DeviceId) -> Unit) = AlertDialog(
    close,
    { TextButton(close) { Text("Cancel") } },
    title = { Text("Send to") },
    text = { Column { for (d in model.devices.collectAsState().value) TextButton({ close(); chosen(d.id) }) { Text(d.name) } } },
)

/** Asks about incoming files, if the person wants to be asked. */
@Composable
private fun Files(model: AppModel) {
    val q = model.questions.collectAsState().value.firstOrNull { it.ask is Ask.Files } ?: return
    val a = q.ask as Ask.Files
    AlertDialog(
        onDismissRequest = {}, // a stray tap shouldn't refuse
        title = { Text("Files from ${a.from}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("${a.offer.files.size} file(s), ${size(a.offer.totalBytes)}", style = MaterialTheme.typography.titleMedium)
                a.offer.files.take(5).forEach { Text("${it.path}  ·  ${size(it.size)}") }
                if (a.offer.files.size > 5) Text("and ${a.offer.files.size - 5} more")
            }
        },
        confirmButton = { Button({ model.answer(q, true) }) { Text("Accept") } },
        dismissButton = { TextButton({ model.answer(q, false) }) { Text("Decline") } },
    )
}

/** The top of a page that covers the tabs. */
@Composable
internal fun PageHeading(text: String, shell: Shell, close: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(12.dp, 12.dp + shell.titleBar, 24.dp, 12.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
        IconButton(close) { Glyph(Icon.Back, "Back") }
        Text(text, style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun Heading(text: String, actions: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(24.dp, 28.dp, 16.dp, 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.displaySmall)
        actions()
    }
}

/** Shown where a list would be. */
@Composable
internal fun Nothing(icon: Icon, title: String, text: String) {
    Column(
        Modifier.fillMaxWidth().padding(32.dp, 56.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Badge(icon, active = false, size = 96.dp)
        Text(title, style = MaterialTheme.typography.titleLarge)
        Text(text, Modifier.widthIn(max = 360.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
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
