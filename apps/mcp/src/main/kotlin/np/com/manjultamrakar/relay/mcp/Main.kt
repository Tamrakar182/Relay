package np.com.manjultamrakar.relay.mcp

import io.modelcontextprotocol.kotlin.sdk.server.StdioServerTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.asSink
import kotlinx.io.asSource
import kotlinx.io.buffered
import np.com.manjultamrakar.relay.FileStore
import np.com.manjultamrakar.relay.Relay
import np.com.manjultamrakar.relay.RelayException
import np.com.manjultamrakar.relay.direct.direct
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileLock
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.minutes

private const val USAGE = """Lets an AI assistant see your paired devices and, if you allow it, send to them.

  relay-mcp pair [code]    Pair a device, with a code from it or for it. Do this first.
  relay-mcp serve [options]    Speak MCP on standard input and output
  relay-mcp login              Join your Tailscale network, before using --tailscale

Options for serve. Without them the assistant can only look.
  --files <folder>   Allow sending files from this folder. Can be repeated.
  --text             Allow sending text
  --no-ask           Don't ask before each send. Without this, sending needs an
                     MCP client that can show you the question.

Options for all three, to find devices over your Tailscale network too:
  --tailscale                Join it as a device of its own. login implies this.
  --tailscale-server <url>   Use your own control server, such as Headscale
RELAY_TAILSCALE_KEY can hold an auth key, to join without logging in.

The assistant can't read the clipboard, receive files or run anything.
RELAY_MCP_HOME sets where the identity is kept (default ~/.relay-mcp)."""

fun main(args: Array<String>) {
    val out = System.out
    if (args.firstOrNull() == "serve") System.setOut(System.err)
    val code = try {
        val rest = args.drop(1).toMutableList()
        val tailnet = tailnet(rest, implied = args.firstOrNull() == "login")
        when (args.firstOrNull()) {
            "pair" -> runBlocking { pair(rest, tailnet) }
            "serve" -> runBlocking { serve(rest, tailnet, out) }
            "login" -> runBlocking { login(rest, tailnet ?: Tailnet(TAILNET_NAME, null)) }
            else -> { println(USAGE); exitProcess(if (args.isEmpty() || args[0] in listOf("help", "--help")) 0 else 2) }
        }
        0
    } catch (e: IllegalArgumentException) {
        System.err.println("relay-mcp: ${e.message}")
        2
    } catch (e: RelayException) {
        System.err.println("relay-mcp: ${e.message}")
        1
    }
    exitProcess(code)
}

private const val TAILNET_NAME = "relay-mcp"

private fun tailnet(args: MutableList<String>, implied: Boolean): Tailnet? {
    val i = args.indexOf("--tailscale-server")
    val server = if (i < 0) null else {
        args.removeAt(i)
        requireNotNull(args.getOrNull(i)) { "--tailscale-server needs an address" }.also { args.removeAt(i) }
    }
    val wanted = args.remove("--tailscale") || implied
    require(wanted || server == null) { "--tailscale-server needs --tailscale" }
    return if (wanted) Tailnet(TAILNET_NAME, server) else null
}

private var lock: FileLock? = null

private fun relay(tailnet: Tailnet?): Relay {
    val home = File(System.getenv("RELAY_MCP_HOME") ?: "${System.getProperty("user.home")}/.relay-mcp").apply { mkdirs() }
    lock = RandomAccessFile(File(home, ".lock"), "rw").channel.tryLock()
    require(lock != null) { "another relay-mcp is running. Stop it, or give this one its own RELAY_MCP_HOME." }
    return Relay.create {
        namespace = "np.com.manjultamrakar.relay.app"
        device { name = "Assistant on ${java.net.InetAddress.getLocalHost().hostName.substringBefore('.')}" }
        store = FileStore(home)
        defaultPermissions = emptySet()
        approvePairing = { println("${it.name} is pairing. Code on both devices: ${it.verificationCode}"); true }
        direct { lan(); tailcat(); tailnet?.join(this) }
    }
}

private suspend fun login(args: List<String>, tailnet: Tailnet) {
    require(args.isEmpty()) { "unknown option: ${args.first()}" }
    val relay = relay(tailnet)
    relay.start()
    try {
        require(tailnet.awaitConnected()) { "not joined" }
    } finally {
        relay.stop()
    }
}

private suspend fun pair(args: List<String>, tailnet: Tailnet?) {
    require(args.size <= 1) { "pair takes one code" }
    val code = args.firstOrNull()
    val relay = relay(tailnet)
    relay.start()
    try {
        tailnet?.awaitConnected()
        if (code != null) {
            val r = relay.pairing.accept(code) { name, digits -> println("Waiting for $name. Code on both devices: $digits") }
            println("Paired with ${r.name}.")
            return
        }
        val before = relay.devices.value.map { it.id }.toSet()
        println("Anyone with this code can pair once in the next 5 minutes:\n${relay.pairing.createInvite().code}")
        val all = withTimeoutOrNull(5.minutes) { relay.devices.first { l -> l.any { it.id !in before } } }
        require(all != null) { "nobody used the code in time" }
        println("Paired with ${all.first { it.id !in before }.name}.")
    } finally {
        relay.stop()
    }
}

private suspend fun serve(args: List<String>, tailnet: Tailnet?, out: java.io.OutputStream) {
    val roots = mutableListOf<File>()
    var text = false
    var ask = true
    val rest = ArrayDeque(args)
    while (rest.isNotEmpty()) when (val a = rest.removeFirst()) {
        "--files" -> roots += File(requireNotNull(rest.removeFirstOrNull()) { "--files needs a folder" }).also { require(it.isDirectory) { "no such folder: $it" } }
        "--text" -> text = true
        "--no-ask" -> ask = false
        else -> throw IllegalArgumentException("unknown option: $a")
    }
    val relay = relay(tailnet)
    Runtime.getRuntime().addShutdownHook(Thread { runBlocking { relay.stop() } })
    relay.start()
    val done = CompletableDeferred<Unit>()
    val session = relayServer(relay, roots, text, ask, tailnet?.status).createSession(StdioServerTransport(System.`in`.asSource().buffered(), out.asSink().buffered()))
    session.onClose { done.complete(Unit) }
    done.await()
}
