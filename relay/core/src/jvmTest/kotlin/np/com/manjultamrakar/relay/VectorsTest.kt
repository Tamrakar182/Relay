package np.com.manjultamrakar.relay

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
import np.com.manjultamrakar.relay.transport.RelayStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

class VectorsTest {
    private val frames = Json.parseToJsonElement(File("../../protocol/vectors.json").readText()).jsonObject.getValue("frames").jsonObject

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
        check("error", FrameType.ERROR, WireError("PermissionDenied"))
        check("pairResponse", FrameType.PAIR_RESPONSE, PairResponse(true))
    }
}
