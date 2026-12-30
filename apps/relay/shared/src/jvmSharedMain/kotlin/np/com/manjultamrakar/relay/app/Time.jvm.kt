package np.com.manjultamrakar.relay.app

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

actual fun dateAndTime(millis: Long, now: Long, seconds: Boolean): String {
    val zone = ZoneId.systemDefault()
    val at = Instant.ofEpochMilli(millis).atZone(zone)
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val day = when (at.toLocalDate()) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        else -> at.format(DateTimeFormatter.ofPattern(if (at.year == today.year) "d MMM" else "d MMM yyyy", Locale.ENGLISH))
    }
    return day + at.format(DateTimeFormatter.ofPattern(if (seconds) " HH:mm:ss" else " HH:mm", Locale.ENGLISH))
}
