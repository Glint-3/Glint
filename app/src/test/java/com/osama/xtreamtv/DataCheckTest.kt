package com.osama.xtreamtv

import com.osama.xtreamtv.DataCheck.Match
import com.osama.xtreamtv.DataCheck.Pic
import com.osama.xtreamtv.DataCheck.Row
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The data check's counting (fd14) over a small made-up library: no Android, no database. */
class DataCheckTest {

    private fun movie(
        name: String, work: String, year: Int? = 2000, match: Match = Match.TMDB, poster: Boolean = true,
        backdrop: Pic = Pic.HAS, logo: Pic = Pic.HAS, score: Boolean = true, folded: String = TextRules.fold(name),
    ) = Row("movies", name, work, folded, year, match, poster, backdrop, logo, score)

    private fun show(name: String, work: String, episodes: Boolean, year: Int? = 2010) =
        Row("series", name, work, TextRules.fold(name), year, Match.TMDB, true, Pic.HAS, Pic.HAS, true, episodes)

    private val rows = listOf(
        // One work, three copies.
        movie("Heat", "tmdb/movie/949", 1995),
        movie("Heat 4K", "tmdb/movie/949", 1995, folded = "heat"),
        movie("Heat CAM", "tmdb/movie/949", 1995, folded = "heat"),
        // Two copies of another.
        movie("Alien", "tmdb/movie/348", 1979),
        movie("Alien HD", "tmdb/movie/348", 1979, folded = "alien"),
        // Suspected duplicates: same folded name, years one apart (one matched, one not).
        movie("Arrival", "tmdb/movie/329865", 2016),
        movie("ARRIVAL", "name:MOVIE:arrival|2017", 2017, match = Match.NONE, poster = false, backdrop = Pic.NOT_ASKED, logo = Pic.NOT_ASKED, score = false),
        // Same name, years far apart: a remake, not a duplicate.
        movie("Dune", "tmdb/movie/841", 1984),
        movie("Dune", "tmdb/movie/438631", 2021),
        // Matched another way, no backdrop at TMDB, no logo asked, no year.
        movie("Obscure", "imdb/movie/tt1", null, match = Match.OTHER, backdrop = Pic.NONE, logo = Pic.NOT_ASKED),
        // Series: two works, one copy each read, one not; a second copy of the read one.
        show("Dark", "tmdb/show/70523", episodes = true),
        show("Dark S01", "tmdb/show/70523", episodes = false),
        show("Lost", "tmdb/show/4607", episodes = false),
    )

    private val report = DataCheck.count(rows, serversKnown = 3, serversFailing = 1, scoresOn = true)
    private val movies = report.kind("movies")!!
    private val series = report.kind("series")!!

    @Test
    fun titlesAndWorks() {
        assertEquals(10, movies.titles)
        assertEquals(7, movies.works)
        assertEquals(3, series.titles)
        assertEquals(2, series.works)
    }

    @Test
    fun matches() {
        assertEquals(8, movies.tmdb)
        assertEquals(1, movies.otherMatch)
        assertEquals(1, movies.unmatched)
        assertEquals(1, movies.problem("unmatched")!!.count)
        assertEquals(listOf("ARRIVAL"), movies.problem("unmatched")!!.examples)
    }

    @Test
    fun copies() {
        assertEquals(2, movies.multiCopyWorks)
        assertEquals(listOf("Heat" to 3, "Alien" to 2), movies.largest)
        assertEquals(1, series.multiCopyWorks)
    }

    @Test
    fun duplicates() {
        val d = movies.problem("duplicates")!!
        assertEquals(2, d.count)
        assertEquals(listOf("Arrival (2016) [tmdb/movie/329865] / ARRIVAL (2017) [name:MOVIE:arrival|2017]"), d.examples)
    }

    @Test
    fun duplicatesWithUnknownYears() {
        val r = DataCheck.count(listOf(movie("X", "a", null), movie("x", "b", null), movie("X", "c", 2001))).kind("movies")!!
        assertEquals(2, r.problem("duplicates")!!.count)
    }

    @Test
    fun pictures() {
        assertEquals(1, movies.problem("no_poster")!!.count)
        val backdrop = movies.problem("no_backdrop")!!
        assertEquals(2, backdrop.count)
        assertEquals(1, backdrop.notAsked)
        // Examples show the ones TMDB answered first (they are the real gaps).
        assertEquals(listOf("Obscure"), backdrop.examples)
        val logo = movies.problem("no_logo")!!
        assertEquals(2, logo.count)
        assertEquals(2, logo.notAsked)
    }

    @Test
    fun scoresYearsEpisodes() {
        assertEquals(1, movies.problem("no_score")!!.count)
        assertEquals(1, movies.problem("no_year")!!.count)
        assertEquals(null, movies.problem("no_episodes"))
        val e = series.problem("no_episodes")!!
        assertEquals(1, e.count)
        assertEquals(listOf("Lost"), e.examples)
    }

    @Test
    fun atMostFiveExamples() {
        val many = (1..12).map { movie("Film $it", "w$it", poster = false) }
        val p = DataCheck.count(many).kind("movies")!!.problem("no_poster")!!
        assertEquals(12, p.count)
        assertEquals(5, p.examples.size)
    }

    @Test
    fun emptyLibrary() {
        val r = DataCheck.count(emptyList())
        assertTrue(r.kinds.isEmpty())
        assertTrue(r.toJson().startsWith("{\"ms\":0"))
    }

    @Test
    fun textAndJson() {
        report.ms = 1234
        val text = report.toText(names = true)
        assertTrue(text.startsWith("Data check (took 1.2 s · scores on)"))
        assertTrue(text.contains("  movies titles: 10\n"))
        assertTrue(text.contains("  movies no backdrop: 2 (1 not asked yet) · e.g. \"Obscure\"\n"))
        assertTrue(text.contains("  picture servers failing: 1 of 3 remembered\n"))
        val hidden = report.toText(names = false)
        assertFalse(hidden.contains("Obscure"))
        assertFalse(hidden.contains("Heat"))
        val json = report.toJson()
        assertTrue(json.contains("\"ms\":1234"))
        assertTrue(json.contains("\"movies\":{\"titles\":10,\"works\":7"))
        assertTrue(json.contains("\"no_backdrop\":{\"count\":2,\"not_asked\":1,\"examples\":[\"Obscure\"]}"))
        assertTrue(json.contains("\"picture_servers_failing\":1"))
        assertTrue(report.summaryLine().contains("movies 10 titles 7 works"))
    }

    @Test
    fun jsonEscapes() {
        assertEquals("\"a\\\"b\\\\c\\nd\\u0001\"", DataCheck.q("a\"b\\c\nd\u0001"))
        assertEquals("\"فيلم\"", DataCheck.q("فيلم"))
    }

    @Test
    fun nameKeyParts() {
        assertEquals("the godfather" to 1972, DataCheck.splitNameKey("name:MOVIE:the godfather|1972"))
        assertEquals("dark|s2" to null, DataCheck.splitNameKey("name:SERIES:dark|s2|"))
        assertEquals("heat" to null, DataCheck.splitNameKey("name:MOVIE:heat|"))
    }
}
