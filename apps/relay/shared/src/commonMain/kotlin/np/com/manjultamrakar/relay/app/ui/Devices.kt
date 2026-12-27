package np.com.manjultamrakar.relay.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import np.com.manjultamrakar.relay.ConnectionState
import np.com.manjultamrakar.relay.DataPath
import np.com.manjultamrakar.relay.Device
import np.com.manjultamrakar.relay.Platform
import np.com.manjultamrakar.relay.app.AppModel
import np.com.manjultamrakar.relay.app.Shelf
import np.com.manjultamrakar.relay.app.explain
import np.com.manjultamrakar.relay.clipboard.Clipboard
import np.com.manjultamrakar.relay.transfer.Transfers

@Composable
internal fun DevicesScreen(model: AppModel, shell: Shell, pair: () -> Unit, details: (Device) -> Unit, modifier: Modifier) {
    val devices by model.devices.collectAsState()
    LazyColumn(modifier, contentPadding = PaddingValues(bottom = 96.dp)) {
        item {
            Heading("Devices") {
                Button(pair) { Glyph(Icon.Add); Text("Pair", Modifier.padding(start = 8.dp)) }
            }
        }
        if (devices.isEmpty()) item {
            Nothing(Icon.Devices, "Nothing paired yet", "Pair your phone or computer to pass files and clipboard straight between them, with no account.")
        }
        items(devices, { it.id.value }) { DeviceCard(model, it, shell) { details(it) } }
        if (shell.dropped != null && devices.isNotEmpty()) item {
            Text("Drop files on a device to send them.", Modifier.padding(36.dp, 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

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
            p.roundTrip?.let { "$kind · ${maxOf(1, it.inWholeMilliseconds)} ms" } ?: kind
        }
        ConnectionState.Paused -> "Waiting for a direct connection"
        ConnectionState.Connecting -> "Connecting"
        ConnectionState.Disconnected -> "Offline"
        ConnectionState.Failed -> "Offline"
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DeviceCard(model: AppModel, d: Device, shell: Shell, details: () -> Unit) {
    val on = d.state == ConnectionState.Connected
    var text by remember { mutableStateOf(false) }
    var edit by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    Surface(
        Modifier.fillMaxWidth().padding(16.dp, 6.dp).takesFiles(shell, RoundedCornerShape(32.dp), MaterialTheme.colorScheme.primary) { model.send(d.id, it) }, RoundedCornerShape(32.dp),
        if (on) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Badge(if (d.platform in setOf(Platform.Android, Platform.Ios)) Icon.Phone else Icon.Laptop, on)
                Column(Modifier.weight(1f)) {
                    Text(d.name, style = MaterialTheme.typography.headlineSmall)
                    Text(describe(d))
                }
                Box {
                    IconButton({ menu = true }) { Glyph(Icon.More, "More for ${d.name}") }
                    DropdownMenu(menu, { menu = false }) {
                        @Composable
                        fun entry(label: String, action: () -> Unit) = DropdownMenuItem({ Text(label) }, { menu = false; action() })
                        shell.pickFolder?.let { pick -> entry("Send a folder") { pick(d.id) } }
                        entry("Name and permissions") { edit = true }
                        entry("Connection details", details)
                        if (on) entry("Disconnect") { model.disconnect(d) } else entry("Connect now") { model.connect(d) }
                        entry("Remove") { model.remove(d) }
                    }
                }
            }
            val e = d.lastError
            if (d.state == ConnectionState.Failed && e != null) Text(explain(e), color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ shell.pickFiles(d.id) }) { Text("Send files") }
                FilledTonalButton({ model.sendClipboard(d.id) }) { Text("Send clipboard") }
                FilledTonalButton({ text = true }) { Text("Send text") }
            }
        }
    }
    if (text) TextDialog("Send text to ${d.name}", "", "Send", { text = false }) { model.sendText(d.id, it) }
    if (edit) EditDialog(model, d) { edit = false }
}

@Composable
internal fun TextDialog(title: String, value: String, action: String, close: () -> Unit, done: (String) -> Unit) {
    var t by remember { mutableStateOf(value) }
    AlertDialog(
        close,
        { Button({ close(); done(t) }, enabled = t.isNotBlank()) { Text(action) } },
        dismissButton = { TextButton(close) { Text("Cancel") } },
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
        { Button({ if (name != d.name) model.rename(d, name.take(100)); close() }) { Text("Done") } },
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
