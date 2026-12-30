package np.com.manjultamrakar.relay.cli

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import np.com.manjultamrakar.relay.ConnectionState
import np.com.manjultamrakar.relay.Device
import np.com.manjultamrakar.relay.FileStore
import np.com.manjultamrakar.relay.Relay
import np.com.manjultamrakar.relay.RelayException
import np.com.manjultamrakar.relay.clipboard.ClipContent
import np.com.manjultamrakar.relay.clipboard.Clipboard
import np.com.manjultamrakar.relay.clipboard.DesktopClipboard
import np.com.manjultamrakar.relay.clipboard.clipboard
import np.com.manjultamrakar.relay.direct.direct
import np.com.manjultamrakar.relay.messaging.Messaging
import np.com.manjultamrakar.relay.messaging.messaging
import np.com.manjultamrakar.relay.messaging.send
import np.com.manjultamrakar.relay.messaging.subscribe
import np.com.manjultamrakar.relay.transfer.FolderDestination
import np.com.manjultamrakar.relay.transfer.Transfers
import np.com.manjultamrakar.relay.transfer.asSources
import np.com.manjultamrakar.relay.transfer.transfers
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileLock
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.minutes

private const val USAGE = """Usage: relay [options] <command>

  invite                        Print an invitation and wait for a device to use it
  accept <code>                 Pair with the device that made the invitation
  devices                       List paired devices
  remove <device>               Unpair a device
  send <device> <path>...       Send files and folders
  message <device> <text>       Send a text message
  receive <folder> [--invite]   Accept files and messages until stopped
  copy <device> [text]          Send text, or what's on the clipboard, to a device
  clipboard                     Share the clipboard with connected devices until
                                stopped. Copies made here are sent on macOS only.
                                Entries marked secret by password managers aren't.

A device is its name or the start of its ID. Devices paired here may send
files, messages and clipboard entries, which are only accepted while `receive`
or `clipboard` runs.

Options:
  --lan-only        Don't use Tailcat to find devices on other networks
  --tailcat-only    Don't use the local network
  --tailscale       Also find devices over your Tailscale network. The first time,
                    this prints a link to log in with.
  --tailscale-only  Find devices only there
  --tailscale-server <url>
                    Use your own control server, such as Headscale
  --trace <file>    Save a diagnostic trace, without names or contents, at the end

RELAY_HOME sets where the identity is kept (default ~/.relay).
RELAY_TAILSCALE_KEY can hold an auth key, to join without logging in."""

private class UsageException(message: String) : Exception(message)

fun main(args: Array<String>) {
    val code = try {
        runBlocking { run(args.toMutableList()) }
        0
    } catch (e: UsageException) {
        System.err.println("${e.message}\n\n$USAGE")
        2
    } catch (e: RelayException) {
        System.err.println("relay: ${e.message}")
        1
    }
    exitProcess(code)
}

private fun MutableList<String>.option(name: String): String? {
    val i = indexOf(name)
    if (i < 0) return null
    removeAt(i)
    return if (i < size) removeAt(i) else throw UsageException("$name needs a value")
}

private var lock: FileLock? = null

private suspend fun run(args: MutableList<String>) {
    val trace = args.option("--trace")
    val lanOnly = args.remove("--lan-only")
    val tailcatOnly = args.remove("--tailcat-only")
    val tailscaleOnly = args.remove("--tailscale-only")
    val server = args.option("--tailscale-server")
    val tailnet = if (args.remove("--tailscale") || tailscaleOnly) Tailnet("relay-cli", server) else null
    val invite = args.remove("--invite")
    if (listOf(lanOnly, tailcatOnly, tailscaleOnly).count { it } > 1) throw UsageException("choose one of --lan-only, --tailcat-only and --tailscale-only")
    if (server != null && tailnet == null) throw UsageException("--tailscale-server needs --tailscale")
    val command = args.removeFirstOrNull() ?: throw UsageException("no command given")
    if (command in listOf("help", "--help", "-h")) return println(USAGE)
    val wanted = when (command) {
        "invite", "devices", "clipboard" -> 0..0
        "accept", "remove", "receive" -> 1..1
        "send" -> 2..Int.MAX_VALUE
        "message" -> 2..2
        "copy" -> 1..2
        else -> throw UsageException("unknown command: $command")
    }
    if (args.size !in wanted) throw UsageException("wrong number of arguments for $command")

    val home = File(System.getenv("RELAY_HOME") ?: "${System.getProperty("user.home")}/.relay").apply { mkdirs() }
    lock = RandomAccessFile(File(home, ".lock"), "rw").channel.tryLock()
    if (lock == null) throw UsageException("relay is already running with $home")

    val relay = Relay.create {
        namespace = "np.com.manjultamrakar.relay.app"
        store = FileStore(home)
        defaultPermissions = setOf(Messaging.SEND, Transfers.SEND, Clipboard.SEND)
        approvePairing = { println("${it.name} is pairing. Code on both devices: ${it.verificationCode}"); true }
        direct {
            if (!tailcatOnly && !tailscaleOnly) lan()
            if (!lanOnly && !tailscaleOnly) tailcat()
            tailnet?.join(this)
        }
    }
    fun finish() {
        runBlocking { relay.stop() }
        trace?.let { File(it).writeText(relay.diagnostics.export()) }
    }
    val hook = Thread { finish() }
    Runtime.getRuntime().addShutdownHook(hook)
    relay.start()
    try {
        if (command !in listOf("devices", "remove")) tailnet?.awaitConnected()
        kotlinx.coroutines.coroutineScope { execute(relay, command, args, invite) }
    } finally {
        Runtime.getRuntime().removeShutdownHook(hook)
        finish()
    }
}

private suspend fun CoroutineScope.execute(relay: Relay, command: String, args: List<String>, invite: Boolean) {
    when (command) {
        "invite" -> {
            val before = relay.devices.value.map { it.id }.toSet()
            printInvitation(relay)
            val d = withTimeoutOrNull(5.minutes) { relay.devices.first { l -> l.any { it.id !in before } } }
                ?: throw UsageException("nobody used the invitation in time")
            println("Paired with ${d.first { it.id !in before }.name}.")
        }
        "accept" -> relay.pairing.accept(args[0]) { name, code -> println("Waiting for $name. Code on both devices: $code") }.let { println("Paired with ${it.name}.") }
        "devices" -> relay.devices.value.forEach { println("${it.id.short}  ${it.platform}  ${it.name}") }
        "remove" -> relay.find(args[0]).let { relay.remove(it.id); println("Removed ${it.name}.") }
        "message" -> {
            val r = relay.send(relay.find(args[0]).id, "text", args[1])
            println("Delivered in ${r.took.inWholeMilliseconds} ms.")
        }
        "copy" -> {
            val content = args.getOrNull(1)?.let { ClipContent(it) } ?: DesktopClipboard().read() ?: throw UsageException("the clipboard is empty")
            val device = relay.find(args[0])
            relay.clipboard.send(device.id, relay.clipboard.add(content))
            println("Sent to ${device.name}.")
        }
        "clipboard" -> {
            relay.clipboard.sync(DesktopClipboard())
            launch {
                var last: String? = null
                relay.clipboard.history.collect { l ->
                    val c = l.firstOrNull()?.takeIf { it.id != last } ?: return@collect
                    last = c.id
                    println("${c.content.mimeType} from ${if (c.origin == relay.deviceId) "here" else c.origin.short}")
                }
            }
            println("Sharing the clipboard. Press Ctrl+C to stop.")
            awaitCancellation()
        }
        "send" -> {
            val device = relay.find(args[0])
            val files = args.drop(1).map(::File)
            files.firstOrNull { !it.exists() }?.let { throw UsageException("no such file: $it") }
            val t = relay.transfers.send(device.id, files.flatMap { it.asSources() })
            val shown = launch {
                t.status.map { s ->
                    if (s.phase.name == "Active") "${s.bytesDone * 20 / maxOf(1, s.bytesTotal) * 5}%" else "${s.phase}${s.error?.let { ": ${it.message}" }.orEmpty()}"
                }.distinctUntilChanged().collect(::println)
            }
            t.await()
            shown.cancel()
            val s = t.status.value
            println("Sent ${s.filesDone} file(s), ${s.bytesTotal} bytes.")
        }
        "receive" -> {
            relay.transfers.receiveInto(FolderDestination(File(args[0]))) { true }
            launch {
                val seen = mutableSetOf<String>()
                relay.clipboard.history.collect { l -> l.filter { seen.add(it.id) }.forEach { println("${it.content.mimeType} copied by ${it.origin.short}") } }
            }
            launch { relay.subscribe<String>("text").collect { m -> println("message from ${m.from.short}: ${m.payload}") } }
            launch {
                val seen = mutableSetOf<String>()
                relay.transfers.all.collect { l ->
                    for (t in l) if (seen.add("${t.device}/${t.id}")) launch {
                        try {
                            t.await()
                            t.savedTo.value.forEach { println("received $it") }
                        } catch (e: RelayException) {
                            println("transfer failed: ${e.message}")
                        }
                    }
                }
            }
            launch {
                relay.devices.map { l -> l.map(::describe) }.distinctUntilChanged().collect { l -> l.forEach(::println) }
            }
            if (invite) printInvitation(relay)
            println("Receiving into ${args[0]}. Press Ctrl+C to stop.")
            awaitCancellation()
        }
    }
}

private fun describe(d: Device): String {
    val p = d.path?.takeIf { d.state == ConnectionState.Connected } ?: return "${d.name}: ${d.state}"
    val network = listOfNotNull(p.networkInterface, p.medium?.name, p.ipv6?.let { if (it) "IPv6" else "IPv4" }).joinToString(" ")
    return "${d.name}: ${d.state}, ${p.kind} through $network, found by ${p.coordination}"
}

private suspend fun printInvitation(relay: Relay) {
    println("Anyone with this code can pair once in the next 5 minutes:\n${relay.pairing.createInvite().code}")
}

private fun Relay.find(text: String): Device {
    val all = devices.value
    val hits = all.filter { it.name.equals(text, true) }.ifEmpty { all.filter { it.id.value.startsWith(text.lowercase()) } }
    return hits.singleOrNull() ?: throw UsageException(if (hits.isEmpty()) "no paired device matches $text" else "$text matches several devices")
}
