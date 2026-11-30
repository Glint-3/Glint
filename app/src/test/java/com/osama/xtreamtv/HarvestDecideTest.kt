package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The one place a title is matched against the library's clues ([Harvest.decide]): each rule, their
 * order, and what must never match. Made-up films; a tiny library in memory.
 */
class HarvestDecideTest {

    private val posters = HashMap<String, String>()
    private val names = HashMap<String, MutableList<Harvest.NameHit>>()

    private fun film(ref: String, name: String, year: Int, sure: Int = 3, rating: Int = 0) {
        val kind = Harvest.kindOf(ref)
        names.getOrPut(Harvest.nameKey(kind, name)!!) { ArrayList() }.add(Harvest.NameHit(ref, year, sure, rating))
    }

    private fun decide(name: String?, year: String? = null, poster: String? = null, hint: IntRange? = null, rating: String? = null, type: ContentType = ContentType.MOVIE) =
        Harvest.decide(type, name, year, poster, hint, { posters[it] }, { names[it].orEmpty() }, Harvest.providerRating(rating))

    @Test fun thePosterDecidesAlone() {
        posters["abcdefghijklmnopqrstuvwx"] = "tmdb/movie/1"
        film("tmdb/movie/2", "Heat", 1995)
        assertEquals("tmdb/movie/1" to "poster", decide("Heat", poster = "abcdefghijklmnopqrstuvwx"))
    }

    @Test fun aSeriesPosterNeverNamesAMovie() {
        posters["abcdefghijklmnopqrstuvwx"] = "tmdb/show/9"
        assertNull(decide("Anything At All", poster = "abcdefghijklmnopqrstuvwx"))
        assertEquals("tmdb/show/9" to "poster", decide("Anything At All", poster = "abcdefghijklmnopqrstuvwx", type = ContentType.SERIES))
    }

    @Test fun aNameWithItsYearOneOffEitherWay() {
        film("tmdb/movie/1", "Enemy", 2014)
        assertEquals("tmdb/movie/1" to "name and year", decide("Enemy", "2013"))
        assertEquals("tmdb/movie/1" to "name and year", decide("Enemy", "2015"))
        assertNull(decide("Enemy", "2010"))
    }

    @Test fun twoFilmsOfOneNameWithinAYearDecideNothing() {
        film("tmdb/movie/1", "The Accident", 2023)
        film("tmdb/movie/2", "The Accident", 2024)
        assertNull(decide("The Accident", "2024"))
        assertNull(decide("The Accident"))
    }

    @Test fun aNameAloneOnlyWhenOneSureFilmHasIt() {
        film("tmdb/movie/1", "Zootopia", 2016)
        assertEquals("tmdb/movie/1" to "name", decide("Zootopia"))
        film("tmdb/movie/5", "Obscure Thing", 2001, sure = 2)
        assertNull("a name that is not sure decides nothing alone", decide("Obscure Thing"))
    }

    @Test fun aMovieAndASeriesOfOneNameAreKeptApart() {
        film("tmdb/movie/1", "Fargo", 1996)
        film("tmdb/show/2", "Fargo", 2014)
        assertEquals("tmdb/movie/1", decide("Fargo")?.first)
        assertEquals("tmdb/show/2", decide("Fargo", type = ContentType.SERIES)?.first)
    }

    @Test fun theNameAsWrittenComesBeforeItsOtherReadings() {
        // "Cherry 2000" is a film's name: it is not read as "Cherry" of the year 2000 when the library knows it.
        film("tmdb/movie/1", "Cherry 2000", 1987)
        film("tmdb/movie/2", "Cherry", 1999)
        assertEquals("tmdb/movie/1" to "name", decide("Cherry 2000"))
    }

    @Test fun aYearLeftAtTheEndIsReadAsTheYearWhenTheNameAsWrittenIsUnknown() {
        film("tmdb/movie/1", "Enemy", 2014)
        assertEquals("tmdb/movie/1" to "name and year", decide("Enemy 2013"))
        film("tmdb/movie/3", "Escape Plan", 2013)
        assertEquals("tmdb/movie/3" to "name", decide("Escape Plan 1"))
    }

    @Test fun theCategorysYearPicksAmongFilmsOfOneName() {
        film("tmdb/movie/1", "The End", 2019)
        film("tmdb/movie/2", "The End", 2024)
        assertNull(decide("The End"))
        assertEquals("tmdb/movie/2" to "name and category", decide("The End", hint = 2024..2024))
    }

    @Test fun theCategorysYearRefusesAnOldFilmOfThatName() {
        film("tmdb/movie/1", "Heat", 1995)
        assertEquals("tmdb/movie/1" to "name", decide("Heat"))
        assertNull("a 1995 film in a category of 2024: more likely a newer film of that name", decide("Heat", hint = 2024..2024))
        assertEquals("tmdb/movie/1" to "name", decide("Heat", hint = 1996..1997))
    }

    @Test fun theProvidersRatingTellsTwoFilmsOfOneNameApart() {
        film("tmdb/movie/1", "Aladdin", 1992, rating = 76)
        film("tmdb/movie/2", "Aladdin", 2019, rating = 67)
        assertEquals("tmdb/movie/2" to "name and rating", decide("Aladdin", rating = "6.7"))
        assertEquals("tmdb/movie/1" to "name and rating", decide("Aladdin", rating = "7.6"))
        assertNull("a rounded rating fits half of all films", decide("Aladdin", rating = "7"))
        assertNull(decide("Aladdin", rating = "7.0"))
        assertNull("no rating", decide("Aladdin"))
    }

    @Test fun theRatingRuleRefusesWhenItCannotTell() {
        film("tmdb/movie/1", "Vice", 2015, rating = 67)
        film("tmdb/movie/2", "Vice", 2018, rating = 70)
        assertNull("two films close to the rating", decide("Vice", rating = "6.8"))
        names.clear()
        film("tmdb/movie/1", "Risk", 2017, rating = 61)
        film("tmdb/movie/2", "Risk", 2020, rating = 0)
        assertNull("a film whose average is not known could be the one", decide("Risk", rating = "6.1"))
    }

    @Test fun namesTooShortToMeanAnything() {
        film("tmdb/movie/1", "Up", 2009)
        assertNull(decide(""))
        assertNull(decide("-"))
        assertNull(decide(null))
        assertNull(decide("X"))
    }

    @Test fun onlyARatingWithADecimalIsWorthComparing() {
        assertEquals(6.7, Harvest.providerRating("6.7")!!, 0.0001)
        assertNull(Harvest.providerRating("6"))
        assertNull(Harvest.providerRating("6.0"))
        assertNull(Harvest.providerRating("0"))
        assertNull(Harvest.providerRating(""))
        assertNull(Harvest.providerRating(null))
        assertNull(Harvest.providerRating("N/A"))
    }

    @Test fun aProvidersOwnPictureIsNeverLearnedAsAPoster() {
        assertEquals("cvsXj3I9Q2iyyIo95AecSd1tad7", Harvest.tmdbPosterFileOf("https://image.tmdb.org/t/p/w600_and_h900_bestv2/cvsXj3I9Q2iyyIo95AecSd1tad7.jpg"))
        assertNull("an md5-named file on a provider's own server", Harvest.tmdbPosterFileOf("https://pictures.example/covers/0123456789abcdef0123456789abcdef.jpg"))
        assertNull(Harvest.tmdbPosterFileOf(null))
    }
}
