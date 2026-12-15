package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Test

class TouchUiTest {
    private val tops = listOf(0, 300, 600, 900)

    @Test fun thePageRestsOnTheNearestRow() {
        assertEquals(300, TouchUi.nearest(tops, 260, 1000))
        assertEquals(300, TouchUi.nearest(tops, 430, 1000))
        assertEquals(600, TouchUi.nearest(tops, 470, 1000))
        assertEquals(0, TouchUi.nearest(tops, 90, 1000))
    }

    @Test fun thePagesEndIsAPlaceToRest() {
        assertEquals(1000, TouchUi.nearest(tops, 1000, 1000))
        assertEquals(1000, TouchUi.nearest(tops, 980, 1000))
        // A row that cannot reach the top rests at the end.
        assertEquals(700, TouchUi.nearest(tops, 690, 700))
    }

    @Test fun aPageWithNoRowsStaysWhereItIs() {
        assertEquals(0, TouchUi.nearest(emptyList(), 0, 0))
    }

    @Test fun aRowDissolvesAsItLeaves() {
        assertEquals(1f, TouchUi.gone(-40, 200), 0.001f)
        assertEquals(1f, TouchUi.gone(0, 200), 0.001f)
        assertEquals(0.5f, TouchUi.gone(35, 200), 0.001f)
        assertEquals(0f, TouchUi.gone(70, 200), 0.001f)
        assertEquals(0f, TouchUi.gone(190, 200), 0.001f)
    }
}
