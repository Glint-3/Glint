package com.osama.xtreamtv

import org.junit.Assert.*
import org.junit.Test

/** The approved B items (3 Dec): the parts that are plain logic. */
class BItemsTest {
    @Test fun wordsStep() {
        assertEquals("In step", WordsStep.words(0))
        assertEquals("0.5 s later", WordsStep.words(500))
        assertEquals("1.25 s earlier", WordsStep.words(-1250))
        assertEquals("10 s later", WordsStep.words(10_000))
        assertEquals(250, WordsStep.next(0, 1))
        assertEquals(-250, WordsStep.next(0, -1))
        assertEquals(WordsStep.MAX_MS, WordsStep.next(WordsStep.MAX_MS, 1))
    }

    @Test fun arabicLines() {
        assertTrue(ArabicLines.mostly("\u0642\u0635\u0629 \u0631\u062C\u0644 HBO"))
        assertFalse(ArabicLines.mostly("The story of \u0631\u062C\u0644"))
        assertFalse(ArabicLines.mostly("2024"))
        assertFalse(ArabicLines.mostly(null))
        assertEquals(1.15f, ArabicLines.spacing("Story", 1.15f), 0f)
        assertEquals(1.15f * ArabicLines.ROOM, ArabicLines.spacing("\u0642\u0635\u0629", 1.15f), 0.001f)
        assertEquals("never tighter than one line", ArabicLines.ROOM, ArabicLines.spacing("\u0642\u0635\u0629", 0.95f), 0.001f)
    }

    @Test fun namesWhole() {
        val sizes = floatArrayOf(17f, 15f, 13f)
        assertEquals(17f, NameFit.size(sizes, 50) { 40 }, 0f)
        assertEquals(15f, NameFit.size(sizes, 50) { if (it > 15f) 60 else 45 }, 0f)
        assertEquals("the card grows", 13f, NameFit.size(sizes, 50) { 80 }, 0f)
        assertTrue(NameFit.bigSize("Action") > NameFit.bigSize("A category with a very long name in it"))
    }

    @Test fun watchedMarksGoBack() {
        val set = setOf("a", "x")
        val before = WatchedMarks.before(set, listOf("a", "b"))
        val marked = WatchedMarks.mark(set, listOf("a", "b"), true)
        assertEquals(setOf("a", "b", "x"), marked)
        assertEquals("a mark made meanwhile stays", setOf("a", "x", "z"), WatchedMarks.back(marked + "z", before))
        assertEquals(setOf("x"), WatchedMarks.mark(set, listOf("a", "b"), false))
        assertEquals(set, WatchedMarks.back(setOf("x"), before))
        assertTrue(WatchedMarks.isPlace("pos_movie_1"))
        assertFalse(WatchedMarks.isPlace("favorites_MOVIE"))
    }

    @Test fun holdMessages() {
        assertEquals("Added to My list", FavouriteHold.words(ContentType.MOVIE, true))
        assertEquals("Removed from favourite channels", FavouriteHold.words(ContentType.LIVE, false))
    }

    @Test fun nightHours() {
        assertNull(NightComfort.night(-1, 10, 23))
        assertEquals(10L, NightComfort.night(22, 10, 23))
        assertEquals("after midnight it is still that night", 10L, NightComfort.night(22, 11, 2))
        assertNull(NightComfort.night(22, 11, 6))
        assertNull(NightComfort.night(22, 10, 21))
    }

    @Test fun nightByHandAndByItself() {
        val off = NightComfort.State(NightComfort.OFF, NightComfort.BOTH, 22, NightComfort.NONE)
        assertEquals(NightComfort.OFF, NightComfort.active(off, 10, 20))
        assertEquals(NightComfort.BOTH, NightComfort.active(off, 10, 22))
        val offTonight = NightComfort.pick(off, NightComfort.OFF, 10, 23)
        assertEquals(NightComfort.OFF, NightComfort.active(offTonight, 11, 1))
        assertEquals("on again the next night", NightComfort.BOTH, NightComfort.active(offTonight, 11, 22))
        val warm = NightComfort.pick(off, NightComfort.WARM, 10, 23)
        assertEquals(NightComfort.WARM, NightComfort.active(warm, 11, 1))
        assertEquals("ends in the morning", NightComfort.OFF, NightComfort.active(warm, 11, 7))
        val early = NightComfort.pick(off, NightComfort.DIM, 10, 20)
        assertEquals(NightComfort.DIM, NightComfort.active(early, 10, 21))
        assertEquals(NightComfort.OFF, NightComfort.active(NightComfort.State(0, 3, -1, NightComfort.NONE), 10, 23))
    }

    @Test fun nightSheets() {
        for (s in 0..2) { assertEquals(0, NightComfort.warm(NightComfort.OFF, s)); assertEquals(0, NightComfort.dim(NightComfort.WARM, s)) }
        assertTrue((NightComfort.dim(NightComfort.DIM, 2) ushr 24) > (NightComfort.dim(NightComfort.DIM, 0) ushr 24))
        assertTrue(NightComfort.warm(NightComfort.BOTH, 1) != 0 && NightComfort.dim(NightComfort.BOTH, 1) != 0)
    }

    @Test fun problemInTwoParts() {
        assertEquals("No internet on this TV", Problem.state(java.io.IOException("x"), false).first)
        assertEquals("The provider isn't answering", Problem.state(java.io.IOException("Failed to connect to a.b"), true).first)
        assertFalse(Problem.state(RuntimeException("a.b:80"), true).second.contains("a.b"))
    }
}
