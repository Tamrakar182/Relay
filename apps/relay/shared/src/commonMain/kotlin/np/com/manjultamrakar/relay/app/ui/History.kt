package np.com.manjultamrakar.relay.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import np.com.manjultamrakar.relay.app.AppModel
import np.com.manjultamrakar.relay.app.Parcel
import np.com.manjultamrakar.relay.app.Past

private sealed class Entry(val id: String, val key: String, val device: String) {
    class Now(val parcel: Parcel) : Entry(parcel.id, "now/${parcel.id}", parcel.device)
    class Earlier(val past: Past) : Entry(past.id, "past/${past.id}/${past.atMillis}", past.device)
}

internal fun matches(search: String, device: String, paths: List<String>) = device.contains(search, true) || paths.any { it.contains(search, true) }

private fun Entry.paths(inside: Map<String, List<String>>) = when (this) {
    is Entry.Now -> parcel.files.map { it.path }
    is Entry.Earlier -> inside[past.id] ?: listOf(past.name)
}

@Composable
internal fun HistoryScreen(model: AppModel, startWithSent: Boolean, shell: Shell, details: (String) -> Unit, close: () -> Unit) {
    var sent by rememberSaveable { mutableStateOf(startWithSent) }
    val field = rememberSearch()
    val searching = field.open
    var clearing by remember { mutableStateOf(false) }
    val transfers by model.transfers.collectAsState()
    val history by model.history.collectAsState()
    val current = transfers.map { it.id }.toSet()
    val all = transfers.filter { it.outgoing == sent }.asReversed().map(Entry::Now) + history.filter { it.outgoing == sent && it.id !in current }.map(Entry::Earlier)
    val inside by produceState(emptyMap<String, List<String>>(), searching, history) {
        if (searching) value = history.filter { it.count > 1 }.associate { p -> p.id to (model.filesOf(p)?.map { it.path } ?: listOf(p.name)) }
    }
    val search = field.query
    val shown = if (search.isEmpty()) all else all.filter { matches(search, it.device, it.paths(inside)) }
    val list = if (sent) "sent" else "received"
    val rows = rememberLazyListState()
    val actions = listOfNotNull(searchAction(field), if (all.isNotEmpty()) clearAction { clearing = true } else null)
    Screen("History", shell, rows::scrolled, close = close, search = field, searchHint = "File or device", actions = actions) { space ->
            LazyColumn(Modifier.fillMaxSize(), rows, space) {
                item(key = "which") { Box(Modifier.padding(start = margin, end = margin, bottom = 12.dp)) { Choice(listOf(true, false), sent, { if (it) "Sent" else "Received" }, { sent = it }) } }
                if (all.isEmpty()) item { Nothing(Icon.History, "Nothing $list yet", if (sent) "What you send is listed here." else "What others send you is listed here.") }
                else if (shown.isEmpty()) item { Nothing(Icon.Search, "No matches", "No $list file or device has \u201c$search\u201d in its name.") }
                rows(shown, { it.key }, { details(it.id) }) { e ->
                    when (e) {
                        is Entry.Now -> TransferRow(model, e.parcel)
                        is Entry.Earlier -> PastRow(model, e.past)
                    }
                }
            }
    }
    if (clearing) AlertDialog(
        { clearing = false },
        { MainButton({ clearing = false; model.clearFinished(sent) }) { Text("Clear") } },
        dismissButton = { QuietButton({ clearing = false }) { Text("Cancel") } },
        title = { Text("Clear the $list list?") },
        text = { Text("The files themselves stay where they are.") },
    )
}
