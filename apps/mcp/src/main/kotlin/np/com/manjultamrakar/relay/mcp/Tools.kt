package np.com.manjultamrakar.relay.mcp

import io.modelcontextprotocol.kotlin.sdk.server.ClientConnection
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.ElicitRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.ElicitResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.ToolAnnotations
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import np.com.manjultamrakar.relay.ConnectionState
import np.com.manjultamrakar.relay.ConnectionStatistics
import np.com.manjultamrakar.relay.Device
import np.com.manjultamrakar.relay.Relay
import np.com.manjultamrakar.relay.RelayException
import np.com.manjultamrakar.relay.TraceEvent
import np.com.manjultamrakar.relay.clipboard.ClipContent
import np.com.manjultamrakar.relay.clipboard.clipboard
import np.com.manjultamrakar.relay.direct.TailscaleStatus
import np.com.manjultamrakar.relay.transfer.Transfer
import np.com.manjultamrakar.relay.transfer.asSources
import np.com.manjultamrakar.relay.transfer.transfers
import java.io.File
import java.io.IOException
import java.nio.file.Path

private class Refused(message: String) : Exception(message)

private val json = Json { prettyPrint = true }

internal fun relayServer(relay: Relay, roots: List<File>, allowText: Boolean, ask: Boolean, tailnet: StateFlow<TailscaleStatus?>? = null): Server {
    val server = Server(
        Implementation("relay", VERSION),
        ServerOptions(ServerCapabilities(tools = ServerCapabilities.Tools(listChanged = false))),
    )

    fun tool(
        name: String, description: String, required: Map<String, String> = emptyMap(), optional: Map<String, String> = emptyMap(),
        readOnly: Boolean = true, run: suspend ClientConnection.(Map<String, String>) -> Any,
    ) = server.addTool(
        name, description,
        ToolSchema(
            properties = buildJsonObject {
                for ((k, v) in required + optional) put(k, buildJsonObject { put("type", "string"); put("description", v) })
            },
            required = required.keys.toList(),
        ),
        toolAnnotations = ToolAnnotations(readOnlyHint = readOnly, destructiveHint = false, openWorldHint = !readOnly),
    ) { request ->
        fun result(text: String, failed: Boolean) = CallToolResult(listOf(TextContent(text)), isError = failed)
        try {
            val args = request.arguments.orEmpty().mapValues { (_, v) -> (v as? JsonPrimitive)?.contentOrNull ?: throw Refused("arguments must be text") }
            (required.keys - args.keys).firstOrNull()?.let { throw Refused("$it is missing") }
            result(run(args).let { if (it is String) it else json.encodeToString(it as kotlinx.serialization.json.JsonElement) }, false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Refused) {
            result(e.message!!, true)
        } catch (e: RelayException) {
            result("${e.error.name}: ${e.error.message}", true)
        } catch (_: Exception) {
            result("That failed inside Relay.", true)
        }
    }

    suspend fun ClientConnection.confirm(question: String) {
        if (!ask) return
        val answer = try {
            createElicitation(question, ElicitRequestParams.RequestedSchema(properties = emptyMap()))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            throw Refused("Not sent: this MCP client can't ask the person to confirm. They can start relay-mcp with --no-ask to allow sending without a question.")
        }
        if (answer.action != ElicitResult.Action.Accept) throw Refused("Not sent: the person said no.")
    }

    val which = mapOf("device" to "Name of a paired device, or the start of its ID")

    tool("relay_list_devices", "Lists the person's paired devices and whether each is connected.") {
        buildJsonArray { relay.devices.value.forEach { add(describe(it)) } }
    }
    tool("relay_get_status", "Says whether Relay runs, and what this server is allowed to do.") {
        buildJsonObject {
            put("state", relay.state.value.name)
            put("devices", relay.devices.value.size)
            put("connected", relay.devices.value.count { it.state == ConnectionState.Connected })
            put("maySendFilesFrom", buildJsonArray { roots.forEach { add(JsonPrimitive(it.path)) } })
            put("maySendText", allowText)
            put("asksBeforeSending", ask)
            if (tailnet != null) put("tailscale", describe(tailnet.value))
        }
    }
    tool("relay_get_capabilities", "Lists what a connected device offers.", which) { a ->
        val d = relay.find(a.getValue("device"))
        buildJsonObject {
            put("device", d.name)
            put("connected", d.state == ConnectionState.Connected)
            put("services", buildJsonArray { d.services.sorted().forEach { add(JsonPrimitive(it)) } })
        }
    }
    tool("relay_test_connection", "Connects to a device directly and measures the round trip. Also gives the connection's totals so far, with packets lost among those sent, and how long its setup took. Sends no data.", which) { a ->
        val d = relay.find(a.getValue("device"))
        relay.connect(d.id)
        buildJsonObject {
            describe(relay.find(d.id.value)).forEach { (k, v) -> put(k, v) }
            relay.statistics(d.id)?.let { put("connection", describe(it)) }
        }
    }
    tool("relay_get_transfers", "Lists file transfers started since this server began.") {
        buildJsonArray { relay.transfers.all.value.forEach { add(describe(it, relay)) } }
    }
    tool(
        "relay_get_diagnostics", "Recent operations with durations and error names, for finding out why something failed. Holds no names, addresses or contents.",
        optional = mapOf("limit" to "How many, at most 200. The default is 50."),
    ) { a ->
        val n = (a["limit"] ?: "50").toIntOrNull()?.takeIf { it in 1..200 } ?: throw Refused("limit must be a number from 1 to 200")
        Json.encodeToJsonElement(relay.diagnostics.events.replayCache.takeLast(n))
    }
    tool("relay_get_trace", "All recent operations that belong to one trace.", mapOf("traceId" to "The traceId from relay_get_diagnostics")) { a ->
        val events: List<TraceEvent> = relay.diagnostics.events.replayCache.filter { it.traceId == a["traceId"] }
        if (events.isEmpty()) throw Refused("no such trace")
        Json.encodeToJsonElement(events)
    }

    if (allowText) tool("relay_send_text", "Puts text in a device's Relay clipboard list.", which + ("text" to "What to send"), readOnly = false) { a ->
        val d = relay.find(a.getValue("device"))
        val text = a.getValue("text")
        if (text.isBlank() || text.length > 100_000) throw Refused("text must have 1 to 100000 characters")
        confirm("Send this text to ${d.name}?\n\n${text.take(500)}${if (text.length > 500) "…\n\n(${text.length} characters)" else ""}")
        relay.clipboard.send(d.id, relay.clipboard.add(ClipContent(text)))
        "Sent to ${d.name}."
    }

    if (roots.isNotEmpty()) {
        tool(
            "relay_send_file", "Starts sending a file or folder straight to a device. Only from: ${roots.joinToString { it.path }}. Follow it with relay_get_transfers.",
            which + ("path" to "Absolute path"), readOnly = false,
        ) { a ->
            val d = relay.find(a.getValue("device"))
            val file = allowed(a.getValue("path"), roots)
            val sources = file.asSources()
            if (sources.isEmpty()) throw Refused("that folder is empty")
            if (sources.size > np.com.manjultamrakar.relay.transfer.Transfers.MAX_FILES) throw Refused("that folder has too many files")
            confirm("Send $file to ${d.name}?\n\n${sources.size} file(s), ${sources.sumOf { it.size }} bytes")
            describe(relay.transfers.send(d.id, sources), relay)
        }
        val id = mapOf("transfer" to "The ID from relay_get_transfers")
        tool("relay_pause_transfer", "Pauses a transfer.", id, readOnly = false) { a -> relay.transfer(a.getValue("transfer")).pause(); "Paused." }
        tool("relay_resume_transfer", "Continues a paused transfer.", id, readOnly = false) { a -> relay.transfer(a.getValue("transfer")).resume(); "Continuing." }
    }
    return server
}

internal fun allowed(path: String, roots: List<File>): File {
    val refusal = Refused("that isn't a file or folder in an allowed place")
    if (!File(path).isAbsolute) throw refusal
    val real: Path = try {
        File(path).toPath().toRealPath()
    } catch (_: IOException) {
        throw refusal
    } catch (_: IllegalArgumentException) {
        throw refusal
    }
    if (roots.none { real.startsWith(it.toPath().toRealPath()) }) throw refusal
    return real.toFile()
}

private fun Relay.find(text: String): Device {
    val all = devices.value
    val hits = all.filter { it.name.equals(text, true) }.ifEmpty { all.filter { text.length >= 4 && it.id.value.startsWith(text.lowercase()) } }
    return hits.singleOrNull() ?: throw Refused(if (hits.isEmpty()) "no paired device is called that" else "several devices match; use the ID")
}

private fun Relay.transfer(id: String): Transfer = transfers.all.value.firstOrNull { it.id == id && it.outgoing } ?: throw Refused("no such transfer")

private fun describe(s: TailscaleStatus?): String = when (s) {
    null -> "Connecting"
    TailscaleStatus.Connected -> "Connected"
    TailscaleStatus.NeedsApproval -> "The network's administrator has to approve this device."
    is TailscaleStatus.NeedsLogin -> "Not logged in. The person has to stop this server and run: relay-mcp login"
    TailscaleStatus.Failed -> "Failed to start"
}

private fun describe(s: ConnectionStatistics): JsonObject = buildJsonObject {
    put("bytesSent", s.bytesSent)
    put("bytesReceived", s.bytesReceived)
    put("packetsSent", s.packetsSent)
    put("packetsLost", s.packetsLost)
    for ((name, time) in listOf("roundTripMs" to s.roundTrip, "negotiationMs" to s.negotiation, "pathSearchMs" to s.pathSearch, "handshakeMs" to s.handshake)) {
        if (time != null) put(name, time.inWholeMicroseconds / 1000.0)
    }
}

private fun describe(d: Device): JsonObject = buildJsonObject {
    put("id", d.id.short)
    put("name", d.name)
    put("platform", d.platform.name)
    put("state", d.state.name)
    d.path?.let { p ->
        put("path", p.kind.name)
        p.medium?.let { put("thisDeviceUses", it.name) }
        p.ipv6?.let { put("ipVersion", if (it) 6 else 4) }
        p.roundTrip?.let { put("roundTripMs", it.inWholeMicroseconds / 1000.0) }
    }
    d.lastError?.let { put("lastError", it.message) }
}

private fun describe(t: Transfer, relay: Relay): JsonObject = buildJsonObject {
    val s = t.status.value
    put("id", t.id)
    put("to", relay.devices.value.firstOrNull { it.id == t.device }?.name ?: t.device.short)
    put("files", t.files.size)
    put("first", t.files.first().path)
    put("state", s.phase.name)
    put("bytesDone", s.bytesDone)
    put("bytesTotal", s.bytesTotal)
    s.error?.let { put("problem", it.message) }
}
