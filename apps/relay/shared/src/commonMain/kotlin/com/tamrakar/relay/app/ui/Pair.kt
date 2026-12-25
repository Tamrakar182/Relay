package com.tamrakar.relay.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tamrakar.relay.Platform
import com.tamrakar.relay.app.AppModel
import com.tamrakar.relay.app.Ask
import com.tamrakar.relay.app.Joining
import com.tamrakar.relay.app.qr

/** Everything about pairing, from the code to the digits to compare. */
@Composable
internal fun PairScreen(model: AppModel, shell: Shell, close: () -> Unit) {
    val before = remember { model.devices.value.map { it.id }.toSet() }
    val devices by model.devices.collectAsState()
    val joining by model.joining.collectAsState()
    val question = model.questions.collectAsState().value.firstOrNull { it.ask is Ask.Pair }
    LaunchedEffect(devices, joining) { if (joining == null && devices.any { it.id !in before }) close() }
    LaunchedEffect(model) { model.seekNearby() }
    Column(Modifier.fillMaxSize()) {
        PageHeading("Pair a device", shell, close)
        val j = joining
        when {
            question != null -> Approve(question, model)
            j != null -> Join(j, model::stopJoining)
            else -> Codes(model, shell)
        }
    }
}

@Composable
private fun Message(title: String, content: @Composable () -> Unit) = Column(
    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
    Arrangement.spacedBy(24.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
) {
    Text(title, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
    content()
}

@Composable
private fun Approve(q: AppModel.Question, model: AppModel) {
    val request = (q.ask as Ask.Pair).request
    Message("Pair with ${request.name}?") {
        Text("Check that it shows the same code:")
        Digits(request.verificationCode)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TextButton({ model.answer(q, false) }) { Text("Decline") }
            Button({ model.answer(q, true) }) { Text("Codes match") }
        }
    }
}

@Composable
private fun Join(j: Joining, stop: () -> Unit) {
    if (j.problem != null) return Message("Couldn't pair") {
        Text(j.problem, Modifier.widthIn(max = 420.dp), textAlign = TextAlign.Center)
        Button(stop) { Text("Try again") }
    }
    Message(j.name?.let { "Waiting for $it" } ?: "Finding the other device") {
        if (j.code == null) LinearProgressIndicator(Modifier.width(240.dp)) else {
            Text("Check that it shows the same code, then approve it there:", textAlign = TextAlign.Center)
            Digits(j.code)
        }
        TextButton(stop) { Text("Cancel") }
    }
}

/** The code that a person compares on both devices. */
@Composable
private fun Digits(code: String) = Text(
    code.chunked(3).joinToString(" "),
    Modifier.background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(32.dp)).padding(32.dp, 20.dp),
    style = MaterialTheme.typography.displayMedium, fontFamily = FontFamily.Monospace,
    color = MaterialTheme.colorScheme.onPrimaryContainer,
)

@Composable
private fun Codes(model: AppModel, shell: Shell) {
    val scanner = shell.scanner
    // Whoever has a camera most likely wants to scan.
    var show by remember { mutableStateOf(scanner == null) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth > 640.dp
        val square = if (wide) minOf(maxHeight - 48.dp, maxWidth / 2 - 48.dp, 460.dp) else minOf(maxWidth - 48.dp, 400.dp)
        val picture: @Composable () -> Unit = {
            Box(Modifier.width(square).aspectRatio(1f), contentAlignment = Alignment.Center) {
                if (show) MyCode(model) else scanner?.invoke(Modifier.fillMaxSize().clip(RoundedCornerShape(32.dp))) { if (it.startsWith("relay://pair/")) model.accept(it) }
            }
        }
        val words: @Composable () -> Unit = {
            Column(Modifier.widthIn(max = 400.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Nearby(model)
                if (scanner != null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(!show, { show = false }, { Text("Scan a code") })
                    FilterChip(show, { show = true }, { Text("Show my code") })
                }
                if (show) {
                    Text("On the other device, press Pair and point its camera here. The code works once, for 5 minutes. Keep it private.")
                    FilledTonalButton(model::copyInvitation) { Text("Copy code") }
                } else Text("On the other device, press Pair and show its code. Then point this camera at it.")
                Text("Or paste a code from the other device", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleMedium)
                var typed by remember { mutableStateOf("") }
                OutlinedTextField(typed, { typed = it }, Modifier.fillMaxWidth(), label = { Text("Paste a code") }, singleLine = true)
                Button({ model.accept(typed) }, enabled = typed.isNotBlank()) { Text("Pair", maxLines = 1, overflow = TextOverflow.Clip) }
            }
        }
        if (wide) Row(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
            Arrangement.spacedBy(48.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
        ) { picture(); words() } else Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp, 8.dp),
            Arrangement.spacedBy(20.dp), Alignment.CenterHorizontally,
        ) { picture(); words() }
    }
}

@Composable
private fun Nearby(model: AppModel) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    val nearby by model.nearby.collectAsState()
    Text("Nearby", style = MaterialTheme.typography.titleMedium)
    if (nearby.isEmpty()) Text("Open this screen on another device on the same network and it appears here.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    for (d in nearby) FilledTonalButton({ model.pairNearby(d) }) {
        Glyph(if (d.platform == Platform.Android) Icon.Phone else Icon.Laptop)
        Text(d.name, Modifier.padding(start = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun MyCode(model: AppModel) {
    val invitation by model.invitation.collectAsState()
    var made by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        model.invite()
        onDispose(model::stopInviting)
    }
    LaunchedEffect(invitation) { if (invitation != null) made = true }
    val code = invitation?.code
    if (code != null) QrCode(code)
    else if (made) Button({ made = false; model.invite() }) { Text("Make a new code") }
    else CircularProgressIndicator()
}

@Composable
private fun QrCode(text: String) {
    val rows = remember(text) { qr(text) }
    // Always dark on white: many cameras can't read inverted codes.
    Canvas(Modifier.fillMaxSize().background(Color.White, RoundedCornerShape(24.dp)).padding(20.dp)) {
        val s = size.width / rows.size
        rows.forEachIndexed { y, row ->
            row.forEachIndexed { x, on -> if (on) drawRect(Color(0xFF1B1218), Offset(x * s, y * s), Size(s + 0.5f, s + 0.5f)) }
        }
    }
}
