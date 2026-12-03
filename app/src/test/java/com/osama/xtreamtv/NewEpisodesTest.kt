package com.osama.xtreamtv

import org.junit.Assert.*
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
}
