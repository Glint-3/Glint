package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HeroFactsTest {
    private fun words(isSeries: Boolean = false, kindSaid: Boolean = false, year: String? = "2024", genre: String? = "Sci-Fi", languages: String? = "English",
                      extras: List<Pair<String, Int>> = emptyList(), length: String? = "2h 21m") =
        HeroFacts.line(isSeries, kindSaid, year, genre, languages, extras, length).map { it.text }

    @Test fun movieOnHome() = assertEquals(listOf("Movie", "2024", "Sci-Fi", "2h 21m"), words())
    @Test fun moviesPageDoesNotSayMovie() = assertEquals(listOf("2024", "Sci-Fi", "Arabic dubbed", "2h 21m"), words(kindSaid = true, languages = "Arabic dubbed"))
    @Test fun seriesHasNoLength() = assertEquals(listOf("Series", "2024", "Sci-Fi", "8 seasons", "Ended"), words(isSeries = true, extras = listOf("8 seasons" to 6, "Ended" to 5)))
    @Test fun severalLanguages() = assertEquals("English, French", HeroFacts.language("English  ·  French"))
    @Test fun anotherLanguageIsNamed() = assertEquals("Turkish", HeroFacts.language("Turkish"))
    @Test fun englishAloneIsNot() { assertNull(HeroFacts.language("English")); assertNull(HeroFacts.language(null)); assertNull(HeroFacts.language("Original")) }
    @Test fun littleKnown() = assertEquals(listOf("Movie", "2025"), words(year = "2025", genre = null, languages = null, length = null))
    @Test fun badges() {
        assertNull(HeroFacts.badge("1080p", false)); assertEquals("1080p", HeroFacts.badge("1080p", true))
        assertEquals("4K", HeroFacts.badge("4K", false)); assertEquals("CAM", HeroFacts.badge("CAM", false))
    }
    @Test fun lengthGoesFirstThenGenreThenYear() {
        val gives = listOf(0, HeroFacts.YEAR, HeroFacts.GENRE, HeroFacts.LENGTH)
        val w = listOf(100, 100, 100, 100)
        assertEquals(listOf(0, 1, 2, 3), HeroFacts.keep(gives, w, 400))
        assertEquals(listOf(0, 1, 2), HeroFacts.keep(gives, w, 399))
        assertEquals(listOf(0, 1), HeroFacts.keep(gives, w, 299))
        assertEquals(listOf(0), HeroFacts.keep(gives, w, 100))
        assertEquals(listOf(0), HeroFacts.keep(gives, w, 10))
    }
}
