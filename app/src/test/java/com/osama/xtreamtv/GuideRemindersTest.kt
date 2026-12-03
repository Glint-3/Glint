package com.osama.xtreamtv

import org.junit.Assert.*
import org.junit.Test

class GuideRemindersTest {
    private fun r(id: String, ch: String, t: String = "News", s: Long = 100) = GuideReminders.Reminder(id, ch, t, s)

    @Test fun oneProgrammeFromTwoPages() {
        assertTrue(ReminderRule.same(r("1", "Al Jazeera"), r("1", "AL JAZEERA HD")))
        assertTrue("another copy", ReminderRule.same(r("1", "Al Jazeera"), r("2", "AL JAZEERA")))
    }

    @Test fun othersStaySeparate() {
        assertFalse(ReminderRule.same(r("1", "Sport 1"), r("2", "Sport 2")))
        assertFalse(ReminderRule.same(r("1", "Sport"), r("2", "Sport", t = "Match")))
        assertFalse(ReminderRule.same(r("1", "Sport"), r("1", "Sport", s = 200)))
        assertFalse(ReminderRule.same(r("1", "Canal"), r("2", "Canal+")))
        assertFalse("names only of signs", ReminderRule.same(r("1", "-"), r("2", "*")))
    }
}
