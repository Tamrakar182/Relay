package np.com.manjultamrakar.relay

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import np.com.manjultamrakar.relay.protocol.FrameType
import np.com.manjultamrakar.relay.protocol.Hello
import np.com.manjultamrakar.relay.protocol.PairResponse
import np.com.manjultamrakar.relay.protocol.StreamOpen
import np.com.manjultamrakar.relay.protocol.Wire
import np.com.manjultamrakar.relay.protocol.WireError
import np.com.manjultamrakar.relay.protocol.readFrame
import np.com.manjultamrakar.relay.protocol.send
import np.com.manjultamrakar.relay.transport.Link
import np.com.manjultamrakar.relay.transport.LinkStatus
import np.com.manjultamrakar.relay.transport.RelayStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class VectorsTest {
    private val vectors = Json.parseToJsonElement(File("../../protocol/vectors.json").readText()).jsonObject
    private val frames = vectors.getValue("frames").jsonObject

    private class Memory(input: ByteArray = ByteArray(0)) : RelayStream {
        val out = ByteArrayOutputStream()
        private val source = ByteArrayInputStream(input)
        override suspend fun read(into: ByteArray, offset: Int, length: Int) = source.read(into, offset, length)
        override suspend fun write(from: ByteArray, offset: Int, length: Int) = out.write(from, offset, length)
        override suspend fun finish() = Unit
        override fun close() = Unit
    }

    private inline fun <reified T> check(name: String, type: Int, value: T) = runBlocking {
        val hex = frames.getValue(name).jsonPrimitive.content
        assertEquals(hex, Memory().also { it.send(type, value) }.out.toByteArray().toHexString())
        val f = Memory(hex.hexToByteArray()).readFrame()!!
        assertEquals(type, f.type)
        assertEquals(value, Wire.decode<T>(f.body))
    }

    @Test
    fun framesMatchSharedVectors() {
        check("hello", FrameType.HELLO, Hello(1, 1, "Mac", "macOS", "com.example", listOf("a", "b"), true))
        check("streamOpen", FrameType.STREAM_OPEN, StreamOpen("rpc:status", "t1", "s1"))
        check("helloDatagrams", FrameType.HELLO, Hello(1, 1, "Mac", "macOS", "com.example", listOf("a", "b"), true, features = listOf("datagrams")))
        check("streamOpenDatagrams", FrameType.STREAM_OPEN, StreamOpen("datagram:cursor", "t1", "s1", 300))
        check("error", FrameType.ERROR, WireError("PermissionDenied"))
        check("pairResponse", FrameType.PAIR_RESPONSE, PairResponse(true))
    }

    @Test
    fun datagramsMatchSharedVectors(): Unit = runBlocking {
        val expected = vectors.getValue("datagrams").jsonObject.mapValues { it.value.jsonPrimitive.content }
        val sent = mutableListOf<String>()
        val inbox = Channel<ByteArray>(Channel.UNLIMITED)
        val router = DatagramRouter(
            object : Link {
                override val peer = DeviceId("peer")
                override val status = MutableStateFlow<LinkStatus>(LinkStatus.Paused)
                override suspend fun open() = error("unused")
                override suspend fun accept() = null
                override fun sendDatagram(data: ByteArray) = sent.add(data.toHexString())
                override suspend fun receiveDatagram() = inbox.receiveCatching().getOrNull()
                override fun close() = Unit
            },
        )
        repeat(299) { router.open() }
        val (id, opened) = router.open()
        val accepted = router.accept(300) { true }
        assertEquals(300, id)
        opened.send("hello".encodeToByteArray())
        accepted.send("hello".encodeToByteArray())
        assertEquals(listOf(expected.getValue("flow300FromOpener"), expected.getValue("flow300FromOther")), sent)
        for (raw in listOf("", "80", "ffffffff", "ffffffff7f", "7f00") + expected.values) inbox.send(raw.hexToByteArray())
        inbox.close()
        router.run()
        assertEquals("hello", accepted.incoming.first().decodeToString())
        assertEquals("hello", opened.incoming.first().decodeToString())
        assertFailsWith<RelayException> { router.accept(300) { true } }
        assertFailsWith<RelayException> { router.accept(0) { true } }
    }
}
