package np.com.manjultamrakar.relay.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import np.com.manjultamrakar.relay.ConnectionState
import np.com.manjultamrakar.relay.Device
import np.com.manjultamrakar.relay.app.AppModel
import np.com.manjultamrakar.relay.app.Parcel
import np.com.manjultamrakar.relay.app.Recipient
import np.com.manjultamrakar.relay.app.Selection

private class Sending(val shown: Map<String, Parcel>, val others: List<Parcel>)

@Composable
private fun sendingTo(recipients: List<Recipient>, parcels: List<Parcel>): Sending {
    val running = unfinishedOf(parcels)
    return remember(recipients, parcels, running) {
        val shown = recipients.mapNotNull { r ->
            val theirs = parcels.filter { it.peer in r.keys }
            (theirs.lastOrNull { it.id in running } ?: theirs.lastOrNull())?.let { r.key to it }
        }.toMap()
        val inRows = shown.values.map { it.id }.toSet()
        Sending(shown, parcels.filter { it.id in running && it.id !in inRows })
    }
}

@Composable
internal fun SendScreen(model: AppModel, shell: Shell, twoPanes: Boolean, pair: () -> Unit, details: (Device) -> Unit, about: (String) -> Unit, history: () -> Unit, modifier: Modifier) {
    val selection by model.selection.collectAsState()
    val devices by model.devices.collectAsState()
    val people by model.people.collectAsState()
    val now = model.transfers.collectAsState().value.filter { it.outgoing }
    var writing by remember { mutableStateOf(false) }
    var addressing by remember { mutableStateOf(false) }
    LaunchedEffect(model) { model.search() }
    val recipients = remember(devices, people) { devices.sortedByDescending { it.state == ConnectionState.Connected }.map { Recipient.Favorite(it) } + people }
    val sending = sendingTo(recipients, now)
    val list: LazyListScope.() -> Unit = {
        item(key = "devices") { DevicesHeading(model, choosing = selection != null, history.takeIf { twoPanes }, pair) }
        if (recipients.isEmpty()) item(key = "nobody") { Nobody(model) }
        itemsIndexed(recipients, { _, r -> "device/${r.key}" }) { i, r ->
            DeviceCard(model, shell, i, recipients.size, r, selection, sending.shown[r.key], about, Modifier.animateItem().padding(top = if (i > 0) gap else 0.dp)) { (r as? Recipient.Favorite)?.let { details(it.device) } }
        }
        item(key = "missing") { Missing(model, choosing = selection != null) { addressing = true } }
        running(model, "Sending", sending.others, about)
    }
    if (twoPanes) Row(modifier.padding(top = shell.titleBar)) {
        Box(Modifier.width(340.dp).fillMaxHeight().padding(start = margin, top = 12.dp, bottom = margin)) {
            Swap(selection) { s ->
                if (s == null) DropZone(model, shell) { writing = true } else Selected(model, shell, s, shown = 40, Modifier.fillMaxSize())
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxHeight(), contentPadding = PaddingValues(bottom = 48.dp), content = list)
    } else {
        val rows = rememberLazyListState()
        Screen("Send", shell, rows::scrolled, modifier, actions = listOf(historyAction(model, history))) { space -> LazyColumn(Modifier.fillMaxSize(), rows, space) {
            item(key = "selection") {
                Box(Modifier.padding(horizontal = margin)) {
                    Swap(selection) { s ->
                        if (s == null) Sources(model, shell) { writing = true } else Selected(model, shell, s, shown = 3)
                    }
                }
            }
            list()
        } }
    }
    if (writing) TextDialog("Send text", "", "Next", { writing = false }, model::selectText)
    if (addressing) AddressDialog({ addressing = false }, model::findAt)
    model.scanLink.collectAsState().value?.let { ScanDialog(it, model::hideScanLink) }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DevicesHeading(model: AppModel, choosing: Boolean, history: (() -> Unit)?, pair: () -> Unit) {
    val finding by model.finding.collectAsState()
    Section(if (choosing) "Send to" else "Devices", Modifier.padding(end = 4.dp)) {
        if (finding) LoadingIndicator(Modifier.padding(end = 4.dp).size(28.dp))
        if (history != null) QuietButton(history) { Text("History") }
        QuietButton(pair) { Text("Add device") }
    }
}

@Composable
private fun Swap(selection: Selection?, content: @Composable (Selection?) -> Unit) = AnimatedContent(
    selection, contentKey = { it == null },
    transitionSpec = { (fadeIn(tween(220, 60)) + scaleIn(tween(220, 60), 0.96f)) togetherWith fadeOut(tween(90)) },
) { content(it) }

@Composable
private fun Nobody(model: AppModel) {
    val settings by model.settings.collectAsState()
    val finding by model.finding.collectAsState()
    val apps = listOfNotNull("Relay", "LocalSend".takeIf { settings.localSend && model.hasLocalSend }, "Quick Share".takeIf { settings.quickShare && model.hasQuickShare })
    val names = if (apps.size < 2) apps.single() else apps.dropLast(1).joinToString(", ") + " or " + apps.last()
    Detail(
        (if (finding) "Looking for devices. " else "No devices found. ") + "Open $names on the other device, on the same network.",
        Modifier.padding(horizontal = margin + 4.dp),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Missing(model: AppModel, choosing: Boolean, address: () -> Unit) {
    val settings by model.settings.collectAsState()
    val code = choosing && model.hasQuickShare && settings.visible && settings.quickShare
    if (!code && !model.hasLocalSend) return
    FlowRow(Modifier.padding(start = margin + 4.dp, end = 8.dp, top = 4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        Detail("Not in the list?", Modifier.padding(end = 4.dp))
        if (code) QuietButton(model::showScanLink) { Text("Quick Share code") }
        if (model.hasLocalSend) QuietButton(address) { Text("Enter address") }
    }
}

@Composable
private fun ScanDialog(link: String, close: () -> Unit) = AlertDialog(
    close, { QuietButton(close) { Text("Cancel") } },
    title = { Text("Scan with the receiving phone") },
    text = {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Box(Modifier.size(240.dp)) { QrCode(link) }
            Text("Point its camera at this code and open the link. Sending starts by itself. Both devices need to be on the same Wi-Fi.")
        }
    },
)

private class Source(val icon: Icon, val label: String, val pick: () -> Unit)

private fun sources(model: AppModel, shell: Shell, write: () -> Unit) = listOfNotNull(
    Source(Icon.File, "Files") { shell.pickFiles(AppModel.TO_SELECTION) },
    shell.pickPhotos?.let { pick -> Source(Icon.Photo, "Photos") { pick(AppModel.TO_SELECTION) } },
    shell.pickFolder?.let { pick -> Source(Icon.Folder, "Folder") { pick(AppModel.TO_SELECTION) } },
    Source(Icon.Text, "Text", write),
    Source(Icon.Clipboard, "Paste") { model.selectClipboard() },
)

private fun linesOf(count: Int) = when (count) {
    5 -> listOf(2, 1, 2)
    4 -> listOf(2, 2)
    else -> listOf(1, 2)
}

@Composable
private fun Sources(model: AppModel, shell: Shell, write: () -> Unit) {
    val all = sources(model, shell, write)
    val lines = linesOf(all.size)
    Column(verticalArrangement = Arrangement.spacedBy(gap)) {
        lines.forEachIndexed { row, columns ->
            val before = lines.take(row).sum()
            Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                for (column in 0..<columns) SourceTile(all[before + column], row, lines.size, column, columns, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun SourceTile(s: Source, row: Int, rows: Int, column: Int, columns: Int, modifier: Modifier) {
    val touch = remember { MutableInteractionSource() }
    Surface(s.pick, modifier, shape = segment(touch, row, rows, column, columns), color = MaterialTheme.colorScheme.surfaceBright, interactionSource = touch) {
        Row(Modifier.heightIn(min = 64.dp).padding(start = margin, end = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Icon(s.icon.vector, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(s.label, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DropZone(model: AppModel, shell: Shell, write: () -> Unit) {
    val line = MaterialTheme.colorScheme.outline
    val all = sources(model, shell, write)
    Column(
        Modifier.fillMaxSize().drawBehind {
            drawRoundRect(line, cornerRadius = CornerRadius(24.dp.toPx()), style = Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))))
        }.verticalScroll(rememberScrollState()).padding(24.dp),
        Arrangement.spacedBy(8.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        Badge(Icon.File, true, Modifier.padding(bottom = 8.dp), 64.dp, tonal = true)
        Text(if (shell.dropped != null) "Drop files here" else "Choose what to send", style = MaterialTheme.typography.titleLarge)
        if (shell.dropped != null) Detail("Or drop them on a device to send them right away.", Modifier.padding(horizontal = 16.dp), align = TextAlign.Center)
        MainButton(all.first().pick, Modifier.padding(top = 12.dp)) { Text("Choose files") }
        FlowRow(horizontalArrangement = Arrangement.Center) { for (s in all.drop(1)) QuietButton(s.pick) { Text(s.label) } }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Selected(model: AppModel, shell: Shell, s: Selection, shown: Int, modifier: Modifier = Modifier) =
    Surface(modifier.fillMaxWidth(), cardShape, MaterialTheme.colorScheme.surfaceBright) {
        Column {
            Row(Modifier.padding(start = margin, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                val title = if (s is Selection.Files) "${countOf(s.files.size)}, ${size(s.files.sumOf { it.size })}" else "Text"
                Text(steady(title), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                GlyphButton(Icon.Close, "Clear the selection", model::clearSelection)
            }
            when (s) {
                is Selection.Text -> Text(s.text, Modifier.padding(margin, 0.dp, margin, margin), maxLines = if (shown > 3) 20 else 4, overflow = TextOverflow.Ellipsis)
                is Selection.Files -> {
                    ChosenFiles(s, shown, if (shown > 3) Modifier.weight(1f, fill = false) else Modifier, model)
                    FlowRow(Modifier.padding(start = 8.dp, bottom = 8.dp)) {
                        QuietButton({ shell.pickFiles(AppModel.TO_SELECTION) }) { Text("Add files") }
                        shell.pickPhotos?.let { pick -> QuietButton({ pick(AppModel.TO_SELECTION) }) { Text("Add photos") } }
                        shell.pickFolder?.let { pick -> QuietButton({ pick(AppModel.TO_SELECTION) }) { Text("Add folder") } }
                    }
                }
            }
        }
    }

@Composable
private fun ChosenFiles(s: Selection.Files, shown: Int, modifier: Modifier, model: AppModel) = Column(modifier.then(if (shown > 3) Modifier.verticalScroll(rememberScrollState()) else Modifier)) {
    s.files.singleOrNull()?.takeIf { hasPreview(it.path) }?.let { LargePreview(model, it, Modifier.padding(start = margin, end = margin, bottom = 8.dp)) }
    val pictures = s.files.size > 1 && s.files.take(shown).any { hasPreview(it.path) }
    for (f in s.files.take(shown)) key(f) {
        Row(Modifier.heightIn(min = if (pictures) 56.dp else 40.dp).padding(start = margin, end = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            if (pictures) SmallPreview(model, f) else Icon(iconFor(f.path).vector, null, Modifier.size(20.dp), MaterialTheme.colorScheme.onSurfaceVariant)
            FileName(f.path, Modifier.weight(1f))
            if (s.files.size > 1) {
                Detail(size(f.size))
                GlyphButton(Icon.Close, "Leave out ${f.path}", { model.unselect(f) }, MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    if (s.files.size > shown) Detail("and ${s.files.size - shown} more", Modifier.padding(margin, 8.dp))
}

@Composable
private fun AddressDialog(close: () -> Unit, find: (String) -> Unit) {
    var typed by remember { mutableStateOf("") }
    AlertDialog(
        close,
        { MainButton({ close(); find(typed) }, enabled = typed.isNotBlank()) { Text("Find") } },
        dismissButton = { QuietButton(close) { Text("Cancel") } },
        title = { Text("Enter an address") },
        text = {
            OutlinedTextField(
                typed, { typed = it.trim().take(40) }, Modifier.fillMaxWidth(), label = { Text("Address") }, placeholder = { Text("192.168.1.20") },
                supportingText = { Text("For a device on this network that doesn't show up. LocalSend shows its address on the Receive tab.") },
                singleLine = true, shape = CircleShape,
            )
        },
    )
}
