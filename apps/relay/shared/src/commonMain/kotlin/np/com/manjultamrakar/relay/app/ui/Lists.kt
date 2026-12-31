package np.com.manjultamrakar.relay.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import np.com.manjultamrakar.relay.app.AppModel
import np.com.manjultamrakar.relay.app.Outcome
import np.com.manjultamrakar.relay.app.Parcel
import np.com.manjultamrakar.relay.app.Past
import np.com.manjultamrakar.relay.app.dateAndTime
import np.com.manjultamrakar.relay.app.explain
import np.com.manjultamrakar.relay.app.problemOf
import np.com.manjultamrakar.relay.clipboard.Clip
import np.com.manjultamrakar.relay.transfer.TransferStatus
import np.com.manjultamrakar.relay.transfer.TransferStatus.Phase

internal fun LazyListScope.transfers(model: AppModel, now: List<Parcel>, earlier: List<Past>, outgoing: Boolean, details: (String) -> Unit) {
    if (now.isEmpty() && earlier.isEmpty()) return
    item(key = "transfers/$outgoing") {
        Row(Modifier.padding(end = 16.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { Section(if (outgoing) "Sent" else "Received") }
            MorphTextButton({ model.clearFinished(outgoing) }) { Text("Clear finished") }
        }
    }
    segments(now.asReversed(), { "now/${it.id}" }, { details(it.id) }) { TransferRow(model, it) }
    if (earlier.isNotEmpty()) item(key = "earlier/$outgoing") { Section("Earlier") }
    segments(earlier, { "past/${it.id}/${it.atMillis}" }, { details(it.id) }) { PastRow(model, it) }
}

@Composable
internal fun transfersOf(model: AppModel, outgoing: Boolean): Pair<List<Parcel>, List<Past>> {
    val all by model.transfers.collectAsState()
    val history by model.history.collectAsState()
    val now = all.filter { it.outgoing == outgoing }
    val current = all.map { it.id }.toSet()
    return now to history.filter { it.outgoing == outgoing && it.id !in current }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun TransferRow(model: AppModel, t: Parcel) {
    val s by t.status.collectAsState()
    val saved by t.savedTo.collectAsState()
    val code by t.code.collectAsState()
    val history by model.history.collectAsState()
    val started by model.started.collectAsState()
    val at = if (s.phase.isFinal) history.firstOrNull { it.id == t.id }?.atMillis else started[t.id]
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val first = t.files.firstOrNull()?.path.orEmpty()
        Text(if (t.files.size > 1) "$first and ${t.files.size - 1} more" else first, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text((if (t.outgoing) "To " else "From ") + t.device + at?.let { " · ${shortTime(it)}" }.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (!s.phase.isFinal) {
            val part = if (s.bytesTotal > 0) s.bytesDone.toFloat() / s.bytesTotal else 0f
            LinearWavyProgressIndicator({ part }, Modifier.fillMaxWidth(), amplitude = { if (s.phase == Phase.Active) 1f else 0f })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                listOfNotNull(progressOf(t, s), code?.takeIf { s.phase == Phase.Waiting }?.let { "code $it" }).joinToString(" · "),
                Modifier.weight(1f).padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium,
            )
            if (t.canPause && s.phase == Phase.Paused) MorphTextButton(t::resume) { Text("Resume") }
            if (t.canPause && (s.phase == Phase.Active || s.phase == Phase.Waiting)) MorphTextButton(t::pause) { Text("Pause") }
            if (!s.phase.isFinal) MorphTextButton(t::cancel) { Text("Cancel") }
            if (s.phase == Phase.Completed && saved.size == 1) MorphTextButton({ model.open(saved.single()) }) { Text("Open") }
        }
    }
}

internal fun progressOf(t: Parcel, s: TransferStatus): String = when (s.phase) {
    Phase.Waiting -> s.error?.let(::explain) ?: "Waiting for the other device"
    Phase.Active -> listOfNotNull(
        "${size(s.bytesDone)} of ${size(s.bytesTotal)}",
        s.bytesPerSecond.takeIf { it > 0 }?.let { "${size(it)}/s" },
        s.remaining?.let { "${it.inWholeSeconds} s left" },
    ).joinToString(" · ")
    Phase.Paused -> "Paused at ${size(s.bytesDone)} of ${size(s.bytesTotal)}"
    Phase.Completed -> "Done · ${size(s.bytesTotal)}"
    Phase.Failed -> s.error?.let { problemOf(t, it) } ?: "Failed"
    Phase.Cancelled -> "Cancelled"
}

internal fun shortTime(millis: Long) = dateAndTime(millis, Clock.System.now().toEpochMilliseconds())

@Composable
private fun PastRow(model: AppModel, p: Past) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(if (p.count > 1) "${p.name} and ${p.count - 1} more" else p.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text((if (p.outgoing) "To " else "From ") + p.device, style = MaterialTheme.typography.bodyMedium, color = quiet)
            val what = when (p.outcome) {
                Outcome.Done -> size(p.bytes)
                Outcome.Failed -> "Failed"
                Outcome.Cancelled -> "Cancelled"
            }
            Text("$what · ${shortTime(p.atMillis)}", style = MaterialTheme.typography.bodyMedium, color = quiet)
        }
        p.location?.let { MorphTextButton({ model.open(it) }) { Text("Open") } }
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
    TabPage("Clipboard", modifier, { if (clips.any { !it.pinned }) MorphTextButton(model::clearClips) { Text("Clear") } }) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
            if (clips.isEmpty()) item {
                Nothing(Icon.Clipboard, "Nothing copied yet", "Text from your favorites lands here. You can also turn on clipboard sharing in Settings.")
            } else item {
                OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth().padding(margin, 0.dp, margin, 12.dp), label = { Text("Search") }, singleLine = true, shape = RoundedCornerShape(24.dp))
            }
            segments(shown, { it.id }) { ClipRow(model, it) }
        }
    }
}

@Composable
private fun ClipRow(model: AppModel, c: Clip) {
    var menu by remember { mutableStateOf(false) }
    Column {
        Text(c.content.text ?: "Image · ${size(c.content.image?.size?.toLong() ?: 0)}", maxLines = 4, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
        Detail((if (c.content.isUrl) "Link · " else "") + model.nameOf(c.origin) + if (c.pinned) " · Pinned" else "")
        Row(Modifier.fillMaxWidth(), Arrangement.End, Alignment.CenterVertically) {
            MorphTextButton({ model.copy(c) }) { Text("Copy") }
            Box {
                MorphTextButton({ menu = true }) { Text("Send") }
                DropdownMenu(menu, { menu = false }) {
                    val devices by model.devices.collectAsState()
                    if (devices.isEmpty()) DropdownMenuItem({ Text("No favorites yet") }, {}, enabled = false)
                    for (d in devices) DropdownMenuItem({ Text(d.name) }, { menu = false; model.send(d.id, c) })
                }
            }
            MorphIconButton(
                Icon.Pin, if (c.pinned) "Unpin" else "Pin", { model.pin(c) },
                if (c.pinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            MorphIconButton(Icon.Close, "Remove", { model.remove(c) })
        }
    }
}
