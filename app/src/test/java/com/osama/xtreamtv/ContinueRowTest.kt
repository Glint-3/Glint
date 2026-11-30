package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Home's Continue watching rules (owner on the TV, 2026-11-21), with made-up entries. */
class ContinueRowTest {

    private class Entry(val key: String, val work: ContinueRow.Work)

    private fun entry(key: String, updated: Long, name: String, kind: String = "SERIES", tmdb: String? = null, group: String? = tmdb, year: Int? = null) =
        Entry(key, ContinueRow.Work(kind, tmdb, group, name, year, updated))

    private fun cards(vararg entries: Entry) = ContinueRow.onePerWork(entries.toList()) { it.work }

    // ---- One card per work ----

    @Test fun twoCopiesOfASeriesAreOneCardTheLastWatchedInFront() {
        val out = cards(
            entry("ep_100", 10, "game of thrones", tmdb = "tmdb/show/1399"),
            entry("movie_7", 30, "heat", kind = "MOVIE", tmdb = "tmdb/movie/949"),
            entry("ep_900", 20, "game of thrones", tmdb = "tmdb/show/1399"),
        )
        assertEquals(listOf("movie_7", "ep_900"), out.map { it.shown.key })
        assertEquals(listOf("ep_100"), out[1].hidden.map { it.key })
        assertTrue(out[0].hidden.isEmpty())
    }

    @Test fun differentWorksAllStayNewestFirst() {
        val out = cards(entry("a", 1, "one", tmdb = "tmdb/show/1"), entry("b", 3, "two", tmdb = "tmdb/show/2"), entry("c", 2, "three"))
        assertEquals(listOf("b", "c", "a"), out.map { it.shown.key })
    }

    @Test fun tmdbDecidesAloneWhenBothHaveIt() {
        // A remake with the same name is another work.
        val old = ContinueRow.Work("MOVIE", "tmdb/movie/1", "tmdb/movie/1", "dune", null, 1)
        val new = ContinueRow.Work("MOVIE", "tmdb/movie/2", "tmdb/movie/2", "dune", null, 2)
        assertFalse(ContinueRow.same(old, new))
    }

    @Test fun theGroupingReferenceWhenTmdbIsMissing() {
        val a = ContinueRow.Work("MOVIE", null, "imdb/movie/tt1", "heat", null, 1)
        val b = ContinueRow.Work("MOVIE", null, "imdb/movie/tt1", "heat hd", null, 2)
        val c = ContinueRow.Work("MOVIE", null, "imdb/movie/tt2", "heat", null, 3)
        assertTrue(ContinueRow.same(a, b))
        assertFalse(ContinueRow.same(a, c))
    }

    @Test fun referencesOfTwoKindsFallBackToTheName() {
        val a = ContinueRow.Work("MOVIE", "tmdb/movie/949", "tmdb/movie/949", "heat", 1995, 1)
        val b = ContinueRow.Work("MOVIE", null, "imdb/movie/tt0113277", "heat", null, 2)
        assertTrue(ContinueRow.same(a, b))
    }

    @Test fun anUnmatchedCopyJoinsByNameAndYear() {
        val matched = ContinueRow.Work("SERIES", "tmdb/show/1399", "tmdb/show/1399", "game of thrones", 2011, 1)
        val unmatched = ContinueRow.Work("SERIES", null, null, "game of thrones", null, 2)
        assertTrue(ContinueRow.same(matched, unmatched))
        assertFalse(ContinueRow.same(matched, ContinueRow.Work("SERIES", null, null, "game of thrones", 2025, 3)))
        assertFalse(ContinueRow.same(matched, ContinueRow.Work("SERIES", null, null, "house of the dragon", null, 3)))
    }

    @Test fun aFilmAndASeriesOfOneNameStayApartAndAnEmptyNameJoinsNothing() {
        assertFalse(ContinueRow.same(ContinueRow.Work("MOVIE", null, null, "fargo", null, 1), ContinueRow.Work("SERIES", null, null, "fargo", null, 2)))
        assertFalse(ContinueRow.same(ContinueRow.Work("MOVIE", null, null, "", null, 1), ContinueRow.Work("MOVIE", null, null, "", null, 2)))
    }

    // ---- Which episode ----

    @Test fun theShortEpisodeFromTheLinesThePagesWrite() {
        assertEquals("S1 · E1", ContinueRow.episodeShort("S1 E1  Winter Is Coming", null))
        assertEquals("S1 · E1", ContinueRow.episodeShort("|FR| Game of Thrones s01e01", null))
        assertEquals("S2 · E5", ContinueRow.episodeShort("Show.S02E05.720p", null))
        assertEquals("S1 · E5", ContinueRow.episodeShort("S01.E05", null))
        assertEquals("S3 · E12", ContinueRow.episodeShort("S3 E12", null))
        assertEquals("S2 · E3", ContinueRow.episodeShort("Season 2 Episode 3", null))
    }

    @Test fun partsOnlyWhenThatIsAllThereIs() {
        assertEquals("S1", ContinueRow.episodeShort("S1 E?  Pilot", null))
        assertEquals("E5", ContinueRow.episodeShort("E05 The Kingsroad", null))
    }

    @Test fun theWorkKeyWhenTheLineSaysNothing() {
        assertEquals("S2 · E6", ContinueRow.episodeShort("The Old Gods and the New", "w:tmdb/show/1399:s2:e6"))
        assertEquals("S2 · E6", ContinueRow.episodeShort(null, "w:tmdb/show/1399:s2:e6"))
        assertEquals("S1 · E4", ContinueRow.episodeShort("S1 E?  Pilot", "w:tmdb/show/1399:s1:e4"))
        assertEquals("tmdb/show/1399", ContinueRow.showRef("w:tmdb/show/1399:s2:e6"))
        assertNull(ContinueRow.showRef("w:tmdb/movie/603"))
    }

    @Test fun nothingKnownShowsNothingExtra() {
        assertNull(ContinueRow.episodeShort(null, null))
        assertNull(ContinueRow.episodeShort("Winter Is Coming", null))
        assertNull(ContinueRow.episodeShort("Windows 10 explained", null))
        assertEquals("57 min left", ContinueRow.line(null, "57 min left"))
        assertEquals("▶ 4:48", ContinueRow.line(null, "▶ 4:48"))
    }

    @Test fun theCardsLine() {
        assertEquals("S1 · E1  ·  57 min left", ContinueRow.line("S1 · E1", "57 min left"))
        assertEquals("S1 · E1  ·  4:48", ContinueRow.line("S1 · E1", "▶ 4:48"))
        assertEquals("S1 · E2  ·  Next", ContinueRow.line("S1 · E2", "Next"))
    }

    @Test fun theLineInShorterFormsForANarrowCard() {
        assertEquals(listOf("S1 · E1  ·  57 min left", "S1 · E1 · 57 min left", "S1 · E1"), ContinueRow.shorter("S1 · E1  ·  57 min left"))
        assertEquals(listOf("57 min left"), ContinueRow.shorter("57 min left"))
    }

    // ---- A length for a file that gave none ----

    @Test fun theProvidersLengthAsMilliseconds() {
        assertEquals(3_723_000L, ContinueRow.lengthMs("01:02:03"))
        assertEquals(3_430_000L, ContinueRow.lengthMs("57:10"))
        assertEquals(0L, ContinueRow.lengthMs("00:00:00"))
        assertEquals(0L, ContinueRow.lengthMs(null))
        assertEquals(0L, ContinueRow.lengthMs("about an hour"))
    }

    @Test fun theLengthTheCardCountsWith() {
        // The file's own length always wins.
        assertEquals(3_000_000L, ContinueRow.lengthToShow(288_000L, 3_000_000L, 3_420_000L))
        // None from the file: the known one.
        assertEquals(3_420_000L, ContinueRow.lengthToShow(288_000L, 0L, 3_420_000L))
        // Nothing known: as before (no line).
        assertEquals(0L, ContinueRow.lengthToShow(288_000L, 0L, 0L))
        // A queued next episode stays "Next".
        assertEquals(0L, ContinueRow.lengthToShow(0L, 0L, 3_420_000L))
        // A runtime shorter than the place reached is not this file's.
        assertEquals(0L, ContinueRow.lengthToShow(3_500_000L, 0L, 3_420_000L))
    }
}
