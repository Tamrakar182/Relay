package com.tamrakar.relay.protocol

import com.tamrakar.relay.RelayError
import com.tamrakar.relay.RelayException
import com.tamrakar.relay.transport.RelayStream
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import kotlinx.serialization.serializer

// Specified in docs/PROTOCOL_V1.md; protocol/vectors.json pins the encoding.

public const val PROTOCOL_VERSION: Int = 1

/** The largest frame body anyone may send. */
public const val MAX_FRAME: Int = 1 shl 20

/** Frame types. Numbers are permanent. */
public object FrameType {
    public const val HELLO: Int = 1
    public const val HELLO_ACK: Int = 2
    public const val PAIR_REQUEST: Int = 3
    public const val PAIR_RESPONSE: Int = 4
    public const val HINTS: Int = 5
    public const val GOODBYE: Int = 6
    public const val STREAM_OPEN: Int = 7
    public const val STREAM_ACCEPT: Int = 8
    public const val ERROR: Int = 9
    public const val SERVICES: Int = 10
    public const val PAIR_NONCE: Int = 11
    public const val EVENT: Int = 16
    public const val ACK: Int = 17
    public const val REQUEST: Int = 24
    public const val RESPONSE: Int = 25
    public const val TRANSFER_OFFER: Int = 32
    public const val TRANSFER_ACCEPT: Int = 33
    public const val TRANSFER_REJECT: Int = 34
    public const val TRANSFER_FILE: Int = 35
    public const val TRANSFER_RESUME: Int = 36
    public const val TRANSFER_CHUNK: Int = 37
    public const val TRANSFER_FILE_END: Int = 38
    public const val TRANSFER_COMPLETE: Int = 39
    public const val STREAM_DATA: Int = 48
    public const val STREAM_CLOSE: Int = 49
}

public class Frame(public val type: Int, public val body: ByteArray)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
public data class Hello(
    @ProtoNumber(1) val minVersion: Int = 0,
    @ProtoNumber(2) val maxVersion: Int = 0,
    @ProtoNumber(3) val name: String = "",
    @ProtoNumber(4) val platform: String = "",
    @ProtoNumber(5) val namespace: String = "",
    @ProtoNumber(6) val services: List<String> = emptyList(),
    /** False if the sender doesn't have the receiver paired. */
    @ProtoNumber(7) val paired: Boolean = false,
    /** True if the sender takes requests from devices nearby. */
    @ProtoNumber(8) val visible: Boolean = false,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
public class PairRequest(
    @ProtoNumber(1) public val secret: ByteArray = ByteArray(0),
    /** Set instead of [secret] when pairing without an invitation. */
    @ProtoNumber(2) public val commitment: ByteArray = ByteArray(0),
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
public class PairNonce(@ProtoNumber(1) public val nonce: ByteArray = ByteArray(0))

@OptIn(ExperimentalSerializationApi::class)
@Serializable
public data class PairResponse(@ProtoNumber(1) val accepted: Boolean = false, @ProtoNumber(2) val error: String = "")

@OptIn(ExperimentalSerializationApi::class)
@Serializable
public data class Hints(@ProtoNumber(1) val hints: List<String> = emptyList())

/** Replaces the services listed in [Hello]. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
public data class Services(@ProtoNumber(1) val services: List<String> = emptyList())

@OptIn(ExperimentalSerializationApi::class)
@Serializable
public data class StreamOpen(
    @ProtoNumber(1) val service: String = "",
    @ProtoNumber(2) val traceId: String = "",
    @ProtoNumber(3) val spanId: String = "",
)

@Serializable
public class Empty

@OptIn(ExperimentalSerializationApi::class)
@Serializable
public data class WireError(@ProtoNumber(1) val error: String = "", @ProtoNumber(2) val detail: String = "") {
    public fun toException(): RelayException = RelayException(
        // An unknown name comes from a newer version.
        RelayError.entries.firstOrNull { it.name == error } ?: RelayError.Internal,
        "reported by the other device",
    )
}

@OptIn(ExperimentalSerializationApi::class)
public object Wire {
    // Unknown fields are skipped and defaults aren't written, as in proto3.
    @PublishedApi
    internal val proto: ProtoBuf = ProtoBuf { encodeDefaults = false }

    public fun <T> encode(serializer: SerializationStrategy<T>, value: T): ByteArray =
        proto.encodeToByteArray(serializer, value)

    public fun <T> decode(serializer: DeserializationStrategy<T>, body: ByteArray): T = try {
        proto.decodeFromByteArray(serializer, body)
    } catch (e: IllegalArgumentException) { // includes SerializationException
        throw RelayException(RelayError.MalformedData, cause = e)
    } catch (e: IndexOutOfBoundsException) {
        throw RelayException(RelayError.MalformedData, cause = e)
    }

    public inline fun <reified T> encode(value: T): ByteArray = encode(serializer<T>(), value)
    public inline fun <reified T> decode(body: ByteArray): T = decode(serializer<T>(), body)
}

/** Writes a frame: one type byte, a four-byte big-endian length, then the body. */
public suspend fun RelayStream.writeFrame(type: Int, body: ByteArray) {
    require(body.size <= MAX_FRAME) { "frame of ${body.size} bytes is too large" }
    val out = ByteArray(5 + body.size)
    out[0] = type.toByte()
    for (i in 0..3) out[1 + i] = (body.size ushr (24 - 8 * i)).toByte()
    body.copyInto(out, 5)
    write(out)
}

/** Reads a frame, or returns null if the peer finished cleanly before one. */
public suspend fun RelayStream.readFrame(max: Int = MAX_FRAME): Frame? {
    val head = ByteArray(5)
    val first = read(head)
    if (first < 0) return null
    readFully(head, first)
    var size = 0
    for (i in 1..4) size = (size shl 8) or (head[i].toInt() and 0xff)
    if (size < 0 || size > max) throw RelayException(RelayError.MalformedData, "frame too large")
    val body = ByteArray(size)
    readFully(body)
    return Frame(head[0].toInt() and 0xff, body)
}

/** Fills [into] from [offset] on, or throws if the stream ends first. */
public suspend fun RelayStream.readFully(into: ByteArray, offset: Int = 0, length: Int = into.size - offset) {
    var at = offset
    while (at < offset + length) {
        val n = read(into, at, offset + length - at)
        if (n < 0) throw RelayException(RelayError.ConnectionLost, "stream ended early")
        at += n
    }
}

public suspend inline fun <reified T> RelayStream.send(type: Int, value: T): Unit = writeFrame(type, Wire.encode(value))

/** Reads a frame that must be of [type]. An ERROR frame is thrown. */
public suspend inline fun <reified T> RelayStream.expect(type: Int, max: Int = MAX_FRAME): T {
    val f = readFrame(max) ?: throw RelayException(RelayError.ConnectionLost, "stream ended early")
    if (f.type == FrameType.ERROR) throw Wire.decode<WireError>(f.body).toException()
    if (f.type != type) throw RelayException(RelayError.MalformedData, "unexpected frame type ${f.type}")
    return Wire.decode(f.body)
}

/** How applications' typed payloads are encoded. */
public val RelayJson: kotlinx.serialization.json.Json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

public fun <T> decodeJson(serializer: DeserializationStrategy<T>, body: ByteArray): T = try {
    RelayJson.decodeFromString(serializer, body.decodeToString())
} catch (e: IllegalArgumentException) {
    throw RelayException(RelayError.MalformedData, "not the expected type", e)
}
