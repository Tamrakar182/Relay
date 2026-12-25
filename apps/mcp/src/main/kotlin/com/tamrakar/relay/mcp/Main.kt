package com.tamrakar.relay.mcp

import com.tamrakar.relay.FileStore
import com.tamrakar.relay.Relay
import com.tamrakar.relay.RelayException
import com.tamrakar.relay.direct.direct
import io.modelcontextprotocol.kotlin.sdk.server.StdioServerTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.asSink
import kotlinx.io.asSource
import kotlinx.io.buffered
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileLock
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.minutes

private const val USAGE = """Lets an AI assistant see your paired devices and, if you allow it, send to them.

  relay-mcp pair [code]    Pair a device, with a code from it or for it. Do this first.
  relay-mcp serve [options]    Speak MCP on standard input and output

Options for serve. Without them the assistant can only look.
  --files <folder>   Allow sending files from this folder. Can be repeated.
  --text             Allow sending text
  --no-ask           Don't ask before each send. Without this, sending needs an
                     MCP client that can show you the question.

The assistant can't read the clipboard, receive files or run anything.
RELAY_MCP_HOME sets where the identity is kept (default ~/.relay-mcp)."""

fun main(args: Array<String>) {
    // Only the protocol may use standard output, and libraries print to it.
    val out = System.out
    if (args.firstOrNull() == "serve") System.setOut(System.err)
    val code = try {
        when (args.firstOrNull()) {
            "pair" -> runBlocking { pair(args.getOrNull(1)) }
            "serve" -> runBlocking { serve(args.drop(1), out) }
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

// Kept here because Java closes an unreachable file, which would end the lock.
private var lock: FileLock? = null

private fun relay(): Relay {
    val home = File(System.getenv("RELAY_MCP_HOME") ?: "${System.getProperty("user.home")}/.relay-mcp").apply { mkdirs() }
    // Two processes with one identity would take each other's connections.
    lock = RandomAccessFile(File(home, ".lock"), "rw").channel.tryLock()
    require(lock != null) { "another relay-mcp is running. Stop it, or give this one its own RELAY_MCP_HOME." }
    return Relay.create {
        namespace = "com.tamrakar.relay.app"
        device { name = "Assistant on ${java.net.InetAddress.getLocalHost().hostName.substringBefore('.')}" }
        store = FileStore(home)
        // Paired devices may do nothing here.
        defaultPermissions = emptySet()
        approvePairing = { println("${it.name} is pairing. Code on both devices: ${it.verificationCode}"); true }
        direct { lan(); tailcat() }
    }
}

private suspend fun pair(code: String?) {
    val relay = relay()
    relay.start()
    try {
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

private suspend fun serve(args: List<String>, out: java.io.OutputStream) {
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
    val relay = relay()
    Runtime.getRuntime().addShutdownHook(Thread { runBlocking { relay.stop() } })
    relay.start()
    val done = CompletableDeferred<Unit>()
    val session = relayServer(relay, roots, text, ask).createSession(StdioServerTransport(System.`in`.asSource().buffered(), out.asSink().buffered()))
    session.onClose { done.complete(Unit) }
    done.await()
}
