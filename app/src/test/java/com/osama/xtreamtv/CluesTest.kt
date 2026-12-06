package com.osama.xtreamtv

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The matching rules read films by name and by poster only through [Clues]: another source changes every answer. */
class CluesTest {
    private class Fake(val posters: Map<String, String>, val byName: Map<String, List<Harvest.NameHit>>, val lens: Map<String, Int> = emptyMap(), val broken: Boolean = false) : ClueSource {
        override fun poster(file: String): String? = if (broken) error("no library") else posters[file]
        override fun names(key: String): List<Harvest.NameHit> = if (broken) error("no library") else byName[key].orEmpty()
        override fun shared(keys: Collection<String>): Set<String> = if (broken) error("no library") else keys.filter { k -> byName[k].orEmpty().map { it.ref }.distinct().size >= 2 }.toSet()
        override fun minutes(ref: String): Int = if (broken) error("no library") else lens[ref] ?: 0
    }

    private val before = Clues.source
    @After fun putBack() { Clues.source = before }

    private val dune = Harvest.nameKey("MOVIE", "Dune")!!
    private val file = "abcdefghijklmnopqrstuvwxyz12"

    @Test fun lookupAsksTheSourceInUse() {
        Clues.source = Fake(mapOf(file to "tmdb/movie/1"), mapOf(dune to listOf(Harvest.NameHit("tmdb/movie/2", 2021, RatingsDb.CLUE_TMDB))))
        assertEquals("tmdb/movie/1" to "poster", Harvest.lookup(ContentType.MOVIE, "Dune", null, "http://x/t/p/w500/$file.jpg"))
        assertEquals("tmdb/movie/2" to "name", Harvest.lookup(ContentType.MOVIE, "Dune", null, null))
        assertEquals("tmdb/movie/2" to "name and year", Harvest.lookup(ContentType.MOVIE, "Dune", "2021", null))
    }

    @Test fun aCompleteListNeverGuessesBetweenTwoFilmsOfOneName() {
        Clues.source = Fake(emptyMap(), mapOf(dune to listOf(
            Harvest.NameHit("tmdb/movie/2", 2021, RatingsDb.CLUE_TMDB), Harvest.NameHit("tmdb/movie/3", 1984, RatingsDb.CLUE_TMDB))))
        assertNull(Harvest.lookup(ContentType.MOVIE, "Dune", null, null))
        assertEquals("tmdb/movie/3" to "name and year", Harvest.lookup(ContentType.MOVIE, "Dune", "1984", null))
        assertEquals(setOf(dune), Clues.shared(listOf(dune, "MOVIE|other")))
    }

    @Test fun aSourceThatFailsDecidesNothing() {
        Clues.source = Fake(emptyMap(), emptyMap(), broken = true)
        assertNull(Clues.poster(file))
        assertEquals(emptyList<Harvest.NameHit>(), Clues.names(dune))
        assertEquals(emptySet<String>(), Clues.shared(listOf(dune)))
        assertEquals(0, Clues.minutes("tmdb/movie/2"))
        assertNull(Harvest.lookup(ContentType.MOVIE, "Dune", null, null))
    }
}
