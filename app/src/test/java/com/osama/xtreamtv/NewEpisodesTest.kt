package com.osama.xtreamtv

import org.junit.Assert.*
import org.junit.Assert.assertEquals
import org.junit.Test

class NewEpisodesTest {
    private val day = 86_400_000L
    private val now = 1_000 * day
    private fun sec(daysAgo: Int) = (now - daysAgo * day) / 1000

    @Test fun firstLookTakesOnlyWhatCameLately() {
        val got = NewEpisodes.firstSeen(listOf("old" to sec(30), "lately" to sec(2), "unknown" to 0L), null, emptyMap(), now)
        assertEquals(mapOf("lately" to now - 2 * day), got)
    }

    @Test fun laterLookTakesWhatWasNotThere() {
        val got = NewEpisodes.firstSeen(listOf("a" to sec(30), "b" to 0L), setOf("a"), emptyMap(), now)
        assertEquals(mapOf("b" to now), got)
    }

    @Test fun aDayOnceNotedStays() =
        assertEquals(mapOf("b" to now - 3 * day), NewEpisodes.firstSeen(listOf("b" to 0L), setOf("a"), mapOf("b" to now - 3 * day), now))

    @Test fun oldOnesAreForgottenAndDoNotComeBack() {
        val got = NewEpisodes.firstSeen(listOf("b" to 0L), setOf("a", "b"), mapOf("b" to now - 15 * day), now)
        assertTrue(got.isEmpty())
    }

    @Test fun aSeriesUploadedAgainIsNotNew() {
        // Owner, 4 Dec: "299 new episodes" / "72 new episodes" of Game of Thrones.
        val seasons = (1..8).flatMap { s -> (1..9).map { e -> "s${s}e$e" to s } }.toMap()
        val all = seasons.keys.associateWith { now }
        assertTrue(NewEpisodes.reupload(all, emptyMap(), seasons).isEmpty())
        // New in two seasons at once (a few, after an earlier look): an upload.
        assertTrue(NewEpisodes.reupload(mapOf("s1e1" to now, "s2e1" to now), emptyMap(), seasons).isEmpty())
        // A real new season: kept.
        val s8 = (1..9).associate { "s8e$it" to now }
        assertEquals(s8, NewEpisodes.reupload(s8, emptyMap(), seasons))
    }
    @Test fun aLookNothingAnsweredIsTriedAgainAtOnce() {
        assertEquals(1234L, NewEpisodes.stampFor(now = 10_000_000L, looked = 5, unanswered = 5, before = 1234L))
    }

    @Test fun aLookWithSomeUnansweredComesBackInTwentyMinutes() {
        val now = 100_000_000L
        val stamp = NewEpisodes.stampFor(now, looked = 5, unanswered = 2, before = 0L)
        assertEquals(now - 2 * 3600_000L + 20 * 60_000L, stamp)
    }

    @Test fun aWholeLookWaitsTheUsualTime() {
        assertEquals(777L, NewEpisodes.stampFor(777L, looked = 5, unanswered = 0, before = 1L))
        assertEquals(777L, NewEpisodes.stampFor(777L, looked = 0, unanswered = 0, before = 1L))
    }

    @Test fun theReportLineHasCountsOnly() {
        assertEquals("new episodes look: 12 series asked, 1 not answered, 3 ended (skipped), 0 over the limit, 2 with new episodes", NewEpisodes.lookLine(12, 1, 3, 0, 2))
    }

    private fun seen(id: String, at: Long) = Prefs.WatchedSeries(id, "t$id", null, at)

    @Test fun theVersionWatchedLastComesBeforeMyList() {
        val got = NewEpisodes.followed(listOf(seen("turkish", 10), seen("dubbed", 20)), listOf(seen("listed", 0), seen("dubbed", 0)))
        assertEquals(listOf("dubbed", "turkish", "listed"), got.keys.toList())
    }

    @Test fun manyFinishedSeriesLeaveRoomForMyList() {
        val got = NewEpisodes.followed((1..60).map { seen("w$it", it.toLong()) }, (1..15).map { seen("m$it", 0) }).keys.toList()
        assertEquals("w60", got.first())
        assertEquals((1..15).map { "m$it" }, got.take(40).filter { it.startsWith("m") })
    }

    @Test fun aSeriesIsNotedOnceWithItsNewestTime() {
        var l = Prefs.watchedSeriesWith(emptyList(), seen("a", 5))
        l = Prefs.watchedSeriesWith(l, seen("b", 6))
        l = Prefs.watchedSeriesWith(l, seen("a", 9))
        l = Prefs.watchedSeriesWith(l, seen("a", 2))
        assertEquals(listOf("a" to 9L, "b" to 6L), l.map { it.seriesId to it.at })
        for (i in 0 until 100) l = Prefs.watchedSeriesWith(l, seen("s$i", 100L + i))
        assertEquals(60, l.size)
        assertEquals("s99", l.first().seriesId)
    }

    @Test fun theShowIsReadFromAWatchedMark() {
        assertEquals("tmdb/show/1399", NewEpisodes.showOf("w:tmdb/show/1399:s2:e6"))
        assertNull(NewEpisodes.showOf("w:tmdb/movie/603"))
        assertNull(NewEpisodes.showOf("ep_123"))
    }
}
