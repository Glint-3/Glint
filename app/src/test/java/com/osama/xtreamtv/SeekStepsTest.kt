package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Test

class SeekStepsTest {
    @Test fun aPressIsAlwaysTenSeconds() {
        assertEquals(10, SeekSteps.step(0))
        assertEquals(10, SeekSteps.step(-1))
    }

    @Test fun holdingDoublesUpToFiveMinutes() {
        assertEquals(listOf(20, 40, 80, 160, 300, 300), (1..6).map { SeekSteps.step(it) })
        assertEquals(300, SeekSteps.step(40))
    }
}
