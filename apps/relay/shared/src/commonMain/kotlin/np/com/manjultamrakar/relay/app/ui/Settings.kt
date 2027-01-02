@file:OptIn(ExperimentalMaterial3Api::class)


package np.com.manjultamrakar.relay.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import np.com.manjultamrakar.relay.app.AppModel
import np.com.manjultamrakar.relay.app.Settings
import np.com.manjultamrakar.relay.app.Theme

internal enum class Topic(val icon: Icon, val title: String) {
    Nearby(Icon.Nearby, "Nearby"), Clipboard(Icon.Clipboard, "Clipboard"), Background(Icon.Moon, "Background"),
    Networks(Icon.Globe, "Other networks"), Appearance(Icon.Palette, "Appearance"),
}

@Composable
private fun summary(topic: Topic, model: AppModel, s: Settings, shell: Shell): String = when (topic) {
    Topic.Nearby -> if (s.visible) "Everyone" else "Favorites"
    Topic.Clipboard -> if (model.privateMode.collectAsState().value) "Private" else if (s.syncClipboard) "Shared" else "Not shared"
    Topic.Background -> if (s.background) "On" else "Off"
    Topic.Networks -> if (model.restartNeeded.collectAsState().value) "Restart needed" else if (s.tailscale) "On" else "Off"
    Topic.Appearance -> when {
        shell.systemColors && s.systemColors -> "Wallpaper"
        s.hue != null -> "Your own color"
        else -> (namedSeeds.firstOrNull { it.id == s.color } ?: namedSeeds.first()).label
    }
}

@Composable
internal fun SettingsScreen(model: AppModel, shell: Shell, open: (Topic) -> Unit, licenses: () -> Unit, modifier: Modifier) {
    val s by model.settings.collectAsState()
    val name = s.deviceName.ifEmpty { model.relay.deviceName }
    var naming by remember { mutableStateOf(false) }
    if (naming) NameDialog(name, { naming = false }) { n -> model.change { it.copy(deviceName = n) } }
    val scroll = rememberScrollState()
    Screen("Settings", shell, { scroll.value.toFloat() }, modifier) { space ->
        Column(Modifier.verticalScroll(scroll).padding(space), Arrangement.spacedBy(16.dp)) {
            Group {
                Tile({ naming = true }) {
                    Badge(if (model.platformIsPhone) Icon.Phone else Icon.Laptop, true, Modifier.padding(end = 16.dp))
                    Column(Modifier.weight(1f).padding(end = 16.dp)) {
                        Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Detail("Name of this device")
                    }
                    Icon(Icon.Edit.vector, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (name != model.relay.deviceName) RestartTile(shell)
            }
            Group {
                for (t in listOfNotNull(Topic.Nearby, Topic.Clipboard, Topic.Background.takeIf { shell.background.isNotEmpty() }, Topic.Networks.takeIf { model.tailnet != null })) Entry(t.icon, t.title, summary(t, model, s, shell)) { open(t) }
            }
            Group {
                Entry(Topic.Appearance.icon, Topic.Appearance.title, summary(Topic.Appearance, model, s, shell)) { open(Topic.Appearance) }
                Entry(Icon.Info, "Licenses", "", licenses)
            }
        }
    }
}

@Composable
private fun Entry(icon: Icon, title: String, value: String, open: () -> Unit) = Tile(open) {
    Glyph(icon, null, Modifier.padding(end = 16.dp))
    Text(title, Modifier.weight(1f).padding(end = 12.dp), style = MaterialTheme.typography.bodyLarge)
    if (value.isNotEmpty()) Detail(value, Modifier.padding(end = 8.dp))
    Icon(Icon.Forward.vector, null, Modifier.size(20.dp), MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun TopicScreen(model: AppModel, topic: Topic, shell: Shell, close: () -> Unit) {
    val s by model.settings.collectAsState()
    val scroll = rememberScrollState()
    Screen(topic.title, shell, { scroll.value.toFloat() }, close = close) { space ->
        Column(Modifier.verticalScroll(scroll).padding(space)) {
            when (topic) {
                Topic.Nearby -> Group {
                    Toggle("Visible to everyone nearby", "Any device on this network sees this device's name and can ask to send something. When off, only favorites can." + (if (shell.background.isEmpty()) " Works while Relay is open." else ""), s.visible) { on -> model.change { it.copy(visible = on) } }
                    if (model.hasLocalSend && s.visible) Toggle("LocalSend devices", "Send to and receive from the LocalSend app too.", s.localSend) { on -> model.change { it.copy(localSend = on) } }
                    if (model.hasQuickShare && s.visible) Toggle("Quick Share devices", "Send to and receive from Android's own sharing too, on the same Wi-Fi.", s.quickShare) { on -> model.change { it.copy(quickShare = on) } }
                }
                Topic.Clipboard -> Group {
                    val private by model.privateMode.collectAsState()
                    Toggle("Share the clipboard", "What you copy goes to connected favorites, and theirs comes here. Passwords marked as secret are left out." + (model.clipboardLimit?.let { " $it" } ?: ""), s.syncClipboard) { on -> model.change { it.copy(syncClipboard = on) } }
                    Toggle("Private mode", "Nothing you copy is recorded or sent until you turn this off or restart Relay.", private, model::setPrivate)
                    shell.shortcut?.let { text -> Toggle("Clipboard shortcut", text, s.shortcut) { on -> model.change { it.copy(shortcut = on) } } }
                }
                Topic.Background -> Group {
                    Toggle("Run in the background", shell.background, s.background) { on -> model.change { it.copy(background = on) } }
                    shell.autostart?.let { text -> Toggle("Start by itself", text, s.autostart) { on -> model.change { it.copy(autostart = on) } } }
                }
                Topic.Networks -> model.tailnet?.let { OtherNetworks(model, s, it, shell) }
                Topic.Appearance -> Look(s, shell, model::change)
            }
        }
    }
}

@Composable
internal fun NameDialog(current: String, close: () -> Unit, save: (String) -> Unit) {
    var typed by remember { mutableStateOf(current) }
    val name = typed.trim()
    AlertDialog(
        close,
        { MainButton({ close(); save(name) }, enabled = name.isNotEmpty()) { Text("Save") } },
        dismissButton = { QuietButton(close) { Text("Cancel") } },
        title = { Text("This device") },
        text = {
            OutlinedTextField(
                typed, { typed = it.take(100) }, Modifier.fillMaxWidth(), label = { Text("Name") },
                supportingText = { Text("Everyone nearby sees this name while this device is visible. So does your Tailscale network, if Relay joins it.") },
                singleLine = true, shape = CircleShape,
            )
        },
    )
}

@Composable
private fun Look(s: Settings, shell: Shell, change: ((Settings) -> Settings) -> Unit) {
    val fromWallpaper = shell.systemColors && s.systemColors
    Group {
        Tile { Choice(Theme.entries, s.theme, { it.name }, { t -> change { it.copy(theme = t) } }) }
        Tile {
            FlowRow(Modifier.weight(1f)) {
                for (named in namedSeeds) {
                    Swatch(SolidColor(named.seed.color), named.label, !fromWallpaper && s.hue == null && s.color == named.id) {
                        change { it.copy(systemColors = false, color = named.id, hue = null) }
                    }
                }
                Swatch(wheel, "Your own color", !fromWallpaper && s.hue != null) {
                    change { it.copy(systemColors = false, hue = it.hue ?: FIRST_CUSTOM_HUE) }
                }
            }
        }
        if (!fromWallpaper && s.hue != null) CustomColor(s.hue, s.vivid, change)
        if (shell.systemColors) Toggle("Match my wallpaper", "Uses the colors Android picks from it", s.systemColors) { on -> change { it.copy(systemColors = on) } }
        Toggle("Round letters", "Softer corners on titles and buttons", s.roundLetters) { on -> change { it.copy(roundLetters = on) } }
    }
}

private const val FIRST_CUSTOM_HUE = 185
private val wheel = Brush.sweepGradient(List(13) { tone(it * 30f, 0.2f, 60) })
private val rainbow = Brush.horizontalGradient(List(13) { tone(it * 30f, 0.2f, 60) })

@Composable
private fun CustomColor(hue: Int, vivid: Boolean, change: ((Settings) -> Settings) -> Unit) = Tile {
    Column(Modifier.weight(1f), Arrangement.spacedBy(12.dp)) {
        Text("Your own color", style = MaterialTheme.typography.titleMedium)
        var drag by remember(hue) { mutableStateOf(hue.toFloat()) }
        val slider = remember { SliderState(drag, trackRange = 0f..359f) }
        slider.value = drag
        Box(contentAlignment = Alignment.Center) {
            Box(Modifier.fillMaxWidth().height(16.dp).background(rainbow, CircleShape))
            Slider(
                slider, { drag = it }, Modifier.semantics { contentDescription = "Any color" },
                onValueChangeFinished = { val h = drag.toInt(); change { it.copy(systemColors = false, hue = h) } },
                colors = SliderDefaults.colors(MaterialTheme.colorScheme.onSurface, Color.Transparent, inactiveTrackColor = Color.Transparent),
            )
        }
        Choice(listOf(true, false), vivid, { if (it) "Vivid" else "Soft" }, { v -> change { it.copy(vivid = v) } })
    }
}

@Composable
private fun Swatch(fill: Brush, name: String, on: Boolean, pick: () -> Unit) = Box(
    Modifier.size(48.dp).clip(cookieShape(on)).clickable(role = Role.RadioButton, onClick = pick).semantics { contentDescription = name; selected = on }
        .padding(4.dp).then(if (on) Modifier.border(2.dp, MaterialTheme.colorScheme.onSurface, cookieShape(true)) else Modifier).padding(6.dp).background(fill, cookieShape(on)),
)
