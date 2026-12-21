package com.osama.xtreamtv

import android.content.Context
import org.json.JSONObject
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

/** The family library's daily updates on the TV (LibraryUpdate, LibraryFetch daily parts, RatingsDb v16). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class LibraryUpdateTest {
    private lateinit var db: RatingsDb

    @Before fun open() {
        val context: Context = RuntimeEnvironment.getApplication()
        context.deleteDatabase("titles.db")
        db = RatingsDb(context)
    }

    private fun one(sql: String, vararg args: String): String? =
        db.readableDatabase.rawQuery(sql, args).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null }

    private val sha = "a".repeat(64)
    private fun index(days: String, base: String? = "2026-11-26") =
        """{"format":1,"key":"daily-1","base_version":5,${if (base != null) "\"base_day\":\"$base\"," else ""}"made":1,"days":[$days]}"""
    private fun day(d: String) = """{"day":"$d","parts":[{"path":"updates/$d/1.gz","size":10,"sha256":"$sha","titles":3}]}"""

    // ---- the daily index ----

    @Test fun aTvNewToUpdatesTakesOnlyTheDaysAfterItsLibrary() {
        val idx = LibraryFetch.parseDailyIndex(index(listOf("2026-11-25", "2026-11-26", "2026-11-27", "2026-11-28").joinToString(",") { day(it) }))
        assertEquals(listOf("2026-11-27", "2026-11-28"), LibraryFetch.daysToTake(idx, null).map { it.day })
        assertEquals(listOf("2026-11-28"), LibraryFetch.daysToTake(idx, "2026-11-27").map { it.day })
        assertTrue(LibraryFetch.daysToTake(idx, "2026-11-28").isEmpty())
    }

    @Test fun anIndexWithoutABaseDayTakesEveryKeptDay() {
        val idx = LibraryFetch.parseDailyIndex(index(day("2026-11-27"), base = null))
        assertNull(idx.baseDay)
        assertEquals(1, LibraryFetch.daysToTake(idx, null).size)
    }

    @Test fun partsOutsideTheUpdatesFolderOrBrokenAreDropped() {
        val bad = """{"day":"2026-11-27","parts":[{"path":"../manifest.json","size":10,"sha256":"$sha"},{"path":"updates/x.gz","size":0,"sha256":"$sha"},{"path":"updates/2026-11-27/1.gz","size":10,"sha256":"short"}]}"""
        val idx = LibraryFetch.parseDailyIndex(index("$bad,{\"day\":\"not a day\",\"parts\":[]}"))
        assertEquals(1, idx.days.size)
        assertTrue(idx.days[0].parts.isEmpty())
        assertEquals(5, idx.baseVersion)
    }

    @Test fun theDailyKeyIsNotAManifestKeyAndTheReverse() {
        assertTrue(LibraryFetch.DAILY_KEYS.none { it in LibraryFetch.PUBLIC_KEYS })
        // Data signed by neither key is refused by both lists.
        assertFalse(LibraryFetch.signedByKeeper("x".toByteArray(), ByteArray(70), LibraryFetch.DAILY_KEYS))
    }

    @Test fun aSignatureMadeWithTheDailyKeyPassesOnlyTheDailyList() {
        val gen = java.security.KeyPairGenerator.getInstance("EC").apply { initialize(java.security.spec.ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val data = "index".toByteArray()
        val sig = java.security.Signature.getInstance("SHA256withECDSA").run { initSign(gen.private); update(data); sign() }
        val pub = okio.ByteString.Companion.run { gen.public.encoded.toByteString() }.base64()
        assertTrue(LibraryFetch.signedByKeeper(data, sig, listOf(pub)))
        assertFalse(LibraryFetch.signedByKeeper(data, sig, LibraryFetch.PUBLIC_KEYS))
    }

    // ---- applying cards ----

    private fun key(name: String) = Harvest.nameKey("MOVIE", name)!!.substringAfter('|')
    private fun card(id: String, names: String, extra: String = "") = """{"card":{"id":"$id","y":1999,"l":"en","n":[$names],"pm":"abcdefghijk","ph":["zzzzzzzz"]$extra,"t":1}}"""

    @Test fun aCardWhoseNameMatchesThePlaylistBringsClueAndFacts() {
        val keys = LibraryImport.Keys(mapOf('m' to setOf(key("The Matrix")), 's' to emptySet()), mapOf('m' to emptyMap(), 's' to emptyMap()))
        val p = LibraryUpdate.plan(listOf(card("m603", "\"The Matrix\"")), keys, emptySet())
        assertEquals(1, p.names.size)
        assertEquals("tmdb/movie/603", p.names[0].ref)
        assertEquals("MOVIE|" + key("The Matrix"), p.names[0].key)
        assertEquals(1, p.works.size)
        assertEquals(2, p.art.size)
    }

    @Test fun aPosterCodeMatchBringsThePlaylistsPosterFiles() {
        val keys = LibraryImport.Keys(mapOf('m' to emptySet(), 's' to emptySet()), mapOf('m' to mapOf("zzzzzzzz" to listOf("zzzzzzzzAAAA")), 's' to emptyMap()))
        val p = LibraryUpdate.plan(listOf(card("m1", "\"Nothing alike\"")), keys, emptySet())
        assertEquals(listOf("zzzzzzzzAAAA" to "tmdb/movie/1"), p.posters)
        assertEquals(1, p.works.size)
    }

    @Test fun aFilmTheTvHoldsGetsItsFactsWithoutAClue() {
        val keys = LibraryImport.Keys(mapOf('m' to emptySet(), 's' to emptySet()), mapOf('m' to emptyMap(), 's' to emptyMap()))
        val p = LibraryUpdate.plan(listOf(card("m2", "\"Other\""), card("m3", "\"Unrelated\"")), keys, setOf("tmdb/movie/2"))
        assertTrue(p.names.isEmpty())
        assertEquals(listOf("tmdb/movie/2"), p.works.map { it.ref })
    }

    @Test fun withNoPlaylistOnlyHeldFilmsAreTaken() {
        val p = LibraryUpdate.plan(listOf(card("m603", "\"The Matrix\""), card("m2", "\"Other\"")), null, setOf("tmdb/movie/2"))
        assertTrue(p.names.isEmpty() && p.posters.isEmpty())
        assertEquals(listOf("tmdb/movie/2"), p.works.map { it.ref })
    }

    @Test fun goneLinesAreCollectedAndRefsAreRead() {
        val lines = listOf("""{"gone":"s99"}""", card("m5", "\"X\""))
        assertEquals(listOf("tmdb/show/99"), LibraryUpdate.plan(lines, null, emptySet()).gone)
        assertEquals(listOf("tmdb/movie/5"), LibraryUpdate.refsOf(lines))
    }

    // ---- the TV's library (v16) ----

    @Test fun goneRemovesTheLibrarysCluesOnlyNeverTheTvsOwn() {
        db.putLibraryClues(listOf(RatingsDb.LibraryName("MOVIE|a", "tmdb/movie/1", 1999, 0)), listOf("posterA" to "tmdb/movie/1"))
        db.putClues("tmdb/movie/1", listOf("posterB"), listOf("MOVIE|b"), 1999, RatingsDb.CLUE_PROVIDER, 0)
        db.removeLibraryRef(listOf("tmdb/movie/1"))
        assertNull(one("SELECT ref FROM name_clue WHERE k = 'MOVIE|a'"))
        assertNull(one("SELECT ref FROM poster_clue WHERE file = 'posterA'"))
        assertEquals("tmdb/movie/1", one("SELECT ref FROM name_clue WHERE k = 'MOVIE|b'"))
        assertEquals("tmdb/movie/1", one("SELECT ref FROM poster_clue WHERE file = 'posterB'"))
    }

    @Test fun aLibraryClueTheTvConfirmsItselfBecomesTheTvsOwn() {
        db.putLibraryClues(listOf(RatingsDb.LibraryName("MOVIE|a", "tmdb/movie/1", 1999, 0)), emptyList())
        assertEquals("1", one("SELECT src FROM name_clue WHERE k = 'MOVIE|a'"))
        db.putClues("tmdb/movie/1", emptyList(), listOf("MOVIE|a"), 1999, RatingsDb.CLUE_TMDB, 0)
        assertEquals("0", one("SELECT src FROM name_clue WHERE k = 'MOVIE|a'"))
        db.removeLibraryRef(listOf("tmdb/movie/1"))
        assertEquals("tmdb/movie/1", one("SELECT ref FROM name_clue WHERE k = 'MOVIE|a'"))
    }

    private fun show(status: String?, seasons: Int, next: Long?, last: Long?) =
        RatingsDb.LibraryWork("tmdb/show/9", 2020, 50, "en", "Show", status, seasons, 0, next, last, 0, null, null, 0L)

    @Test fun movingFactsReplaceButNeverWithNothingOrBackwards() {
        val now = System.currentTimeMillis()
        db.putLibraryDaily(listOf(show("Returning Series", 2, now + 10 * 86_400_000L, now - 5 * 86_400_000L)), emptyList())
        db.putLibraryDaily(listOf(show("Ended", 3, null, now - 6 * 86_400_000L)), emptyList())
        assertEquals("Ended", one("SELECT status FROM works WHERE ref = 'tmdb/show/9'"))
        assertEquals("3", one("SELECT seasons FROM works WHERE ref = 'tmdb/show/9'"))
        // No next date in the update: the TV's stays; an older last date never moves it back.
        assertEquals((now + 10 * 86_400_000L).toString(), one("SELECT next_air FROM works WHERE ref = 'tmdb/show/9'"))
        assertEquals((now - 5 * 86_400_000L).toString(), one("SELECT last_air FROM works WHERE ref = 'tmdb/show/9'"))
        db.putLibraryDaily(listOf(show(null, 0, now + 3 * 86_400_000L, null)), emptyList())
        assertEquals("Ended", one("SELECT status FROM works WHERE ref = 'tmdb/show/9'"))
        assertEquals("3", one("SELECT seasons FROM works WHERE ref = 'tmdb/show/9'"))
        assertEquals((now + 10 * 86_400_000L).toString(), one("SELECT next_air FROM works WHERE ref = 'tmdb/show/9'"))
    }

    @Test fun aNextEpisodeDateAlreadyPastIsReplaced() {
        val now = System.currentTimeMillis()
        // The TV's "next episode" already aired two days ago: the update's date stands even when it is not later.
        db.putLibraryDaily(listOf(show("Returning Series", 1, now - 2 * 86_400_000L, null)), emptyList())
        db.putLibraryDaily(listOf(show("Returning Series", 1, now - 3 * 86_400_000L, null)), emptyList())
        assertEquals((now - 3 * 86_400_000L).toString(), one("SELECT next_air FROM works WHERE ref = 'tmdb/show/9'"))
    }

    @Test fun worksHeldAndMatchedCount() {
        db.writableDatabase.execSQL("INSERT INTO works (ref) VALUES ('tmdb/movie/1')")
        assertEquals(setOf("tmdb/movie/1"), db.worksHeld(listOf("tmdb/movie/1", "tmdb/movie/2")))
        db.writableDatabase.execSQL("INSERT INTO titles (pl, type, id, ref) VALUES ('p', 'MOVIE', '1', 'tmdb/movie/1'), ('p', 'MOVIE', '2', 'local/x'), ('p', 'MOVIE', '3', NULL)")
        assertEquals(1, db.matchedCount("p", ContentType.MOVIE))
    }

    // ---- the match report ----

    @Test fun theReportCarriesExactlyItsFields() {
        val o = JSONObject(LibraryUpdate.reportBody("id", "Living room", 1, 2, 3, 4, 5, 0, "3.0.0", 12))
        assertEquals(setOf("id", "nick", "fm", "ft", "sm", "st", "lv", "behind", "app", "android"), o.keys().asSequence().toSet())
    }

    @Test fun nicknameAndVersionFollowTheKeepersRules() {
        assertEquals("Living room", LibraryUpdate.cleanNick("  Living   room  "))
        assertEquals("Grandmas TV", LibraryUpdate.cleanNick("Grandma<s> TV!"))
        assertEquals(24, LibraryUpdate.cleanNick("x".repeat(40)).length)
        assertEquals("3.0.0", LibraryUpdate.appVersion("3.0.0-glint"))
        assertEquals("0", LibraryUpdate.appVersion(null))
    }

    // ---- weekly scores ----

    @Test fun aScoreLineRefreshesAHeldFilmsScoresOnly() {
        val lines = listOf("""{"score":{"id":"m603","imdb":8.8,"imdb_votes":10,"rt":84,"at":2000}}""", """{"score":{"id":"m9","imdb":5.0,"at":2000}}""")
        val p = LibraryUpdate.plan(lines, null, setOf("tmdb/movie/603"))
        assertEquals(listOf("tmdb/movie/603"), p.works.map { it.ref })
        assertEquals("8.8", p.works[0].imdb)
        assertEquals(84, p.works[0].critics)
        assertEquals(2_000_000L, p.works[0].scoresAt)
        assertEquals(listOf("tmdb/movie/603", "tmdb/movie/9"), LibraryUpdate.refsOf(lines))
    }

    @Test fun aWeeklyScoreNeverErasesAndAnOlderOneOnlyFills() {
        db.writableDatabase.execSQL("INSERT INTO works (ref, imdb, rt, at) VALUES ('tmdb/movie/603', '8.7', 83, 5000000)")
        // Older (at 1,000 s) than the TV's (5,000 s): fills nothing (both known), replaces nothing.
        db.putLibraryDaily(LibraryUpdate.plan(listOf("""{"score":{"id":"m603","imdb":9.9,"at":1000}}"""), null, setOf("tmdb/movie/603")).works, emptyList())
        assertEquals("8.7", one("SELECT imdb FROM works WHERE ref = 'tmdb/movie/603'"))
        // Newer, without critics: IMDb replaced, critics kept.
        db.putLibraryDaily(LibraryUpdate.plan(listOf("""{"score":{"id":"m603","imdb":8.8,"at":9000}}"""), null, setOf("tmdb/movie/603")).works, emptyList())
        assertEquals("8.8", one("SELECT imdb FROM works WHERE ref = 'tmdb/movie/603'"))
        assertEquals("83", one("SELECT rt FROM works WHERE ref = 'tmdb/movie/603'"))
    }

    // ---- the catch-up (step C) ----

    @Test fun onlyATvPastTheKeptDaysTakesTheCatchUp() {
        val idx = LibraryFetch.parseDailyIndex(index(listOf("2026-11-27", "2026-11-28").joinToString(",") { day(it) }))
        assertFalse(LibraryFetch.needsCatchUp(idx, "2026-11-26"))   // the day before the oldest kept day: the days are enough
        assertFalse(LibraryFetch.needsCatchUp(idx, "2026-11-28"))
        assertTrue(LibraryFetch.needsCatchUp(idx, "2026-11-25"))    // 2026-11-26 is no longer kept
        assertTrue(LibraryFetch.needsCatchUp(idx, "2026-10-01"))
        assertTrue(LibraryFetch.needsCatchUp(idx, null))
        assertFalse(LibraryFetch.needsCatchUp(LibraryFetch.parseDailyIndex(index("")), "2026-10-01"))   // no days kept: nothing to catch up to
        assertTrue(LibraryFetch.needsCatchUp(LibraryFetch.parseDailyIndex(index(day("2026-01-02"))), "2025-12-30"))   // across the year
    }

    @Test fun theCatchUpIndexKeepsOnlyItsOwnPlainFiles() {
        val d = LibraryFetch.parseDeltaIndex("""{"format":1,"key":"daily-1","base_version":5,"as_of":"2026-11-27","buckets":[
            {"path":"updates/delta/2026-11-27/0.gz","size":10,"sha256":"$sha","titles":3},
            {"path":"updates/delta/../../x.gz","size":10,"sha256":"$sha","titles":3},
            {"path":"updates/2026-11-27/1.gz","size":10,"sha256":"$sha","titles":3},
            {"path":"updates/delta/2026-11-27/1.gz","size":0,"sha256":"$sha","titles":0}]}""")
        assertEquals("2026-11-27", d.asOf)
        assertEquals(5, d.baseVersion)
        assertEquals(listOf("updates/delta/2026-11-27/0.gz"), d.buckets.map { it.path })
        assertEquals("", LibraryFetch.parseDeltaIndex("""{"format":1,"as_of":"soon","buckets":[]}""").asOf)
    }

    @Test fun aBucketOfJoinedGzipPiecesIsReadToTheEnd() {
        fun gz(t: String) = java.io.ByteArrayOutputStream().also { o -> java.util.zip.GZIPOutputStream(o).use { it.write(t.toByteArray()) } }.toByteArray()
        val f = java.io.File.createTempFile("bucket", ".gz")
        f.writeBytes(gz("{\"card\":{\"id\":\"m1\"}}\n") + gz("{\"card\":{\"id\":\"m2\"}}\n") + gz("{\"gone\":\"m3\"}\n"))
        val lines = java.io.BufferedReader(java.io.InputStreamReader(java.util.zip.GZIPInputStream(f.inputStream().buffered(64 * 1024)))).readLines()
        assertEquals(3, lines.size)
        assertEquals(listOf("tmdb/movie/1", "tmdb/movie/2"), LibraryUpdate.refsOf(lines))
        assertEquals("{\"gone\":\"m3\"}", lines.last())
        f.delete()
    }

    @Test fun aTitleChangedBeforeAndAfterTheCutEndsWithItsNewerCard() {
        // Main's review (step C): the catch-up of day d holds the card written before the cut; the newer card written
        // after it is in day d+1, which the TV applies after the catch-up. The TV must end with the newer one.
        val held = setOf("tmdb/show/9")
        fun showCard(status: String, seasons: Int) = """{"card":{"id":"s9","y":2020,"l":"en","n":["Show"],"st":"$status","ss":$seasons,"t":1}}"""
        val catchUp = LibraryUpdate.plan(listOf(showCard("Returning Series", 2)), null, held)
        db.putLibraryDaily(catchUp.works, catchUp.art)
        val nextDay = LibraryUpdate.plan(listOf(showCard("Ended", 3)), null, held)
        db.putLibraryDaily(nextDay.works, nextDay.art)
        assertEquals("Ended", one("SELECT status FROM works WHERE ref = 'tmdb/show/9'"))
        assertEquals("3", one("SELECT seasons FROM works WHERE ref = 'tmdb/show/9'"))
    }

    @Test fun daysAreNeverTakenAcrossAGap() {
        assertTrue(LibraryFetch.followsOn("2026-11-27", "2026-11-28"))
        assertTrue(LibraryFetch.followsOn("2026-11-28", "2026-11-28"))
        assertFalse(LibraryFetch.followsOn("2026-11-25", "2026-11-28"))
        assertTrue(LibraryFetch.followsOn("2025-12-31", "2026-01-01"))
        assertTrue(LibraryFetch.followsOn(null, "2026-11-28"))
    }

    @Test fun anIndexIsCountedAsSent() {
        val b = index(listOf("2026-11-27", "2026-11-28").joinToString(",") { day(it) }).toByteArray()
        assertEquals(2, LibraryFetch.rawCount(b, "days", "parts"))
        assertEquals(2, LibraryFetch.parseDailyIndex(String(b)).days.sumOf { it.parts.size })
        val odd = index("""{"day":"2026-11-28","parts":[{"path":"elsewhere/1.gz","size":10,"sha256":"$sha","titles":3}]}""").toByteArray()
        assertEquals(1, LibraryFetch.rawCount(odd, "days", "parts"))
        assertEquals(0, LibraryFetch.parseDailyIndex(String(odd)).days.sumOf { it.parts.size })   // dailyIndex refuses it
    }

    @Test fun aQuietDayIsNoGapWhenTheKeeperSaysWhatCameBefore() {
        val quiet = LibraryFetch.parseDailyIndex(index("""{"day":"2026-11-30","prev":"2026-11-28","parts":[{"path":"updates/2026-11-30/1.gz","size":10,"sha256":"$sha","titles":3}]}""")).days.first()
        assertEquals("2026-11-28", quiet.prev)
        assertTrue(LibraryFetch.followsOn("2026-11-28", quiet))    // nothing packed on 29 Nov: no gap
        assertFalse(LibraryFetch.followsOn("2026-11-27", quiet))   // 28 Nov missing on this TV
        val plain = LibraryFetch.parseDailyIndex(index(day("2026-11-30"))).days.first()
        assertFalse(LibraryFetch.followsOn("2026-11-28", plain))   // no prev sent: dates must follow on
    }

    @Test fun theReportNamesAPlaylistOnlyByARandomCode() {
        val b = JSONObject(LibraryUpdate.reportBody("11111111-2222-4333-8444-555555555555", "Living room", 10, 20, 5, 9, 5, 0, "3.0.0", 10, "aaaaaaaa-1111-4111-8111-111111111111", 2))
        assertEquals("aaaaaaaa-1111-4111-8111-111111111111", b.getString("pl"))
        assertEquals(2, b.getInt("pn"))
        assertEquals(setOf("id", "nick", "fm", "ft", "sm", "st", "lv", "behind", "app", "android", "pl", "pn"), b.keys().asSequence().toSet())
        val c: Context = RuntimeEnvironment.getApplication()
        val code = LibraryUpdate.playlistCode(c, "playlist-a")
        assertEquals(code, LibraryUpdate.playlistCode(c, "playlist-a"))
        assertTrue(code != LibraryUpdate.playlistCode(c, "playlist-b"))
        assertFalse(code.contains("playlist"))
        // the library removed and given again on the same TV: still the same TV and playlist on the dashboard (owner, 28 Nov)
        val sp = c.getSharedPreferences("library", Context.MODE_PRIVATE)
        sp.edit().putString("tv_id", "tv-kept").commit()
        LibraryCode.forget(c)
        assertEquals("tv-kept", sp.getString("tv_id", null))
        assertEquals(code, LibraryUpdate.playlistCode(c, "playlist-a"))
        // removed on the family dashboard (option A): the code goes; the TV stays the same TV (the same card if given again)
        LibraryCode.save(c, "ABCDEFGH")
        assertTrue(LibraryCode.givenAt(c) > 0)
        LibraryUpdate.removedByFamily(c)
        assertNull(LibraryCode.saved(c))
        assertEquals(0L, LibraryCode.givenAt(c))
        assertEquals("tv-kept", sp.getString("tv_id", null))
        assertEquals(code, LibraryUpdate.playlistCode(c, "playlist-a"))
    }

    @Test fun oneTvIsOneCardAlsoAfterTheAppIsInstalledAgain() {
        // made from the TV's own ID: the same every time, in the keeper's UUID form, never the ID itself
        val a = LibraryUpdate.tvCodeOf("a1b2c3d4e5f60718")!!
        assertEquals(a, LibraryUpdate.tvCodeOf("A1B2C3D4E5F60718"))
        assertTrue(Regex("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$").matches(a))
        assertFalse(a.replace("-", "").contains("a1b2c3d4"))
        assertTrue(a != LibraryUpdate.tvCodeOf("a1b2c3d4e5f60719"))
        // no usable ID (an emulator's well-known one, empty, zeros): the random code as before
        assertNull(LibraryUpdate.tvCodeOf("9774d56d682e549c")); assertNull(LibraryUpdate.tvCodeOf(null)); assertNull(LibraryUpdate.tvCodeOf("0000000000000000"))
        // the report says when the code was given and, once, the earlier code
        val b = JSONObject(LibraryUpdate.reportBody(a, "", 1, 2, 1, 2, 5, 0, "3.0.0", 10, null, 0, joined = 1234L, was = "11111111-2222-4333-8444-555555555555"))
        assertEquals(1234L, b.getLong("joined"))
        assertEquals("11111111-2222-4333-8444-555555555555", b.getString("was"))
        assertFalse(JSONObject(LibraryUpdate.reportBody(a, "", 1, 2, 1, 2, 5, 0, "3.0.0", 10, was = a)).has("was"))
    }

    @Test fun aTranslatedTitleInAnotherWritingSystemIsSkippedButLatinAndArabicStillMatch() {
        val keys = LibraryImport.Keys(mapOf('m' to setOf(key("The Matrix"), key("ماتريكس")), 's' to emptySet()), mapOf('m' to emptyMap(), 's' to emptyMap()))
        assertTrue(Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS !in keys.blocks)
        val c = """{"card":{"id":"m603","y":1999,"l":"en","n":["Matrix"],"nt":["黑客帝国","ماتريكس","The Matrix"],"t":1}}"""
        val p = LibraryUpdate.plan(listOf(c), keys, emptySet())
        assertEquals(setOf("MOVIE|" + key("The Matrix"), "MOVIE|" + key("ماتريكس")), p.names.map { it.key }.toSet())
    }

    @Test fun aClueAlreadyThereIsFilledAndANewOneIsWrittenWhole() {
        // name_clue is WITHOUT ROWID: "already there" is read from executeInsert's -1 (no row changed); main's review.
        db.putLibraryClues(listOf(RatingsDb.LibraryName("MOVIE|old", "tmdb/movie/1", 0, 0)), emptyList())
        db.putLibraryClues(listOf(RatingsDb.LibraryName("MOVIE|old", "tmdb/movie/1", 1999, 70), RatingsDb.LibraryName("MOVIE|new", "tmdb/movie/2", 2005, 60)), emptyList())
        assertEquals("1999", one("SELECT year FROM name_clue WHERE k = 'MOVIE|old' AND ref = 'tmdb/movie/1'"))
        assertEquals("70", one("SELECT rating FROM name_clue WHERE k = 'MOVIE|old' AND ref = 'tmdb/movie/1'"))
        assertEquals("2005", one("SELECT year FROM name_clue WHERE k = 'MOVIE|new' AND ref = 'tmdb/movie/2'"))
        assertEquals("60", one("SELECT rating FROM name_clue WHERE k = 'MOVIE|new' AND ref = 'tmdb/movie/2'"))
        // a work new to the TV is written whole; one already there only gets what it lacks
        db.putLibraryWorks(listOf(RatingsDb.LibraryWork("tmdb/movie/5", 2001, 100, "en", "Five", null, 0, 0, null, null, 0, "7.1", 80, 1000L, null)), emptyList())
        assertEquals("2001", one("SELECT year FROM works WHERE ref = 'tmdb/movie/5'"))
        assertEquals("7.1", one("SELECT imdb FROM works WHERE ref = 'tmdb/movie/5'"))
        db.putLibraryWorks(listOf(RatingsDb.LibraryWork("tmdb/movie/5", 1990, 90, "fr", "Other", null, 0, 0, null, null, 0, null, null, 0L, null)), emptyList())
        assertEquals("2001", one("SELECT year FROM works WHERE ref = 'tmdb/movie/5'"))
        assertEquals("Five", one("SELECT name FROM works WHERE ref = 'tmdb/movie/5'"))
        assertEquals("7.1", one("SELECT imdb FROM works WHERE ref = 'tmdb/movie/5'"))
    }

    @Test fun theLibrarysPosterIsTheCardsPoster() {
        // TV build 92: Game of Thrones' card showed the provider's French picture; the library's poster (chosen by the
        // owner's language rule in artOf) becomes the card's, the Arabic row never does.
        val got = org.json.JSONObject("""{"id":"s1399","l":"en","pm":"mainEn","p":{"en":["en1"],"ar":["ar1"]}}""")
        val (plain, ar) = LibraryImport.artOf(got)
        assertEquals("/mainEn.jpg", plain.poster)
        db.putLibraryWorks(listOf(RatingsDb.LibraryWork("tmdb/tv/1399", 2011, 60, "en", "Game of Thrones", null, 8, 73, null, null, 0, null, null, 0L, null)),
            listOf("tmdb/tv/1399" to plain, "tmdb/tv/1399|ar" to ar))
        assertEquals("https://image.tmdb.org/t/p/w342/mainEn.jpg", one("SELECT poster FROM works WHERE ref = 'tmdb/tv/1399'"))
        assertEquals("1", one("SELECT poster_ok FROM works WHERE ref = 'tmdb/tv/1399'"))
        // an Arabic work keeps its own Arabic poster
        val (arPlain, _) = LibraryImport.artOf(org.json.JSONObject("""{"id":"s7","l":"ar","pm":"mainX","p":{"ar":["arOwn"]}}"""))
        assertEquals("/arOwn.jpg", arPlain.poster)
    }

    @Test fun anOpenAppWaitsForThePlaylistThenRunsAndTriesAgainLater() {
        val some = listOf(1); val none = emptyList<Int>(); val late = LibraryUpdate.ONE_LIST_MS
        assertFalse(LibraryUpdate.listsReady(null, null, late))     // nothing loaded: never, however long
        assertFalse(LibraryUpdate.listsReady(none, none, late))
        assertFalse(LibraryUpdate.listsReady(some, null, late - 1)) // half the playlist: not yet
        assertFalse(LibraryUpdate.listsReady(null, some, late - 1))
        assertTrue(LibraryUpdate.listsReady(some, null, late))      // the other never came
        assertTrue(LibraryUpdate.listsReady(some, none, 0))         // a provider with no series
        assertTrue(LibraryUpdate.listsReady(some, some, 0))
        assertTrue(LibraryUpdate.lookAgain(5_000, 0))               // not tried since Glint started
        assertFalse(LibraryUpdate.lookAgain(1 + LibraryUpdate.RETRY_MS - 1, 1))
        assertTrue(LibraryUpdate.lookAgain(1 + LibraryUpdate.RETRY_MS, 1))
    }

    @Test fun dayFilesGoOnlyWhenBothReadersAreDone() {
        val names = listOf("2026-11-27-1.gz", "2026-11-28-2.gz", "2026-12-08-7.gz", "2026-12-09-1.gz", "catchup-x.gz", "notes.txt")
        // No complete list: the daily update alone.
        assertEquals(listOf("2026-11-27-1.gz", "2026-11-28-2.gz"), LibraryUpdate.spentDays(names, "2026-11-28", null, listReady = false))
        // With the list: the later of the two must be done too.
        assertEquals(listOf("2026-11-27-1.gz"), LibraryUpdate.spentDays(names, "2026-12-09", "2026-11-27", listReady = true))
        assertEquals(names.take(4), LibraryUpdate.spentDays(names, "2026-12-09", "2026-12-09", listReady = true))
        // Nothing known: nothing goes.
        assertTrue(LibraryUpdate.spentDays(names, null, "2026-12-09", listReady = true).isEmpty())
        assertTrue(LibraryUpdate.spentDays(names, "2026-12-09", null, listReady = true).isEmpty())
    }

    @Test fun onlyTheUnreadFirstDownloadFilesGo() {
        val names = listOf("names.97321e34.json.gz", "seasons-popular.e7493bc3.jsonl.gz", "scores.ad8a6002.jsonl.gz",
            "groups.89e5a5ec.tsv.gz", "playlist-keys2.gz", "manifest.json", "updates", "pages-cache", "names.97321e34.json.gz.part")
        assertEquals(names.take(3), LibraryUpdate.unreadFirstFiles(names))
    }
    @Test fun theDailyUpdateWaitsWhileTheRemoteIsInUseButNotForEver() {
        val hour = 3_600_000L
        val now = 1_000 * hour
        // A key a minute ago, updated yesterday: wait.
        assertTrue(LibraryUpdate.remoteInUse(upNow = 600_000, lastKey = 540_000, wallNow = now, lastOk = now - 24 * hour))
        // Quiet for five minutes: go.
        assertFalse(LibraryUpdate.remoteInUse(600_000, 300_000, now, now - 24 * hour))
        // No key since Glint started (the sleeping TV's job): go.
        assertFalse(LibraryUpdate.remoteInUse(600_000, 0, now, now - 24 * hour))
        // Three days behind: go even while browsing. Never updated: go.
        assertFalse(LibraryUpdate.remoteInUse(600_000, 540_000, now, now - 73 * hour))
        assertFalse(LibraryUpdate.remoteInUse(600_000, 540_000, now, 0))
    }

    @Test fun aMatchReportNotTakenIsOwedAndTriedAgain() {
        val hour = 3_600_000L
        val now = 1_000 * 24 * hour
        // A new TV: never taken, never tried.
        assertTrue(LibraryUpdate.reportOwed(now, 0L, 100L, 0L))
        // Tried a moment ago, then two hours ago.
        assertFalse(LibraryUpdate.reportOwed(now, 0L, 3 * hour, 2 * hour))
        assertTrue(LibraryUpdate.reportOwed(now, 0L, 4 * hour, 2 * hour))
        // Taken today.
        assertFalse(LibraryUpdate.reportOwed(now, now - 3 * hour, 100L, 0L))
        assertTrue(LibraryUpdate.reportTaken(200)); assertTrue(LibraryUpdate.reportTaken(429))
        assertFalse(LibraryUpdate.reportTaken(0)); assertFalse(LibraryUpdate.reportTaken(503))
    }

    @Test fun aCutShortUpdateCarriesOnWithTheStepsLeft() {
        fun parts(day: String) = (0 until 128).map { LibraryFetch.DailyPart("updates/delta/$day/$it.gz", 10, "%064d".format(it), 1) }
        fun mark(day: String) = { p: LibraryFetch.DailyPart -> "${LibraryUpdate.bucketOf(p.path)}@$day" }
        val monday = parts("2026-12-21")
        val taken = monday.take(40).map(mark("2026-12-21")).toSet()
        assertTrue("0@2026-12-21" in taken)
        assertEquals(88, LibraryUpdate.stepsLeft(monday, taken, mark("2026-12-21")).size)
        // The next day every file is packed again under another path: the same 88 parts are left, not all 128.
        val left = LibraryUpdate.stepsLeft(parts("2026-12-22"), taken, mark("2026-12-22"))
        assertEquals((40 until 128).map { "$it" }, left.map { LibraryUpdate.bucketOf(it.path) })
        // The days after the oldest step are taken next.
        assertEquals("2026-12-21", LibraryUpdate.oldestStep((taken + left.map(mark("2026-12-22"))).joinToString(","), "2026-12-22"))
        assertEquals("2026-12-22", LibraryUpdate.oldestStep(null, "2026-12-22"))
    }

    @Test fun aTvSaysHowFarItsLibraryIs() {
        assertEquals("library", LibraryUpdate.setupOf(code = false, pending = true, version = 0, caughtUp = false, done = 0, all = 0)?.stage)
        LibraryUpdate.setupOf(code = true, pending = false, version = 3, caughtUp = false, done = 40, all = 128)!!.let {
            assertEquals("updates", it.stage); assertEquals(40, it.done); assertEquals(128, it.all)
        }
        assertNull(LibraryUpdate.setupOf(code = true, pending = false, version = 3, caughtUp = true, done = 0, all = 0))
        assertNull(LibraryUpdate.setupOf(code = false, pending = false, version = 0, caughtUp = false, done = 0, all = 0))
        val body = LibraryUpdate.reportBody("i", "n", 1, 2, 3, 4, 5, 0, "3.1.3", 12, setup = LibraryUpdate.Setup("updates", 40, 128))
        assertTrue(body.contains("\"setup\":\"updates\"") && body.contains("\"sd\":40") && body.contains("\"so\":128"))
        assertFalse(LibraryUpdate.reportBody("i", "n", 1, 2, 3, 4, 5, 0, "3.1.3", 12).contains("setup"))
    }

    @Test fun ownWorkBesideAVideoOnlyWithPlentyAhead() {
        val now = 1_001_000L
        fun s(ahead: Long, live: Boolean = false, ready: Boolean = true, most: Long = ahead, at: Long = now - 1_000, stop: Long = 0) = PlayRoom.Seen(live, ready, ahead, most, at, stop)
        assertFalse(PlayRoom.room(null, now, writing = false))
        assertTrue(PlayRoom.room(s(35_000), now, writing = true))
        assertFalse(PlayRoom.room(s(10_000, most = 40_000), now, writing = false))
        // A heavy film whose buffer never holds half a minute.
        assertTrue(PlayRoom.room(s(16_000, most = 19_000), now, writing = true))
        assertFalse(PlayRoom.room(s(12_500, most = 19_000), now, writing = true))
        assertFalse(PlayRoom.room(s(35_000, ready = false), now, writing = true))
        assertFalse(PlayRoom.room(s(35_000, stop = now - 60_000), now, writing = true))
        assertTrue(PlayRoom.room(s(35_000, stop = now - 180_000), now, writing = true))
        assertFalse(PlayRoom.room(s(35_000, at = now - 10_000), now, writing = true))
        // A live channel: downloading only.
        assertTrue(PlayRoom.room(s(20_000, live = true), now, writing = false))
        assertFalse(PlayRoom.room(s(20_000, live = true), now, writing = true))
    }

    @Test fun aNewGlintIsLookedForAgainAndOfferedOnceInHalfADay() {
        val hour = 3_600_000L
        assertTrue(Updates.lookDue(50, 0, 0))
        assertFalse(Updates.lookDue(2 * hour, hour, 0)); assertTrue(Updates.lookDue(5 * hour, hour, 0))
        assertFalse(Updates.lookDue(30_000, 0, 10_000)); assertTrue(Updates.lookDue(90_000, 0, 10_000))
        assertTrue(Updates.offerDue(100 * hour, 1008, 0, 0))
        assertFalse(Updates.offerDue(100 * hour, 1008, 1008, 95 * hour)); assertTrue(Updates.offerDue(100 * hour, 1008, 1008, 80 * hour))
        assertTrue(Updates.offerDue(100 * hour, 1009, 1008, 99 * hour))
    }
}
