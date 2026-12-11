package com.osama.xtreamtv

import java.util.Calendar
import java.util.TimeZone

/**
 * Days as a person counts them: by the date on the calendar, not by 24 hours (TV, 11 Dec: a subscription
 * ending at some hour on 12 Dec read "ends today (12 Dec)" on the 11th, because less than 24 hours were left).
 */
object CalendarDays {
    /** 0 when [thenMs] falls on the same date as [nowMs] in [zone], 1 for the next date, negative for a past one. */
    fun until(thenMs: Long, nowMs: Long, zone: TimeZone = TimeZone.getDefault()): Int {
        fun dayNumber(ms: Long): Long {
            val c = Calendar.getInstance(zone).apply { timeInMillis = ms }
            // The date as a count of days, free of the hour and of summer time.
            val utc = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { clear(); set(c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH)) }
            return utc.timeInMillis / 86_400_000L
        }
        return (dayNumber(thenMs) - dayNumber(nowMs)).toInt()
    }
}
