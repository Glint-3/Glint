package com.osama.xtreamtv

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SeekModeTest {
    @Test fun oneSlowJumpIsNotEnough() {
        val m = SeekMode()
        m.jumped(4_000); m.jumped(300); m.jumped(300)
        assertFalse(m.fast)
    }

    @Test fun twoSlowOfThreeTurnsFastOn() {
        val m = SeekMode()
        m.jumped(4_000); m.jumped(500)
        assertTrue(m.jumped(3_200))
        assertTrue(m.fast)
    }

    @Test fun threeQuickInARowGoBackToExact() {
        val m = SeekMode()
        m.jumped(4_000); m.jumped(4_000)
        assertTrue(m.fast)
        m.jumped(400); m.jumped(400)
        assertTrue(m.fast)
        assertTrue(m.jumped(400))
        assertFalse(m.fast)
    }

    @Test fun resetStartsExact() {
        val m = SeekMode()
        m.jumped(5_000); m.jumped(5_000)
        m.reset()
        assertFalse(m.fast)
    }
}
