package com.tamrakar.relay.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.tamrakar.relay.TraceEvent
import com.tamrakar.relay.app.AppModel
import com.tamrakar.relay.app.explain
import kotlin.time.Clock
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds

/** How a device is connected, and what happened lately. */
@Composable
internal fun ConnectionScreen(model: AppModel, id: String, shell: Shell, close: () -> Unit) {
    val d = model.devices.collectAsState().value.firstOrNull { it.id.value == id } ?: return LaunchedEffect(Unit) { close() }
    val events = remember { mutableStateListOf<TraceEvent>() }
    LaunchedEffect(id) {
        model.relay.diagnostics.events.collect {
            if (it.peer == d.id.short) events.add(0, it)
            if (events.size > 100) events.removeAt(events.lastIndex)
        }
    }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        PageHeading(d.name, shell, close)
        LazyColumn(Modifier.widthIn(max = 880.dp), contentPadding = PaddingValues(bottom = 48.dp)) {
            item {
                Card {
                    SelectionContainer {
                        Column {
                            Fact("Now", describe(d))
                            d.path?.let { p ->
                                Fact("Network", p.networkInterface)
                                Fact("Found through", when (p.coordination) {
                                    "lan" -> "The local network"
                                    "system-tailscale" -> "Tailscale. The data doesn't go through it."
                                    "tailcat" -> "A public relay. The data doesn't go through it."
                                    null -> "Unknown"
                                    else -> p.coordination.orEmpty()
                                })
                            }
                            d.lastError?.let { Fact("Last problem", "${explain(it)} (${it.name})") }
                            Fact("Device ID", d.id.short)
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(24.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("The report holds no names, addresses or contents.", Modifier.weight(1f).padding(end = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FilledTonalButton({ model.copyReport(d) }) { Text("Copy report") }
                }
                Section("Lately")
                if (events.isEmpty()) Text("Nothing yet", Modifier.padding(36.dp, 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(events.toList()) { e ->
                Row(Modifier.fillMaxWidth().padding(36.dp, 8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(e.name.replace('.', ' ').replaceFirstChar { it.uppercase() })
                        Text(
                            listOfNotNull(e.error, e.durationMicros.microseconds.toString(), e.attributes["bytes"]?.toLongOrNull()?.let(::size)).joinToString(" · "),
                            color = if (e.error != null && e.error != "Cancelled") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(ago((Clock.System.now().toEpochMilliseconds() - e.startedAtMillis).milliseconds), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun Fact(name: String, value: String) = Row(Modifier.padding(vertical = 4.dp)) {
    Text(name, Modifier.weight(0.4f), color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(value, Modifier.weight(0.6f))
}
