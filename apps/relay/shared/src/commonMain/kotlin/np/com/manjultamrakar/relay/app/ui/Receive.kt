package np.com.manjultamrakar.relay.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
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
import np.com.manjultamrakar.relay.app.AppModel
import np.com.manjultamrakar.relay.app.QuickSave
import np.com.manjultamrakar.relay.app.isPhone

@Composable
internal fun ReceiveScreen(model: AppModel, about: (String) -> Unit, modifier: Modifier) {
    val s by model.settings.collectAsState()
    val (now, earlier) = transfersOf(model, outgoing = false)
    var naming by remember { mutableStateOf(false) }
    val name = model.relay.deviceName
    if (naming) NameDialog(s.deviceName.ifEmpty { name }, { naming = false }) { n ->
        model.change { it.copy(deviceName = n) }
        if (n != name) model.say("The new name shows after Relay restarts")
    }
    TabPage("Receive", modifier) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
            item(key = "me") {
                Row(Modifier.fillMaxWidth().padding(horizontal = margin), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
                    Badge(if (model.platformIsPhone) Icon.Phone else Icon.Laptop, s.visible, 72.dp)
                    Column(Modifier.weight(1f)) {
                        Text(name, style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Detail(if (s.visible) "Everyone nearby can see this device and ask to send." else "Only your favorites can reach this device.")
                    }
                    MorphTextButton({ naming = true }) { Text("Rename") }
                }
            }
            item(key = "quick save") {
                Column(Modifier.fillMaxWidth().padding(margin, 16.dp), Arrangement.spacedBy(8.dp)) {
                    Text("Save files without asking", style = MaterialTheme.typography.titleMedium)
                    Choice(QuickSave.entries, s.saves, { it.name }, { q -> model.change { it.copy(quickSave = q) } })
                    if (s.saves == QuickSave.Everyone && s.visible) Detail("Anyone on this network can put files on this device. Turn this off on networks you don't trust.")
                }
            }
            transfers(model, now, earlier, outgoing = false, about)
        }
    }
}
