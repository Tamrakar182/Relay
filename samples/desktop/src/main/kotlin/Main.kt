import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import np.com.manjultamrakar.relay.FileStore
import np.com.manjultamrakar.relay.Relay
import np.com.manjultamrakar.relay.direct.direct
import np.com.manjultamrakar.relay.messaging.Messaging
import np.com.manjultamrakar.relay.messaging.messaging
import np.com.manjultamrakar.relay.rpc.CallMethods
import np.com.manjultamrakar.relay.rpc.handle
import np.com.manjultamrakar.relay.rpc.request
import np.com.manjultamrakar.relay.transfer.FolderDestination
import np.com.manjultamrakar.relay.transfer.Transfers
import np.com.manjultamrakar.relay.transfer.asSources
import np.com.manjultamrakar.relay.transfer.transfers
import java.io.File

@Serializable
data class Hello(val text: String)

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
            true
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
