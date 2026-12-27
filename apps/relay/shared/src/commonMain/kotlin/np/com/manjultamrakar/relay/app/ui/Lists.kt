package np.com.manjultamrakar.relay.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import np.com.manjultamrakar.relay.app.AppModel
import np.com.manjultamrakar.relay.app.Outcome
import np.com.manjultamrakar.relay.app.Past
import np.com.manjultamrakar.relay.app.explain
import np.com.manjultamrakar.relay.clipboard.Clip
import np.com.manjultamrakar.relay.transfer.Transfer
import np.com.manjultamrakar.relay.transfer.TransferStatus.Phase

@Composable
internal fun Card(content: @Composable () -> Unit) =
    Surface(Modifier.fillMaxWidth().padding(16.dp, 5.dp), RoundedCornerShape(24.dp), MaterialTheme.colorScheme.surfaceContainer) {
        Box(Modifier.padding(20.dp, 14.dp)) { content() }
    }

@Composable
internal fun TransfersScreen(model: AppModel, modifier: Modifier) {
    val all by model.transfers.collectAsState()
    val history by model.history.collectAsState()
    val current = all.map { it.id }.toSet()
    val earlier = history.filter { it.id !in current }
    LazyColumn(modifier, contentPadding = PaddingValues(bottom = 96.dp)) {
        item { Heading("Transfers") { if (all.isNotEmpty() || earlier.isNotEmpty()) TextButton(model::clearFinished) { Text("Clear finished") } } }
        if (all.isEmpty() && earlier.isEmpty()) item { Nothing(Icon.Transfers, "No transfers", "Files go straight to the other device. If there's no direct way, they stay here.") }
        items(all.asReversed(), { "${it.device}/${it.id}" }) { Card { TransferRow(model, it) } }
        if (earlier.isNotEmpty()) item { Section("Earlier") }
        items(earlier, { "past/${it.id}/${it.atMillis}" }) { Card { PastRow(model, it) } }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun TransferRow(model: AppModel, t: Transfer) {
    val s by t.status.collectAsState()
    val saved by t.savedTo.collectAsState()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val first = t.files.firstOrNull()?.path.orEmpty()
        Text(if (t.files.size > 1) "$first and ${t.files.size - 1} more" else first, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text((if (t.outgoing) "To " else "From ") + model.nameOf(t.device), color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (!s.phase.isFinal) {
            val part = if (s.bytesTotal > 0) s.bytesDone.toFloat() / s.bytesTotal else 0f
            LinearWavyProgressIndicator({ part }, Modifier.fillMaxWidth(), amplitude = { if (s.phase == Phase.Active) 1f else 0f })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                when (s.phase) {
                    Phase.Waiting -> s.error?.let(::explain) ?: "Waiting for the other device"
                    Phase.Active -> listOfNotNull(
                        "${size(s.bytesDone)} of ${size(s.bytesTotal)}",
                        s.bytesPerSecond.takeIf { it > 0 }?.let { "${size(it)}/s" },
                        s.remaining?.let { "${it.inWholeSeconds} s left" },
                    ).joinToString(" · ")
                    Phase.Paused -> "Paused at ${size(s.bytesDone)} of ${size(s.bytesTotal)}"
                    Phase.Completed -> "Done · ${size(s.bytesTotal)}"
                    Phase.Failed -> s.error?.let(::explain) ?: "Failed"
                    Phase.Cancelled -> "Cancelled"
                },
                Modifier.weight(1f).padding(vertical = 8.dp),
            )
            if (t.outgoing && s.phase == Phase.Paused) TextButton(t::resume) { Text("Resume") }
            if (t.outgoing && (s.phase == Phase.Active || s.phase == Phase.Waiting)) TextButton(t::pause) { Text("Pause") }
            if (!s.phase.isFinal) TextButton(t::cancel) { Text("Cancel") }
            if (s.phase == Phase.Completed && saved.size == 1) TextButton({ model.open(saved.single()) }) { Text("Open") }
        }
    }
}

@Composable
private fun PastRow(model: AppModel, p: Past) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(if (p.count > 1) "${p.name} and ${p.count - 1} more" else p.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text((if (p.outgoing) "To " else "From ") + p.device, color = quiet)
            val what = when (p.outcome) {
                Outcome.Done -> size(p.bytes)
                Outcome.Failed -> "Failed"
                Outcome.Cancelled -> "Cancelled"
            }
            Text("$what · ${ago((Clock.System.now().toEpochMilliseconds() - p.atMillis).milliseconds)}", color = quiet)
        }
        p.location?.let { TextButton({ model.open(it) }) { Text("Open") } }
    }
}

internal fun ago(d: Duration): String {
    fun of(n: Long, unit: String) = "$n $unit${if (n == 1L) "" else "s"} ago"
    return when {
        d < 1.minutes -> "Just now"
        d < 1.hours -> of(d.inWholeMinutes, "minute")
        d < 1.days -> of(d.inWholeHours, "hour")
        else -> of(d.inWholeDays, "day")
    }
}

@Composable
internal fun ClipboardScreen(model: AppModel, modifier: Modifier) {
    val clips by model.clips.collectAsState()
    var search by remember { mutableStateOf("") }
    val shown = clips.filter { search.isBlank() || it.content.text?.contains(search, true) == true }.sortedByDescending { it.pinned }
    LazyColumn(modifier, contentPadding = PaddingValues(bottom = 96.dp)) {
        item { Heading("Clipboard") { if (clips.any { !it.pinned }) TextButton(model::clearClips) { Text("Clear") } } }
        if (clips.isEmpty()) item {
            Nothing(Icon.Clipboard, "Nothing copied yet", "Send something from a device's card, or turn on clipboard sharing in Settings.")
        } else item {
            OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth().padding(16.dp, 4.dp), label = { Text("Search") }, singleLine = true, shape = RoundedCornerShape(24.dp))
        }
        items(shown, { it.id }) { Card { ClipRow(model, it) } }
    }
}

@Composable
private fun ClipRow(model: AppModel, c: Clip) {
    var menu by remember { mutableStateOf(false) }
    Column {
        Text(c.content.text ?: "Image · ${size(c.content.image?.size?.toLong() ?: 0)}", maxLines = 4, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                (if (c.content.isUrl) "Link · " else "") + model.nameOf(c.origin) + if (c.pinned) " · Pinned" else "",
                Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge,
            )
            TextButton({ model.copy(c) }) { Text("Copy") }
            Box {
                TextButton({ menu = true }) { Text("Send") }
                DropdownMenu(menu, { menu = false }) {
                    val devices by model.devices.collectAsState()
                    if (devices.isEmpty()) DropdownMenuItem({ Text("No paired devices") }, {}, enabled = false)
                    for (d in devices) DropdownMenuItem({ Text(d.name) }, { menu = false; model.send(d.id, c) })
                }
            }
            IconButton({ model.pin(c) }) {
                CompositionLocalProvider(LocalContentColor provides if (c.pinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant) {
                    Glyph(Icon.Pin, if (c.pinned) "Unpin" else "Pin")
                }
            }
            IconButton({ model.remove(c) }) { Glyph(Icon.Close, "Remove") }
        }
    }
}
