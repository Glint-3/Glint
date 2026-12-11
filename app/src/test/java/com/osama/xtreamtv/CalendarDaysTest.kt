package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class CalendarDaysTest {
    private val zone = TimeZone.getTimeZone("Africa/Cairo")
    private fun at(y: Int, m: Int, d: Int, h: Int, min: Int = 0) = Calendar.getInstance(zone).apply { clear(); set(y, m - 1, d, h, min) }.timeInMillis

    @Test fun tomorrowMorningIsTomorrowEvenWithFewerThan24Hours() = assertEquals(1, CalendarDays.until(at(2026, 12, 12, 2), at(2026, 12, 11, 14), zone))
    @Test fun laterTheSameDateIsToday() = assertEquals(0, CalendarDays.until(at(2026, 12, 11, 23, 59), at(2026, 12, 11, 0, 1), zone))
    @Test fun aWeekAhead() = assertEquals(7, CalendarDays.until(at(2026, 12, 18, 1), at(2026, 12, 11, 23), zone))
    @Test fun yesterdayIsMinusOne() = assertEquals(-1, CalendarDays.until(at(2026, 12, 10, 23), at(2026, 12, 11, 1), zone))
    @Test fun acrossTheNewYear() = assertEquals(2, CalendarDays.until(at(2027, 1, 1, 0, 30), at(2026, 12, 30, 22), zone))
}
