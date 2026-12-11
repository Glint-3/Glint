package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A subtitle track that names no language: what its name says, and what its letters say. */
class CopyTracksTest {
    @Test fun arabicWordsAreArabic() = assertEquals("Arabic", CopyTracks.languageByLetters("حتى أنهم قتلوا الأولاد"))
    @Test fun latinWordsAreClearlyNotArabic() = assertEquals("", CopyTracks.languageByLetters("They even killed the children"))
    @Test fun aNameInsideArabicIsStillArabic() = assertEquals("Arabic", CopyTracks.languageByLetters("قال Jon إنه سيذهب إلى الجدار"))
    @Test fun tooShortSaysNothing() = assertNull(CopyTracks.languageByLetters("لا"))
    @Test fun signsAndNumbersSayNothing() = assertNull(CopyTracks.languageByLetters("... 12:04 ♪"))

    @Test fun persianIsNotCalledArabic() = assertEquals("", CopyTracks.languageByLetters("من به خانه می‌روم چون گرسنه هستم پدر"))
    @Test fun otherAlphabetsToldForSure() {
        assertEquals("Hebrew", CopyTracks.languageByLetters("שלום לכולם מה שלומכם"))
        assertEquals("Greek", CopyTracks.languageByLetters("Καλημέρα σε όλους"))
        assertEquals("Korean", CopyTracks.languageByLetters("안녕하세요 여러분"))
        assertEquals("Japanese", CopyTracks.languageByLetters("こんにちは、皆さん"))
    }
    @Test fun cyrillicNamesNoLanguage() = assertEquals("", CopyTracks.languageByLetters("Привет всем как дела"))

    @Test fun namesWrittenByHand() {
        assertEquals("Arabic", CopyTracks.languageInLabel("Arabic"))
        assertEquals("Arabic", CopyTracks.languageInLabel("عربي"))
        assertEquals("Arabic", CopyTracks.languageInLabel("ARA [SRT]"))
        assertEquals("English", CopyTracks.languageInLabel("English (SDH)"))
        assertEquals("French", CopyTracks.languageInLabel("Français"))
        assertNull(CopyTracks.languageInLabel("Track 3"))
        assertNull(CopyTracks.languageInLabel(null))
        assertNull(CopyTracks.languageInLabel("Forced"))
    }
}
