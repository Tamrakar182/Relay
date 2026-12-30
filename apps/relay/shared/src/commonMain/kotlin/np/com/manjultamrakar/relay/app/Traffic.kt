package np.com.manjultamrakar.relay.app

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import np.com.manjultamrakar.relay.ConnectionStatistics
import np.com.manjultamrakar.relay.DeviceId
import np.com.manjultamrakar.relay.Relay
import kotlin.math.roundToLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

data class Traffic(val sentPerSecond: Long, val receivedPerSecond: Long, val totals: ConnectionStatistics)

fun Relay.traffic(id: DeviceId, every: Duration = 1.seconds): Flow<Traffic?> = flow {
    var before: ConnectionStatistics? = null
    var at = TimeSource.Monotonic.markNow()
    while (true) {
        val now = statistics(id)
        val time = at.elapsedNow()
        at = TimeSource.Monotonic.markNow()
        emit(now?.let { trafficBetween(before, it, time) })
        before = now
        delay(every)
    }
}.distinctUntilChanged()

internal fun trafficBetween(before: ConnectionStatistics?, now: ConnectionStatistics, time: Duration): Traffic {
    val sameConnection = before != null && now.bytesSent >= before.bytesSent && now.bytesReceived >= before.bytesReceived
    fun rate(bytes: (ConnectionStatistics) -> Long) =
        if (before == null || !sameConnection || time <= Duration.ZERO) 0 else ((bytes(now) - bytes(before)) * 1e6 / time.inWholeMicroseconds.coerceAtLeast(1)).roundToLong()
    return Traffic(rate { it.bytesSent }, rate { it.bytesReceived }, now)
}

internal fun lossPercent(s: ConnectionStatistics): String {
    if (s.packetsLost <= 0 || s.packetsSent <= 0) return "0%"
    val hundredths = (s.packetsLost * 10_000.0 / s.packetsSent).roundToLong()
    return if (hundredths == 0L) "under 0.01%" else "${hundredths / 100}.${(hundredths % 100).toString().padStart(2, '0')}%"
}
