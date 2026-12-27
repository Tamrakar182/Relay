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
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import np.com.manjultamrakar.relay.ConnectionState
import np.com.manjultamrakar.relay.app.AppModel
import np.com.manjultamrakar.relay.app.ShelfItem

@Composable
internal fun ShelfScreen(model: AppModel, shell: Shell, modifier: Modifier) {
    val mine by model.shelf.mine.collectAsState()
    val others by model.shelf.others.collectAsState()
    val devices by model.devices.collectAsState()
    var search by remember { mutableStateOf("") }
    var text by remember { mutableStateOf(false) }
    fun List<ShelfItem>.found() = filter { search.isBlank() || it.name.contains(search, true) || it.text?.contains(search, true) == true }
    LazyColumn(modifier, contentPadding = PaddingValues(bottom = 96.dp)) {
        item {
            Heading("Shelf")
            Row(Modifier.padding(24.dp, 0.dp, 24.dp, 12.dp), Arrangement.spacedBy(8.dp)) {
                FilledTonalButton({ shell.pickFiles(null) }) { Text("Add files") }
                FilledTonalButton({ text = true }) { Text("Add text") }
            }
        }
        if (mine.isEmpty() && others.values.all { it.isEmpty() }) item {
            Nothing(Icon.Shelf, "Nothing here", "Put files and text here to reach them from your other devices. They stay on the device you add them on until another asks for them.")
        } else {
            if (mine.size + others.values.sumOf { it.size } > 4) item {
                OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth().padding(16.dp, 4.dp), label = { Text("Search") }, singleLine = true, shape = RoundedCornerShape(24.dp))
            }
            val here = mine.found()
            if (here.isNotEmpty()) item { Section("On this device") }
            items(here, { it.id }) { Card { Mine(model, it) } }
            for (d in devices) {
                val list = others[d.id].orEmpty().found()
                if (list.isEmpty()) continue
                val on = d.state == ConnectionState.Connected
                item { Section(if (on) "On ${d.name}" else "On ${d.name}, offline") }
                items(list, { "${d.id.value}/${it.id}" }) { i ->
                    Card {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            About(i, Modifier.weight(1f))
                            if (i.text != null) TextButton({ model.copy(i) }) { Text("Copy") }
                            else TextButton({ model.fetch(d.id, i) }, enabled = on) { Text("Get") }
                        }
                    }
                }
            }
        }
    }
    if (text) TextDialog("Put on the shelf", "", "Add", { text = false }, model::shelveText)
}

@Composable
private fun About(i: ShelfItem, modifier: Modifier = Modifier) = Column(modifier) {
    Text(i.text ?: i.name, maxLines = if (i.text != null) 4 else 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
    val left = i.expiresAtMillis?.let { (it - Clock.System.now().toEpochMilliseconds()).milliseconds }
    val until = when {
        left == null -> "Kept"
        left < 1.days -> "Goes today"
        else -> ((left + 12.hours).inWholeDays).let { "Goes in $it day${if (it == 1L) "" else "s"}" }
    }
    Text(if (i.text != null) until else "${size(i.size)} · $until", color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Mine(model: AppModel, i: ShelfItem) = Column {
    var menu by remember { mutableStateOf(false) }
    About(i)
    Row(Modifier.fillMaxWidth(), Arrangement.End, Alignment.CenterVertically) {
        if (i.text != null) TextButton({ model.copy(i) }) { Text("Copy") }
        Box {
            TextButton({ menu = true }) { Text("Send") }
            DropdownMenu(menu, { menu = false }) {
                val devices by model.devices.collectAsState()
                if (devices.isEmpty()) DropdownMenuItem({ Text("No paired devices") }, {}, enabled = false)
                for (d in devices) DropdownMenuItem({ Text(d.name) }, { menu = false; model.send(d.id, i) })
            }
        }
        val kept = i.expiresAtMillis == null
        IconButton({ model.keep(i, !kept) }) {
            CompositionLocalProvider(LocalContentColor provides if (kept) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant) {
                Glyph(Icon.Pin, if (kept) "Let it expire" else "Keep")
            }
        }
        IconButton({ model.unshelve(i) }) { Glyph(Icon.Close, "Remove") }
    }
}
