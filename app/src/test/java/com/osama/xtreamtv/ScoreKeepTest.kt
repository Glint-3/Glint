package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Test

/** Scores are never lost to a thinner answer, and every copy of a film shows the same ones (24 Nov). */
class ScoreKeepTest {
    private val film = "tmdb/movie/157336"

    @Test fun answerWithoutCriticsKeepsTheKnownOne() {
        assertEquals("8.7" to 73, ScoreKeep.keep(film, "8.6", 73, film, "8.7", null))
    }

    @Test fun answerWithBothReplacesBoth() {
        assertEquals("8.7" to 75, ScoreKeep.keep(film, "8.6", 73, film, "8.7", 75))
    }

    @Test fun anotherWorkKeepsNothing() {
        // A corrected match (another film) starts clean: the old film's scores must not follow it.
        assertEquals("7.1" to null, ScoreKeep.keep(film, "8.6", 73, "tmdb/movie/1", "7.1", null))
    }

    @Test fun noOldAnswer() {
        assertEquals("8.7" to null, ScoreKeep.keep(null, null, null, film, "8.7", null))
    }

    @Test fun copiesShareWhatAnyOfThemKnows() {
        val best = ScoreKeep.Best()
        best.note(film, "8.7", 73)   // one version's answer
        best.note(film, "8.7", null) // another version asked when MDBList left the critics out
        assertEquals("8.7" to 73, best.complete(film, "8.7", null))
        assertEquals("8.7" to 73, best.complete(film, null, null))
    }

    @Test fun aLaterScoreWins() {
        val best = ScoreKeep.Best()
        best.note(film, "8.6", 72)
        best.note(film, "8.7", 73)
        assertEquals("8.7" to 73, best.complete(film, null, null))
    }

    @Test fun aCompleteCopyIsLeftAsItIs() {
        val best = ScoreKeep.Best()
        best.note(film, "8.7", 73)
        assertEquals("8.5" to 70, best.complete(film, "8.5", 70))
    }

    @Test fun noReferenceNoSharing() {
        val best = ScoreKeep.Best()
        best.note(null, "8.7", 73)
        assertEquals(null to null, best.complete(null, null, null))
    }
}
