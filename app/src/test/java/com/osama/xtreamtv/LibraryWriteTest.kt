package com.osama.xtreamtv

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What the shared library writes into the TV's library: never over the TV's own, scores never erased. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class LibraryWriteTest {
    private lateinit var db: RatingsDb

    @Before fun open() {
        val context: Context = RuntimeEnvironment.getApplication()
        context.deleteDatabase("titles.db")
        db = RatingsDb(context)
    }

    private fun work(ref: String, imdb: String?, critics: Int?, at: Long, year: Int = 1999) =
        RatingsDb.LibraryWork(ref, year, 136, "en", "The Matrix", null, 0, 0, null, null, 0, imdb, critics, at)

    private fun one(sql: String, vararg args: String): String? =
        db.readableDatabase.rawQuery(sql, args).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null }

    @Test fun aScoreTheTvHasIsNeverErasedByAThinnerOne() {
        db.writableDatabase.execSQL("INSERT INTO works (ref, imdb, rt, at) VALUES ('tmdb/movie/603', '8.7', 83, 100)")
        db.putLibraryWorks(listOf(work("tmdb/movie/603", "8.8", null, 200)), emptyList())
        assertEquals("8.8", one("SELECT imdb FROM works WHERE ref = ?", "tmdb/movie/603"))
        assertEquals("83", one("SELECT rt FROM works WHERE ref = ?", "tmdb/movie/603"))
    }

    @Test fun anOlderLibraryScoreFillsOnlyWhatIsMissing() {
        db.writableDatabase.execSQL("INSERT INTO works (ref, imdb, rt, at) VALUES ('tmdb/movie/603', '8.7', NULL, 500)")
        db.putLibraryWorks(listOf(work("tmdb/movie/603", "6.0", 80, 200)), emptyList())
        assertEquals("80", one("SELECT rt FROM works WHERE ref = ?", "tmdb/movie/603"))
        // The TV's newer IMDb score stays (independent review, 25 Nov).
        assertEquals("8.7", one("SELECT imdb FROM works WHERE ref = ?", "tmdb/movie/603"))
        assertEquals("500", one("SELECT at FROM works WHERE ref = ?", "tmdb/movie/603"))
    }

    @Test fun aNewerTvScoreIsNeverReplacedWhenAnotherIsMissing() {
        db.writableDatabase.execSQL("INSERT INTO works (ref, imdb, rt, at) VALUES ('tmdb/movie/603', NULL, 85, 500)")
        db.putLibraryWorks(listOf(work("tmdb/movie/603", "7.1", 80, 200)), emptyList())
        assertEquals("85", one("SELECT rt FROM works WHERE ref = ?", "tmdb/movie/603"))
        assertEquals("7.1", one("SELECT imdb FROM works WHERE ref = ?", "tmdb/movie/603"))
    }

    @Test fun factsFillOnlyEmptyColumns() {
        db.writableDatabase.execSQL("INSERT INTO works (ref, year, minutes) VALUES ('tmdb/movie/603', 1998, 0)")
        db.putLibraryWorks(listOf(work("tmdb/movie/603", null, null, 0)), emptyList())
        assertEquals("1998", one("SELECT year FROM works WHERE ref = ?", "tmdb/movie/603"))
        assertEquals("136", one("SELECT minutes FROM works WHERE ref = ?", "tmdb/movie/603"))
        assertNull(one("SELECT imdb FROM works WHERE ref = ?", "tmdb/movie/603"))
    }

    @Test fun cluesNeverReplaceTheTvsOwn() {
        db.writableDatabase.execSQL("INSERT INTO poster_clue (file, ref, sure) VALUES ('FILE1', 'tmdb/movie/1', 3)")
        db.putLibraryClues(listOf(RatingsDb.LibraryName("MOVIE|the matrix", "tmdb/movie/603", 1999, 87)), listOf("FILE1" to "tmdb/movie/603", "FILE2" to "tmdb/movie/603"))
        assertEquals("tmdb/movie/1", one("SELECT ref FROM poster_clue WHERE file = ?", "FILE1"))
        assertEquals("tmdb/movie/603", one("SELECT ref FROM poster_clue WHERE file = ?", "FILE2"))
        assertEquals("1999", one("SELECT year FROM name_clue WHERE k = ? AND ref = ?", "MOVIE|the matrix", "tmdb/movie/603"))
        assertEquals("87", one("SELECT rating FROM name_clue WHERE k = ? AND ref = ?", "MOVIE|the matrix", "tmdb/movie/603"))
    }

    @Test fun picturesAreWrittenOnlyWhereTheTvHasNoneOfTheCurrentRules() {
        db.putArt("tmdb/movie/603", RatingsDb.ArtRow("/own.jpg", null, null, null, GlintArt.RULES))
        db.putLibraryWorks(emptyList(), listOf("tmdb/movie/603" to RatingsDb.ArtRow("/lib.jpg", null, null, null, GlintArt.RULES),
            "tmdb/movie/604" to RatingsDb.ArtRow("/lib2.jpg", null, null, null, GlintArt.RULES)))
        assertEquals("/own.jpg", db.art("tmdb/movie/603")?.backdrop)
        assertEquals("/lib2.jpg", db.art("tmdb/movie/604")?.backdrop)
    }

    @Test fun anAnswerPutDuringTheImportSurvivesTheReload() {
        val cache = hashMapOf(
            "pl:MOVIE:1" to Ratings.Entry("7.0", 70, 100, Ratings.How.ID, "tmdb/movie/1"),   // written already
            "pl:MOVIE:2" to Ratings.Entry("8.0", 80, 200, Ratings.How.ID, "tmdb/movie/2"),   // put, not written yet
        )
        val fresh = mapOf(
            "pl:MOVIE:1" to Ratings.Entry("7.1", 71, 300, Ratings.How.ID, "tmdb/movie/1"),
            "pl:MOVIE:3" to Ratings.Entry(null, null, 0, Ratings.How.TMDB, "tmdb/movie/3"),
        )
        Ratings.mergeAfterReload(cache, fresh, setOf("pl:MOVIE:2"))
        assertEquals("7.1", cache["pl:MOVIE:1"]?.imdb)
        assertEquals("8.0", cache["pl:MOVIE:2"]?.imdb)
        assertEquals(Ratings.How.TMDB, cache["pl:MOVIE:3"]?.how)
    }

    @Test fun aLibraryDateNeverMovesTheTvsNewerOneBack() {
        db.writableDatabase.execSQL("INSERT INTO works (ref, imdb, rt, at) VALUES ('tmdb/movie/603', '8.7', NULL, 900)")
        db.putLibraryWorks(listOf(work("tmdb/movie/603", null, 83, 200)), emptyList())
        assertEquals("83", one("SELECT rt FROM works WHERE ref = ?", "tmdb/movie/603"))
        assertEquals("900", one("SELECT at FROM works WHERE ref = ?", "tmdb/movie/603"))
    }

    @Test fun anEmptyAnswerNeverErasesTheProvidersRunningTime() {
        val key = "pl1:MOVIE:42"
        db.putDetail(key, RatingsDb.Detail(RatingsDb.Detail.TMDB_OWED, null, null, null, null, null, 0, 47, "provider"))
        db.putDetail(key, RatingsDb.Detail(RatingsDb.Detail.NO_ID, null, null, null, null, null, 0, 0, "tmdb"))
        assertEquals("local/pl1/MOVIE/42", one("SELECT ref FROM titles WHERE pl = 'pl1' AND id = '42'"))
        assertEquals(47, db.localMinutes("pl1", ContentType.MOVIE)["42"])
    }

    @Test fun theMinutesReadKeepsTimeOrMarksNone() {
        db.putLocalMinutes("pl1:MOVIE:7", 95)
        db.putLocalMinutes("pl1:MOVIE:8", 0)
        assertEquals(95, db.localMinutes("pl1", ContentType.MOVIE)["7"])
        assertNull(db.localMinutes("pl1", ContentType.MOVIE)["8"])          // no time: never a pick
        assertTrue("8" in db.localIds("pl1", ContentType.MOVIE))              // but not asked again
        db.writableDatabase.execSQL("INSERT INTO titles (pl, type, id, ref) VALUES ('pl1', 'MOVIE', '9', 'tmdb/movie/603')")
        db.putLocalMinutes("pl1:MOVIE:9", 120)
        assertEquals("tmdb/movie/603", one("SELECT ref FROM titles WHERE pl = 'pl1' AND id = '9'"))   // a film link is never replaced
    }

    @Test fun theLibrarysTrailerFillsOnlyAnEmptyOne() {
        db.writableDatabase.execSQL("INSERT INTO works (ref, trailer, trailer_ok) VALUES ('tmdb/movie/1', 'https://youtube.com/watch?v=OWNOWNOWN01', 1)")
        db.putLibraryWorks(listOf(
            RatingsDb.LibraryWork("tmdb/movie/1", 1999, 100, "en", "A", null, 0, 0, null, null, 0, null, null, 0, "https://www.youtube.com/watch?v=LIBRARY0001"),
            RatingsDb.LibraryWork("tmdb/movie/2", 1999, 100, "en", "B", null, 0, 0, null, null, 0, null, null, 0, "https://www.youtube.com/watch?v=LIBRARY0002"),
        ), emptyList())
        assertEquals("https://youtube.com/watch?v=OWNOWNOWN01", one("SELECT trailer FROM works WHERE ref = 'tmdb/movie/1'"))
        assertEquals("https://www.youtube.com/watch?v=LIBRARY0002", one("SELECT trailer FROM works WHERE ref = 'tmdb/movie/2'"))
        assertEquals("1", one("SELECT trailer_ok FROM works WHERE ref = 'tmdb/movie/2'"))
    }

    @Test fun aWorksEntryCarriesEveryKnownField() {
        db.writableDatabase.execSQL("INSERT INTO works (ref, imdb, rt, at, trailer, trailer_ok, award) VALUES ('tmdb/movie/603', '8.7', 83, 100, 'https://youtube.com/x', 1, 'Oscar')")
        val e = db.workEntry("tmdb/movie/603", Ratings.How.TMDB)!!
        assertEquals("8.7", e.imdb); assertEquals(83, e.tomatoes); assertEquals(100L, e.at)
        assertEquals("https://youtube.com/x", e.trailer); assertEquals("Oscar", e.award)
        assertNull(db.workEntry("tmdb/movie/999", Ratings.How.TMDB))
    }
}
