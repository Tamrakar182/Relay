import com.tamrakar.relay.FileStore
import com.tamrakar.relay.Relay
import com.tamrakar.relay.direct.direct
import com.tamrakar.relay.messaging.Messaging
import com.tamrakar.relay.messaging.messaging
import com.tamrakar.relay.rpc.CallMethods
import com.tamrakar.relay.rpc.handle
import com.tamrakar.relay.rpc.request
import com.tamrakar.relay.transfer.FolderDestination
import com.tamrakar.relay.transfer.Transfers
import com.tamrakar.relay.transfer.asSources
import com.tamrakar.relay.transfer.transfers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import java.io.File

@Serializable
data class Hello(val text: String)

/**
 * Two computers, one conversation:
 *
 *     sample host <folder>             prints a code, then answers
 *     sample guest <folder> <code>     pairs, says hello and sends this file
 *
 * The folder keeps the device's identity and what it receives.
 */
fun main(args: Array<String>): Unit = runBlocking {
    val folder = File(args.getOrElse(1) { error("host <folder>, or guest <folder> <code>") })
    val relay = Relay.create {
        namespace = "com.example.sample"
        store = FileStore(File(folder, "identity"))
        defaultPermissions = setOf(Messaging.SEND, Transfers.SEND, CallMethods)
        direct { lan() }
    }
    relay.start()

    if (args[0] == "host") {
        relay.messaging.on<Hello>("hello") { println("They say: ${it.payload.text}") }
        relay.handle<Int, Int>("double") { it * 2 }
        relay.transfers.receiveInto(FolderDestination(File(folder, "received"))) { offer ->
            println("Receiving ${offer.files.joinToString { it.path }}")
            true // a real app would ask
        }
        println(relay.pairing.createInvite().code)
        awaitCancellation()
    }

    val host = relay.pairing.accept(args[2]).device
    relay.messaging.send(host, "hello", Hello("Good morning"))
    println("Twice 21 is ${relay.request<Int, Int>(host, "double", 21)}")
    val file = File(folder, "note.txt").apply { writeText("Sent straight to you.\n") }
    relay.transfers.send(host, file.asSources()).await()
    println("Sent ${file.name}")
    relay.stop()
}
