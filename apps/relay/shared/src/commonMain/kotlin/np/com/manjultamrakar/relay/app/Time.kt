package np.com.manjultamrakar.relay.app

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

expect fun dateAndTime(millis: Long, now: Long, seconds: Boolean = false): String

internal fun lasting(d: Duration): String {
    val s = (d.inWholeMilliseconds + 500) / 1000
    return when {
        d < 1.seconds -> "Less than a second"
        s < 60 -> "$s s"
        s < 3600 -> "${s / 60} min ${s % 60} s"
        else -> "${s / 3600} h ${s % 3600 / 60} min"
    }
}
