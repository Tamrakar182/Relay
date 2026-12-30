package np.com.manjultamrakar.relay.app.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.StateFlow
import np.com.manjultamrakar.relay.app.AppModel
import np.com.manjultamrakar.relay.app.Settings
import np.com.manjultamrakar.relay.app.TailnetStatus

@Composable
internal fun OtherNetworks(model: AppModel, s: Settings, status: StateFlow<TailnetStatus>, shell: Shell) {
    val now by status.collectAsState()
    val restart by model.restartNeeded.collectAsState()
    var editing by remember { mutableStateOf(false) }
    Section("Other networks")
    Group {
        Toggle(
            "Join Tailscale without its app",
            "Leave this off if the Tailscale app runs on your devices: Relay already uses it to find them, with no login. Otherwise Relay can join your network by itself. What you send never goes through it.",
            s.tailscale,
        ) { on -> model.change { it.copy(tailscale = on) } }
        if (s.tailscale) Tile({ editing = true }) {
            Text("Server", Modifier.padding(end = 16.dp), style = MaterialTheme.typography.titleMedium)
            Text(
                s.tailscaleServer.ifEmpty { "Tailscale" }.substringAfter("://"), Modifier.weight(1f), textAlign = TextAlign.End,
                style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        if (restart) RestartTile(shell) else if (s.tailscale) JoinState(now, model::say)
    }
    if (editing) ServerDialog(s.tailscaleServer, { editing = false }) { url -> model.change { it.copy(tailscaleServer = url) } }
}

@Composable
internal fun RestartTile(shell: Shell) = Tile {
    Detail("Quit Relay and open it again to apply this.", Modifier.weight(1f).padding(end = 16.dp))
    shell.quit?.let { quit -> MorphTonalButton(quit) { Text("Quit") } }
}

@Composable
private fun JoinState(status: TailnetStatus, say: (String) -> Unit) = Tile {
    val browser = LocalUriHandler.current
    Detail(
        when (status) {
            TailnetStatus.Off, TailnetStatus.Joining -> "Connecting to Tailscale"
            is TailnetStatus.NeedsLogin -> "Log in to add this device to your network."
            TailnetStatus.NeedsApproval -> "Your network's administrator has to approve this device."
            TailnetStatus.Connected -> "Connected to your network"
            TailnetStatus.Failed -> "Tailscale couldn't start. Check the server, then quit Relay and open it again."
        },
        Modifier.weight(1f).padding(end = 16.dp),
        if (status == TailnetStatus.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (status is TailnetStatus.NeedsLogin && isWebAddress(status.url)) MorphTonalButton({
        try {
            browser.openUri(status.url)
        } catch (_: IllegalArgumentException) {
            say("No browser could open the login page.")
        }
    }) { Text("Log in") }
}

@Composable
private fun ServerDialog(current: String, close: () -> Unit, save: (String) -> Unit) {
    var typed by remember { mutableStateOf(current) }
    val url = typed.trim().trimEnd('/')
    AlertDialog(
        close,
        { MorphButton({ close(); save(url) }, enabled = url.isEmpty() || isWebAddress(url)) { Text("Save") } },
        dismissButton = { MorphTextButton(close) { Text("Cancel") } },
        title = { Text("Server") },
        text = {
            OutlinedTextField(
                typed, { typed = it }, Modifier.fillMaxWidth(), label = { Text("Address of your Headscale server") },
                supportingText = { Text("Leave it empty to use Tailscale.") }, singleLine = true, shape = RoundedCornerShape(24.dp),
            )
        },
    )
}

internal fun isWebAddress(text: String): Boolean =
    listOf("https://", "http://").any { text.startsWith(it) && text.length > it.length } && text.none { it.isWhitespace() }
