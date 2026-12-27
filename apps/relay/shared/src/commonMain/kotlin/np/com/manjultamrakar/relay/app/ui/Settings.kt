package np.com.manjultamrakar.relay.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import np.com.manjultamrakar.relay.app.AppModel
import np.com.manjultamrakar.relay.app.Settings
import np.com.manjultamrakar.relay.app.Theme

@Composable
internal fun SettingsScreen(model: AppModel, shell: Shell, licenses: () -> Unit, modifier: Modifier) {
    val s by model.settings.collectAsState()
    val private by model.privateMode.collectAsState()
    Column(modifier.verticalScroll(rememberScrollState()).padding(bottom = 48.dp)) {
        Heading("Settings")
        Section("Sharing")
        Toggle("Share the clipboard", "What you copy goes to connected devices, and theirs comes here. Passwords marked as secret are left out." + (model.clipboardLimit?.let { " $it" } ?: ""), s.syncClipboard) { on -> model.change { it.copy(syncClipboard = on) } }
        Toggle("Private mode", "Nothing you copy is recorded or sent until you turn this off or restart Relay.", private, model::setPrivate)
        Toggle("Accept files without asking", "From paired devices that may send files.", s.acceptFiles) { on -> model.change { it.copy(acceptFiles = on) } }
        Toggle("Run in the background", shell.background, s.background) { on -> model.change { it.copy(background = on) } }
        shell.shortcut?.let { text -> Toggle("Clipboard shortcut", text, s.shortcut) { on -> model.change { it.copy(shortcut = on) } } }
        shell.autostart?.let { text -> Toggle("Start by itself", text, s.autostart) { on -> model.change { it.copy(autostart = on) } } }
        Section("Look")
        Look(s, shell) { edit -> model.change(edit) }
        Section("About")
        Card {
            Column(Modifier.fillMaxWidth().clickable(onClick = licenses)) {
                Text("Licenses", style = MaterialTheme.typography.titleMedium)
                Text("The libraries Relay is built with", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Text("This device is ${model.relay.deviceName}", Modifier.padding(36.dp, 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun Section(name: String) = Text(name, Modifier.padding(36.dp, 20.dp, 36.dp, 6.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)

@Composable
private fun Toggle(title: String, text: String, on: Boolean, change: (Boolean) -> Unit) = Card {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(on, change)
    }
}

private val hues = listOf(25 to "Red", 65 to "Amber", 130 to "Green", 185 to "Teal", 250 to "Blue", 295 to "Violet", 350 to "Pink")

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Look(s: Settings, shell: Shell, change: ((Settings) -> Settings) -> Unit) = Card {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Brightness", style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (t in Theme.entries) FilterChip(s.theme == t, { change { it.copy(theme = t) } }, { Text(t.name) })
        }
        Text("Color", style = MaterialTheme.typography.titleMedium)
        val system = shell.systemColors && s.systemColors
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            if (shell.systemColors) FilterChip(system, { change { it.copy(systemColors = true) } }, { Text("From wallpaper") })
            Swatch(Color(0xFFD9531E), "Relay orange", !system && s.hue == null) { change { it.copy(systemColors = false, hue = null) } }
            for ((h, name) in hues) Swatch(tone(h.toFloat(), 0.2f, 55), name, !system && s.hue == h) { change { it.copy(systemColors = false, hue = h) } }
        }
        var drag by remember(s.hue) { mutableStateOf((s.hue ?: 40).toFloat()) }
        val slider = remember { SliderState(drag, trackRange = 0f..359f) }
        slider.value = drag
        Box(contentAlignment = Alignment.Center) {
            Box(Modifier.fillMaxWidth().height(12.dp).background(rainbow, CircleShape))
            Slider(
                slider, { drag = it }, Modifier.semantics { contentDescription = "Any color" },
                onValueChangeFinished = { val h = drag.toInt(); change { it.copy(systemColors = false, hue = h) } },
                colors = SliderDefaults.colors(MaterialTheme.colorScheme.onSurface, Color.Transparent, inactiveTrackColor = Color.Transparent),
            )
        }
        if (!system && s.hue != null) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(s.vivid, { change { it.copy(vivid = true) } }, { Text("Vivid") })
            FilterChip(!s.vivid, { change { it.copy(vivid = false) } }, { Text("Soft") })
        }
        Text("Letters", style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(s.roundLetters, { change { it.copy(roundLetters = true) } }, { Text("Round") })
            FilterChip(!s.roundLetters, { change { it.copy(roundLetters = false) } }, { Text("Straight") })
        }
    }
}

private val rainbow = Brush.horizontalGradient(List(13) { tone(it * 30f, 0.2f, 60) })

@Composable
private fun Swatch(color: Color, name: String, on: Boolean, pick: () -> Unit) = Box(
    Modifier.size(40.dp).clip(CircleShape).clickable(onClick = pick)
        .border(3.dp, if (on) MaterialTheme.colorScheme.onSurface else Color.Transparent, CircleShape)
        .padding(6.dp).background(color, CircleShape).semantics { contentDescription = name; selected = on },
)
