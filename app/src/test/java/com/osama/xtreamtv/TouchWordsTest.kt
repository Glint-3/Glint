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
}
