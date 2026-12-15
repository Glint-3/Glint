package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerTouchTest {
    @Test fun aDoubleTapKnowsItsThird() {
        assertEquals(-1, PlayerTouch.third(0.10f))
        assertEquals(0, PlayerTouch.third(0.50f))
        assertEquals(1, PlayerTouch.third(0.90f))
        assertEquals(0, PlayerTouch.third(0.34f))
        assertEquals(0, PlayerTouch.third(0.66f))
    }

    @Test fun onlyTheEdgesAreBrightnessAndVolume() {
        assertEquals(-1, PlayerTouch.edge(0.05f))
        assertEquals(1, PlayerTouch.edge(0.95f))
        assertEquals(0, PlayerTouch.edge(0.30f))
        assertEquals(0, PlayerTouch.edge(0.70f))
    }

    @Test fun aLevelFollowsTheFingerAndStopsAtItsEnds() {
        assertEquals(0.5f, PlayerTouch.level(0.5f, 0f), 0.001f)
        assertEquals(0.74f, PlayerTouch.level(0.5f, 0.2f), 0.001f)
        assertEquals(0.26f, PlayerTouch.level(0.5f, -0.2f), 0.001f)
        assertEquals(1f, PlayerTouch.level(0.9f, 0.5f), 0.001f)
        assertEquals(0f, PlayerTouch.level(0.1f, -0.5f), 0.001f)
    }
}
