package com.osama.xtreamtv

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 21 Dec: a refused login replaced the saved playlist, and Glint was empty for hours. */
class ListAnswerTest {
    @Test
    fun onlyAListTakesASavedListsPlace() {
        for (no in listOf("{\"user_info\": {\"auth\": 0}}", "{\"user_info\":{\"auth\":\"0\"}}", "\uFEFF <html><body>502</body></html>")) {
            assertTrue(no, ListCheck.notAList(no)); assertTrue(no, ListCheck.refused(no))
        }
        // The account's facts (a panel with no series): never over a saved list, but not a refusal.
        val facts = "{\"user_info\":{\"username\":\"u\",\"auth\":1}}"
        assertTrue(ListCheck.notAList(facts)); assertFalse(ListCheck.refused(facts))
        for (yes in listOf("[]", " [{\"stream_id\":1}]", "{\"1\":{\"stream_id\":1}}", "")) {
            assertFalse(yes, ListCheck.notAList(yes)); assertFalse(yes, ListCheck.refused(yes))
        }
    }
}
