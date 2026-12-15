package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Test

/** The guide under a finger: a drag moves whole half hours and whole rows. */
class GuideTouchTest {
    @Test
    fun aDragMovesWholeSteps() {
        assertEquals(0, GuideGridView.steps(40f, 100f))
        assertEquals(1, GuideGridView.steps(100f, 100f))
        assertEquals(2, GuideGridView.steps(250f, 100f))
        assertEquals(-1, GuideGridView.steps(-130f, 100f))
        assertEquals(0, GuideGridView.steps(-99f, 100f))
        assertEquals(0, GuideGridView.steps(500f, 0f))
    }
}
