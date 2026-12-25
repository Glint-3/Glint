package com.osama.xtreamtv

import android.content.Context
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** 25 Dec: the saved Movies, Series and Search pages come back as they were, and never under another setting or playlist. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class PageSnapshotTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private fun film(n: Int) = StreamItem(ContentType.MOVIE, "$n", "Film $n", "p$n.jpg", "20", "mp4", null, "7", added = 5L + n, year = "1999", tmdb = "$n")
    private fun page(guard: String = "a", films: Int = 25) = PageSnapshot.Page(guard, 42, 21790, listOf(
        PageSnapshot.Row("new", "New and well rated", 0, null, null, 0, (1..films).map(::film), emptyList()),
        PageSnapshot.Row("genres", "Browse by genre", 0, null, "a note", 7, emptyList(), listOf(PageSnapshot.Tile("Drama", "9 movies", film(1), "more:genre:Drama", listOf(film(2), film(3))))),
    ), listOf(PageSnapshot.Choice("__all__", "All movies", 21790)))

    @Before fun clean() = PageSnapshot.forget(context, "p1")

    @Test fun aPageComesBackAsItWas() {
        PageSnapshot.save(context, "p1", ContentType.MOVIE, page())
        val p = PageSnapshot.load(context, "p1", ContentType.MOVIE, "a")!!
        assertEquals(listOf("new", "genres"), p.rows.map { it.key })
        assertEquals((1..25).map(::film), p.rows[0].items)
        assertNull(p.rows[0].note)
        assertEquals("a note", p.rows[1].note)
        assertEquals(page().rows[1].tiles, p.rows[1].tiles)
        assertEquals(listOf(42, 21790), listOf(p.mine, p.count))
        assertEquals(page().choices, p.choices)
    }

    @Test fun neverAnotherPlaylistsKindsOrSettingsPage() {
        PageSnapshot.save(context, "p1", ContentType.MOVIE, page())
        assertNull(PageSnapshot.load(context, "p2", ContentType.MOVIE, "a"))
        assertNull(PageSnapshot.load(context, "p1", ContentType.SERIES, "a"))
        assertNull(PageSnapshot.load(context, "p1", ContentType.MOVIE, "b"))
        assertNotNull(PageSnapshot.load(context, "p1", ContentType.MOVIE, "a"))
        PageSnapshot.forget(context, "p1")
        assertNull(PageSnapshot.load(context, "p1", ContentType.MOVIE, "a"))
    }

    @Test fun aNewerPageTakesItsPlaceAndRowsStayShort() {
        PageSnapshot.save(context, "p1", ContentType.MOVIE, page())
        PageSnapshot.load(context, "p1", ContentType.MOVIE, "a")
        PageSnapshot.save(context, "p1", ContentType.MOVIE, page(films = 90))
        assertEquals(PageSnapshot.ROW_MAX, PageSnapshot.load(context, "p1", ContentType.MOVIE, "a")!!.rows[0].items.size)
    }

    @Test fun aBrokenOrOlderFileIsNoPage() {
        java.io.File(context.filesDir, "page_MOVIE_p1.json").writeText("{\"format\":1,\"rows\":[{")
        assertNull(PageSnapshot.load(context, "p1", ContentType.MOVIE, "a"))
        assertNull(PageSnapshot.decode(JSONObject("{\"format\":0}")))
        assertNull(PageSnapshot.decodeBrowse(JSONObject("{}")))
    }

    @Test fun searchTilesComeBack() {
        val b = PageSnapshot.Browse(listOf(PageSnapshot.Genre("Action", 3582, 410, listOf("a.jpg", "b.jpg")), PageSnapshot.Genre("Soap", 0, 12, emptyList())), 5537)
        PageSnapshot.saveBrowse(context, "p1", b)
        val back = PageSnapshot.browse(context, "p1")!!
        assertEquals(b.genres, back.genres)
        assertEquals(5537, back.channels)
        assertNull(PageSnapshot.browse(context, "p2"))
    }
}
