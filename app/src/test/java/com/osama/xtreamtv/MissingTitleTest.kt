package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The page of a title not in the playlist (approved 20 Nov, tp-not-in-playlist.png). */
class MissingTitleTest {

    @Test fun reference() {
        assertEquals("tmdb/movie/603", MissingTitle.ref(ContentType.MOVIE, "603"))
        assertEquals("tmdb/show/84773", MissingTitle.ref(ContentType.SERIES, "84773"))
    }

    @Test fun trailSaysWhyItIsHere() {
        assertEquals("Home  ›  Top 10 this week  ·  #1 in series", MissingTitle.top10Trail(1, isSeries = true))
        assertEquals("Home  ›  Top 10 this week  ·  #4 in movies", MissingTitle.top10Trail(4, isSeries = false))
        assertEquals("Home  ›  Top 10 this week", MissingTitle.top10Trail(null, isSeries = false))
        assertEquals("The Godfather  ›  The Godfather Collection", MissingTitle.collectionTrail("The Godfather", "The Godfather Collection"))
        assertEquals("Collection", MissingTitle.collectionTrail(null, null))
    }

    @Test fun chipsAsDrawn() {
        assertEquals(listOf("Series", "English", "Action & Adventure", "2022", "2 seasons"),
            MissingTitle.chips(true, "English", "Action & Adventure, Drama", 2022, 2, 0))
        assertEquals(listOf("Movie", "1972", "2h 55m"), MissingTitle.chips(false, null, null, 1972, 0, 175))
        assertEquals(listOf("Series", "1 season"), MissingTitle.chips(true, "", " ", 0, 1, 50))
    }

    @Test fun languageNames() {
        assertEquals("English", MissingTitle.languageName("en"))
        assertEquals("Korean", MissingTitle.languageName("KO"))
        assertNull(MissingTitle.languageName(null))
        assertNull(MissingTitle.languageName("12"))
    }

    @Test fun watchedTitleArrivesThenLeaves() {
        val day = 86_400_000L
        val now = 100 * day
        val watch = mapOf("tmdb/show/1" to 0L, "tmdb/movie/2" to 0L, "tmdb/movie/3" to now - 8 * day, "tmdb/movie/4" to now - 2 * day)
        val next = MissingTitle.arrivals(watch, have = setOf("tmdb/show/1", "tmdb/movie/4"), now = now)
        // Arrived now; still waiting; arrived more than a week ago (gone); arrived two days ago (kept as it was).
        assertEquals(mapOf("tmdb/show/1" to now, "tmdb/movie/2" to 0L, "tmdb/movie/4" to now - 2 * day), next)
        // Nothing changes on the next look the same day.
        assertEquals(next, MissingTitle.arrivals(next, setOf("tmdb/show/1", "tmdb/movie/4"), now + 1000))
    }

    @Test fun arrivedStandFirstInNewSinceYourLastVisit() {
        val fresh = listOf("b", "a", "c")
        assertEquals(listOf("a", "x", "b", "c"), MissingTitle.waitedFirst(listOf("a", "x"), fresh) { it })
        assertEquals(fresh, MissingTitle.waitedFirst(emptyList(), fresh) { it })
    }

    @Test fun similarRowCountsItsTitles() {
        assertEquals("Similar, in your playlist now" to "9 titles", TitlePlan.rowTitle(TitlePlan.RowKind.SIMILAR_IN_PLAYLIST, 9))
        assertEquals("Similar, in your playlist now" to "1 title", TitlePlan.rowTitle(TitlePlan.RowKind.SIMILAR_IN_PLAYLIST, 1))
    }
}
