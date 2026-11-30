package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A provider's own words for the sound of a whole category (22 Nov): "MULTI FR", "NL MULTI", and a
 * language code closing a name in capitals. The names shown stay as the provider wrote them.
 */
class CategoryWordsTest {
    private fun read(name: String, type: ContentType = ContentType.MOVIE) = CategoryMap.read(name, type)

    @Test fun multiBesideACodeIsSeveralLanguagesAndNamesOne() {
        for (name in listOf("FILMS 2026 MULTI FR", "FILMS 1900-2022 MULTI FR", "FILMS SAGAS FR MULTI")) {
            val r = read(name)
            assertTrue(name, r.multi)
            assertEquals(name, "French", r.origin)
        }
        val nl = read("BEST MOVIES NL MULTI")
        assertTrue(nl.multi)
        assertEquals("Dutch", nl.origin)
        val series = read("SERIES NETFLIX FR MULTI", ContentType.SERIES)
        assertTrue(series.multi)
        assertEquals("French", series.origin)
    }

    @Test fun aCodeClosingANameInCapitalsIsItsLanguage() {
        val r = read("FILMS POUR ENFANTS FR")
        assertEquals("French", r.origin)
        assertFalse(r.multi)
    }

    // The words of the name stay: only what it says is read.
    @Test fun theShownNameKeepsItsWords() {
        assertTrue(read("FILMS 2026 MULTI FR").name.contains("multi", ignoreCase = true))
        assertTrue(read("FILMS POUR ENFANTS FR").name.contains("enfants", ignoreCase = true))
    }

    // Short words that close names in other languages are not taken for a language.
    @Test fun ordinaryShortWordsAreNotCodes() {
        assertNull(read("LO MEJOR DE").origin)
        assertNull(read("BEST OF IT").origin)
        assertNull(read("Pour Enfants fr").origin)
        assertFalse(read("Action").multi)
    }

    // What was read before is unchanged.
    @Test fun aCodeSetApartStillReadsAsBefore() {
        val r = read("EN | Comedy")
        assertEquals("English", r.origin)
        assertEquals("Comedy", r.name)
    }

    // Two more words seen on the second playlist.
    @Test fun spainAndArb() {
        assertEquals("Spanish/Latin", read("FILMS SPAIN PARA NIÑO").origin)
        assertEquals("Arabic", read("Watching Now ARB. 2026", ContentType.SERIES).origin)
    }

    // A category that promises Full HD or 4K is believed over a bare "HD" in a title's name.
    @Test fun aCategorysQualityBeatsABareHd() {
        Versions.noteCategories(ContentType.MOVIE, listOf(Category("9001", "FILMS 1080 FHD"), Category("9002", "FILMS 4K"), Category("9003", "Action")))
        fun item(name: String, cat: String) = StreamItem(ContentType.MOVIE, "x", name, null, cat, "mkv", null, null)
        assertEquals(1080, Versions.copy(item("The Wrecker HD", "9001")).height)
        assertEquals(1080, Versions.copy(item("The Wrecker", "9001")).height)
        assertEquals(2160, Versions.copy(item("The Wrecker", "9002")).height)
        // The name's own 720 is kept; a plain category changes nothing.
        assertEquals(720, Versions.copy(item("The Wrecker 720p", "9001")).height)
        assertEquals(720, Versions.copy(item("The Wrecker HD", "9003")).height)
        assertEquals(0, Versions.copy(item("The Wrecker", "9003")).height)
    }
}
