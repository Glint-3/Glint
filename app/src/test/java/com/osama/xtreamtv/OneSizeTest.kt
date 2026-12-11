package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Test

/** Glint has one size on every TV (owner, 3 Dec 2026). */
class OneSizeTest {
    @Test fun everyScreenShowsTheSameLayout() {
        assertEquals(1f, Look.FONT_SCALE, 0f)
        for (pixels in listOf(1280, 1920, 3840)) {
            val across = pixels * 160 / Look.densityFor(pixels)
            assertEquals("$pixels px", Look.WIDTH_DP, across, 12)
        }
    }
    private fun assertEquals(what: String, want: Int, got: Int, near: Int) =
        org.junit.Assert.assertTrue("$what: $got", kotlin.math.abs(want - got) <= near)
}
