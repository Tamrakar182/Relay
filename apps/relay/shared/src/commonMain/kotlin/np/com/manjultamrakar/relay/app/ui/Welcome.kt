package np.com.manjultamrakar.relay.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import np.com.manjultamrakar.relay.app.AppModel

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun WelcomeScreen(model: AppModel, shell: Shell) {
    val s by model.settings.collectAsState()
    val name = s.deviceName.ifEmpty { model.relay.deviceName }
    val others = listOfNotNull("LocalSend".takeIf { model.hasLocalSend }, "Android's Quick Share".takeIf { model.hasQuickShare })
    var naming by remember { mutableStateOf(false) }
    if (naming) NameDialog(name, { naming = false }) { n ->
        model.change { it.copy(deviceName = n) }
        if (n != model.relay.deviceName) model.say("The new name shows after Relay restarts")
    }
    Column(Modifier.fillMaxSize().padding(top = shell.titleBar), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.weight(1f).widthIn(max = 560.dp).verticalScroll(rememberScrollState()).padding(top = 32.dp, bottom = 16.dp)) {
            Column(Modifier.padding(start = margin + 4.dp, end = margin + 4.dp, bottom = 24.dp), Arrangement.spacedBy(8.dp)) {
                Text("Welcome to Relay", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
                Text("Send files, photos and text straight from one device to another, without uploading them.", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Group {
                Point(Icon.Send, MaterialShapes.Cookie9Sided.toShape(), "Choose something, then a device", "Devices on the same network show up by themselves.")
                if (others.isNotEmpty()) Point(Icon.Phone, MaterialShapes.Clover4Leaf.toShape(), "Relay isn't needed on both", "It also works with ${others.joinToString(" and ")}.")
                Point(Icon.Star, MaterialShapes.Sunny.toShape(), "Add the devices you own", "They become favorites, and can reach each other from other networks too.")
            }
            Section("This device")
            Group {
                Tile({ naming = true }) {
                    Column(Modifier.weight(1f).padding(end = 16.dp)) {
                        Text("Name", style = MaterialTheme.typography.bodyLarge)
                        Detail(name, lines = 1)
                    }
                    Icon(Icon.Edit.vector, "Rename this device", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Toggle("Visible to everyone nearby", "Others see this name and can ask to send you something. You can change this in Settings.", s.visible) { on -> model.change { it.copy(visible = on) } }
            }
        }
        MainButton(model::endWelcome, Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(margin, 12.dp).heightIn(min = 52.dp)) { Text("Get started") }
    }
}

@Composable
private fun Point(icon: Icon, shape: Shape, title: String, text: String) = Tile {
    Badge(icon, true, Modifier.padding(end = 16.dp), 48.dp, shape = shape)
    Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Detail(text)
    }
}
