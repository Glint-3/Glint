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

    @Test fun anOlderAnswerOnlyFillsGaps() {
        val best = ScoreKeep.Best()
        best.note(film, "8.7", null)
        best.fill(film, "8.1", 73)
        assertEquals("8.7" to 73, best.complete(film, null, null))
    }

    @Test fun readWhileBeingNoted() {
        val best = ScoreKeep.Best()
        val failed = java.util.concurrent.atomic.AtomicReference<Throwable?>()
        val noters = (0..2).map { t ->
            Thread { runCatching { for (i in 0 until 20_000) { if (t == 0) best.note("r${i % 500}", "8.$t", null) else best.fill("r${i % 500}", null, 70) } }.onFailure { failed.set(it) } }
        }
        val reader = Thread { runCatching { repeat(200) { for (i in 0 until 500) best.complete("r$i", null, null) } }.onFailure { failed.set(it) } }
        (noters + reader).onEach { it.start() }.forEach { it.join() }
        assertEquals(null, failed.get())
        // Nothing noted is lost, whichever thread came first.
        for (i in 0 until 500) assertEquals("8.0" to 70, best.complete("r$i", null, null))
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
