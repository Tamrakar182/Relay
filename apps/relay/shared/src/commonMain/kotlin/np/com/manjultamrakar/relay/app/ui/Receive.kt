package np.com.manjultamrakar.relay.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import np.com.manjultamrakar.relay.app.AppModel
import np.com.manjultamrakar.relay.app.QuickSave

@Composable
internal fun ReceiveScreen(model: AppModel, shell: Shell, about: (String) -> Unit, history: () -> Unit, modifier: Modifier) {
    val s by model.settings.collectAsState()
    val incoming = model.transfers.collectAsState().value.filter { !it.outgoing }
    val unfinished = unfinishedOf(incoming)
    val arriving = incoming.filter { it.id in unfinished }
    var naming by remember { mutableStateOf(false) }
    val name = model.relay.deviceName
    if (naming) NameDialog(s.deviceName.ifEmpty { name }, { naming = false }) { n ->
        model.change { it.copy(deviceName = n) }
        if (n != name) model.say("The new name shows after Relay restarts")
    }
    val list = rememberLazyListState()
    Screen("Receive", shell, list::scrolled, modifier, actions = listOf(historyAction(model, history))) { space ->
        LazyColumn(Modifier.fillMaxSize(), list, space) {
            item(key = "me") {
                Group {
                    Tile {
                        Badge(if (model.platformIsPhone) Icon.Phone else Icon.Laptop, s.visible, Modifier.padding(end = 16.dp), 56.dp)
                        Column(Modifier.weight(1f)) {
                            Text(name, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Detail(if (s.visible) "Visible to everyone nearby" else "Only favorites can reach this device")
                        }
                        GlyphButton(Icon.Edit, "Rename this device", { naming = true }, MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Tile {
                        Column(Modifier.weight(1f), Arrangement.spacedBy(10.dp)) {
                            Text("Save files without asking", style = MaterialTheme.typography.titleMedium)
                            Choice(QuickSave.entries, s.saves, { if (it == QuickSave.Off) "Always ask" else it.name }, { q -> model.change { it.copy(quickSave = q) } }, Modifier.widthIn(max = 420.dp))
                            if (s.saves == QuickSave.Everyone && s.visible) Detail("Anyone on this network can put files on this device. Turn this off on networks you don't trust.")
                        }
                    }
                    shell.pickSaveFolder?.let { pick ->
                        Tile(pick) {
                            Glyph(Icon.Folder, null, Modifier.padding(end = 16.dp))
                            Column(Modifier.weight(1f)) {
                                Text("Save files in", style = MaterialTheme.typography.titleMedium)
                                Detail(model.nameOfPlace(s.saveIn))
                            }
                            if (s.saveIn.isNotEmpty()) QuietButton({ model.change { it.copy(saveIn = "") } }) { Text("Reset") }
                        }
                    }
                }
            }
            if (arriving.isEmpty()) item(key = "empty") {
                Nothing(Icon.Receive, "Ready to receive", "Choose $name on the other device to send something here.")
            }
            running(model, "Receiving", arriving, about)
        }
    }
}
