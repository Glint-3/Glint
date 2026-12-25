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

    /** A few pieces at a time: the same answers between them, also when a day is read in between. */
    @Test fun aFoldInPiecesAnswersTheSameAndTakesDaysBetween() {
        val w = db.writableDatabase
        PackedLayer.apply(w, listOf(newFilm, goneDune).map { PackedLayer.changeOf(it)!! })
        val before = answers(clues())
        assertFalse(PackedLayer.fold(w, pieces = 2).done)
        assertEquals(before, answers(clues()))
        PackedLayer.apply(w, listOf(dune2NoV, takesCode).map { PackedLayer.changeOf(it)!! })
        val after = answers(clues())
        assertEquals(after, run { PackedLayer.fold(w, pieces = 3); answers(clues()) })
        assertTrue(PackedLayer.fold(w).done)
        assertEquals(after, answers(clues()))
    }

    /** Only the differences are kept: a card with the list's own names and posters leaves one facts line. */
    @Test fun aNewScoreAloneLeavesOneLine() {
        val w = db.writableDatabase
        val id = "m1001"
        val names = ArrayList<String>(); val codes = ArrayList<String>()
        for (g in 0 until Format2.GROUPS) for ((part, into) in listOf(0 to names, 1 to codes))
            w.rawQuery("SELECT z FROM packed WHERE id = ?", arrayOf((part * Format2.GROUPS + g).toString())).use { c -> if (c.moveToFirst()) Format2.inflate(c.getBlob(0)).split('\n').filter { it.split('\t')[1] == id }.let(into::addAll) }
        assertTrue(names.isNotEmpty() && codes.isNotEmpty())
        val card = PackedLayer.Change.Card(id, 1984, 90, 137, "0123456789abcdef", names.associate { "MOVIE|" + it.split('\t')[0] to it.split('\t')[2].toInt() }, codes.map { it.split('\t')[0] })
        PackedLayer.apply(w, listOf(card))
        assertEquals(1, w.rawQuery("SELECT count(*) FROM layer_diff", null).use { it.moveToFirst(); it.getInt(0) })
        assertEquals(1, PackedLayer.films(w))
        assertEquals(90, clues().facts(id)!!.rating)
    }

    /** The layer of an app before 25 Dec (whole lines) answers as it is, and the same once it is taken over. */
    @Test fun anOldLayerIsTakenOver() {
        val w = db.writableDatabase
        val cards = listOf(newFilm, dune2NoV, takesCode).map { PackedLayer.changeOf(it) as PackedLayer.Change.Card }
        PackedLayer.apply(w, cards + PackedLayer.changeOf(goneDune)!!)
        val wanted = answers(clues())
        PackedLayer.reset(w)
        w.execSQL("CREATE TABLE layer_films (id TEXT PRIMARY KEY, slots TEXT NOT NULL, rating INTEGER, gone INTEGER NOT NULL, to_id TEXT)")
        w.execSQL("CREATE TABLE layer_groups (id INTEGER PRIMARY KEY, txt TEXT NOT NULL)")
        val lines = HashMap<Int, ArrayList<String>>()
        for (c in cards) {
            for ((k, s) in c.names) lines.getOrPut(Format2.group(k)) { ArrayList() }.add("${k.substringAfter('|')}\t${c.id}\t$s")
            for (p in c.posters) lines.getOrPut(4096 + Format2.group(p)) { ArrayList() }.add("$p\t${c.id}")
            lines.getOrPut(8192 + Format2.group(c.id)) { ArrayList() }.add("${c.id}\t${c.year}\t${c.rating ?: ""}\t${c.minutes}\t${c.check}")
            w.execSQL("INSERT INTO layer_films (id, slots, rating, gone) VALUES (?, '', ?, 0)", arrayOf<Any?>(c.id, c.rating))
        }
        w.execSQL("INSERT INTO layer_films (id, slots, gone) VALUES ('m1001', '', 1)")
        for ((sl, l) in lines) w.execSQL("INSERT INTO layer_groups (id, txt) VALUES (?, ?)", arrayOf<Any>(sl, l.joinToString("\n")))
        PackedLayer.setDay(w, "2026-12-20")
        assertEquals("before it is taken over", wanted, answers(clues()))
        assertEquals(4, PackedLayer.films(w))
        var steps = 0
        assertTrue(runCatching { PackedLayer.convert(w) { steps++ < 70 } }.isFailure)
        assertEquals("stopped half way", wanted, answers(clues()))
        assertTrue(PackedLayer.convert(w))
        assertEquals("taken over", wanted, answers(clues()))
        assertEquals(4, PackedLayer.films(w)); assertEquals("2026-12-20", PackedLayer.day(w))
        assertFalse(w.rawQuery("SELECT 1 FROM sqlite_master WHERE name = 'layer_groups'", null).use { it.moveToFirst() })
        assertTrue(PackedLayer.fold(w).done)
        assertEquals("folded", wanted, answers(clues()))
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

    /** The app's own SHA-1 is SHA-1 (the groups are frozen in the library's format). */
    @Test fun theGroupsAreShaOnes() {
        val r = java.util.Random(7)
        for (n in (0..200).toList() + List(3000) { r.nextInt(150) }) {
            val b = ByteArray(n).also(r::nextBytes)
            assertEquals("$n bytes", java.nio.ByteBuffer.wrap(java.security.MessageDigest.getInstance("SHA-1").digest(b)).int, Format2.sha1Start(b))
        }
        assertEquals(java.security.MessageDigest.getInstance("SHA-256").digest("قطر é".toByteArray()).take(8).joinToString("") { "%02x".format(it) }, Format2.cardCheck("قطر é"))
    }
}
