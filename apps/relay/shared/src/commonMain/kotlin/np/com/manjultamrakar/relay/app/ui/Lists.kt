package np.com.manjultamrakar.relay.app.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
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
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import np.com.manjultamrakar.relay.app.AppModel
import np.com.manjultamrakar.relay.app.Outcome
import np.com.manjultamrakar.relay.app.Parcel
import np.com.manjultamrakar.relay.app.Past
import np.com.manjultamrakar.relay.app.dateAndTime
import np.com.manjultamrakar.relay.app.explain
import np.com.manjultamrakar.relay.app.lasting
import np.com.manjultamrakar.relay.app.problemOf
import np.com.manjultamrakar.relay.clipboard.Clip
import np.com.manjultamrakar.relay.transfer.TransferStatus
import np.com.manjultamrakar.relay.transfer.TransferStatus.Phase

@Composable
internal fun unfinishedOf(parcels: List<Parcel>): Set<String> {
    val ids = parcels.map { it.id }
    val found by remember(ids) {
        if (parcels.isEmpty()) flowOf(emptySet())
        else combine(parcels.map { p -> p.status.map { if (it.phase.isFinal) null else p.id }.distinctUntilChanged() }) { it.filterNotNull().toSet() }
    }.collectAsState(parcels.filter { !it.status.value.phase.isFinal }.map { it.id }.toSet())
    return found
}

internal fun LazyListScope.running(model: AppModel, title: String, parcels: List<Parcel>, details: (String) -> Unit) {
    if (parcels.isEmpty()) return
    item(key = "running") { Section(title) }
    rows(parcels.asReversed(), { "running/${it.id}" }, { details(it.id) }) { TransferRow(model, it) }
}

internal fun countOf(files: Int) = if (files == 1) "1 file" else "$files files"

private fun titleOf(first: String, count: Int) = first.substringAfterLast('/') + if (count > 1) " and ${count - 1} more" else ""

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Waves(part: Float, moving: Boolean) {
    val shown by animateFloatAsState(part, tween(200, easing = LinearEasing))
    LinearWavyProgressIndicator({ shown }, Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 2.dp), amplitude = { if (moving) 1f else 0f })
}

@Composable
private fun Record(path: String, count: Int, detail: String, bad: Boolean, part: Float? = null, moving: Boolean = false, actions: @Composable () -> Unit) =
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(iconFor(path).vector, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f)) {
            FileName(titleOf(path, count), style = MaterialTheme.typography.titleMedium)
            Detail(detail, color = if (bad) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            if (part != null) Waves(part, moving)
        }
        Row(verticalAlignment = Alignment.CenterVertically) { actions() }
    }

@Composable
internal fun TransferRow(model: AppModel, t: Parcel) {
    val s by t.status.collectAsState()
    val saved by t.savedTo.collectAsState()
    val code by t.code.collectAsState()
    val history by model.history.collectAsState()
    val whom = (if (t.outgoing) "To " else "From ") + t.device
    val at = if (s.phase.isFinal) history.firstOrNull { it.id == t.id }?.atMillis else null
    val detail = when (s.phase) {
        Phase.Completed -> listOfNotNull(whom, size(s.bytesTotal), at?.let(::shortTime))
        else -> listOfNotNull(whom, progressOf(t, s), code?.takeIf { s.phase == Phase.Waiting }?.let { "code $it" })
    }.joinToString(", ")
    val part = if (s.phase.isFinal) null else if (s.bytesTotal > 0) s.bytesDone.toFloat() / s.bytesTotal else 0f
    Record(t.files.firstOrNull()?.path.orEmpty(), t.files.size, detail, s.phase == Phase.Failed, part, s.phase == Phase.Active) {
        if (t.canPause && s.phase == Phase.Paused) GlyphButton(Icon.Play, "Resume", t::resume)
        if (t.canPause && (s.phase == Phase.Active || s.phase == Phase.Waiting)) GlyphButton(Icon.Pause, "Pause", t::pause)
        if (!s.phase.isFinal) GlyphButton(Icon.Close, "Cancel", t::cancel)
        if (s.phase == Phase.Completed && saved.size == 1) QuietButton({ model.open(saved.single()) }) { Text("Open") }
    }
}

internal fun briefProgress(t: Parcel, s: TransferStatus): String = when (s.phase) {
    Phase.Active -> listOfNotNull(
        "${if (s.bytesTotal > 0) s.bytesDone * 100 / s.bytesTotal else 0}%",
        s.bytesPerSecond.takeIf { it > 0 }?.let { "${size(it)}/s" },
        s.remaining?.let { "${lasting(it).replaceFirstChar(Char::lowercase)} left" },
    ).joinToString(", ")
    else -> progressOf(t, s)
}

internal fun progressOf(t: Parcel, s: TransferStatus): String = when (s.phase) {
    Phase.Waiting -> s.error?.let(::explain) ?: "Waiting for the other device"
    Phase.Active -> listOfNotNull(
        "${size(s.bytesDone)} of ${size(s.bytesTotal)}",
        s.bytesPerSecond.takeIf { it > 0 }?.let { "${size(it)}/s" },
        s.remaining?.let { "${lasting(it).replaceFirstChar(Char::lowercase)} left" },
    ).joinToString(", ")
    Phase.Paused -> "Paused at ${size(s.bytesDone)} of ${size(s.bytesTotal)}"
    Phase.Completed -> "Done, ${size(s.bytesTotal)}"
    Phase.Failed -> s.error?.let { problemOf(t, it) } ?: "Failed"
    Phase.Cancelled -> "Cancelled"
}

internal fun shortTime(millis: Long) = dateAndTime(millis, Clock.System.now().toEpochMilliseconds())

@Composable
internal fun PastRow(model: AppModel, p: Past) {
    val what = when (p.outcome) {
        Outcome.Done -> size(p.bytes)
        Outcome.Failed -> "failed"
        Outcome.Cancelled -> "cancelled"
    }
    Record(p.name, p.count, "${if (p.outgoing) "To" else "From"} ${p.device}, $what, ${shortTime(p.atMillis)}", p.outcome == Outcome.Failed) {
        p.location?.let { QuietButton({ model.open(it) }) { Text("Open") } }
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
internal fun ClipboardScreen(model: AppModel, shell: Shell, modifier: Modifier) {
    val clips by model.clips.collectAsState()
    val search = rememberSearch()
    val query = search.query
    val shown = clips.filter { query.isEmpty() || it.content.text?.contains(query, true) == true }.sortedByDescending { it.pinned }
    val list = rememberLazyListState()
    val actions = listOfNotNull(if (clips.isNotEmpty()) searchAction(search) else null, if (clips.any { !it.pinned }) clearAction(model::clearClips) else null)
    Screen("Clipboard", shell, list::scrolled, modifier, search = search, searchHint = "Search the clipboard", actions = actions) { space ->
        LazyColumn(Modifier.fillMaxSize(), list, space) {
            if (clips.isEmpty()) item {
                Nothing(Icon.Clipboard, "Nothing copied yet", "Text from your favorites lands here. You can also turn on clipboard sharing in Settings.")
            } else if (shown.isEmpty()) item { Nothing(Icon.Search, "No matches", "Nothing copied has \u201c$query\u201d in it.") }
            rows(shown, { it.id }, model::copy) { ClipRow(model, it) }
        }
    }
}

@Composable
private fun ClipRow(model: AppModel, c: Clip) {
    var menu by remember { mutableStateOf(false) }
    val devices by model.devices.collectAsState()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 8.dp), Arrangement.spacedBy(2.dp)) {
            Text(c.content.text ?: "Image, ${size(c.content.image?.size?.toLong() ?: 0)}", maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (c.pinned) Icon(Icon.Pin.vector, "Pinned", Modifier.size(16.dp), MaterialTheme.colorScheme.primary)
                Detail(model.nameOf(c.origin))
            }
        }
        QuietButton({ model.copy(c) }) { Text("Copy") }
        Box {
            GlyphButton(Icon.More, "More", { menu = true }, MaterialTheme.colorScheme.onSurfaceVariant)
            Menu(
                menu, { menu = false },
                devices.map { d -> MenuEntry(Icon.Send, "Send to ${d.name}") { model.send(d.id, c) } } + MenuEntry(Icon.Pin, if (c.pinned) "Unpin" else "Pin") { model.pin(c) },
                listOf(MenuEntry(Icon.Trash, "Remove", danger = true) { model.remove(c) }),
            )
        }
    }
}
