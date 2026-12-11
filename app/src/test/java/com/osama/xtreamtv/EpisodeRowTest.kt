package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The title page's season row rules (approved 2026-11-18), with made-up seasons. */
class EpisodeRowTest {

    private fun ep(n: Int, pic: Boolean = false, watched: Boolean = false, left: Int = 0, new: Boolean = false, name: String? = "Episode $n") =
        EpisodeRow.In(n, name, if (pic) "/p$n.jpg" else null, 45, watched, left, new)

    @Test fun notStartedOpensOnTheFirst() {
        val row = EpisodeRow.build((1..10).map { ep(it) })
        assertEquals(0, row.focus)
        assertEquals("Play S1 · E1", EpisodeRow.mainButton(1, row))
        assertEquals(EpisodeRow.Style.NUMBERS, row.style)
    }

    @Test fun startedEpisodeIsWhereItOpens() {
        val row = EpisodeRow.build((1..10).map { ep(it, watched = it < 9, left = if (it == 9) 40 else 0) })
        assertEquals(8, row.focus)
        assertEquals(EpisodeRow.Mark.STARTED, row.cards[8].mark)
        assertEquals("Continue S3 · E9", EpisodeRow.mainButton(3, row))
        assertEquals(1, row.firstSet)
        assertEquals("Episodes 6 – 10 of 10", row.counter(1))
        assertEquals(EpisodeRow.Mark.WATCHED, row.cards[0].mark)
    }

    @Test fun afterAFinishedEpisodeTheNextIsUpNext() {
        val row = EpisodeRow.build((1..10).map { ep(it, watched = it <= 4) })
        assertEquals(4, row.focus)
        assertEquals(EpisodeRow.Mark.UP_NEXT, row.cards[4].mark)
        assertEquals("Up next", row.cards[4].line)
        assertEquals("Play S2 · E5", EpisodeRow.mainButton(2, row))
    }

    @Test fun longSeasonTurnsFiveAtATimeAndCountsOnlyWhatIsOut() {
        val row = EpisodeRow.build((1..29).map { ep(it, watched = it < 8, left = if (it == 8) 22 else 0) }, coming = 30 to "Fri 20 Nov")
        assertEquals(30, row.cards.size)
        assertEquals(29, row.outCount)
        assertEquals(6, row.sets)
        assertEquals("Episodes 6 – 10 of 29", row.counter(row.firstSet))
        assertEquals("Episodes 26 – 29 of 29", row.counter(5))
        assertEquals(EpisodeRow.Mark.COMING, row.cards.last().mark)
        assertEquals("Fri 20 Nov", row.cards.last().line)
        assertEquals(5, row.set(1).size)
    }

    @Test fun shortSeasonHasNoCounter() {
        assertNull(EpisodeRow.build((1..5).map { ep(it) }).counter(0))
    }

    @Test fun oneStylePerSeason() {
        // Most have their own picture: picture cards for all.
        val mostly = EpisodeRow.build((1..10).map { ep(it, pic = it != 3) })
        assertEquals(EpisodeRow.Style.PICTURES, mostly.style)
        // Only one has a picture (Kairos): numbered cards for the whole season, no picture on any card.
        val few = EpisodeRow.build((1..6).map { ep(it, pic = it == 1) })
        assertEquals(EpisodeRow.Style.NUMBERS, few.style)
        assertTrue(few.cards.all { it.picture == null })
    }

    @Test fun plainNamesBecomeEpisodeN() {
        assertNull(EpisodeRow.realName("Episode 5"))
        assertNull(EpisodeRow.realName("S01.E05"))
        assertNull(EpisodeRow.realName("E05"))
        assertNull(EpisodeRow.realName("الحلقة 5"))
        assertNull(EpisodeRow.realName("7"))
        assertEquals("The ferry", EpisodeRow.realName("The ferry"))
        assertEquals("The ferry", EpisodeRow.build(listOf(ep(1, name = "The ferry"))).cards[0].title)
        assertEquals("Episode 2", EpisodeRow.build(listOf(ep(2, name = "E02"))).cards[0].title)
    }

    @Test fun newEpisodesAreMarked() {
        val row = EpisodeRow.build((1..6).map { ep(it, watched = it <= 3, new = it == 6) })
        assertEquals(EpisodeRow.Mark.UP_NEXT, row.cards[3].mark)
        assertEquals(EpisodeRow.Mark.NEW, row.cards[5].mark)
    }

    private fun s(n: Int, year: Int = 2020 + n) = EpisodeRow.SeasonIn(n, 10, year, false, false)

    @Test fun oneSeasonIsALabel() {
        val r = EpisodeRow.seasons(listOf(s(1)), 1, 6)
        assertEquals("Season 1 · 10 episodes", (r as EpisodeRow.Seasons.Label).text)
    }

    @Test fun fewSeasonsAreTabsWithoutYears() {
        val r = EpisodeRow.seasons(listOf(s(1), s(2), s(3)), 3, 6) as EpisodeRow.Seasons.Tabs
        assertEquals(listOf("Season 1", "Season 2", "Season 3"), r.tabs.map { it.second })
        assertNull(r.more)
    }

    // The season's year sits beside the count, never on the tabs (owner, 21 Nov).
    @Test fun theYearIsSaidBesideTheCount() {
        assertEquals("2011  \u00b7  Episodes 1 \u2013 5 of 10", EpisodeRow.counterLine(2011, "Episodes 1 \u2013 5 of 10"))
        assertEquals("Episodes 1 \u2013 5 of 10", EpisodeRow.counterLine(0, "Episodes 1 \u2013 5 of 10"))
        assertEquals("2011", EpisodeRow.counterLine(2011, ""))
    }

    @Test fun manySeasonsShowWholeTabsAndAllN() {
        val all = (1..12).map { s(it) }
        val first = EpisodeRow.seasons(all, 1, 6) as EpisodeRow.Seasons.Tabs
        assertEquals(listOf(1, 2, 3, 4, 5), first.tabs.map { it.first })
        assertEquals("All 12 seasons", first.more)
        // The season you are in is always among the tabs.
        val seventh = EpisodeRow.seasons(all, 7, 6) as EpisodeRow.Seasons.Tabs
        assertTrue(7 in seventh.tabs.map { it.first })
        assertEquals(5, seventh.tabs.size)
        val last = EpisodeRow.seasons(all, 12, 6) as EpisodeRow.Seasons.Tabs
        assertEquals(listOf(8, 9, 10, 11, 12), last.tabs.map { it.first })
    }
}
