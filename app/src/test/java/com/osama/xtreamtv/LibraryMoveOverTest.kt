package com.osama.xtreamtv

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** Step 5: the old library rows the complete list repeats go; every row with something of its own stays. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class LibraryMoveOverTest {
    private lateinit var db: RatingsDb
    private val tinyDir: File get() = File(javaClass.classLoader!!.getResource("format2-tiny/manifest2.json")!!.toURI()).parentFile

    @Before fun open() {
        val context: Context = RuntimeEnvironment.getApplication()
        context.deleteDatabase("titles.db")
        db = RatingsDb(context)
        Format2Store.install(db.writableDatabase, tinyDir, Format2Store.parseManifest(File(tinyDir, "manifest2.json").readText()))
    }

    private fun name(k: String, ref: String, year: Int = 0, sure: Int = 3, rating: Int = 0) =
        db.writableDatabase.execSQL("INSERT INTO name_clue (k, ref, year, sure, rating, src) VALUES (?, ?, ?, ?, ?, 0)", arrayOf<Any>(k, ref, year, sure, rating))
    private fun poster(file: String, ref: String) =
        db.writableDatabase.execSQL("INSERT INTO poster_clue (file, ref, sure, src) VALUES (?, ?, 3, 0)", arrayOf<Any>(file, ref))
    private fun hasName(k: String, ref: String) = db.readableDatabase.rawQuery("SELECT 1 FROM name_clue WHERE k = ? AND ref = ?", arrayOf(k, ref)).use { it.moveToFirst() }
    private fun hasPoster(file: String) = db.readableDatabase.rawQuery("SELECT 1 FROM poster_clue WHERE file = ?", arrayOf(file)).use { it.moveToFirst() }

    private fun onPlaylist(ref: String) =
        db.writableDatabase.execSQL("INSERT INTO titles (pl, type, id, ref) VALUES ('p', 'MOVIE', ?, ?)", arrayOf<Any>(ref, ref))

    private fun fill() {
        onPlaylist("tmdb/movie/1002"); onPlaylist("tmdb/movie/1003")
        val dune = Harvest.nameKey("MOVIE", "Dune")!!
        name(dune, "tmdb/movie/1001", year = 1984)                     // a film on no playlist: goes
        name(Harvest.nameKey("MOVIE", "Something Else")!!, "tmdb/movie/1001")   // same film: goes
        name(dune, "tmdb/movie/1002", sure = 9)                        // a film on a playlist: stays
        name(Harvest.nameKey("MOVIE", "Only One")!!, "tmdb/movie/1003", year = 2000, rating = 55)   // on a playlist: stays
        poster("AAAAAAA1abcdefghijklmno.jpg", "tmdb/movie/1001")       // the list gives this code to 1001 only: goes
        poster("SHARED01abcdefghijklmno.jpg", "tmdb/movie/1001")       // a code two films hold: stays
        poster("BBBBBBB2abcdefghijklmno.jpg", "tmdb/movie/1001")       // the list gives it to another film: stays
    }

    @Test fun onlyRowsTheListRepeatsGo() {
        fill()
        assertTrue(LibraryMoveOver.due(db.writableDatabase))
        val r = LibraryMoveOver.run(db.writableDatabase)
        assertTrue(r.done); assertEquals(2, r.names); assertEquals(1, r.posters)
        val dune = Harvest.nameKey("MOVIE", "Dune")!!
        assertFalse(hasName(dune, "tmdb/movie/1001"))
        assertTrue(hasName(dune, "tmdb/movie/1002"))
        assertFalse(hasName(Harvest.nameKey("MOVIE", "Something Else")!!, "tmdb/movie/1001"))
        assertTrue(hasName(Harvest.nameKey("MOVIE", "Only One")!!, "tmdb/movie/1003"))
        assertFalse(hasPoster("AAAAAAA1abcdefghijklmno.jpg"))
        assertTrue(hasPoster("SHARED01abcdefghijklmno.jpg"))
        assertTrue(hasPoster("BBBBBBB2abcdefghijklmno.jpg"))
        assertFalse("once per list version", LibraryMoveOver.due(db.writableDatabase))
        LibraryMoveOver.forget(db.writableDatabase)
        assertTrue("again after a restore", LibraryMoveOver.due(db.writableDatabase))
    }

    /** The films on the playlists keep today's answers (a film on no playlist answers from the list alone). */
    @Test fun thePlaylistAnswersStayTheSame() {
        fill()
        val own = object : CombinedClues.OwnClues {
            override fun poster(file: String) = db.posterClueOwn(file)
            override fun names(key: String) = db.nameCluesOwn(key)
            override fun minutes(ref: String) = db.workMinutes(ref)
        }
        val c = CombinedClues(Format2Store.clues(db.writableDatabase)!!, own)
        val keys = listOf("Dune", "Dune Part One", "Something Else", "Only One").map { Harvest.nameKey("MOVIE", it)!! }
        val files = listOf("AAAAAAA1abcdefghijklmno.jpg", "SHARED01abcdefghijklmno.jpg", "BBBBBBB2abcdefghijklmno.jpg")
        val here = setOf("tmdb/movie/1002", "tmdb/movie/1003")
        fun answers() = keys.map { k -> c.names(k).filter { it.ref in here }.sortedBy { it.ref }.joinToString { "${it.ref}/${it.year}/${it.sure}/${it.rating}" } } + files.map { c.poster(it) }
        val before = answers()
        LibraryMoveOver.run(db.writableDatabase)
        assertEquals(before, answers())
    }

    @Test fun aStopHalfWayGoesOnFromWhereItWas() {
        fill()
        var steps = 0
        val half = LibraryMoveOver.run(db.writableDatabase, keepGoing = { steps++ < 100 }, batch = 16)
        assertFalse(half.done)
        assertTrue(LibraryMoveOver.due(db.writableDatabase))
        val rest = LibraryMoveOver.run(db.writableDatabase)
        assertTrue(rest.done)
        assertEquals(2, half.names + rest.names); assertEquals(1, half.posters + rest.posters)
    }
}
