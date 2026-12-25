package com.osama.xtreamtv

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** 7 Dec: what can be fetched again goes after 30 days unused; what the family uses always stays. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class CacheExpiryTest {
    private lateinit var db: RatingsDb
    private val day = 86_400_000L
    private val now = 400 * day

    @Before fun open() {
        val context: Context = RuntimeEnvironment.getApplication()
        context.deleteDatabase("titles.db")
        db = RatingsDb(context)
    }

    private val w get() = db.writableDatabase
    private fun has(sql: String, vararg a: String) = w.rawQuery(sql, a).use { it.moveToFirst() }
    private fun title(type: String, id: String, ref: String) = w.execSQL("INSERT INTO titles (pl, type, id, ref) VALUES ('p', ?, ?, ?)", arrayOf<Any>(type, id, ref))
    private fun work(ref: String) {
        w.execSQL("INSERT OR REPLACE INTO works (ref) VALUES (?)", arrayOf<Any>(ref))
        w.execSQL("INSERT OR REPLACE INTO extras (ref, data, at) VALUES (?, '{}', 0)", arrayOf<Any>(ref))
        w.execSQL("INSERT OR REPLACE INTO art (key, poster) VALUES (?, 'p.jpg')", arrayOf<Any>(ref))
    }
    private fun season(ref: String, at: Long) = w.execSQL("INSERT OR REPLACE INTO season_episodes (ref, season, data, at) VALUES (?, 1, '[]', ?)", arrayOf<Any>(ref, at))
    private fun store(k: String, v: String) {
        w.execSQL("CREATE TABLE IF NOT EXISTS store (name TEXT NOT NULL, k TEXT NOT NULL, t TEXT NOT NULL, v TEXT, PRIMARY KEY (name, k))")
        w.execSQL("INSERT OR REPLACE INTO store (name, k, t, v) VALUES ('playlist_p', ?, 's', ?)", arrayOf<Any>(k, v))
    }

    @Test fun oldSeasonsGoUnlessSomeoneIsWatching() {
        title("SERIES", "7", "tmdb/show/7")
        season("tmdb/show/1", now - 40 * day)       // old, nobody watching: goes
        season("tmdb/show/2", now - 3 * day)        // fresh: stays
        season("tmdb/show/3", now - 40 * day)       // old but watched: stays
        season("tmdb/show/7", now - 40 * day)       // old, on the playlist: stays
        store("watched", "[\"w:tmdb/show/3:s1:e2\"]")
        val r = CacheExpiry.run(w, now)
        assertEquals(1, r.seasons)
        assertFalse(has("SELECT 1 FROM season_episodes WHERE ref = 'tmdb/show/1'"))
        assertTrue(has("SELECT 1 FROM season_episodes WHERE ref = 'tmdb/show/2'"))
        assertTrue(has("SELECT 1 FROM season_episodes WHERE ref = 'tmdb/show/3'"))
        assertTrue(has("SELECT 1 FROM season_episodes WHERE ref = 'tmdb/show/7'"))
    }

    @Test fun aFilmThatLeftGoesAfterThirtyDaysAway() {
        title("MOVIE", "1", "tmdb/movie/1"); work("tmdb/movie/1")
        work("tmdb/movie/2")                         // left the playlists
        work("tmdb/movie/3")                         // left, but in My list
        title("MOVIE", "30", "tmdb/movie/3")
        store("favorites_MOVIE", "[{\"type\":\"MOVIE\",\"id\":\"30\"}]")
        w.execSQL("DELETE FROM titles WHERE id = '30'")
        // My list is read through the titles: kept by its id while the title is still known somewhere else.
        title("MOVIE", "30", "tmdb/movie/3")
        CacheExpiry.run(w, now)                      // day one: noted as away, nothing removed
        assertTrue(has("SELECT 1 FROM works WHERE ref = 'tmdb/movie/2'"))
        val r = CacheExpiry.run(w, now + 31 * day)   // a month later: gone, with its picture and trailers
        assertEquals(1, r.films)
        assertFalse(has("SELECT 1 FROM works WHERE ref = 'tmdb/movie/2'"))
        assertFalse(has("SELECT 1 FROM art WHERE key = 'tmdb/movie/2'"))
        assertFalse(has("SELECT 1 FROM extras WHERE ref = 'tmdb/movie/2'"))
        assertTrue(has("SELECT 1 FROM works WHERE ref = 'tmdb/movie/1'"))
        assertTrue(has("SELECT 1 FROM works WHERE ref = 'tmdb/movie/3'"))
    }

    @Test fun aFilmThatCameBackStays() {
        work("tmdb/movie/5")
        CacheExpiry.run(w, now)                      // away
        title("MOVIE", "5", "tmdb/movie/5")          // back on the playlist before the month is over
        CacheExpiry.run(w, now + 10 * day)
        val r = CacheExpiry.run(w, now + 40 * day)
        assertEquals(0, r.films)
        assertTrue(has("SELECT 1 FROM works WHERE ref = 'tmdb/movie/5'"))
    }

    private fun page(ref: String, at: Long) = w.execSQL("INSERT OR REPLACE INTO extras (ref, data, at) VALUES (?, '{}', ?)", arrayOf<Any>(ref, at))

    @Test fun aPageGoesAfterTwoWeeksUnlessItIsTheFamilysOwn() {
        for (i in 1..4) title("MOVIE", "$i", "tmdb/movie/$i")
        title("SERIES", "9", "tmdb/show/9")
        page("tmdb/movie/1", now - 15 * day)        // on the playlist, opened long ago: goes
        page("tmdb/movie/2", now - 13 * day)        // still fresh: stays
        page("tmdb/movie/3", now - 90 * day)        // in My list: stays
        page("tmdb/movie/4", now - 90 * day)        // a resume point: stays
        title("MOVIE", "5", "tmdb/movie/5"); page("tmdb/movie/5", now - 90 * day)   // downloaded: stays
        page("tmdb/show/9", now - 90 * day)         // Continue watching, by its series: stays
        store("favorites_MOVIE", "[{\"type\":\"MOVIE\",\"id\":\"3\"}]")
        store("pos_w:tmdb/movie/4", "1000")
        store("continue_series", "[{\"type\":\"EPISODE\",\"id\":\"77\",\"series\":\"9\"}]")
        assertEquals(1, CacheExpiry.run(w, now, downloaded = setOf("MOVIE:5")).pages)
        assertFalse(has("SELECT 1 FROM extras WHERE ref = 'tmdb/movie/1'"))
        for (r in listOf("tmdb/movie/2", "tmdb/movie/3", "tmdb/movie/4", "tmdb/movie/5", "tmdb/show/9")) assertTrue(r, has("SELECT 1 FROM extras WHERE ref = '$r'"))
    }

    @Test fun theFillerKeepsNoPageAheadButRenewsAnOpenedOne() {
        w.execSQL("INSERT OR REPLACE INTO works (ref) VALUES ('tmdb/show/1')"); w.execSQL("INSERT OR REPLACE INTO works (ref) VALUES ('tmdb/show/2')")
        db.putExtras("tmdb/show/1", "{\"a\":1}", 5, "Ended", null, 3, ahead = true)
        assertNull(db.extras("tmdb/show/1"))
        assertEquals("the status is kept all the same", "Ended", db.workStatus("tmdb/show/1"))
        db.putExtras("tmdb/show/2", "{\"a\":1}", 5, null, null, 0)
        db.putExtras("tmdb/show/2", "{\"a\":2}", 6, null, null, 0, ahead = true)
        assertEquals("{\"a\":2}", db.extras("tmdb/show/2")!!.first)
    }

    @Test fun onceADay() {
        CacheExpiry.runIfDue(w, now)
        assertNull(CacheExpiry.runIfDue(w, now + 1000))
        assertTrue(CacheExpiry.runIfDue(w, now + day) != null)
    }
}
