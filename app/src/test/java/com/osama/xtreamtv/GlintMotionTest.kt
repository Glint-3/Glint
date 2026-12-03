package com.osama.xtreamtv

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every motion's time is in GlintMotion (pp12): a number written on a screen is found here. */
class GlintMotionTest {
    @Test fun noTimingIsWrittenOutsideTheKit() {
        val dir = listOf("src/main/java/com/osama/xtreamtv", "app/src/main/java/com/osama/xtreamtv").map(::File).first { it.isDirectory }
        val old = setOf("DetailsActivity.kt", "BrowseActivity.kt")   // 2.x pages, removed at the clean-up
        val literal = Regex("(setDuration|setStartDelay)[(][1-9]")
        val files = dir.listFiles { f -> f.name.endsWith(".kt") && f.name !in old }.orEmpty()
        assertTrue(files.size > 50)
        val found = files.flatMap { f -> f.readLines().mapIndexedNotNull { i, l -> if (literal.containsMatchIn(l)) "${f.name}:${i + 1}" else null } }
        assertEquals(emptyList<String>(), found)
    }
}
