package com.osama.xtreamtv

import com.osama.xtreamtv.PictureCheck.Check
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PictureCheckTest {
    private val tv = PictureCheck.Facts(3840, 2160, 60, true, false, false, true, true, true, false, 6)

    @Test fun everyAnswerSaysSomething() {
        for (c in Check.entries) for (i in c.answers.indices) {
            val v = PictureCheck.verdict(c, i)
            assertTrue(v.head.isNotBlank() && v.text.isNotBlank())
            // Bold marks come in pairs.
            assertEquals(0, v.text.split("**").size.minus(1) % 2)
        }
    }

    @Test fun theFirstAnswerIsTheGoodOne() {
        for (c in Check.entries.filter { !it.settingOnly }) assertTrue(c.name, PictureCheck.verdict(c, 0).good)
        for (c in Check.entries.filter { !it.settingOnly && it != Check.SOUND }) assertFalse(c.name, PictureCheck.verdict(c, c.answers.size - 1).good)
    }

    @Test fun theApprovedWordsOfBlackLevel() {
        val v = PictureCheck.verdict(Check.BLACK, 2)
        assertEquals("Dark parts are a little lost", v.head)
        val (plain, bold) = PictureCheck.bold(v.text)
        assertEquals(listOf("Brightness", "Black level"), bold.map { plain.substring(it) })
    }

    @Test fun stepsOfTheQuickCheck() {
        assertEquals(4, PictureCheck.QUICK.size)
        assertEquals(Check.BLACK, PictureCheck.after(Check.MODE, true))
        assertEquals(Check.MODE, PictureCheck.before(Check.BLACK, true))
        assertNull(PictureCheck.before(Check.MODE, true))
        assertNull(PictureCheck.after(Check.FIT, true))
        assertNull(PictureCheck.after(Check.MODE, false))
        assertNull(PictureCheck.before(Check.BLACK, false))
    }

    @Test fun aLateBeepMovesTheSoundEarlier() {
        assertEquals(-50, SoundStep.next(0, PictureCheck.soundMove(1)))
        assertEquals(50, SoundStep.next(0, PictureCheck.soundMove(2)))
        assertEquals(0, PictureCheck.soundMove(0))
    }

    @Test fun doneDays() {
        assertNull(PictureCheck.doneWords(0, 20_000))
        assertEquals("Done today", PictureCheck.doneWords(20_000, 20_000))
        assertEquals("Done yesterday", PictureCheck.doneWords(19_999, 20_000))
        assertEquals("Done 5 days ago", PictureCheck.doneWords(19_995, 20_000))
    }

    @Test fun factsAreReadNeverGuessed() {
        assertEquals("4K · HDR10 · 60 pictures a second", PictureCheck.screenWords(tv))
        assertEquals("Dolby sound 5.1", PictureCheck.soundWords(tv))
        assertEquals("Best copy to pick: 4K. An HDR copy plays in HDR by itself.", PictureCheck.bestWords(tv))
        // A 4K screen whose chip does not play 4K; HDR not reported.
        val weak = tv.copy(hdr10 = null, hlg = false, decodes4k = false, dolby = false, channels = 2)
        assertEquals("4K · 60 pictures a second", PictureCheck.screenWords(weak))
        assertEquals("Stereo sound", PictureCheck.soundWords(weak))
        assertEquals("Best copy to pick: Full HD.", PictureCheck.bestWords(weak))
        assertEquals("", PictureCheck.bestWords(tv.copy(width = 0)))
    }
}

class CountedTest {
    @Test fun oneAndMany() {
        assertEquals("1 movie", TextRules.counted(1, "movie"))
        assertEquals("0 channels", TextRules.counted(0, "channel"))
        assertEquals("1,204 movies", TextRules.counted(1204, "movie"))
    }
}
