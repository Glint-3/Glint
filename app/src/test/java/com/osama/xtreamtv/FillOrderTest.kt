package com.osama.xtreamtv

import org.junit.Assert.*
import org.junit.Test

class FillOrderTest {
    @Test fun groupsComeInOrder() {
        val screen = FillOrder.rank(true, true, true, 0)
        val home = FillOrder.rank(false, true, true, 99_999_999_999L)
        val opened = FillOrder.rank(false, false, true, 99_999_999_999L)
        val rest = FillOrder.rank(false, false, false, 99_999_999_999L)
        assertEquals(listOf(screen, home, opened, rest), listOf(rest, opened, home, screen).sorted())
    }

    @Test fun newestFirstInsideAGroup() = assertTrue(FillOrder.rank(false, false, false, 2_000) < FillOrder.rank(false, false, false, 1_000))

    @Test fun strangeDatesStayInTheirGroup() {
        assertTrue(FillOrder.rank(false, true, false, -5) < FillOrder.rank(false, false, true, Long.MAX_VALUE))
        assertTrue(FillOrder.rank(false, true, false, Long.MAX_VALUE) >= FillOrder.rank(false, true, false, 99_999_999_999L))
    }
}
