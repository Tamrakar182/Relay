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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import np.com.manjultamrakar.relay.ConnectionState
import np.com.manjultamrakar.relay.DataPath
import np.com.manjultamrakar.relay.Device
import np.com.manjultamrakar.relay.Platform
import np.com.manjultamrakar.relay.app.AppModel
import np.com.manjultamrakar.relay.app.Shelf
import np.com.manjultamrakar.relay.app.explain
import np.com.manjultamrakar.relay.app.isPhone
import np.com.manjultamrakar.relay.clipboard.Clipboard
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
            ).joinToString(" · ")
        }
        ConnectionState.Paused -> "Waiting for a direct connection"
        ConnectionState.Connecting -> "Connecting"
        ConnectionState.Disconnected -> "Offline"
        ConnectionState.Failed -> "Offline"
    }
}

@Composable
internal fun FavoriteRow(model: AppModel, d: Device, shell: Shell, details: () -> Unit) {
    val on = d.state == ConnectionState.Connected
    var edit by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val e = d.lastError
    RecipientRow(if (d.platform.isPhone) Icon.Phone else Icon.Laptop, on, d.name, if (d.state == ConnectionState.Failed && e != null) explain(e) else describe(d)) {
        MorphIconButton(Icon.More, "More for ${d.name}", { menu = true })
        DropdownMenu(menu, { menu = false }) {
            @Composable
            fun entry(label: String, action: () -> Unit) = DropdownMenuItem({ Text(label) }, { menu = false; action() })
            entry("Send files") { shell.pickFiles(d.id.value) }
            shell.pickFolder?.let { pick -> entry("Send a folder") { pick(d.id.value) } }
            entry("Send clipboard") { model.sendClipboard(d.id) }
            entry("Name and permissions") { edit = true }
            entry("Connection details", details)
            if (on) entry("Disconnect") { model.disconnect(d) } else entry("Connect now") { model.connect(d) }
            entry("Remove") { model.remove(d) }
        }
    }
    if (edit) EditDialog(model, d) { edit = false }
}

@Composable
internal fun RecipientRow(icon: Icon, active: Boolean, name: String, detail: String, action: @Composable () -> Unit = {}) =
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Badge(icon, active, 52.dp)
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Detail(detail, color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Box { action() }
    }

@Composable
internal fun TextDialog(title: String, value: String, action: String, close: () -> Unit, done: (String) -> Unit) {
    var t by remember { mutableStateOf(value) }
    AlertDialog(
        close,
        { MorphButton({ close(); done(t) }, enabled = t.isNotBlank()) { Text(action) } },
        dismissButton = { MorphTextButton(close) { Text("Cancel") } },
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
        { MorphButton({ if (name != d.name) model.rename(d, name.take(100)); close() }) { Text("Done") } },
        title = { Text("${d.platform.name} device") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
                for ((label, p) in listOf("May send files here" to Transfers.SEND, "May use the clipboard here" to Clipboard.SEND, "May see this device's shelf" to Shelf.SEE)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(label, Modifier.weight(1f))
                        Switch(p in now.permissions, { model.allow(now, p, it) })
                    }
                }
            }
        },
    )
}
