package np.com.manjultamrakar.relay.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import np.com.manjultamrakar.relay.ConnectionState
import np.com.manjultamrakar.relay.Device
import np.com.manjultamrakar.relay.app.AppModel
import np.com.manjultamrakar.relay.app.Recipient
import np.com.manjultamrakar.relay.app.Selection

@Composable
internal fun SendScreen(model: AppModel, shell: Shell, pair: () -> Unit, details: (Device) -> Unit, about: (String) -> Unit, modifier: Modifier) {
    val selection by model.selection.collectAsState()
    val devices by model.devices.collectAsState()
    val people by model.people.collectAsState()
    val finding by model.finding.collectAsState()
    val settings by model.settings.collectAsState()
    val (now, earlier) = transfersOf(model, outgoing = true)
    var writing by remember { mutableStateOf(false) }
    var addressing by remember { mutableStateOf(false) }
    LaunchedEffect(model) { model.search() }
    fun send(to: Recipient) {
        if (selection == null) shell.pickFiles(to.key) else model.sendSelection(to)
    }
    val favorites = devices.sortedByDescending { it.state == ConnectionState.Connected }.map { Recipient.Favorite(it) }
    TabPage("Send", modifier) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
            item(key = "selection") {
                val s = selection
                if (s == null) Pick(model, shell) { writing = true } else Selected(model, shell, s)
            }
            item(key = "favorites") {
                Row(Modifier.padding(end = 16.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { Section("Favorites") }
                    MorphTextButton(pair) { Text("Add") }
                }
            }
            if (favorites.isEmpty()) item(key = "no favorites") {
                Detail("Add your own devices to reach them from anywhere and share the clipboard with them.", Modifier.padding(horizontal = margin))
            }
            segments(favorites, { "favorite/${it.key}" }, ::send) { FavoriteRow(model, it.device, shell) { details(it.device) } }
            item(key = "nearby") { NearbyHeading(finding) { addressing = true } }
            if (people.isEmpty()) item(key = "nobody") {
                Detail(
                    if (finding) "Looking for devices on this network."
                    else if (settings.localSend && model.hasLocalSend) "Nobody else yet. Open Relay or LocalSend on the other device, on the same network."
                    else "Nobody else yet. Open Relay on the other device, on the same network.",
                    Modifier.padding(horizontal = margin),
                )
            }
            segments(people, { "nearby/${it.key}" }, ::send) { p ->
                val relay = (p as? Recipient.Nearby)?.relay
                RecipientRow(if (p.phone) Icon.Phone else Icon.Laptop, false, p.name, originOf(p)) {
                    if (relay != null) MorphIconButton(Icon.Star, "Add ${p.name} to favorites", { model.pairNearby(relay) })
                }
            }
            transfers(model, now, earlier, outgoing = true, about)
        }
    }
    if (writing) TextDialog("Send text", "", "Next", { writing = false }, model::selectText)
    if (addressing) AddressDialog({ addressing = false }, model::findAt)
    model.scanLink.collectAsState().value?.let { ScanDialog(it, model::hideScanLink) }
}

private fun originOf(p: Recipient) = when (p) {
    is Recipient.Favorite -> "Favorite"
    is Recipient.Nearby -> if (p.relay != null) "Relay" else "LocalSend · ${p.localSend?.address}"
    is Recipient.QuickShare -> "Quick Share"
}

@Composable
private fun ScanDialog(link: String, close: () -> Unit) = AlertDialog(
    close, { MorphTextButton(close) { Text("Cancel") } },
    title = { Text("Scan with the receiving phone") },
    text = {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Box(Modifier.size(240.dp)) { QrCode(link) }
            Text("Point its camera at this code and open the link. Sending starts by itself. Both devices need to be on the same Wi-Fi.")
        }
    },
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun NearbyHeading(finding: Boolean, address: () -> Unit) =
    Row(Modifier.padding(end = 16.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Section("Nearby")
        Box(Modifier.weight(1f)) { if (finding) LoadingIndicator(Modifier.size(28.dp)) }
        MorphTextButton(address) { Text("Enter address") }
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Pick(model: AppModel, shell: Shell, write: () -> Unit) = Column(Modifier.padding(horizontal = margin), Arrangement.spacedBy(12.dp)) {
    @Composable
    fun choice(icon: Icon, label: String, action: () -> Unit) = MorphTonalButton(action) {
        Glyph(icon)
        Text(label, Modifier.padding(start = 8.dp))
    }
    Text("What do you want to send?", style = MaterialTheme.typography.titleMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        choice(Icon.File, "Files") { shell.pickFiles(AppModel.TO_SELECTION) }
        shell.pickPhotos?.let { pick -> choice(Icon.Photo, "Photos") { pick(AppModel.TO_SELECTION) } }
        shell.pickFolder?.let { pick -> choice(Icon.Folder, "Folder") { pick(AppModel.TO_SELECTION) } }
        choice(Icon.Text, "Text", write)
        choice(Icon.Clipboard, "Paste", model::selectClipboard)
    }
    if (shell.dropped != null) Detail("Or drop files anywhere in this window.")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Selected(model: AppModel, shell: Shell, s: Selection) = Surface(
    Modifier.fillMaxWidth().padding(horizontal = margin), RoundedCornerShape(32.dp), MaterialTheme.colorScheme.primaryContainer,
) {
    val settings by model.settings.collectAsState()
    Column(Modifier.padding(20.dp), Arrangement.spacedBy(8.dp)) {
        when (s) {
            is Selection.Files -> {
                Text("${if (s.files.size == 1) "1 file" else "${s.files.size} files"} · ${size(s.files.sumOf { it.size })}", style = MaterialTheme.typography.titleLarge)
                Text(s.files.take(3).joinToString("\n") { it.path } + if (s.files.size > 3) "\nand ${s.files.size - 3} more" else "", maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
            is Selection.Text -> {
                Text("Text", style = MaterialTheme.typography.titleLarge)
                Text(s.text, maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
        }
        Text("Tap everyone who should get it.", style = MaterialTheme.typography.bodyMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MorphButton(model::clearSelection) { Text("Done") }
            if (s is Selection.Files) MorphTonalButton({ shell.pickFiles(AppModel.TO_SELECTION) }) { Text("Add files") }
            if (model.hasQuickShare && settings.visible && settings.quickShare) MorphTonalButton(model::showScanLink) { Text("Quick Share code") }
        }
    }
}

@Composable
private fun AddressDialog(close: () -> Unit, find: (String) -> Unit) {
    var typed by remember { mutableStateOf("") }
    AlertDialog(
        close,
        { MorphButton({ close(); find(typed) }, enabled = typed.isNotBlank()) { Text("Find") } },
        dismissButton = { MorphTextButton(close) { Text("Cancel") } },
        title = { Text("Enter an address") },
        text = {
            OutlinedTextField(
                typed, { typed = it.trim().take(40) }, Modifier.fillMaxWidth(), label = { Text("Address") }, placeholder = { Text("192.168.1.20") },
                supportingText = { Text("For a device on this network that doesn't show up. LocalSend shows its address on the Receive tab.") },
                singleLine = true, shape = RoundedCornerShape(24.dp),
            )
        },
    )
}
