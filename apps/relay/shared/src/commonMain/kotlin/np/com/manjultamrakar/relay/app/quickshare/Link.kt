package np.com.manjultamrakar.relay.app.quickshare

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.channels.produce
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.encodeToByteArray
import kotlinx.serialization.protobuf.ProtoBuf
import np.com.manjultamrakar.relay.Platform
import np.com.manjultamrakar.relay.RelayException
import np.com.manjultamrakar.relay.app.net.Connection
import np.com.manjultamrakar.relay.app.net.EOFException
import np.com.manjultamrakar.relay.app.net.Guard
import np.com.manjultamrakar.relay.app.net.IOException
import np.com.manjultamrakar.relay.app.net.Input
import np.com.manjultamrakar.relay.app.net.Output
import np.com.manjultamrakar.relay.app.net.P256Pair
import np.com.manjultamrakar.relay.app.net.blocking
import np.com.manjultamrakar.relay.app.net.sameBytes
import np.com.manjultamrakar.relay.app.net.sha512
import np.com.manjultamrakar.relay.currentPlatform
import np.com.manjultamrakar.relay.secureRandomBytes as randomBytes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalSerializationApi::class)
internal val protobuf = ProtoBuf { encodeDefaults = false }

@OptIn(ExperimentalSerializationApi::class)
internal inline fun <reified T> proto(value: T): ByteArray = protobuf.encodeToByteArray(value)

@OptIn(ExperimentalSerializationApi::class)
internal inline fun <reified T> parse(bytes: ByteArray): T = try {
    protobuf.decodeFromByteArray(bytes)
} catch (e: IllegalArgumentException) {
    broken("message", e)
} catch (e: IndexOutOfBoundsException) {
    broken("message", e)
}

private class Gathered {
    private val parts = ArrayList<ByteArray>()
    var size = 0
        private set

    fun add(part: ByteArray) {
        parts += part
        size += part.size
    }

    fun all() = ByteArray(size).also { all ->
        var at = 0
        for (part in parts) {
            part.copyInto(all, at)
            at += part.size
        }
    }
}

internal sealed interface Event {
    class Data(val payload: Long, val bytes: ByteArray) : Event {
        val sharing by lazy { parse<SharingFrame>(bytes).v1 ?: broken("sharing frame") }
    }
    class Chunk(val payload: Long, val offset: Long, val body: ByteArray, val last: Boolean) : Event
    data object Cancelled : Event
    data object Goodbye : Event
}

internal class Link private constructor(private val socket: Connection, private val input: Input, private val output: Output, private val keys: SessionKeys, val peer: Endpoint) {
    private val writing = Guard()
    private var sent = 0
    private var received = 0
    private val buffers = HashMap<Long, Gathered>()
    val code get() = keys.code
    val authentication get() = keys.authentication

    private fun write(message: Offline) = writing.locked {
        output.writeFrame(keys.seal(proto(NumberedMessage(proto(OfflineFrame(V1, message)), ++sent))))
    }

    fun sendChunk(id: Long, type: Int, total: Long, offset: Long, body: ByteArray?, last: Boolean) =
        write(Offline(Offline.PAYLOAD, payload = PayloadTransfer(PayloadTransfer.DATA, PayloadHeader(id, type, total, false), PayloadChunk(if (last) PayloadChunk.LAST else 0, offset, body))))

    fun sendBytes(id: Long, bytes: ByteArray) {
        sendChunk(id, PayloadHeader.BYTES, bytes.size.toLong(), 0, bytes, last = false)
        sendChunk(id, PayloadHeader.BYTES, bytes.size.toLong(), bytes.size.toLong(), null, last = true)
    }

    fun send(frame: Sharing) = sendBytes(newPayloadId(), proto(SharingFrame(V1, frame)))

    fun sayGoodbye() = write(Offline(Offline.DISCONNECTION, disconnection = Disconnection()))

    private fun read(): Offline {
        val numbered = parse<NumberedMessage>(keys.open(input.readFrame(MAX_FRAME)))
        if (numbered.number != ++received) broken("order")
        return parse<OfflineFrame>(numbered.message ?: broken("message")).v1 ?: broken("frame")
    }

    suspend fun <T> talk(block: suspend CoroutineScope.(ReceiveChannel<Event>) -> T): T = coroutineScope {
        launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                socket.close()
            }
        }
        val events = listen()
        launch(blocking) {
            while (true) {
                delay(10.seconds)
                try {
                    write(Offline(Offline.KEEP_ALIVE, keepAlive = KeepAlive(false)))
                } catch (_: IOException) {
                    return@launch
                }
            }
        }
        withContext(blocking) { block(events) }.also { coroutineContext.cancelChildren() }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun CoroutineScope.listen(): ReceiveChannel<Event> = produce(blocking, capacity = 4) {
        socket.timeoutMillis = 60_000
        try {
            forward()
        } catch (_: EOFException) {
            return@produce
        } catch (e: IOException) {
            close(e)
        } catch (e: RelayException) {
            close(e)
        }
    }

    private suspend fun SendChannel<Event>.forward() {
        while (true) {
            val message = read()
            when (message.type) {
                Offline.KEEP_ALIVE -> if (message.keepAlive?.ack != true) write(Offline(Offline.KEEP_ALIVE, keepAlive = KeepAlive(true)))
                Offline.DISCONNECTION -> {
                    send(Event.Goodbye)
                    return
                }
                Offline.PAYLOAD -> message.payload?.let { eventIn(it) }?.let { send(it) }
            }
        }
    }

    private fun eventIn(p: PayloadTransfer): Event? {
        val id = p.header?.id ?: broken("payload")
        if (p.packet == PayloadTransfer.CONTROL) return Event.Cancelled
        val chunk = p.chunk ?: return null
        val last = (chunk.flags ?: 0) and PayloadChunk.LAST != 0
        val body = chunk.body ?: ByteArray(0)
        if (p.header.type == PayloadHeader.FILE) return Event.Chunk(id, chunk.offset ?: 0, body, last)
        if (p.header.type != PayloadHeader.BYTES) return null
        if (id !in buffers && buffers.size >= MAX_BUFFERS) broken("payloads")
        val buffer = buffers.getOrPut(id) { Gathered() }
        if ((chunk.offset ?: 0) != buffer.size.toLong() || buffer.size + body.size > MAX_BYTES) broken("chunk")
        buffer.add(body)
        if (!last) return null
        buffers.remove(id)
        return Event.Data(id, buffer.all())
    }

    suspend fun finish(events: ReceiveChannel<Event>): Boolean {
        try {
            sayGoodbye()
        } catch (_: IOException) {
        }
        return withTimeoutOrNull(15.seconds) {
            for (e in events) {
                if (e is Event.Goodbye) break
                if (e is Event.Cancelled) return@withTimeoutOrNull false
            }
            true
        } ?: false
    }

    companion object {
        private const val BUFFER = 256 * 1024
        private const val MAX_PLAIN = 64 * 1024
        private const val MAX_FRAME = 5 * 1024 * 1024
        private const val MAX_BYTES = 4 * 1024 * 1024
        private const val MAX_BUFFERS = 8
        private const val P256_SHA512 = 100
        private const val NEXT_PROTOCOL = "AES_256_CBC-HMAC_SHA256"
        private const val ANDROID = 1
        private const val APPLE = 4
        private const val WINDOWS = 3
        private const val LINUX = 100
        private val system = when (currentPlatform) {
            Platform.Android -> ANDROID
            Platform.MacOS, Platform.Ios -> APPLE
            Platform.Windows -> WINDOWS
            else -> LINUX
        }

        private fun Output.writeFrame(bytes: ByteArray) {
            writeInt(bytes.size)
            write(bytes)
            flush()
        }

        private fun Input.readFrame(max: Int): ByteArray {
            val size = readInt()
            if (size !in 0..max) broken("frame of $size bytes")
            return ByteArray(size).also(::readFully)
        }

        private fun hello() = proto(OfflineFrame(V1, Offline(Offline.CONNECTION_RESPONSE, connectionResponse = ConnectionResponse(0, ConnectionResponse.ACCEPT, SystemInfo(system)))))

        private fun Input.readHello() {
            val answer = parse<OfflineFrame>(readFrame(MAX_PLAIN)).v1
            if (answer?.type != Offline.CONNECTION_RESPONSE || answer.connectionResponse?.response != ConnectionResponse.ACCEPT) broken("connection refused")
        }

        fun connect(socket: Connection, id: String, me: Endpoint, them: Endpoint): Link {
            socket.timeoutMillis = 15_000
            val input = Input(socket, BUFFER)
            val output = Output(socket, BUFFER)
            val request = ConnectionRequest(id, me.name, listOf(ConnectionRequest.WIFI_LAN), me.encode(), 10_000, 30_000)
            output.writeFrame(proto(OfflineFrame(V1, Offline(Offline.CONNECTION_REQUEST, connectionRequest = request))))
            val mine = P256Pair()
            val finish = proto(UkeyMessage(UkeyMessage.CLIENT_FINISH, proto(ClientFinished(encoded(mine.public)))))
            val start = proto(UkeyMessage(UkeyMessage.CLIENT_INIT, proto(ClientInit(1, randomBytes(32), listOf(CipherCommitment(P256_SHA512, sha512(finish))), NEXT_PROTOCOL))))
            output.writeFrame(start)
            val reply = input.readFrame(MAX_PLAIN)
            val chosen = parse<UkeyMessage>(reply).let { if (it.type == UkeyMessage.SERVER_INIT && it.data != null) parse<ServerInit>(it.data) else broken("key exchange") }
            if (chosen.version != 1 || chosen.random?.size != 32 || chosen.cipher != P256_SHA512) broken("key exchange")
            val keys = SessionKeys(mine, pointIn(chosen.publicKey ?: broken("public key")), start, reply, server = false)
            output.writeFrame(finish)
            output.writeFrame(hello())
            input.readHello()
            return Link(socket, input, output, keys, them)
        }

        fun accept(socket: Connection): Link {
            socket.timeoutMillis = 10_000
            val input = Input(socket, BUFFER)
            val output = Output(socket, BUFFER)
            val request = parse<OfflineFrame>(input.readFrame(MAX_PLAIN)).v1?.connectionRequest ?: broken("connection request")
            val peer = request.endpointInfo?.let(Endpoint::decode) ?: broken("endpoint")
            val start = input.readFrame(MAX_PLAIN)
            val offered = parse<UkeyMessage>(start).let { if (it.type == UkeyMessage.CLIENT_INIT && it.data != null) parse<ClientInit>(it.data) else broken("key exchange") }
            val commitment = offered.commitments.firstOrNull { it.cipher == P256_SHA512 }?.commitment
            if (offered.version != 1 || offered.random?.size != 32 || offered.nextProtocol != NEXT_PROTOCOL || commitment == null) broken("key exchange")
            val mine = P256Pair()
            val reply = proto(UkeyMessage(UkeyMessage.SERVER_INIT, proto(ServerInit(1, randomBytes(32), P256_SHA512, encoded(mine.public)))))
            output.writeFrame(reply)
            val finish = input.readFrame(MAX_PLAIN)
            if (!sameBytes(sha512(finish), commitment)) broken("commitment")
            val theirs = parse<UkeyMessage>(finish).let { if (it.type == UkeyMessage.CLIENT_FINISH && it.data != null) parse<ClientFinished>(it.data).publicKey else null } ?: broken("public key")
            val keys = SessionKeys(mine, pointIn(theirs), start, reply, server = true)
            input.readHello()
            output.writeFrame(hello())
            return Link(socket, input, output, keys, peer)
        }
    }
}
