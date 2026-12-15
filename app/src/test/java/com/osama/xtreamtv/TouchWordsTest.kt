package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Test

class TouchWordsTest {
    private fun t(s: String) = TouchWords.say(s, "tablet")

    @Test fun thisTvIsThisTablet() {
        assertEquals("Auto picks Full on this tablet", t("Auto picks Full on this TV"))
        assertEquals("Same Wi-Fi as this tablet; nothing goes through the internet.", t("Same Wi-Fi as this TV; nothing goes through the internet."))
        assertEquals("No internet on this phone.", TouchWords.say("No internet on this TV.", "phone"))
    }

    @Test fun namesStay() {
        assertEquals("Live TV", t("Live TV"))
        assertEquals("TV guide", t("TV guide"))
        assertEquals("Open the TV guide", t("Open the TV guide"))
        assertEquals("On TV now", t("On TV now"))
        assertEquals("The TV Set", t("The TV Set"))
        assertEquals("Send them to another TV", t("Send them to another TV"))
    }

    @Test fun okIsAFinger() {
        assertEquals("Press and hold any film or series to keep it here.", t("Hold OK on any film or series to keep it here."))
        assertEquals("Press and hold pins a category", t("Hold OK pins a category"))
        assertEquals("Tap to tick or untick.", t("Press OK to tick or untick."))
        assertEquals("OK", t("OK"))
    }

    @Test fun theRemoteIsTheScreen() {
        assertEquals("or tap the letters", t("or pick the letters with the remote"))
        assertEquals("paused while you use the screen", t("paused while you use the remote"))
    }

    @Test
    fun okBecomesATap() {
        assertEquals("Tap to continue", TouchWords.say("OK to continue", "tablet"))
        assertEquals("Removed · Tap to undo", TouchWords.say("Removed · OK to undo", "tablet"))
        assertEquals("No guide for this channel  ·  Tap to watch", TouchWords.say("No guide for this channel  ·  OK to watch", "tablet"))
        assertEquals("Go back to cancel", TouchWords.say("Press Back to cancel", "tablet"))
        assertEquals("Tap a letter to type it", TouchWords.say("Remote: arrows pick a letter, OK types it, Back deletes", "tablet"))
    }

    @Test
    fun changesInPlaceGiveTheSameWords() {
        for (text in listOf("LIVE  ·  Today 19:00 – 20:00  ·  OK to watch", "Hold OK on this TV, then press OK", "Live TV", "Press Back to cancel")) {
            val b = StringBuilder(text)
            for ((from, to, words) in TouchWords.changes(text, "tablet")) b.replace(from, to, words)
            assertEquals(TouchWords.say(text, "tablet"), b.toString())
        }
    }

    @Test
    fun aStoryKeepsItsOwnWords() {
        for (text in listOf("She joins the TV series as a detective.", "A family gathers around the TV set.", "He asks if it is OK to leave.", "The TV show that changed everything")) {
            assertEquals(text, TouchWords.say(text, "tablet"))
            assertEquals(0, TouchWords.changes(text, "tablet").size)
        }
        assertEquals(false, TouchWords.mayApply("TV ".repeat(100)))
    }
}
