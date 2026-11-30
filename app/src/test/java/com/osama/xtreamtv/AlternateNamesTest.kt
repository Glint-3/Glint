package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The other forms a cleaned name is asked under when the name itself finds nothing (made-up spellings). */
class AlternateNamesTest {

    @Test fun languageWordInFront() {
        assertTrue("Once Upon A Time In Hollywood" in Versions.alternates("Fr Once Upon A Time In Hollywood"))
        assertTrue("Cruella" in Versions.alternates("Sp Cruella"))
    }

    @Test fun aSoundTrackWordInFront() {
        assertTrue("The Silent Hour" in Versions.alternates("Voge The Silent Hour"))
        assertTrue("Kahla Wa Bayda" in Versions.alternates("Voal Kahla Wa Bayda"))
    }

    @Test fun otherReadingsOfAName() {
        // A year left at the end is the film's year; a "1" at the end is the first film.
        assertTrue(("Enemy" to 2013) in Versions.otherReadings("Enemy 2013"))
        assertTrue(("Escape Plan" to null) in Versions.otherReadings("Escape Plan 1"))
        assertEquals(emptyList<Pair<String, Int?>>(), Versions.otherReadings("Inception"))
    }

    @Test fun whatACategorySaysOfTheYear() {
        assertEquals(2023..2024, Versions.categoryYears("FILMS 2024-2023 MULTI FR"))
        assertEquals(2025..2025, Versions.categoryYears("Ramadan 2025"))
        assertEquals(null, Versions.categoryYears("FILMS 1900-2022 MULTI FR"))
        assertEquals(null, Versions.categoryYears("Turkish Series"))
    }

    @Test fun articlePutLast() {
        assertEquals(listOf("The Dude In Me"), Versions.alternates("Dude In Me The"))
        assertTrue("The Lupin" in Versions.alternates("It Lupin The"))
    }

    @Test fun aPlainNameHasNone() {
        assertEquals(emptyList<String>(), Versions.alternates("Inception"))
        assertEquals(emptyList<String>(), Versions.alternates("Eileen"))
    }

    @Test fun theCleanNameItselfIsNeverChanged() {
        // "It Follows" is a name: it stays the clean name, and "Follows" is only asked when "It Follows" finds nothing.
        assertEquals("It Follows", Versions.clean("It Follows", "2014"))
        assertEquals(listOf("Follows"), Versions.alternates("It Follows"))
    }
}
