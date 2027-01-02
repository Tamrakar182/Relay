package np.com.manjultamrakar.relay.app

import platform.Foundation.NSCalendar
import platform.Foundation.NSCalendarUnitDay
import platform.Foundation.NSCalendarUnitYear
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSLocale
import platform.Foundation.dateWithTimeIntervalSince1970

actual fun dateAndTime(millis: Long, now: Long, seconds: Boolean): String {
    val at = NSDate.dateWithTimeIntervalSince1970(millis / 1000.0)
    val today = NSDate.dateWithTimeIntervalSince1970(now / 1000.0)
    val calendar = NSCalendar.currentCalendar
    fun text(pattern: String) = NSDateFormatter().run {
        locale = NSLocale("en_US_POSIX")
        dateFormat = pattern
        stringFromDate(at)
    }
    val yesterday = calendar.dateByAddingUnit(NSCalendarUnitDay, -1, today, 0u)
    val day = when {
        calendar.isDate(at, inSameDayAsDate = today) -> "Today"
        yesterday != null && calendar.isDate(at, inSameDayAsDate = yesterday) -> "Yesterday"
        else -> text(if (calendar.component(NSCalendarUnitYear, at) == calendar.component(NSCalendarUnitYear, today)) "d MMM" else "d MMM yyyy")
    }
    return day + text(if (seconds) " HH:mm:ss" else " HH:mm")
}
