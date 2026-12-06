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
import java.io.File

/**
 * The changes layer (owner's choice A, 6 Dec): day files read beside the packed list answer at once, and the weekly
 * fold gives the same answers from the list alone, also when it stops half way.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class PackedLayerTest {
    private lateinit var db: RatingsDb
    private val tinyDir: File get() = File(javaClass.classLoader!!.getResource("format2-tiny/manifest2.json")!!.toURI()).parentFile

    @Before fun open() {
        val context: Context = RuntimeEnvironment.getApplication()
        context.deleteDatabase("titles.db")
        db = RatingsDb(context)
        Format2Store.install(db.writableDatabase, tinyDir, Format2Store.parseManifest(File(tinyDir, "manifest2.json").readText()))
    }

    private fun key(kind: String, name: String) = Harvest.nameKey(kind, name)!!
    private fun clues() = Format2Store.clues(db.writableDatabase)!!
    private fun refs(c: PackedClues, k: String) = c.names(k).map { it.ref }.sorted()

    private val newFilm = """{"card":{"id":"m5001","y":2024,"v":71,"r":101,"n":["Brand New Film"],"nt":["Ein neuer Film","فيلم جديد","Brand New Film"],"ph":["NEWCODE1"]}}"""
    private val dune2NoV = """{"card":{"id":"m1002","y":2021,"r":155,"n":["Dune Two"],"nt":[],"ph":["BBBBBBB2"]}}"""
    private val goneDune = """{"gone":"m1001","to":"m1002"}"""
    private val takesCode = """{"card":{"id":"m5002","y":2023,"v":50,"r":90,"n":["Copy Cat"],"ph":["AAAAAAA1"]}}"""

    @Test fun aDayLineGivesTheLinesTheBuildWould() {
        val c = PackedLayer.changeOf(newFilm) as PackedLayer.Change.Card
        assertEquals("m5001", c.id); assertEquals(2024, c.year); assertEquals(71, c.rating); assertEquals(101, c.minutes)
        assertEquals(Format2.cardCheck(newFilm), c.check)
        assertEquals(PackedLayer.SURE_MAIN, c.names[key("MOVIE", "Brand New Film")])          // main title (also in nt: stays main)
        assertEquals(PackedLayer.SURE_TRANSLATED, c.names[key("MOVIE", "Ein neuer Film")])     // Latin translated
        assertEquals(PackedLayer.SURE_MAIN, c.names[key("MOVIE", "فيلم جديد")])                // Arabic translated
        assertEquals(listOf("NEWCODE1"), c.posters)
        assertNull("no v: the list's rating stays", (PackedLayer.changeOf(dune2NoV) as PackedLayer.Change.Card).rating)
        val g = PackedLayer.changeOf(goneDune) as PackedLayer.Change.Gone
        assertEquals("m1001", g.id); assertEquals("m1002", g.to)
        assertNull(PackedLayer.changeOf("""{"score":{"id":"m1","imdb":7.1}}"""))
        assertFalse("other scripts are not kept", PackedLayer.keptKey("映画"))
    }

    @Test fun theLayerAnswersOverTheList() {
        val w = db.writableDatabase
        val dune = key("MOVIE", "Dune")
        assertTrue(refs(clues(), dune).contains("tmdb/movie/1002"))
        PackedLayer.apply(w, listOf(newFilm, dune2NoV, takesCode).map { PackedLayer.changeOf(it)!! })
        val c = clues()
        // A new film by its names and poster.
        val hit = c.names(key("MOVIE", "Brand New Film")).single()
        assertEquals("tmdb/movie/5001", hit.ref); assertEquals(2024, hit.year); assertEquals(71, hit.rating)
        assertEquals("tmdb/movie/5001", c.poster("NEWCODE1abcdefghijkl.jpg"))
        // A changed film: its old name goes, its new one comes, its rating stays the list's (no v).
        assertFalse(refs(c, dune).contains("tmdb/movie/1002"))
        assertEquals(78, c.names(key("MOVIE", "Dune Two")).single().rating)
        assertEquals(Format2.cardCheck(dune2NoV), c.facts("m1002")!!.card)
        // A code now held by two films answers nothing.
        assertNull(c.poster("AAAAAAA1abcdefghijkl.jpg"))
        // Gone: no lines at all.
        PackedLayer.apply(w, listOf(PackedLayer.changeOf(goneDune)!!))
        val c2 = clues()
        assertNull(c2.facts("m1001"))
        assertFalse(refs(c2, dune).contains("tmdb/movie/1001"))
    }

    private fun answers(c: PackedClues): List<String> {
        val ks = listOf(key("MOVIE", "Dune"), key("MOVIE", "Dune Part One"), key("MOVIE", "Dune Two"), key("MOVIE", "Brand New Film"),
            key("MOVIE", "Ein neuer Film"), key("MOVIE", "فيلم جديد"), key("SERIES", "Dune"), key("MOVIE", "Copy Cat"), key("MOVIE", "Only One"))
        val out = ArrayList<String>()
        for (k in ks) out += "$k=" + c.names(k).sortedBy { it.ref }.joinToString { "${it.ref}/${it.year}/${it.sure}/${it.rating}" }
        for (code in listOf("AAAAAAA1", "BBBBBBB2", "CCCCCCC3", "NEWCODE1", "SHARED01")) out += "$code=" + c.poster("${code}abcdefghijkl.jpg")
        for (id in listOf("m1001", "m1002", "m1003", "s2001", "m5001", "m5002")) out += "$id=" + c.facts(id)?.let { "${it.year}/${it.rating}/${it.minutes}/${it.card}" }
        return out
    }

    @Test fun theFoldGivesTheSameAnswersFromTheListAlone() {
        val w = db.writableDatabase
        PackedLayer.apply(w, listOf(newFilm, dune2NoV, takesCode, goneDune).map { PackedLayer.changeOf(it)!! })
        PackedLayer.setDay(w, "2026-12-07")
        val before = answers(clues())
        val r = PackedLayer.fold(w)
        assertTrue(r.done); assertTrue(r.rewritten > 0)
        assertEquals(0, PackedLayer.films(w))
        assertEquals("the day stays: the list holds it now", "2026-12-07", PackedLayer.day(w))
        assertEquals(before, answers(clues()))
        assertEquals("the list's rating carried into the folded line", 78, clues().facts("m1002")!!.rating)
    }

    @Test fun aFoldStoppedHalfWayAnswersTheSameAndGoesOn() {
        val w = db.writableDatabase
        PackedLayer.apply(w, listOf(newFilm, dune2NoV, takesCode, goneDune).map { PackedLayer.changeOf(it)!! })
        val before = answers(clues())
        var batches = 0
        val half = PackedLayer.fold(w, keepGoing = { batches++ < 40 }, batch = 128)
        assertFalse(half.done)
        assertTrue(PackedLayer.foldDue(w, System.currentTimeMillis()))
        assertEquals("half folded, layer still there", before, answers(clues()))
        assertTrue(PackedLayer.fold(w).done)
        assertEquals(before, answers(clues()))
        assertFalse(PackedLayer.foldDue(w, System.currentTimeMillis()))
    }

    @Test fun aNewListEmptiesTheLayer() {
        val w = db.writableDatabase
        PackedLayer.apply(w, listOf(PackedLayer.changeOf(newFilm)!!))
        PackedLayer.setDay(w, "2026-12-07")
        Format2Store.install(w, tinyDir, Format2Store.parseManifest(File(tinyDir, "manifest2.json").readText()))
        assertEquals(0, PackedLayer.films(w))
        assertNull(PackedLayer.day(w))
        assertTrue(clues().names(key("MOVIE", "Brand New Film")).isEmpty())
    }

    @Test fun aLaterCardWithoutVKeepsTheEarlierDaysRating() {
        val w = db.writableDatabase
        PackedLayer.apply(w, listOf(PackedLayer.changeOf(newFilm)!!))
        PackedLayer.apply(w, listOf(PackedLayer.changeOf(newFilm.replace("\"v\":71,", ""))!!))
        assertEquals(71, clues().facts("m5001")!!.rating)
    }

    @Test fun foldDueAfterAWeek() {
        val w = db.writableDatabase
        assertFalse(PackedLayer.foldDue(w, System.currentTimeMillis()))
        PackedLayer.apply(w, listOf(PackedLayer.changeOf(newFilm)!!))
        assertFalse(PackedLayer.foldDue(w, System.currentTimeMillis()))
        assertTrue(PackedLayer.foldDue(w, System.currentTimeMillis() + 8L * 24 * 60 * 60 * 1000))
    }
}
