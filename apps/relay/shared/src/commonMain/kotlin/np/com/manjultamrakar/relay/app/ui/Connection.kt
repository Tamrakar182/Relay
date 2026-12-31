package np.com.manjultamrakar.relay.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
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
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import np.com.manjultamrakar.relay.ConnectionStatistics
import np.com.manjultamrakar.relay.DataPath
import np.com.manjultamrakar.relay.TraceEvent
import np.com.manjultamrakar.relay.app.AppModel
import np.com.manjultamrakar.relay.app.explain
import np.com.manjultamrakar.relay.app.lossPercent
import np.com.manjultamrakar.relay.app.traffic

@Composable
internal fun ConnectionScreen(model: AppModel, id: String, shell: Shell, close: () -> Unit) {
    val d = model.devices.collectAsState().value.firstOrNull { it.id.value == id } ?: return LaunchedEffect(Unit) { close() }
    val events = remember { mutableStateListOf<TraceEvent>() }
    val traffic by remember(id) { model.relay.traffic(d.id) }.collectAsState(null)
    LaunchedEffect(id) {
        model.relay.diagnostics.events.collect {
            if (it.peer == d.id.short) events.add(0, it)
            if (events.size > 100) events.removeAt(events.lastIndex)
        }
    }
    val list = rememberLazyListState()
    Screen(d.name, shell, list::scrolled, close = close) { space ->
        LazyColumn(Modifier.fillMaxSize(), list, space) {
            item {
                SelectionContainer {
                    Group {
                            Fact("Now", describe(d))
                            d.path?.let { p ->
                                Fact("This device uses", networkName(p))
                                p.ipv6?.let { Fact("Address type", if (it) "IPv6" else "IPv4") }
                                Fact("Found through", when (p.coordination) {
                                    "lan" -> if (p.kind == DataPath.Kind.DirectInternet) "Its last known internet address" else "The local network"
                                    "system-tailscale", "tailscale" -> "Tailscale. The data doesn't go through it."
                                    "tailcat" -> "A public relay. The data doesn't go through it."
                                    null -> "Unknown"
                                    else -> p.coordination.orEmpty()
                                })
                            }
                            traffic?.let { t ->
                                Fact("Speed", "${size(t.sentPerSecond)}/s out, ${size(t.receivedPerSecond)}/s in")
                                t.totals.roundTrip?.let { Fact("Round trip", milliseconds(it)) }
                                Fact("Lost packets", "${lossPercent(t.totals)} of those sent from here")
                                setupTime(t.totals)?.let { Fact("Set up in", it) }
                            }
                            d.lastError?.let { Fact("Last problem", "${explain(it)} (${it.name})") }
                            Fact("Device ID", d.id.short)
                    }
                }
                Row(Modifier.fillMaxWidth().padding(margin, 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("The report holds no names, addresses or contents.", Modifier.weight(1f).padding(end = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    SoftButton({ model.copyReport(d) }) { Text("Copy report") }
                }
                Section("Lately")
                if (events.isEmpty()) Text("Nothing yet", Modifier.padding(margin, 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            rows(events.toList()) { e ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(e.name.replace('.', ' ').replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.titleSmall)
                        Text(
                            listOfNotNull(e.error, e.durationMicros.microseconds.toString(), e.attributes["bytes"]?.toLongOrNull()?.let(::size)).joinToString(", "),
                            color = if (e.error != null && e.error != "Cancelled") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(ago((Clock.System.now().toEpochMilliseconds() - e.startedAtMillis).milliseconds), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

internal fun networkName(p: DataPath): String = when (p.medium) {
    DataPath.Medium.WiFi -> "Wi-Fi (${p.networkInterface})"
    DataPath.Medium.Mobile -> "Mobile data (${p.networkInterface})"
    DataPath.Medium.Cable -> "Cable (${p.networkInterface})"
    null -> p.networkInterface
}

private fun milliseconds(d: Duration) = "${(d.inWholeMicroseconds / 100) / 10.0} ms"

private fun setupTime(s: ConnectionStatistics): String? {
    val parts = listOf("to agree" to s.negotiation, "to find a path" to s.pathSearch, "to encrypt" to s.handshake).mapNotNull { (what, time) -> time?.let { what to it } }
    if (parts.isEmpty()) return null
    return milliseconds(parts.fold(Duration.ZERO) { sum, (_, time) -> sum + time }) + parts.joinToString(prefix = " (", postfix = ")") { (what, time) -> "${milliseconds(time)} $what" }
}

@Composable
internal fun Fact(name: String, value: String) = Row(Modifier.fillMaxWidth().card().padding(margin, 12.dp), Arrangement.spacedBy(16.dp)) {
    Detail(name, Modifier.weight(0.42f))
    Text(steady(value), Modifier.weight(0.58f), style = MaterialTheme.typography.bodyMedium)
}
