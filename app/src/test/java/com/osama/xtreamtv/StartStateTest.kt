package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Kept between starts (fd9): whether a list changed, and whether a Home row looks different. */
class StartStateTest {

    // ---- ListCheck ----

    @Test fun notModifiedIsUnchanged() {
        assertEquals(ListCheck.Answer.UNCHANGED, ListCheck.decide(304, "abc", null, false))
        assertEquals(ListCheck.Answer.UNCHANGED, ListCheck.decide(304, null, null, false))
    }

    @Test fun sameFingerprintIsUnchanged() {
        assertEquals(ListCheck.Answer.UNCHANGED, ListCheck.decide(200, "ABCdef", "abcDEF", true))
    }

    @Test fun otherFingerprintIsChanged() {
        assertEquals(ListCheck.Answer.CHANGED, ListCheck.decide(200, "abc", "abd", true))
    }

    @Test fun unknownOldListCountsAsChanged() {
        assertEquals(ListCheck.Answer.CHANGED, ListCheck.decide(200, null, "abc", true))
    }

    @Test fun emptyAnswerKeepsTheOldList() {
        assertEquals(ListCheck.Answer.KEEP_OLD, ListCheck.decide(200, "abc", "da39", false))
        assertEquals(ListCheck.Answer.KEEP_OLD, ListCheck.decide(200, "abc", null, true))
    }

    @Test fun askOnlyWithWhatTheProviderGave() {
        assertTrue(ListCheck.askHeaders(null).isEmpty())
        assertTrue(ListCheck.askHeaders(ListCheck.Saved(null, " ", "x", 3)).isEmpty())
        val both = ListCheck.askHeaders(ListCheck.Saved("\"v1\"", "Wed, 19 Nov 2026 10:00:00 GMT", "x", 3))
        assertEquals("\"v1\"", both["If-None-Match"])
        assertEquals("Wed, 19 Nov 2026 10:00:00 GMT", both["If-Modified-Since"])
    }

    @Test fun recordRoundTrip() {
        val s = ListCheck.Saved("\"e\"", null, "0123abcd", 123_456_789L)
        assertEquals(s, ListCheck.decode(ListCheck.encode(s)))
        val none = ListCheck.Saved(null, null, null, 0)
        assertEquals(none, ListCheck.decode(ListCheck.encode(none)))
    }

    @Test fun brokenRecordIsNull() {
        assertNull(ListCheck.decode(null))
        assertNull(ListCheck.decode(""))
        assertNull(ListCheck.decode("{not json"))
    }

    @Test fun blankBytesAreNotContent() {
        for (c in listOf(' ', '\n', '\r', '\t')) assertFalse(ListCheck.isContent(c.code))
        assertTrue(ListCheck.isContent('['.code))
        assertTrue(ListCheck.isContent(0xEF))
    }

    @Test fun hexOfDigest() {
        assertEquals("00ff10ab", ListCheck.hex(byteArrayOf(0, -1, 16, -85)))
        val sha1 = java.security.MessageDigest.getInstance("SHA-1").digest("abc".toByteArray())
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", ListCheck.hex(sha1))
    }

    // ---- RowLook ----

    private fun movie(id: String, image: String? = "http://p/$id.jpg", plot: String? = null, cats: List<String> = emptyList()) =
        StreamItem(ContentType.MOVIE, id, "Title $id", image, null, "mkv", null, "7.1", plot = plot, categoryIds = cats, year = "2024")

    @Test fun savedCardsLookLikeRowsFromTheLists() {
        // The saved picture keeps fewer fields and the poster it showed: still the same row.
        val fromLists = listOf(movie("1", plot = "A plot", cats = listOf("5", "9")), movie("2", plot = "B"))
        val saved = listOf(movie("1", image = "https://image.tmdb.org/t/p/w342/x.jpg"), movie("2"))
        assertTrue(RowLook.same(saved, fromLists))
        assertFalse(saved == fromLists)
    }

    @Test fun anotherTitleOrOrderIsAChange() {
        val row = listOf(movie("1"), movie("2"))
        assertFalse(RowLook.same(row, listOf(movie("2"), movie("1"))))
        assertFalse(RowLook.same(row, listOf(movie("1"))))
        assertFalse(RowLook.same(row, listOf(movie("1"), movie("3"))))
    }

    @Test fun whatACardShowsIsCompared() {
        val a = movie("1")
        assertFalse(RowLook.sameCard(a, a.copy(name = "Other")))
        assertFalse(RowLook.sameCard(a, a.copy(note = "12 min left")))
        assertFalse(RowLook.sameCard(a, a.copy(progress = 0.5f)))
        assertFalse(RowLook.sameCard(a, a.copy(rating = "8.0")))
        assertFalse(RowLook.sameCard(a, a.copy(type = ContentType.SERIES)))
        assertFalse(RowLook.sameCard(a, a.copy(ratingId = "9")))
    }

    @Test fun aChannelLogoIsCompared() {
        val ch = StreamItem(ContentType.LIVE, "7", "News", "http://l/7.png", "1", "ts", "7", null)
        assertTrue(RowLook.sameCard(ch, ch.copy(categoryIds = listOf("1", "2"))))
        assertFalse(RowLook.sameCard(ch, ch.copy(image = "http://l/7b.png")))
    }

    @Test fun emptyRowsAreTheSame() {
        assertTrue(RowLook.same(emptyList(), emptyList()))
    }
}
