package com.osama.xtreamtv

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Each test is a case met in the playlists, or one the owner raised (22 Nov). */
class MatchFitTest {
    private fun seasons(vararg episodes: Int) = episodes.withIndex().associate { (i, n) -> (i + 1) to n }
    private val thrones = seasons(10, 10, 10, 10, 10, 10, 7, 6)
    private val reunion = seasons(2)

    // The fault itself: eight seasons matched to a two-episode talk special.
    @Test fun eightSeasonsAreNotATwoEpisodeSpecial() {
        assertTrue(MatchFit.wrong(seasons(10, 10, 10, 10, 10, 10, 10, 10), reunion, "Talk"))
        assertTrue(MatchFit.wrong(seasons(10, 10, 10, 10, 10, 10, 10, 10), reunion, null))
        assertFalse(MatchFit.fits(seasons(10, 10, 10, 10, 10, 10, 10, 10), reunion))
    }

    // The right title fits, with exactly what it has.
    @Test fun theRealSeriesFits() {
        assertFalse(MatchFit.wrong(thrones, thrones, "Sci-Fi & Fantasy, Drama"))
        assertTrue(MatchFit.fits(thrones, thrones))
    }

    // The owner's point: a provider that misses episodes or seasons is still the right title.
    @Test fun fewerEpisodesOrSeasonsNeverCount() {
        assertFalse(MatchFit.wrong(seasons(10, 8, 3), thrones, "Drama"))
        assertTrue(MatchFit.fits(seasons(10, 8, 3), thrones))
        assertFalse(MatchFit.wrong(seasons(4), thrones, "Drama"))
    }

    // A provider with doubles: 95 episodes of a 73-episode show (seen on the second playlist).
    @Test fun aFewDoublesAreAllowed() {
        val doubled = seasons(14, 13, 13, 13, 12, 12, 10, 8)
        assertFalse(MatchFit.wrong(doubled, thrones, "Drama"))
        assertTrue(MatchFit.fits(doubled, thrones))
    }

    // A provider that numbers a whole show as one season.
    @Test fun aWholeShowInOneSeasonIsNotWrong() {
        assertFalse(MatchFit.wrong(seasons(73), thrones, "Drama"))
        assertTrue(MatchFit.fits(seasons(73), thrones))
    }

    // One more season than the title lists (a new season not in the title's list yet): not wrong.
    @Test fun oneSeasonMoreIsNotWrong() {
        assertFalse(MatchFit.wrong(seasons(10, 10, 10), seasons(10, 10), "Drama"))
    }

    // One sign alone is not enough for a scripted title; with a talk title it is.
    @Test fun oneSignNeedsTheKindToAgree() {
        val ours = seasons(8, 8, 8)
        val theirs = seasons(20)
        assertTrue(MatchFit.moreSeasons(ours, theirs))
        assertFalse(MatchFit.moreEpisodes(ours, theirs))
        assertFalse(MatchFit.wrong(ours, theirs, "Drama"))
        assertTrue(MatchFit.wrong(ours, theirs, "Talk"))
    }

    // Nothing known of one side: nothing to judge by.
    @Test fun nothingKnownIsNotWrong() {
        assertFalse(MatchFit.wrong(emptyMap(), reunion, "Talk"))
        assertFalse(MatchFit.wrong(thrones, emptyMap(), "Talk"))
        assertFalse(MatchFit.fits(thrones, emptyMap()))
    }

    @Test fun kinds() {
        assertTrue(MatchFit.unscripted("Talk"))
        assertTrue(MatchFit.unscripted("Reality, Talk"))
        assertFalse(MatchFit.unscripted("Drama, Talk"))
        assertFalse(MatchFit.unscripted(null))
        assertFalse(MatchFit.unscripted(""))
    }
}
