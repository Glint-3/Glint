package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The packed list with the TV's own clues beside it (6 Dec 2026): the list answers first, a film only the TV
 * knows still answers, and for a film both know the list's facts win while the surer "sure" is kept.
 */
class CombinedCluesTest {
    private class FakeOwn(
        val posters: Map<String, String> = emptyMap(),
        val names: Map<String, List<Harvest.NameHit>> = emptyMap(),
        val minutes: Map<String, Int> = emptyMap(),
    ) : CombinedClues.OwnClues {
        override fun poster(file: String) = posters[file]
        override fun names(key: String) = names[key].orEmpty()
        override fun minutes(ref: String) = minutes[ref] ?: 0
    }

    private val packed = PackedCluesTest().tiny().first

    @Test fun listAloneWhenTheTvKnowsNothing() {
        val c = CombinedClues(packed, FakeOwn())
        assertEquals(listOf("tmdb/movie/1001", "tmdb/movie/1002"), c.names("MOVIE|dune").map { it.ref }.sorted())
        assertEquals("tmdb/movie/1001", c.poster("AAAAAAA1xyz.jpg"))
        assertEquals(155, c.minutes("tmdb/movie/1002"))
        assertEquals(setOf("MOVIE|dune"), c.shared(listOf("MOVIE|dune", "MOVIE|dune part one")))
    }

    @Test fun theTvsOwnFilmStillAnswers() {
        val own = FakeOwn(
            posters = mapOf("ZZZZZZZ9.jpg" to "tmdb/movie/77"),
            names = mapOf("MOVIE|my home video" to listOf(Harvest.NameHit("tmdb/movie/77", 2001, 3, 50))),
            minutes = mapOf("tmdb/movie/77" to 90),
        )
        val c = CombinedClues(packed, own)
        assertEquals("tmdb/movie/77", c.poster("ZZZZZZZ9.jpg"))
        assertEquals(listOf("tmdb/movie/77"), c.names("MOVIE|my home video").map { it.ref })
        assertEquals(90, c.minutes("tmdb/movie/77"))
        assertNull(c.poster("QQQQQQQ0.jpg"))
    }

    @Test fun theTvsWholePosterFileBeatsTheListsCode() {
        val c = CombinedClues(packed, FakeOwn(posters = mapOf("AAAAAAA1other.jpg" to "tmdb/movie/88")))
        assertEquals("tmdb/movie/88", c.poster("AAAAAAA1other.jpg"))
        assertEquals("tmdb/movie/1001", c.poster("AAAAAAA1xyz.jpg"))
    }

    @Test fun bothKnowAFilm_listFactsWin_surerSureKept() {
        val own = FakeOwn(names = mapOf("MOVIE|der wustenplanet" to listOf(
            Harvest.NameHit("tmdb/movie/1001", 1999, 3, 10),  // the TV taught it surer; its year and score are older
            Harvest.NameHit("tmdb/movie/55", 1984, 1, 0),     // a film only the TV links to this name
        )), minutes = mapOf("tmdb/movie/1001" to 1))
        val c = CombinedClues(packed, own)
        val hits = c.names("MOVIE|der wustenplanet").associateBy { it.ref }
        assertEquals(setOf("tmdb/movie/1001", "tmdb/movie/55"), hits.keys)
        hits.getValue("tmdb/movie/1001").let { assertEquals(1984, it.year); assertEquals(3, it.sure); assertEquals(63, it.rating) }
        assertEquals(137, c.minutes("tmdb/movie/1001"))
        assertEquals(setOf("MOVIE|der wustenplanet"), c.shared(listOf("MOVIE|der wustenplanet")))
    }
}
