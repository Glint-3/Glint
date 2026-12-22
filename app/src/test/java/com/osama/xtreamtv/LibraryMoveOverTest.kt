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
        val half = LibraryMoveOver.run(db.writableDatabase, keepGoing = { steps++ < 1 }, batch = 1)
        assertFalse(half.done)
        assertTrue(LibraryMoveOver.due(db.writableDatabase))
        val rest = LibraryMoveOver.run(db.writableDatabase)
        assertTrue(rest.done)
        assertEquals(2, half.names + rest.names); assertEquals(1, half.posters + rest.posters)
    }

    private fun meta(k: String, v: String?) =
        if (v == null) db.writableDatabase.execSQL("DELETE FROM meta WHERE k = ?", arrayOf(k))
        else db.writableDatabase.execSQL("INSERT OR REPLACE INTO meta (k, v) VALUES (?, ?)", arrayOf(k, v))

    /** A TV cleaned before 22 Dec: its poster rows once more, its names (and Search's word list) left as they are. */
    @Test fun aTvCleanedBeforeClearsOnlyItsPosterRowsAgain() {
        LibraryMoveOver.run(db.writableDatabase)
        fill()
        assertFalse(LibraryMoveOver.due(db.writableDatabase))
        meta("moveover_posters", null)
        assertTrue(LibraryMoveOver.due(db.writableDatabase))
        val r = LibraryMoveOver.run(db.writableDatabase)
        assertTrue(r.done); assertEquals(0, r.names); assertEquals(1, r.posters)
        assertTrue(hasName(Harvest.nameKey("MOVIE", "Something Else")!!, "tmdb/movie/1001"))
        assertFalse(LibraryMoveOver.due(db.writableDatabase))
    }

    /** A new list that arrives while the second pass is half way still gets its names cleaned. */
    @Test fun aNewListHalfWayStartsWithItsNames() {
        LibraryMoveOver.run(db.writableDatabase)
        fill(); meta("moveover_posters", null)
        assertFalse(LibraryMoveOver.run(db.writableDatabase, keepGoing = { false }).done)
        meta("moveover_done", "0")
        assertEquals(2, LibraryMoveOver.run(db.writableDatabase).names)
    }

    /** A film of the changes layer: its poster rows go by what the layer says, and the answers stay the same. */
    @Test fun aChangedFilmGoesByTheLayer() {
        PackedLayer.apply(db.writableDatabase, listOf(PackedLayer.Change.Card("m1001", 1984, null, 100, "0123456789abcdef", emptyMap(), listOf("NEWPOST1"))))
        poster("NEWPOST1abcdefghijklmno.jpg", "tmdb/movie/1001")       // the layer gives it to 1001: goes
        poster("AAAAAAA1abcdefghijklmno.jpg", "tmdb/movie/1001")       // no longer among its posters: stays
        val c = { CombinedClues(Format2Store.clues(db.writableDatabase)!!, object : CombinedClues.OwnClues {
            override fun poster(file: String) = db.posterClueOwn(file)
            override fun names(key: String) = db.nameCluesOwn(key)
            override fun minutes(ref: String) = db.workMinutes(ref)
        }) }
        val files = listOf("NEWPOST1abcdefghijklmno.jpg", "AAAAAAA1abcdefghijklmno.jpg")
        val before = files.map { c().poster(it) }
        LibraryMoveOver.run(db.writableDatabase)
        assertFalse(hasPoster(files[0])); assertTrue(hasPoster(files[1]))
        assertEquals(before, files.map { c().poster(it) })
    }

    /** Only the posters the list does not already give to the film are worth a row. */
    @Test fun aFilmReadAheadKeepsOnlyWhatTheListLacks() {
        val c = CombinedClues(Format2Store.clues(db.writableDatabase)!!)
        val files = listOf("AAAAAAA1abcdefghijklmno.jpg", "SHARED01abcdefghijklmno.jpg", "BBBBBBB2abcdefghijklmno.jpg", "UNKNOWN9abcdefghijklmno.jpg")
        assertEquals(files.drop(1), c.notInList("tmdb/movie/1001", files))
    }
}
