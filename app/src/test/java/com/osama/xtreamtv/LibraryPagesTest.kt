package com.osama.xtreamtv

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The family library's title details (LibraryPages): paths, lines, the check list, story language, TMDB readers. */
class LibraryPagesTest {

    @Test fun groupPathsFollowTheFormat() {
        assertEquals("pages/m/603.jsonl.gz", LibraryPages.pagePath("tmdb/movie/603"))
        assertEquals("pages/m/0.jsonl.gz", LibraryPages.pagePath("tmdb/movie/4096"))
        assertEquals("pages/s/1399.jsonl.gz", LibraryPages.pagePath("tmdb/show/1399"))
        assertEquals("pages/s/1.jsonl.gz", LibraryPages.pagePath("tmdb/show/2049"))
        assertEquals("seasons/1399.jsonl.gz", LibraryPages.seasonPath("tmdb/show/1399"))
        assertNull(LibraryPages.seasonPath("tmdb/movie/603"))
        assertNull(LibraryPages.pagePath("local/x"))
        assertEquals("m603", LibraryPages.idOf("tmdb/movie/603"))
    }

    @Test fun onlyTheAskedIdsLineCounts() {
        val lines = sequenceOf("""{"id":"m60","page":{"title":"Other"}}""", """{"id":"m6030","page":{"title":"Longer id"}}""", """{"id":"m603","page":{"title":"The Matrix"}}""")
        assertEquals("The Matrix", LibraryPages.lineOf(lines, "m603")?.optJSONObject("page")?.optString("title"))
    }

    @Test fun aFileWhoseLinesCarryAnotherIdIsIgnored() {
        val lines = sequenceOf("""{"id":"m1","page":{"title":"One"}}""", """{"id":"m2","page":{"title":"Two"}}""", "not json")
        assertNull(LibraryPages.lineOf(lines, "m603"))
    }

    @Test fun theCheckListKeepsOnlyPlainListedFiles() {
        val idx = LibraryPages.parseIndex("pages/m/1.jsonl.gz\t100\t${"a".repeat(64)}\n../x\t1\t${"b".repeat(64)}\npages/m/2.jsonl.gz\tbig\t${"c".repeat(64)}\nseasons/3.jsonl.gz\t5\tshort\n")
        assertEquals(setOf("pages/m/1.jsonl.gz"), idx.keys)
        assertEquals(100L to "a".repeat(64), idx["pages/m/1.jsonl.gz"])
    }

    private val page = JSONObject("""{"id":1,"overview":"An English story that is long enough to show.","translations":{"translations":[
        {"iso_639_1":"ar","data":{"overview":"قصة عربية طويلة بما يكفي لتظهر على الشاشة"}},{"iso_639_1":"en","data":{"overview":"An English story that is long enough to show."}}]},
        "credits":{"cast":[{"name":"Keanu Reeves","character":"Neo","profile_path":"/k.jpg"}],"crew":[{"name":"Lana Wachowski","job":"Director"}]},
        "videos":{"results":[{"key":"abcdefghijk","name":"Trailer","type":"Trailer","official":true,"iso_639_1":"en","site":"YouTube"}]},
        "recommendations":{"results":[{"id":604,"title":"Reloaded"}]},"belongs_to_collection":{"id":2344,"name":"The Matrix Collection"}}""")

    @Test fun theStoryFollowsTheTitlesLanguage() {
        assertTrue(LibraryPages.story(page, arabic = true)!!.startsWith("قصة"))
        assertTrue(LibraryPages.story(page, arabic = false)!!.startsWith("An English"))
    }

    @Test fun thePageIsReadByTheAppsOwnTmdbReader() {
        val x = TitleExtras.parse(page.toString(), false, listOf("en"), 1L)
        assertEquals(listOf("Lana Wachowski"), x.directors)
        assertEquals("Keanu Reeves", x.cast.first().name)
        assertEquals("abcdefghijk", x.videos.first().key)
        assertEquals("The Matrix Collection", x.collection)
        assertEquals("""{"results":[{"id":604,"title":"Reloaded"}]}""", LibraryPages.recommendations(page))
    }

    @Test fun aSeasonIsReadByTheAppsOwnSeasonReader() {
        val body = JSONObject().put("episodes", org.json.JSONArray("""[{"episode_number":1,"name":"Pilot","still_path":"/p.jpg","air_date":"2008-01-20","runtime":58}]""")).toString()
        val eps = TitleExtras.parseSeason(body, 1)
        assertEquals("Pilot", eps.single().name)
        assertEquals(58, eps.single().minutes)
    }

    @Test fun theManifestListsTheCheckListAsACheckedFile() {
        val sha = "d".repeat(64)
        val m = LibraryFetch.parseManifest("""{"format":1,"version":5,"match":[],"show":[],"groups_index":"groups.12345678.tsv.gz","sizes":{"groups.12345678.tsv.gz":[10,"$sha"]}}""")
        assertEquals("groups.12345678.tsv.gz", m.groupsIndex)
        assertTrue(m.groupsIndex !in m.firstDownload)   // fetched when a title page needs it, not with the library
    }

    // ---- the keeper's fresh rows (overlay) ----

    private val gen = java.security.KeyPairGenerator.getInstance("EC").apply { initialize(java.security.spec.ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    private val pub = okio.ByteString.Companion.run { gen.public.encoded.toByteString() }.base64()
    private fun gz(text: String): ByteArray = java.io.ByteArrayOutputStream().also { o -> java.util.zip.GZIPOutputStream(o).use { it.write(text.toByteArray()) } }.toByteArray()
    private fun sign(b: ByteArray): ByteArray = java.security.Signature.getInstance("SHA256withECDSA").run { initSign(gen.private); update(b); sign() }

    @Test fun aSignedFreshRowOfTheAskedTitleIsTaken() {
        val body = gz("""{"id":"m603","page":{"title":"The Matrix"}}""")
        assertEquals("The Matrix", LibraryPages.overlayRow(body, sign(body), "m603", keys = listOf(pub))?.optJSONObject("page")?.optString("title"))
    }

    @Test fun aFreshRowWithABadSealAnotherIdOrAnotherSeasonIsRefused() {
        val body = gz("""{"id":"m603","page":{"title":"The Matrix"}}""")
        assertNull(LibraryPages.overlayRow(body, sign(gz("other")), "m603", keys = listOf(pub)))
        assertNull(LibraryPages.overlayRow(body, sign(body), "m604", keys = listOf(pub)))
        assertNull(LibraryPages.overlayRow(body, sign(body), "m603", keys = LibraryFetch.PUBLIC_KEYS))   // the manifest key never counts
        val s = gz("""{"id":"s1399","season":2,"episodes":[]}""")
        assertTrue(LibraryPages.overlayRow(s, sign(s), "s1399", 2, keys = listOf(pub)) != null)
        assertNull(LibraryPages.overlayRow(s, sign(s), "s1399", 3, keys = listOf(pub)))
        assertNull(LibraryPages.overlayRow(null, null, "m603", keys = listOf(pub)))
    }
}
