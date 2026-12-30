package np.com.manjultamrakar.relay.mcp

import io.modelcontextprotocol.kotlin.sdk.server.StdioServerTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout
import kotlinx.io.asSink
import kotlinx.io.asSource
import kotlinx.io.buffered
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import np.com.manjultamrakar.relay.Relay
import np.com.manjultamrakar.relay.clipboard.Clipboard
import np.com.manjultamrakar.relay.clipboard.clipboard
import np.com.manjultamrakar.relay.direct.TailscaleStatus
import np.com.manjultamrakar.relay.testing.SimulatedNetwork
import np.com.manjultamrakar.relay.testing.pair
import np.com.manjultamrakar.relay.testing.testRelay
import np.com.manjultamrakar.relay.transfer.FolderDestination
import np.com.manjultamrakar.relay.transfer.Transfers
import np.com.manjultamrakar.relay.transfer.transfers
import java.io.BufferedReader
import java.io.File
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

private class Client(private val send: PipedOutputStream, private val receive: BufferedReader, var answer: String) {
    private var id = 0
    val questions = mutableListOf<String>()

    fun raw(line: String) { send.write((line + "\n").toByteArray()); send.flush() }

    suspend fun call(method: String, params: String): JsonObject {
        val mine = ++id
        raw("""{"jsonrpc":"2.0","id":$mine,"method":"$method","params":$params}""")
        while (true) {
            val m = Json.parseToJsonElement(runInterruptible { receive.readLine() }).jsonObject
            if (m["method"]?.jsonPrimitive?.content == "elicitation/create") {
                questions += m["params"]!!.jsonObject["message"]!!.jsonPrimitive.content
                raw("""{"jsonrpc":"2.0","id":${m["id"]},"result":{"action":"$answer"${if (answer == "accept") ",\"content\":{}" else ""}}}""")
            } else if (m["id"]?.jsonPrimitive?.content == "$mine") return m["result"]?.jsonObject ?: error("$m")
        }
    }

    suspend fun tool(name: String, vararg args: Pair<String, String>): String {
        val a = args.joinToString(",") { (k, v) -> Json.encodeToString(k) + ":" + Json.encodeToString(v) }
        val r = call("tools/call", """{"name":"$name","arguments":{$a}}""")
        return (if (r["isError"]?.jsonPrimitive?.content == "true") "!" else "") + r["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
    }

    suspend fun tools() = call("tools/list", "{}")["tools"]!!.jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content }.toSet()
}

class ToolsTest {
    private val dir = Files.createTempDirectory("relay-mcp").toRealPath().toFile()
    private val root = File(dir, "allowed").apply { mkdirs() }

    private fun test(files: Boolean = true, text: Boolean = true, ask: Boolean = true, canAsk: Boolean = true, tailnet: StateFlow<TailscaleStatus?>? = null, block: suspend (Client, Relay) -> Unit) = runBlocking(Dispatchers.IO) {
        val net = SimulatedNetwork()
        val me = testRelay("Assistant", net)
        val phone = testRelay("Phone", net, setOf(Clipboard.SEND, Transfers.SEND))
        me.start(); phone.start()
        phone.clipboard
        phone.transfers.receiveInto(FolderDestination(File(dir, "phone"))) { true }
        pair(me, phone)
        val toServer = PipedOutputStream()
        val fromServer = PipedInputStream(1 shl 16)
        val session = relayServer(me, if (files) listOf(root) else emptyList(), text, ask, tailnet)
            .createSession(StdioServerTransport(PipedInputStream(toServer, 1 shl 16).asSource().buffered(), PipedOutputStream(fromServer).asSink().buffered()))
        val c = Client(toServer, fromServer.bufferedReader(), "accept")
        try {
            withTimeout(10.seconds) {
                c.call("initialize", """{"protocolVersion":"2025-06-18","capabilities":{${if (canAsk) "\"elicitation\":{}" else ""}},"clientInfo":{"name":"t","version":"1"}}""")
                c.raw("""{"jsonrpc":"2.0","method":"notifications/initialized"}""")
                block(c, phone)
            }
        } finally {
            session.close()
            me.stop(); phone.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun byDefaultItCanOnlyLook() = test(files = false, text = false) { c, _ ->
        assertEquals(
            setOf("relay_list_devices", "relay_get_status", "relay_get_capabilities", "relay_test_connection", "relay_get_transfers", "relay_get_diagnostics", "relay_get_trace"),
            c.tools(),
        )
        assertTrue("\"Phone\"" in c.tool("relay_list_devices"))
        c.tool("relay_test_connection", "device" to "phone").let { assertTrue("\"Connected\"" in it && "\"packetsLost\"" in it, it) }
        assertTrue(c.tool("relay_test_connection", "device" to "nobody").startsWith("!"))
        assertTrue(c.tool("relay_test_connection").startsWith("!device is missing"))
        val events = Json.parseToJsonElement(c.tool("relay_get_diagnostics", "limit" to "5")).jsonArray
        assertTrue(events.size in 1..5)
        assertTrue("traceId" in c.tool("relay_get_trace", "traceId" to events[0].jsonObject["traceId"]!!.jsonPrimitive.content))
    }

    @Test
    fun sendsWhatThePersonConfirms() = test { c, phone ->
        val file = File(root, "notes.txt").apply { writeText("hello") }
        assertTrue("notes.txt" in c.tool("relay_send_file", "device" to "Phone", "path" to file.path))
        phone.transfers.all.first { it.isNotEmpty() }.single().await()
        assertEquals("hello", File(dir, "phone/notes.txt").readText())
        assertEquals("Sent to Phone.", c.tool("relay_send_text", "device" to "Phone", "text" to "a text"))
        assertEquals("a text", phone.clipboard.history.value.single().content.text)
        assertTrue(file.path in c.questions[0] && "a text" in c.questions[1])

        c.answer = "decline"
        assertTrue(c.tool("relay_send_text", "device" to "Phone", "text" to "no").startsWith("!Not sent"))
        c.answer = "cancel"
        assertTrue(c.tool("relay_send_file", "device" to "Phone", "path" to file.path).startsWith("!Not sent"))
        assertEquals(1, phone.clipboard.history.value.size)
        assertEquals(1, phone.transfers.all.value.size)
    }

    @Test
    fun nothingLeavesTheAllowedFolders() = test { c, phone ->
        val secret = File(dir, "secret.txt").apply { writeText("secret") }
        File(dir, "allowed-not").mkdirs()
        File(dir, "allowed-not/x").writeText("x")
        Files.createSymbolicLink(File(root, "link").toPath(), secret.toPath())
        Files.createSymbolicLink(File(root, "folder").toPath(), dir.toPath())
        for (path in listOf(secret.path, "$root/../secret.txt", "$root/link", "$root/folder/secret.txt", "$dir/allowed-not/x", "secret.txt", "$root/none", "/etc/hosts", "\u0000")) {
            assertEquals("!that isn't a file or folder in an allowed place", c.tool("relay_send_file", "device" to "Phone", "path" to path), path)
        }
        File(root, "real.txt").writeText("ok")
        c.tool("relay_send_file", "device" to "Phone", "path" to root.path)
        val t = phone.transfers.all.first { it.isNotEmpty() }.single()
        assertEquals(listOf("allowed/real.txt"), t.files.map { it.path })
        t.await()
    }

    @Test
    fun saysWhetherItIsOnTheTailnetWithoutTheLink() {
        val status = MutableStateFlow<TailscaleStatus?>(TailscaleStatus.NeedsLogin("https://login.example/secret"))
        test(tailnet = status) { c, _ ->
            val asked = c.tool("relay_get_status")
            assertTrue("relay-mcp login" in asked && "secret" !in asked, asked)
            status.value = TailscaleStatus.Connected
            assertTrue("\"tailscale\": \"Connected\"" in c.tool("relay_get_status"))
        }
        test { c, _ -> assertTrue("tailscale" !in c.tool("relay_get_status")) }
    }

    @Test
    fun refusesWhenNobodyCanBeAsked() = test(canAsk = false) { c, phone ->
        assertTrue("--no-ask" in c.tool("relay_send_text", "device" to "Phone", "text" to "x"))
        assertEquals(0, phone.clipboard.history.value.size)
    }
}
