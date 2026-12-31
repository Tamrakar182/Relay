package np.com.manjultamrakar.relay.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import np.com.manjultamrakar.relay.ConnectionState
import np.com.manjultamrakar.relay.DataPath
import np.com.manjultamrakar.relay.Device
import np.com.manjultamrakar.relay.app.AppModel
import np.com.manjultamrakar.relay.app.Parcel
import np.com.manjultamrakar.relay.app.Recipient
import np.com.manjultamrakar.relay.app.Selection
import np.com.manjultamrakar.relay.app.explain
import np.com.manjultamrakar.relay.app.noCode
import np.com.manjultamrakar.relay.clipboard.Clipboard
import np.com.manjultamrakar.relay.transfer.TransferStatus
import np.com.manjultamrakar.relay.transfer.TransferStatus.Phase
import np.com.manjultamrakar.relay.transfer.Transfers

internal fun describe(d: Device): String {
    val p = d.path
    return when (d.state) {
        ConnectionState.Connected -> if (p == null) "Connected" else {
            val kind = when (p.kind) {
                DataPath.Kind.DirectLan -> "Direct, local network"
                DataPath.Kind.DirectInternet -> "Direct, Internet"
                DataPath.Kind.Usb -> "USB"
                DataPath.Kind.Simulated -> "Simulated"
            }
            listOfNotNull(
                kind,
                "Mobile data".takeIf { p.medium == DataPath.Medium.Mobile },
                p.roundTrip?.let { "${maxOf(1, it.inWholeMilliseconds)} ms" },
            ).joinToString(", ")
        }
        ConnectionState.Paused -> "Waiting for a direct connection"
        ConnectionState.Connecting -> "Connecting"
        ConnectionState.Disconnected -> "Offline"
        ConnectionState.Failed -> "Offline"
    }
}

private fun brief(d: Device): String = when (d.state) {
    ConnectionState.Connected -> when (d.path?.kind) {
        DataPath.Kind.DirectLan -> "Connected on this network"
        DataPath.Kind.DirectInternet -> if (d.path?.medium == DataPath.Medium.Mobile) "Connected over mobile data" else "Connected over the internet"
        DataPath.Kind.Usb -> "Connected by USB"
        else -> "Connected"
    }
    ConnectionState.Failed -> d.lastError?.let(::explain) ?: "Offline"
    else -> describe(d)
}

private fun about(r: Recipient) = when (r) {
    is Recipient.Favorite -> brief(r.device)
    is Recipient.Nearby -> if (r.relay != null) "Relay" else "LocalSend, ${r.localSend?.address}"
    is Recipient.QuickShare -> "Quick Share"
}

private fun Selection.isIn(p: Parcel) =
    this is Selection.Files && files.size == p.files.size && files.zip(p.files).all { (mine, sent) -> mine.path == sent.path && mine.size == sent.size }

private val nothing = MutableStateFlow<TransferStatus?>(null)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun DeviceCard(model: AppModel, shell: Shell, row: Int, rows: Int, r: Recipient, selection: Selection?, parcel: Parcel?, about: (String) -> Unit, modifier: Modifier = Modifier, details: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val status by remember(parcel) { parcel?.status ?: nothing }.collectAsState()
    val code by remember(parcel) { parcel?.code ?: noCode }.collectAsState()
    val reaching = r.key in model.reaching.collectAsState().value
    val texted = r.key in model.texted.collectAsState().value
    val s = status
    val running = s != null && !s.phase.isFinal
    val same = remember(selection, parcel) { selection != null && parcel != null && selection.isIn(parcel) }
    val sent = selection != null && (texted || same && s?.phase == Phase.Completed)
    val failed = !running && same && s != null && s.phase != Phase.Completed
    val connected = (r as? Recipient.Favorite)?.device?.state == ConnectionState.Connected
    val touch = remember { MutableInteractionSource() }
    val shape = segment(touch, row, rows)
    fun act() = if (selection == null) shell.pickFiles(r.key) else model.sendSelection(r)
    Surface(
        modifier.fillMaxWidth().padding(horizontal = margin).takesFiles(shell, shape, colors.primary) { model.send(r, it) },
        shape, colors.surfaceBright,
    ) {
        Row(
            Modifier.fillMaxWidth()
                .clickable(
                    touch, ripple(), !reaching && !(texted && selection != null),
                    if (running || sent) "Show details" else if (selection == null) "Choose files for ${r.name}" else "Send to ${r.name}",
                ) { if (parcel != null && (running || sent)) about(parcel.id) else act() }
                .heightIn(min = 76.dp).padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
            Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
        ) {
            Badge(if (sent) Icon.Check else if (r.phone) Icon.Phone else Icon.Laptop, connected || sent)
            Column(Modifier.weight(1f)) {
                Text(r.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                when {
                    running -> Detail(listOfNotNull(briefProgress(parcel!!, s), code?.takeIf { s.phase == Phase.Waiting }?.let { "code $it" }).joinToString(", "))
                    reaching -> Detail("Connecting")
                    sent -> Detail("Sent")
                    failed -> Detail(progressOf(parcel!!, s), color = colors.error)
                    else -> Detail(about(r))
                }
                if (running) Waves(if (s.bytesTotal > 0) s.bytesDone.toFloat() / s.bytesTotal else 0f, s.phase == Phase.Active)
            }
            when {
                running -> Row {
                    if (parcel!!.canPause && s.phase == Phase.Paused) GlyphButton(Icon.Play, "Resume", parcel::resume)
                    else if (parcel.canPause) GlyphButton(Icon.Pause, "Pause", parcel::pause)
                    GlyphButton(Icon.Close, "Cancel", parcel::cancel)
                }
                reaching -> LoadingIndicator(Modifier.padding(end = 8.dp).size(32.dp))
                sent -> QuietButton(::act) { Text("Send again") }
                selection != null -> MainButton(::act, Modifier.padding(end = 4.dp)) { Text(if (failed) "Try again" else "Send") }
                r is Recipient.Favorite -> FavoriteMenu(model, r.device, shell, details)
                r is Recipient.Nearby && r.relay != null -> GlyphButton(Icon.Star, "Add ${r.name} to favorites", { model.pairNearby(r.relay) }, colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun FavoriteMenu(model: AppModel, d: Device, shell: Shell, details: () -> Unit) {
    var edit by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    Box {
        GlyphButton(Icon.More, "More for ${d.name}", { menu = true }, MaterialTheme.colorScheme.onSurfaceVariant)
        Menu(
            menu, { menu = false },
            listOfNotNull(
                MenuEntry(Icon.File, "Send files") { shell.pickFiles(d.id.value) },
                shell.pickFolder?.let { pick -> MenuEntry(Icon.Folder, "Send a folder") { pick(d.id.value) } },
                MenuEntry(Icon.Clipboard, "Send clipboard") { model.sendClipboard(d.id) },
            ),
            listOf(
                MenuEntry(Icon.Edit, "Name and permissions") { edit = true },
                MenuEntry(Icon.Info, "Connection details", run = details),
                if (d.state == ConnectionState.Connected) MenuEntry(Icon.Close, "Disconnect") { model.disconnect(d) } else MenuEntry(Icon.Link, "Connect now") { model.connect(d) },
            ),
            listOf(MenuEntry(Icon.Trash, "Remove", danger = true) { removing = true }),
        )
    }
    if (removing) AlertDialog(
        { removing = false },
        { MainButton({ removing = false; model.remove(d) }) { Text("Remove") } },
        dismissButton = { QuietButton({ removing = false }) { Text("Cancel") } },
        title = { Text("Remove ${d.name}?") },
        text = { Text("To use it as a favorite again, you have to pair the two devices again.") },
    )
    if (edit) EditDialog(model, d) { edit = false }
}

@Composable
internal fun TextDialog(title: String, value: String, action: String, close: () -> Unit, done: (String) -> Unit) {
    var t by remember { mutableStateOf(value) }
    AlertDialog(
        close,
        { MainButton({ close(); done(t) }, enabled = t.isNotBlank()) { Text(action) } },
        dismissButton = { QuietButton(close) { Text("Cancel") } },
        title = { Text(title) },
        text = { OutlinedTextField(t, { t = it }, Modifier.fillMaxWidth(), minLines = 2, maxLines = 8) },
    )
}

@Composable
private fun EditDialog(model: AppModel, d: Device, close: () -> Unit) {
    var name by remember { mutableStateOf(d.name) }
    val now = model.devices.collectAsState().value.firstOrNull { it.id == d.id } ?: d
    AlertDialog(
        close,
        { MainButton({ if (name != d.name) model.rename(d, name.take(100)); close() }) { Text("Done") } },
        title = { Text("${d.platform.name} device") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, shape = CircleShape)
                for ((label, p) in listOf("May send files here" to Transfers.SEND, "May use the clipboard here" to Clipboard.SEND)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(label, Modifier.weight(1f))
                        Switch(p in now.permissions, { model.allow(now, p, it) })
                    }
                }
            }
        },
    )
}
