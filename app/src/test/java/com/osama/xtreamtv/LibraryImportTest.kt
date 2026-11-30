package com.osama.xtreamtv

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryImportTest {
    private fun movie(name: String, year: String? = null, image: String? = null) =
        StreamItem(ContentType.MOVIE, "1", name, image, null, null, null, null, year = year)

    @Test fun aMatchLineIsRead() {
        val l = LibraryImport.parseMatch("m603\t1999\tthe matrix\u001fmatrix\tla matrice\tmatrix reloaded\tabcdEFGH,12345678")!!
        assertEquals("m603", l.id); assertEquals(1999, l.year)
        assertEquals(listOf("the matrix", "matrix"), l.n)
        assertEquals(listOf("la matrice"), l.nt)
        assertEquals(listOf("abcdEFGH", "12345678"), l.posters)
        val empty = LibraryImport.parseMatch("s1\t\t\t\t\t")!!
        assertEquals(0, empty.year); assertTrue(empty.n.isEmpty() && empty.posters.isEmpty())
        assertNull(LibraryImport.parseMatch("x1\t1\ta\tb\tc\td"))
        assertNull(LibraryImport.parseMatch("garbage"))
    }

    @Test fun theKeysAreTheOnesDecideWillAskFor() {
        val keys = LibraryImport.keysOf(listOf(movie("EN - The Matrix (1999) 4K"), movie("Enemy 2013"),
            movie("Dune", image = "https://image.tmdb.org/t/p/w500/d5NXSklXo0qyIYkgV94XAgMIckC.jpg")))
        val m = keys.names.getValue('m')
        assertTrue("the matrix" in m)
        // "Enemy 2013": as written, and the reading "Enemy" of 2013 decide tries when that finds nothing.
        assertTrue("enemy 2013" in m); assertTrue("enemy" in m)
        assertEquals(listOf("d5NXSklXo0qyIYkgV94XAgMIckC"), keys.posters.getValue('m')["d5NXSklX"])
        assertTrue(keys.names.getValue('s').isEmpty())
    }

    @Test fun onlyFilmsTheseTitlesCanHitAreTaken() {
        val keys = LibraryImport.keysOf(listOf(movie("The Matrix"), movie("Dune", image = "http://x/t/p/w500/d5NXSklXo0qyIYkgV94XAgMIckC.jpg")))
        val f = LibraryImport.Found()
        LibraryImport.scan(LibraryImport.parseMatch("m603\t1999\tthe matrix\t\t\t")!!, keys, true, f)
        LibraryImport.scan(LibraryImport.parseMatch("m999\t2021\tthe matrix\t\t\t")!!, keys, true, f)  // same name: also taken
        LibraryImport.scan(LibraryImport.parseMatch("m438631\t2021\tdune\t\t\td5NXSklX")!!, keys, true, f)
        LibraryImport.scan(LibraryImport.parseMatch("m11\t1977\tstar wars\t\t\tzzzzzzzz")!!, keys, true, f)
        LibraryImport.scan(LibraryImport.parseMatch("s603\t1999\tthe matrix\t\t\t")!!, keys, true, f)  // a series: not a film's key
        assertEquals(setOf("m603", "m999", "m438631"), f.ids)
        assertEquals(listOf("d5NXSklXo0qyIYkgV94XAgMIckC" to "tmdb/movie/438631"), f.posters)
        assertTrue(f.names.all { it.key.startsWith("MOVIE|") })
    }

    @Test fun aTranslatedTitleInLatinLettersHelpsWithAYearOnly() {
        val keys = LibraryImport.keysOf(listOf(movie("Pollen"), movie("Wings of Life")))
        val f = LibraryImport.Found()
        LibraryImport.scan(LibraryImport.parseMatch("m5\t2011\twings of life\tpollen\t\t")!!, keys, true, f)
        val byKey = f.names.associateBy { it.key }
        assertEquals(RatingsDb.CLUE_TMDB, byKey["MOVIE|wings of life"]?.sure)
        assertEquals(RatingsDb.CLUE_PROVIDER_SURE, byKey["MOVIE|pollen"]?.sure)
        assertTrue(LibraryImport.latinOnly("pollen")); assertTrue(!LibraryImport.latinOnly("الفيل"))
    }

    // ---- The pick by running time (Harvest.pickByMinutes) ----

    private val heidi = listOf(Harvest.NameHit("tmdb/movie/1995", 1995, 3), Harvest.NameHit("tmdb/movie/2015", 2015, 3), Harvest.NameHit("tmdb/movie/1937", 1937, 3))
    private val heidiMinutes = mapOf("tmdb/movie/1995" to 47, "tmdb/movie/2015" to 111, "tmdb/movie/1937" to 88)
    private fun pick(name: String, minutes: Int, lens: Map<String, Int> = heidiMinutes, year: String? = null) =
        Harvest.pickByMinutes(ContentType.MOVIE, name, year, minutes, { k -> if (k == "MOVIE|heidi") heidi else emptyList() }, { lens[it] ?: 0 })

    @Test fun runningTimeTellsFilmsOfOneNameApart() {
        assertEquals("tmdb/movie/1995", pick("Heidi", 47))
        assertEquals("tmdb/movie/1995", pick("Heidi", 49))   // within 3 minutes
        assertEquals("tmdb/movie/2015", pick("Heidi", 110))
    }

    @Test fun runningTimeNeverGuessesWhenUnsure() {
        assertEquals(null, pick("Heidi", 0))                 // no time: no pick
        assertEquals(null, pick("Heidi", 95))                // nothing within 3 minutes
        assertEquals(null, pick("Heidi", 52))                // 5 minutes off: not close enough
        assertEquals(null, pick("Heidi", 47, heidiMinutes + ("tmdb/movie/1937" to 55)))   // another only 8 minutes away
        assertEquals(null, pick("Heidi", 47, heidiMinutes - "tmdb/movie/1937"))           // another's length unknown
        assertEquals(null, pick("Heidi 2015", 47))           // a year decides first
        assertEquals(null, Harvest.pickByMinutes(ContentType.MOVIE, "Heidi", null, 47, { emptyList() }, { 0 }))
    }

    @Test fun theCardsTrailerIsTakenIn() {
        val w = LibraryImport.workOf(JSONObject("""{"id":"m603","y":1999,"l":"en","n":["The Matrix"],"yt":"vKQi3bBA1y8"}"""), "tmdb/movie/603")
        assertEquals("https://www.youtube.com/watch?v=vKQi3bBA1y8", w.trailer)
        assertEquals(null, LibraryImport.workOf(JSONObject("""{"id":"m1","yt":"short"}"""), "tmdb/movie/1").trailer)
    }

    @Test fun alternativeTitlesAreNotUsed() {
        val keys = LibraryImport.keysOf(listOf(movie("Matrix Reloaded")))
        val f = LibraryImport.Found()
        LibraryImport.scan(LibraryImport.parseMatch("m603\t1999\tthe matrix\t\tmatrix reloaded\t")!!, keys, true, f)
        assertTrue(f.ids.isEmpty())
    }

    @Test fun anotherNameRuleTakesPostersOnly() {
        val keys = LibraryImport.keysOf(listOf(movie("The Matrix", image = "http://x/t/p/w500/abcdEFGHijklmnopqrstuvwxyz1.jpg")))
        val f = LibraryImport.Found()
        LibraryImport.scan(LibraryImport.parseMatch("m603\t1999\tthe matrix\t\t\tabcdEFGH")!!, keys, false, f)
        assertTrue(f.names.isEmpty()); assertEquals(1, f.posters.size)
    }

    @Test fun picturesFollowTheLogoLanguageRule() {
        val card = JSONObject("""{"id":"m1","l":"ar","pm":"MAIN","p":{"ar":["ARPOSTER"],"en":["ENPOSTER"]},"g":{"ar":"ARLOGO","en":"ENLOGO"},"b":"WIDE"}""")
        val (plain, arabic) = LibraryImport.artOf(card)
        assertEquals("/ARLOGO.png", plain.logo); assertEquals("/ARPOSTER.jpg", plain.poster); assertEquals("/WIDE.jpg", plain.backdrop)
        assertEquals("/ARLOGO.png", arabic.logo)
        val english = LibraryImport.artOf(JSONObject("""{"id":"m2","l":"en","pm":"MAIN","p":{"ar":["ARPOSTER"]},"g":{"en":"ENLOGO","ar":"ARLOGO"}}"""))
        assertEquals("/ENLOGO.png", english.first.logo); assertEquals("/MAIN.jpg", english.first.poster)
        assertEquals("/ARLOGO.png", english.second.logo); assertEquals("/ARPOSTER.jpg", english.second.poster)
        assertNull(english.first.backdrop); assertNull(english.first.story)
        val turkish = LibraryImport.artOf(JSONObject("""{"id":"s3","l":"tr","g":{"en":"ENLOGO","tr":"TRLOGO"}}"""))
        assertEquals("/TRLOGO.png", turkish.first.logo)
    }

    @Test fun aCardsFactsAreRead() {
        val w = LibraryImport.workOf(JSONObject("""{"id":"s1399","y":2011,"l":"en","n":["Game of Thrones","GoT"],"r":60,"st":"Ended","ss":8,"ep":73,"la_d":"2019-05-19"}"""), "tmdb/show/1399")
        assertEquals(2011, w.year); assertEquals(60, w.minutes); assertEquals("Game of Thrones", w.name)
        assertEquals("Ended", w.status); assertEquals(8, w.seasons); assertEquals(73, w.episodes)
        assertEquals(1558224000000L, w.lastAir); assertNull(w.nextAir); assertNull(w.imdb)
    }

    @Test fun anIdIsReadWithoutParsingTheLine() {
        assertEquals("m603", LibraryImport.idOfLine("{\"id\":\"m603\",\"y\":1999}"))
        assertNull(LibraryImport.idOfLine("{\"y\":1999}"))
        assertEquals("tmdb/movie/603", LibraryImport.refOf("m603"))
        assertEquals("tmdb/show/1399", LibraryImport.refOf("s1399"))
        assertFalse(LibraryImport.dayMs("2026-1") != null)
    }

    @Test fun keysOnSeveralCoresAreTheSameAsOnOne() {
        val items = (1..5_000).map { n ->
            StreamItem(if (n % 3 == 0) ContentType.SERIES else ContentType.MOVIE, "$n", "Film number $n (${1990 + n % 30})", "https://image.tmdb.org/t/p/w500/abcdefgh${n % 400}.jpg", null, null, null, null, year = "${1990 + n % 30}")
        }
        var calls = 0
        val many = LibraryImport.keysOf(items) { _, _ -> calls++ }
        val one = LibraryImport.keysOf(items.take(1_999)).let { _ -> null }
        // the same keys whatever the split: compare with a run on single parts of under 2,000 titles joined by hand
        val parts = items.chunked(1_999).map { LibraryImport.keysOf(it) }
        for (c in listOf('m', 's')) {
            assertEquals(parts.flatMap { it.names[c].orEmpty() }.toSet(), many.names[c])
            assertEquals(parts.flatMap { it.posters[c].orEmpty().keys }.toSet(), many.posters[c]!!.keys)
        }
        assertTrue(calls >= 1)
        assertEquals(null, one)
    }

    @Test fun keptKeysAreMadeOnlyForNewOrChangedTitles() {
        val items = (1..300).map { n -> StreamItem(if (n % 2 == 0) ContentType.SERIES else ContentType.MOVIE, "$n", "Title $n", "https://image.tmdb.org/t/p/w500/zyxwvutsrqponmlkjihg$n.jpg", null, null, null, null, year = "2001") }
        val f = java.io.File.createTempFile("keys", ".gz"); f.delete()
        var counted = 0
        val first = LibraryImport.keysCached(f, items)
        assertEquals(LibraryImport.keysOf(items).names, first.names)
        assertEquals(300, LibraryImport.loadKeyCache(f)!!.size)
        // one title renamed, one added, one gone: the file follows, the keys are the same as made from scratch
        val next = items.drop(1).toMutableList().also { it[4] = it[4].copy(name = "Another title") } + StreamItem(ContentType.MOVIE, "999", "Brand New", null, null, null, null, null, year = "2026")
        val again = LibraryImport.keysCached(f, next) { _, _ -> counted++ }
        assertEquals(LibraryImport.keysOf(next).names, again.names)
        assertEquals(300, LibraryImport.loadKeyCache(f)!!.size)
        assertEquals(0, counted)   // two titles made: under the 1,000 between progress calls
        f.delete()
    }
}
