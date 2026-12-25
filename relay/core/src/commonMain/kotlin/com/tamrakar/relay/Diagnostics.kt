package com.tamrakar.relay

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.time.Clock
import kotlin.time.TimeSource

/** Links work on both devices that belongs to one operation. */
public data class TraceContext(val traceId: String, val spanId: String) {
    public fun child(): TraceContext = TraceContext(traceId, hex(8))

    public companion object {
        public fun create(): TraceContext = TraceContext(hex(16), hex(8))
        private fun hex(bytes: Int) = secureRandomBytes(bytes).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    }
}

/**
 * One finished operation. [attributes] hold only counts, sizes, durations and
 * fixed names. Payloads, file names, addresses and keys must never go in.
 */
@Serializable
public data class TraceEvent(
    val name: String,
    val traceId: String,
    val spanId: String,
    /** Wall-clock start; compare it across devices with care. */
    val startedAtMillis: Long,
    /** Measured with a monotonic clock. */
    val durationMicros: Long,
    val peer: String? = null,
    val attributes: Map<String, String> = emptyMap(),
    val error: String? = null,
)

/** Local diagnostics. Nothing here is ever sent anywhere by Relay. */
public class Diagnostics internal constructor(private val capacity: Int) {
    // The replay cache is the bounded history.
    private val flow = MutableSharedFlow<TraceEvent>(replay = capacity, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Recent events, followed by new ones. */
    public val events: SharedFlow<TraceEvent> = flow.asSharedFlow()

    public fun record(event: TraceEvent) {
        flow.tryEmit(event)
    }

    /** Records only the kind of failure: messages can contain names and addresses. */
    internal fun unexpected(e: Throwable) {
        val t = TraceContext.create()
        val kind = (e as? RelayException)?.error?.name ?: e::class.simpleName ?: "Unknown"
        record(TraceEvent("background.failure", t.traceId, t.spanId, Clock.System.now().toEpochMilliseconds(), 0, null, emptyMap(), kind))
    }

    /** Recent events as JSON, safe to attach to a bug report. */
    public fun export(): String = json.encodeToString(flow.replayCache)

    /** Runs [block] and records how long it took and whether it failed. */
    public suspend fun <T> span(
        name: String,
        peer: DeviceId? = null,
        trace: TraceContext = TraceContext.create(),
        block: suspend (MutableMap<String, String>) -> T,
    ): T {
        val attributes = mutableMapOf<String, String>()
        val wall = Clock.System.now().toEpochMilliseconds()
        val start = TimeSource.Monotonic.markNow()
        fun done(error: String?) = record(
            TraceEvent(name, trace.traceId, trace.spanId, wall, start.elapsedNow().inWholeMicroseconds, peer?.short, attributes.toMap(), error),
        )
        return try {
            block(attributes).also { done(null) }
        } catch (e: CancellationException) {
            done("Cancelled")
            throw e
        } catch (e: Throwable) {
            done((e as? RelayException)?.error?.name ?: e::class.simpleName ?: "Unknown")
            throw e
        }
    }

    private companion object {
        val json = Json { prettyPrint = true }
    }
}
