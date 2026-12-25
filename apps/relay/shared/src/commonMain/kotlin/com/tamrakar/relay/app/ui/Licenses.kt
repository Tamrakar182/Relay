package com.tamrakar.relay.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.tamrakar.relay.app.resources.Res
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Written by scripts/licenses.py. */
@Serializable
internal class Licenses(val libraries: List<Library>, val texts: List<String>) {
    @Serializable
    class Library(val name: String, val version: String, val license: String, val text: Int, val parts: List<String> = emptyList(), val note: String = "")

    companion object {
        suspend fun load(): Licenses = Json.decodeFromString(Res.readBytes("files/licenses.json").decodeToString())
    }
}

@Composable
internal fun LicensesScreen(shell: Shell, close: () -> Unit) {
    val all by produceState<Licenses?>(null) { value = Licenses.load() }
    var open by remember { mutableStateOf<Licenses.Library?>(null) }
    val list = rememberLazyListState()
    val o = open
    shell.back(o != null) { open = null }
    Column(Modifier.fillMaxSize()) {
        PageHeading(o?.name ?: "Licenses", shell) { if (o != null) open = null else close() }
        val a = all ?: return@Column
        if (o != null) return@Column LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(24.dp, 0.dp, 24.dp, 48.dp)) {
            if (o.parts.isNotEmpty()) item { Text(o.parts.joinToString(", "), Modifier.padding(bottom = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(a.texts[o.text].split("\n\n")) { Text(it, Modifier.padding(bottom = 12.dp), style = MaterialTheme.typography.bodyMedium) }
        }
        LazyColumn(Modifier.fillMaxSize(), list, PaddingValues(bottom = 48.dp)) {
            item { Text("Relay is built with these ${a.libraries.size} libraries. Thank you to everyone who made them.", Modifier.padding(24.dp, 0.dp, 24.dp, 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(a.libraries) { l ->
                Row(Modifier.fillMaxWidth().clickable { open = l }.padding(24.dp, 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 16.dp)) {
                        Text(l.name, style = MaterialTheme.typography.titleMedium)
                        val more = listOf(l.version, l.note).filter { it.isNotEmpty() }.joinToString(" · ")
                        if (more.isNotEmpty()) Text(more, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(l.license, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}
