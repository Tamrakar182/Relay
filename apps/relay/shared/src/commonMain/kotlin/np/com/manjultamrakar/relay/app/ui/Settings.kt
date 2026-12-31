@file:OptIn(ExperimentalMaterial3Api::class)

package np.com.manjultamrakar.relay.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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

@Composable
internal fun SettingsScreen(model: AppModel, shell: Shell, licenses: () -> Unit, modifier: Modifier) {
    val s by model.settings.collectAsState()
    val private by model.privateMode.collectAsState()
    val name = s.deviceName.ifEmpty { model.relay.deviceName }
    var naming by remember { mutableStateOf(false) }
    if (naming) NameDialog(name, { naming = false }) { n -> model.change { it.copy(deviceName = n) } }
    TabPage("Settings", modifier) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 48.dp)) {
            Look(s, shell, model::change)
            Section("Nearby")
            Group {
                Toggle("Visible to everyone nearby", "Any device on this network sees this device's name and can ask to send something. When off, only favorites can.", s.visible) { on -> model.change { it.copy(visible = on) } }
                if (model.hasLocalSend && s.visible) Toggle("LocalSend devices", "Send to and receive from the LocalSend app too.", s.localSend) { on -> model.change { it.copy(localSend = on) } }
                if (model.hasQuickShare && s.visible) Toggle("Quick Share devices", "Send to and receive from Android's own sharing too, on the same Wi-Fi.", s.quickShare) { on -> model.change { it.copy(quickShare = on) } }
            }
            Section("Sharing")
            Group {
                Toggle("Share the clipboard", "What you copy goes to connected favorites, and theirs comes here. Passwords marked as secret are left out." + (model.clipboardLimit?.let { " $it" } ?: ""), s.syncClipboard) { on -> model.change { it.copy(syncClipboard = on) } }
                Toggle("Private mode", "Nothing you copy is recorded or sent until you turn this off or restart Relay.", private, model::setPrivate)
                shell.shortcut?.let { text -> Toggle("Clipboard shortcut", text, s.shortcut) { on -> model.change { it.copy(shortcut = on) } } }
            }
            Section("Background")
            Group {
                Toggle("Run in the background", shell.background, s.background) { on -> model.change { it.copy(background = on) } }
                shell.autostart?.let { text -> Toggle("Start by itself", text, s.autostart) { on -> model.change { it.copy(autostart = on) } } }
            }
            model.tailnet?.let { OtherNetworks(model, s, it, shell) }
            Section("About")
            Group {
                Tile({ naming = true }) {
                    Text("This device", Modifier.weight(1f).padding(end = 16.dp), style = MaterialTheme.typography.titleMedium)
                    Text(name, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (name != model.relay.deviceName) RestartTile(shell)
                Tile(licenses) {
                    Text("Licenses", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    Glyph(Icon.Forward)
                }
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
        { MorphButton({ close(); save(name) }, enabled = name.isNotEmpty()) { Text("Save") } },
        dismissButton = { MorphTextButton(close) { Text("Cancel") } },
        title = { Text("This device") },
        text = {
            OutlinedTextField(
                typed, { typed = it.take(100) }, Modifier.fillMaxWidth(), label = { Text("Name") },
                supportingText = { Text("Everyone nearby sees this name while this device is visible. So does your Tailscale network, if Relay joins it.") },
                singleLine = true, shape = RoundedCornerShape(24.dp),
            )
        },
    )
}

@Composable
private fun Look(s: Settings, shell: Shell, change: ((Settings) -> Settings) -> Unit) {
    val fromWallpaper = shell.systemColors && s.systemColors
    Section("Brightness")
    Choice(Theme.entries, s.theme, { it.name }, { t -> change { it.copy(theme = t) } }, contentPadding = PaddingValues(horizontal = margin))
    Section("Color")
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = margin), Arrangement.spacedBy(6.dp)) {
        for (named in namedSeeds) {
            Swatch(SolidColor(named.seed.color), named.seed, named.label, !fromWallpaper && s.hue == null && s.color == named.id, s.theme) {
                change { it.copy(systemColors = false, color = named.id, hue = null) }
            }
        }
        Swatch(wheel, customSeed(s.hue ?: FIRST_CUSTOM_HUE, s.vivid), "Your own color", !fromWallpaper && s.hue != null, s.theme) {
            change { it.copy(systemColors = false, hue = it.hue ?: FIRST_CUSTOM_HUE) }
        }
    }
    Group(Modifier.padding(top = 24.dp)) {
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
private fun Swatch(fill: Brush, seed: Seed, name: String, on: Boolean, theme: Theme, pick: () -> Unit) {
    val dark = isDark(theme)
    val scheme = remember(seed.color, seed.style, dark, theme) { seed.scheme(dark, theme == Theme.Black) }
    Box(
        Modifier.size(60.dp).clip(cookieShape(on)).background(fill).clickable(role = Role.RadioButton, onClick = pick)
            .semantics { contentDescription = name; selected = on },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(30.dp).background(scheme.primaryContainer, CircleShape), contentAlignment = Alignment.Center) {
            if (on) CompositionLocalProvider(LocalContentColor provides scheme.onPrimaryContainer) { Glyph(Icon.Check, modifier = Modifier.size(20.dp)) }
        }
    }
}
