package com.osama.xtreamtv

import com.osama.xtreamtv.CopyChoice.Copy
import com.osama.xtreamtv.CopyChoice.Picked
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** One copy's failure must not break the page (copies plan, step 1, 22 Nov). */
class CopyHealthTest {
    @Before fun clean() = CopyHealth.clear()

    @Test fun aFailedCopyRestsThenIsTriedAgain() {
        CopyHealth.markFailed("p:SERIES:1", now = 1_000)
        assertTrue(CopyHealth.isFailed("p:SERIES:1", now = 1_000 + CopyHealth.REST_MS - 1))
        assertFalse(CopyHealth.isFailed("p:SERIES:1", now = 1_000 + CopyHealth.REST_MS))
        assertFalse(CopyHealth.isFailed("p:SERIES:2", now = 1_000))
    }

    @Test fun aCopyThatAnswersIsCleanAtOnce() {
        CopyHealth.markFailed("p:SERIES:1", now = 1_000)
        CopyHealth.markOk("p:SERIES:1")
        assertFalse(CopyHealth.isFailed("p:SERIES:1", now = 1_001))
    }

    // The same copy on another playlist is another copy.
    @Test fun failuresAreKeptPerPlaylist() {
        CopyHealth.markFailed("p1:SERIES:7", now = 1_000)
        assertFalse(CopyHealth.isFailed("p2:SERIES:7", now = 1_001))
    }

    @Test fun theFallbackIsAnotherCopyThatHasNotFailed() {
        assertEquals("2", CopyHealth.fallback("1", "2") { false })
        assertNull(CopyHealth.fallback("1", "1") { false })
        assertNull(CopyHealth.fallback("1", "2") { it == "2" })
        assertNull(CopyHealth.fallback("1", null) { false })
    }

    // The case itself: the English-only copy does not answer; the copy with French and English does.
    @Test fun englishComesFromTheCopyThatAnswers() {
        fun copies(firstFailed: Boolean) = listOf(
            Copy("1", fileSounds = listOf("English"), failed = firstFailed),
            Copy("2", fileSounds = listOf("French", "English")),
            Copy("3", fileSounds = listOf("French")),
        )
        // Before it is known to fail, the rules may pick either English copy.
        assertTrue(CopyChoice.panel(copies(false), "English", Picked(sound = "English")).play.id in setOf("1", "2"))
        // Once it has failed: English is still offered, from the copy that answers.
        val p = CopyChoice.panel(copies(true), "English", Picked(sound = "English"))
        assertEquals("2", p.play.id)
        assertTrue(p.sound.any { it.value == "English" })
        assertTrue(p.sound.any { it.value == "French" })
    }

    // Every copy failed: the page still has a copy to try (and says so); nothing loops.
    @Test fun whenEveryCopyFailedThereIsNoFallback() {
        val all = listOf(Copy("1", fileSounds = listOf("English"), failed = true), Copy("2", fileSounds = listOf("English"), failed = true))
        val pick = CopyChoice.panel(all, "English").play.id
        assertNull(CopyHealth.fallback("1", pick) { true })
    }

    // Step 5: the copy about to play is read first, two files in all on one visit.
    @Test fun theCopyAboutToPlayIsReadFirst() {
        assertEquals(listOf("c", "a"), CopyTracks.readOrder(listOf("a", "b", "c", "d"), play = "c"))
        assertEquals(listOf("a", "b"), CopyTracks.readOrder(listOf("a", "b", "c"), play = "z"))
        assertEquals(listOf("a"), CopyTracks.readOrder(listOf("a"), play = null))
        assertEquals(emptyList<String>(), CopyTracks.readOrder(emptyList(), play = "a"))
    }

    // Step 7: a picture this TV cannot play is never picked while another copy will do.
    @Test fun aPictureTheTvCannotPlayComesLast() {
        val copies = listOf(Copy("4k", fileSounds = listOf("English"), fileHeight = 2160), Copy("hd", fileSounds = listOf("English"), fileHeight = 1080))
        assertEquals("4k", CopyChoice.panel(copies, "English").play.id)
        assertEquals("hd", CopyChoice.panel(copies, "English", canPlay = { it < 2000 }).play.id)
        // The only copy is still played.
        assertEquals("4k", CopyChoice.panel(listOf(copies[0]), "English", canPlay = { it < 2000 }).play.id)
    }
}
