package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** One answer of TMDB sorted onto the library's shelves (made-up answer, no device). */
class HarvestTest {

    private val movie = """
        {"id":677179,"title":"Creed III","original_title":"Creed III","original_language":"en","release_date":"2023-03-01",
         "overview":"Adonis has been thriving.","poster_path":"/cvsXj3I9Q2iyyIo95AecSd1tad7.jpg",
         "external_ids":{"imdb_id":"tt11145118"},
         "images":{"posters":[
             {"file_path":"/cvsXj3I9Q2iyyIo95AecSd1tad7.jpg","iso_639_1":"en","vote_average":5.5},
             {"file_path":"/aB12cD34eF56gH78iJ90kLmNoPq.jpg","iso_639_1":"ar","vote_average":5.0},
             {"file_path":"/zZ98yY76xX54wW32vV10uUtTsSr.jpg","iso_639_1":null,"vote_average":4.0}],
           "logos":[{"file_path":"/logoEn1234567890abcdefgh.png","iso_639_1":"en","vote_average":5.0},
                    {"file_path":"/logoAr1234567890abcdefgh.png","iso_639_1":"ar","vote_average":5.0}],
           "backdrops":[{"file_path":"/backWords1234567890abcde.jpg","iso_639_1":"en","aspect_ratio":1.778,"vote_count":3,"vote_average":6.0,"width":1920},
                        {"file_path":"/backClean1234567890abcde.jpg","iso_639_1":null,"aspect_ratio":1.778,"vote_count":2,"vote_average":5.0,"width":1920}]},
         "translations":{"translations":[
             {"iso_639_1":"ar","iso_3166_1":"SA","data":{"title":"كريد 3","overview":"يعيش أدونيس حياة ناجحة."}},
             {"iso_639_1":"fr","iso_3166_1":"FR","data":{"title":"Creed III : La Relève de Rocky Balboa","overview":"..."}}]},
         "alternative_titles":{"titles":[{"iso_3166_1":"US","title":"Creed 3"}]},
         "videos":{"results":[{"site":"YouTube","key":"AHmCH7iB_IM","type":"Trailer","official":true,"iso_639_1":"en","name":"Official Trailer"}]},
         "credits":{"crew":[{"job":"Director","name":"Michael B. Jordan"}]}}
    """.trimIndent()

    @Test fun everyPosterIsAClue() {
        val r = Harvest.read(movie, isSeries = false, now = 1L)!!
        assertEquals(listOf("cvsXj3I9Q2iyyIo95AecSd1tad7", "aB12cD34eF56gH78iJ90kLmNoPq", "zZ98yY76xX54wW32vV10uUtTsSr"), r.posterFiles)
    }

    @Test fun everyNameIsAClue() {
        val r = Harvest.read(movie, isSeries = false, now = 1L)!!
        assertTrue("Creed III" in r.names)
        assertTrue("كريد 3" in r.names)
        assertTrue("Creed 3" in r.names)
        assertEquals("كريد 3", r.arabicTitle)
        assertEquals(2023, r.year)
        assertEquals("tt11145118", r.imdb)
    }

    @Test fun artFollowsTheRules() {
        val r = Harvest.read(movie, isSeries = false, now = 1L)!!
        // An English film: the English logo, the picture without words, the English story.
        assertEquals("/logoEn1234567890abcdefgh.png", r.art.logo)
        assertEquals("/backClean1234567890abcde.jpg", r.art.backdrop)
        assertEquals("Adonis has been thriving.", r.art.story)
        // An Arabic copy of it: the Arabic logo, the Arabic poster, the Arabic story.
        assertEquals("/logoAr1234567890abcdefgh.png", r.artArabic.logo)
        assertEquals("/aB12cD34eF56gH78iJ90kLmNoPq.jpg", r.artArabic.poster)
        assertEquals("يعيش أدونيس حياة ناجحة.", r.artArabic.story)
    }

    @Test fun trailersAndDirectorsComeWithIt() {
        val r = Harvest.read(movie, isSeries = false, now = 1L)!!
        assertEquals("AHmCH7iB_IM", r.extras.videos.first().key)
        assertEquals(listOf("Michael B. Jordan"), r.extras.directors)
    }

    @Test fun notAnAnswer() {
        assertNull(Harvest.read("{\"status_code\":34}", isSeries = false, now = 1L))
        assertNull(Harvest.read("not json", isSeries = false, now = 1L))
    }

    @Test fun nameCluesFoldSpellings() {
        // "Creed III" and "CREED III [4K]" are one clue; the year is kept beside it, not in it.
        assertEquals(Harvest.nameKey("MOVIE", "Creed III"), Harvest.nameKey("MOVIE", "CREED III [4K]"))
        assertNotNull(Harvest.nameKey("MOVIE", "كريد 3"))
        assertNull(Harvest.nameKey("MOVIE", "-"))
        assertTrue(Harvest.nameKey("MOVIE", "Creed III") != Harvest.nameKey("SERIES", "Creed III"))
    }

    @Test fun posterFileOnlyWhenItLooksLikeTmdbs() {
        assertEquals("cvsXj3I9Q2iyyIo95AecSd1tad7", Harvest.posterFileOf("https://image.example/t/p/w600_and_h900_bestv2/cvsXj3I9Q2iyyIo95AecSd1tad7.jpg"))
        assertNull(Harvest.posterFileOf("https://pictures.example/covers/12345.jpg"))
        assertNull(Harvest.posterFileOf(null))
    }
}
