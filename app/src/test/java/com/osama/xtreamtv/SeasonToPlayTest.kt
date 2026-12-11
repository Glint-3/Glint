package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Test

/** The main button after a season is watched to its end (3 Dec). */
class SeasonToPlayTest {
    private fun at(at: Int, vararg done: Int) = EpisodeRow.seasonToPlay(at, listOf(0, 1, 2, 3)) { it in done }

    @Test
    fun goesOn() {
        assertEquals(1, at(1))
        assertEquals(2, at(1, 1))
        assertEquals(3, at(1, 1, 2))
        assertEquals(1, at(1, 1, 2, 3))
        assertEquals(1, at(0, 0))
    }
}
