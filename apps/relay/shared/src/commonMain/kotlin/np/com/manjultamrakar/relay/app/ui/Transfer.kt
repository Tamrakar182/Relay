package np.com.manjultamrakar.relay.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import np.com.manjultamrakar.relay.app.AppModel
import np.com.manjultamrakar.relay.app.Outcome
import np.com.manjultamrakar.relay.app.Parcel
import np.com.manjultamrakar.relay.app.Past
import np.com.manjultamrakar.relay.app.PastFile
import np.com.manjultamrakar.relay.app.dateAndTime
import np.com.manjultamrakar.relay.app.lasting
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds

@Composable
internal fun TransferScreen(model: AppModel, id: String, shell: Shell, close: () -> Unit) {
    val history by model.history.collectAsState()
    val transfers by model.transfers.collectAsState()
    val past = history.firstOrNull { it.id == id }
    val running = transfers.firstOrNull { it.id == id }
    when {
        past != null -> Finished(model, past, shell, close)
        running != null -> Running(model, running, shell, close)
        else -> LaunchedEffect(Unit) { close() }
    }
}

@Composable
private fun Finished(model: AppModel, p: Past, shell: Shell, close: () -> Unit) {
    val files by produceState<List<PastFile>?>(emptyList(), p.listKey) { value = model.filesOf(p) }
    Details(title(p.name, p.count), files, p.count, shell, close, p.location?.let { { model.open(it) } }) {
        Fact("Status", when (p.outcome) {
            Outcome.Done -> "Done"
            Outcome.Failed -> p.problem ?: "Failed"
            Outcome.Cancelled -> "Cancelled"
        })
        Fact(if (p.outgoing) "To" else "From", p.device)
        p.startedAtMillis?.let { Fact("Started", exactTime(it)) }
        Fact(if (p.outcome == Outcome.Done) "Finished" else "Ended", exactTime(p.atMillis))
        p.startedAtMillis?.let { Fact("Took", lasting((p.atMillis - it).milliseconds)) }
        p.bytesPerSecond?.let { Fact("Average speed", "${size(it)}/s") }
        Fact("Size", size(p.bytes))
        if (p.savedIn.isNotEmpty()) Fact("Saved in", p.savedIn.joinToString("\n"))
    }
}

@Composable
private fun Running(model: AppModel, t: Parcel, shell: Shell, close: () -> Unit) {
    val s by t.status.collectAsState()
    val started by model.started.collectAsState()
    Details(title(t.files.first().path.substringAfterLast('/'), t.files.size), t.files.map { PastFile(it.path, it.size) }, t.files.size, shell, close, null) {
        Fact("Status", progressOf(t, s))
        Fact(if (t.outgoing) "To" else "From", t.device)
        started[t.id]?.let { Fact("Started", exactTime(it)) }
        Fact("Size", size(s.bytesTotal))
    }
}

private fun title(name: String, count: Int) = if (count == 1) name else "$count files"

private fun exactTime(millis: Long) = dateAndTime(millis, Clock.System.now().toEpochMilliseconds(), seconds = true)

@Composable
private fun Details(title: String, files: List<PastFile>?, count: Int, shell: Shell, close: () -> Unit, open: (() -> Unit)?, facts: @Composable () -> Unit) =
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        PageHeading(title, shell, close)
        LazyColumn(Modifier.widthIn(max = 880.dp), contentPadding = PaddingValues(bottom = 48.dp)) {
            item {
                SelectionContainer { Group { facts() } }
                if (open != null) MorphTonalButton(open, Modifier.padding(margin, 12.dp)) { Text("Open") }
                Section(if (count == 1) "File" else "$count files")
                if (files == null) Detail("The list of files wasn't kept for this transfer.", Modifier.padding(horizontal = margin))
            }
            segments(files.orEmpty()) { f ->
                Column {
                    Text(f.path, style = MaterialTheme.typography.titleSmall)
                    Detail(size(f.size))
                }
            }
        }
    }
