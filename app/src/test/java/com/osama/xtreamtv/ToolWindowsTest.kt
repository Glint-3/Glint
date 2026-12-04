package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** w7 (4 Dec): What's new in the update offer, and why Wrong title offers a title. */
class ToolWindowsTest {
    @Test fun whatsNewTakesTheFirstBulletsInPlainWords() {
        val body = "Glint 3.0.1\n\n- **Faster** start\n* Live TV names [cleaner](https://example.org)\n- See https://example.org\n- Pin categories\n- Fourth"
        assertEquals(listOf("Faster start", "Live TV names cleaner", "Pin categories"), Updates.notesOf(body))
        assertTrue(Updates.notesOf("No bullets here").isEmpty())
    }

    @Test fun wrongTitleSaysWhyEachTitleIsOffered() {
        assertEquals("Same name, same year", WrongTitleUi.reason("Dune (2021)", "Dune", 2021))
        assertEquals("Same name, 1984 (your playlist says 2021)", WrongTitleUi.reason("Dune (2021)", "Dune", 1984))
        assertEquals("Name close to yours", WrongTitleUi.reason("Dune", "Dune: Part Two", 0))
        assertEquals("Found by the words", WrongTitleUi.reason("Arrival", "Story of Your Life", 0))
    }
}
