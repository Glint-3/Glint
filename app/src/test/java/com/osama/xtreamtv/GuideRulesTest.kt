package com.osama.xtreamtv

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Foundations fd13: the rule parts of the shared programme guide ([Guide]), on any computer. */
class GuideRulesTest {

    private fun p(start: Long, end: Long, title: String) = Guide.Programme(start, end, title)

    @Test
    fun base64Text() {
        assertEquals("Hello", Guide.text("SGVsbG8="))
        assertEquals("Hello", Guide.text("SGVsbG8"))                 // "=" left off
        assertEquals("نشرة الأخبار", Guide.text("2YbYtNix2Kkg2KfZhNij2K7YqNin2LE="))
        assertEquals("Türkçe haber", Guide.text("VMO8cmvDp2UgaGFiZXI="))
        assertEquals("Hello", Guide.text("SGVs\nbG8="))              // a line break inside
        assertEquals("?>?", Guide.text("Pz4_"))                      // URL-safe letters
        assertEquals("News at 9", Guide.text("News at 9"))           // plain text stays
        assertEquals("Hello", Guide.text("Hello"))                   // a length base64 never has
        assertEquals("", Guide.text(null))
        assertEquals("", Guide.text(""))
    }

    @Test
    fun parseServerAnswer() {
        val root = JSONObject("""{"epg_listings":[
            {"title":"TmV3cw==","description":"","start":"2026-11-18 20:00:00","start_timestamp":"1800","stop_timestamp":"3600","has_archive":1},
            {"title":"TW92aWU=","description":"QSBmaWxt","start_timestamp":3600,"end_timestamp":7200},
            {"title":"QnJva2Vu","start_timestamp":"9000","stop_timestamp":"8000"},
            {"title":"Tm8gdGltZQ=="}
        ]}""")
        val list = Guide.parse(root)
        assertEquals(2, list.size)
        assertEquals(Guide.Programme(1800, 3600, "News", "", "2026-11-18 20:00:00", true), list[0])
        assertEquals(Guide.Programme(3600, 7200, "Movie", "A film", null, false), list[1])
        assertTrue(Guide.parse(JSONObject("{}")).isEmpty())
        assertTrue(Guide.parse(null).isEmpty())
    }

    @Test
    fun mergeReplacesOnlyTheHoursSent() {
        val old = listOf(p(0, 100, "A"), p(100, 200, "B"), p(200, 300, "C"), p(300, 400, "D"))
        val merged = Guide.merge(old, listOf(p(100, 250, "B2"), p(250, 300, "C2")))
        assertEquals(listOf("A", "B2", "C2", "D"), merged.map { it.title })
        assertEquals(old, Guide.merge(old, emptyList()))
    }

    @Test
    fun nowAndNext() {
        val list = listOf(p(0, 100, "A"), p(100, 200, "B"), p(300, 400, "C"))
        assertEquals("A" to "B", Guide.nowNext(list, 50).let { it.first?.title to it.second?.title })
        assertEquals(null to "C", Guide.nowNext(list, 250).let { it.first?.title to it.second?.title })
        assertEquals(null to null, Guide.nowNext(list, 500))
    }

    @Test
    fun whenToAskAgain() {
        val now = 1_000_000L
        assertTrue(Guide.needsFetch(null, now, 1))
        // Fetched a minute ago, programmes for 3 more hours.
        val fresh = Guide.Freshness(now - 60, now + 3 * 3600)
        assertFalse(Guide.needsFetch(fresh, now, 1))
        assertTrue(Guide.needsFetch(fresh, now, 24))                       // the full guide wants a day
        assertTrue(Guide.needsFetch(Guide.Freshness(now - 7 * 3600, now + 30 * 3600), now, 1))   // too old
        assertFalse(Guide.needsFetch(Guide.Freshness(now - 600, 0), now, 1))                    // sent nothing, ten minutes ago
        assertTrue(Guide.needsFetch(Guide.Freshness(now - 3600, 0), now, 1))                    // sent nothing, an hour ago
    }

    @Test
    fun sizeLimit() {
        val counts = linkedMapOf("old" to 30L, "older" to 30L, "recent" to 50L)
        assertEquals(listOf("old"), Guide.dropFirst(counts, 110, limit = 100))      // 110 -> 80, under 90
        assertEquals(listOf("old", "older"), Guide.dropFirst(counts, 140, limit = 100))
        assertTrue(Guide.dropFirst(counts, 80, limit = 100).isEmpty())
    }

    @Test
    fun guideIdIsSharedAcrossPlaylists() {
        val a = Channels.Source("1", "AR: MBC 1 HD", "MBC1.ae", playlist = "one")
        val b = Channels.Source("77", "MBC 1 FHD", null, playlist = "two")
        val ch = Channels.group(listOf(a, b)) { _, _ -> true }
        assertEquals(1, ch.size)
        assertEquals("mbc1.ae", ch[0].guideId)
        assertNull(Channels.epg(" null "))
    }

    @Test
    fun storyLeavesOutALeadingProgrammeType() {
        assertEquals("A study of the life of the Prophet.", Guide.story("Religion A study of the life of the Prophet."))
        assertEquals("A fast-paced thriller.", Guide.story(". A fast-paced thriller."))
        // Kept: a type word that is the story's own first word, or nothing after it.
        assertEquals("News from around the world.", Guide.story("News from around the world."))
        assertEquals("Religion", Guide.story("Religion"))
        assertEquals("Religious Affairs", Guide.story("Religious Affairs"))
        assertEquals("Comprehensive coverage of the news.", Guide.story("Investigation Comprehensive coverage of the news."))
    }
}
