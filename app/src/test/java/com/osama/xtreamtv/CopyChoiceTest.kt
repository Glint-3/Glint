package com.osama.xtreamtv

import com.osama.xtreamtv.CopyChoice.Copy
import com.osama.xtreamtv.CopyChoice.Picked
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The situations a viewer can meet, from the catalogue of both playlists (22 Nov): each test is one
 * of them, built like a real title that has it.
 */
class CopyChoiceTest {
    private fun values(lines: List<CopyChoice.Line>) = lines.map { it.value }

    // 1. One copy, plain: nothing to choose.
    @Test fun oneCopyHasNoPill() {
        val p = CopyChoice.panel(listOf(Copy("a")), "Turkish")
        assertNull(p.pill)
        assertEquals("a", p.play.id)
    }

    // 2. One copy that is a dub: still nothing to choose, and it is not called the original.
    @Test fun oneDubbedCopyIsNotTheOriginal() {
        val p = CopyChoice.panel(listOf(Copy("a", hintSounds = listOf("Arabic"))), "Turkish")
        assertNull(p.pill)
        assertEquals(listOf("Arabic"), values(p.sound))
        assertEquals("Arabic", p.sound[0].label)
    }

    // 3. Copies that differ in quality only, by name: the best plays, the other is its spare, no quality list from names alone.
    @Test fun qualityByNameOnlyPicksTheBestSilently() {
        val p = CopyChoice.panel(listOf(Copy("sd", hintHeight = 720), Copy("hd", hintHeight = 1080)), "English")
        assertEquals("hd", p.play.id)
        assertEquals(listOf("sd"), p.spares.map { it.id })
        assertTrue(p.quality.isEmpty())
        // Since 23 Nov the two copies are shown as versions, named by their quality (rule 9).
        assertEquals("English", p.pill)
        assertEquals(listOf("1080p", "720p"), p.versions.map { it.badge })
    }

    // 3b. The same once both files are read: quality is offered.
    @Test fun twoRealQualitiesAreOffered() {
        val p = CopyChoice.panel(
            listOf(Copy("sd", fileSounds = listOf("English"), fileHeight = 720), Copy("hd", fileSounds = listOf("English"), fileHeight = 1080)), "English",
        )
        assertEquals(listOf("1080p", "720p"), values(p.quality))
        assertEquals("hd", p.play.id)
    }

    // 4. Language only (Halef: Turkish, and Turkish dubbed): the original first, both hints until read.
    @Test fun originalFirstAndHintsSaySo() {
        val p = CopyChoice.panel(listOf(Copy("dub", hintSounds = listOf("Arabic")), Copy("tr")), "Turkish")
        assertEquals(listOf("Turkish", "Arabic"), values(p.sound))
        assertEquals("Turkish (original)", p.sound[0].label)
        assertEquals("not checked yet", p.sound[1].note)
        assertFalse(p.sound[1].checked)
        assertEquals("tr", p.play.id)
        assertEquals("Turkish", p.pill)
    }

    // 5/6. Quality and language together (Moana): the dub only exists lower, and its line says so.
    @Test fun aSoundOnlyAtLowerQualitySaysSo() {
        val copies = listOf(
            Copy("en", fileSounds = listOf("English"), fileHeight = 1080),
            Copy("eg", fileSounds = listOf("Arabic (Egyptian)"), fileHeight = 720),
            Copy("ar", fileSounds = listOf("Arabic"), fileHeight = 1080),
        )
        val p = CopyChoice.panel(copies, "English")
        assertEquals(listOf("English", "Arabic", "Arabic (Egyptian)"), values(p.sound))
        assertEquals("720p", p.sound[2].note)
        assertNull(p.sound[1].note)
    }

    // 7. Look-alike copies (All Night Wrong): one line, the others are spares.
    @Test fun lookAlikesAreSpares() {
        val p = CopyChoice.panel(listOf(Copy("a"), Copy("b"), Copy("c")), "English")
        assertEquals(2, p.spares.size)
        // Since 23 Nov they can be told apart by the viewer: a copy with Arabic printed on its picture
        // looks like its twins to the app (owner, 22 Nov), so each is a numbered version.
        assertEquals(listOf("Version 1", "Version 2", "Version 3"), p.versions.map { it.label })
    }

    // 7b. A copy that failed is left for last; the spare plays.
    @Test fun aFailedCopyGivesWayToItsSpare() {
        val p = CopyChoice.panel(listOf(Copy("a", hintHeight = 1080, failed = true), Copy("b", hintHeight = 720)), "English")
        assertEquals("b", p.play.id)
    }

    // 9. "Multi" (From the Ashes): one file with several sounds, read from the file.
    @Test fun oneFileWithSeveralSounds() {
        val p = CopyChoice.panel(listOf(Copy("m", hintSounds = listOf("French"), fileSounds = listOf("Spanish", "French", "English"))), "Spanish")
        assertEquals(listOf("Spanish", "English", "French"), values(p.sound))
        assertTrue(p.sound.all { it.checked })
        assertEquals("Spanish", p.pill)
    }

    // 11. Marked subtitled (مترجم): Arabic subtitles on by default under a sound that is not Arabic.
    @Test fun arabicSubtitlesByDefaultUnderAForeignSound() {
        val p = CopyChoice.panel(listOf(Copy("a", fileSounds = listOf("English"), fileSubs = listOf("English", "Arabic", "French"))), "English")
        assertEquals("English  ·  Arabic subtitles", p.pill)
        assertEquals(listOf("Off", "Arabic", "English", "French"), values(p.subtitles))
    }

    // 11b. Not under Arabic sound.
    @Test fun noSubtitlesByDefaultUnderArabicSound() {
        val c = Copy("a", fileSounds = listOf("Arabic (Egyptian)"), fileSubs = listOf("Arabic"))
        assertEquals("Off", CopyChoice.subtitlesOf(c, "Arabic (Egyptian)", Picked()))
    }

    // 11c. The copy with the subtitles wanted is preferred over a look-alike without them.
    @Test fun theCopyWithArabicSubtitlesIsPreferred() {
        val p = CopyChoice.panel(
            listOf(Copy("plain", fileSounds = listOf("English"), fileSubs = emptyList(), fileHeight = 1080), Copy("subbed", fileSounds = listOf("English"), fileSubs = listOf("Arabic"), fileHeight = 1080)),
            "English",
        )
        assertEquals("subbed", p.play.id)
    }

    // A subtitle track with no language named (Game of Thrones 1080p): on by default, and says so.
    @Test fun anUnnamedSubtitleTrackIsOn() {
        val p = CopyChoice.panel(listOf(Copy("a", fileSounds = listOf("English", "French"), fileSubs = listOf(CopyChoice.UNNAMED))), "English")
        assertEquals("English  ·  Subtitles", p.pill)
        assertEquals("On", p.subtitles.last().label)
    }

    // 12. Several copies, none the plain original (Winnie the Pooh): the first on offer starts, nothing is called original.
    @Test fun noCopyInTheOriginalLanguage() {
        val p = CopyChoice.panel(listOf(Copy("eg", hintSounds = listOf("Arabic (Egyptian)")), Copy("ar", hintSounds = listOf("Arabic"))), "English")
        assertEquals(listOf("Arabic", "Arabic (Egyptian)"), values(p.sound))
        assertEquals("ar", p.play.id)
        assertTrue(p.sound.none { it.label.contains("original") })
    }

    // 14. A cinema recording beside a proper copy (الجواهرجي): never chosen by itself.
    @Test fun aCinemaRecordingIsNeverChosenByItself() {
        val p = CopyChoice.panel(listOf(Copy("cam", hintHeight = 1080, cam = true), Copy("ok", hintHeight = 720)), "Arabic")
        assertEquals("ok", p.play.id)
    }

    // 14b. A cinema recording alone: it plays, and its line says what it is.
    @Test fun aCinemaRecordingAloneSaysSo() {
        val p = CopyChoice.panel(listOf(Copy("cam", cam = true), Copy("dub", hintSounds = listOf("English"))), "Arabic")
        assertEquals("cinema recording", p.sound[0].note)
    }

    // A file's wrong label (the "Icelandic" Game of Thrones copy named French): the copy's own name wins.
    @Test fun aSingleOddLabelGivesWayToTheName() {
        assertEquals(listOf("French"), CopyChoice.sounds(Copy("a", hintSounds = listOf("French"), fileSounds = listOf("Icelandic")), "English"))
        // Two tracks, or a label the work supports, are believed.
        assertEquals(listOf("English"), CopyChoice.sounds(Copy("a", hintSounds = listOf("French"), fileSounds = listOf("English")), "English"))
        assertEquals(listOf("Icelandic", "English"), CopyChoice.sounds(Copy("a", hintSounds = listOf("French"), fileSounds = listOf("Icelandic", "English")), "English"))
    }

    // What the viewer picked is kept while it is still on offer.
    @Test fun thePickedSoundAndSubtitlesAreKept() {
        val copies = listOf(Copy("en", fileSounds = listOf("English"), fileSubs = listOf("Arabic", "English")), Copy("fr", fileSounds = listOf("French"), fileSubs = listOf("French")))
        val p = CopyChoice.panel(copies, "English", Picked(sound = "French", subtitles = "French"))
        assertEquals("fr", p.play.id)
        assertEquals("French  ·  French subtitles", p.pill)
        // A sound no longer in the playlist falls back to the original.
        assertEquals("en", CopyChoice.panel(copies, "English", Picked(sound = "German")).play.id)
    }

    // A copy pinned for this title plays when it offers the sound.
    @Test fun aPinnedCopyPlays() {
        val copies = listOf(Copy("a", fileSounds = listOf("English"), fileHeight = 1080), Copy("b", fileSounds = listOf("English"), fileHeight = 720))
        assertEquals("b", CopyChoice.panel(copies, "English", Picked(copy = "b")).play.id)
    }

    // The quality picked for a slow connection chooses among the copies of that sound.
    @Test fun aPickedQualityChoosesTheCopy() {
        val copies = listOf(Copy("a", fileSounds = listOf("English"), fileHeight = 1080), Copy("b", fileSounds = listOf("English"), fileHeight = 720))
        assertEquals("b", CopyChoice.panel(copies, "English", Picked(quality = "720p")).play.id)
    }

    // The work's language unknown: the first sound on offer starts, and nothing is called original.
    @Test fun unknownOriginalLanguage() {
        val p = CopyChoice.panel(listOf(Copy("a", hintSounds = listOf("French")), Copy("b", hintSounds = listOf("Arabic"))), null)
        assertEquals(listOf("Arabic", "French"), values(p.sound))
        assertEquals("Arabic", p.pill)
    }

    // A wide cinema picture counts by its width (22 Nov: "544p" on films that are 720p).
    @Test fun aWidePictureCountsByItsWidth() {
        assertEquals("1080p", Versions.qualityLabel(Versions.pictureHeight(1920, 800)))
        assertEquals("720p", Versions.qualityLabel(Versions.pictureHeight(1280, 536)))
        assertEquals("720p", Versions.qualityLabel(Versions.pictureHeight(1280, 720)))
        assertEquals("4K", Versions.qualityLabel(Versions.pictureHeight(3840, 1600)))
        // An old 4:3 picture keeps its height; a width not known changes nothing.
        assertEquals(576, Versions.pictureHeight(720, 576))
        assertEquals(544, Versions.pictureHeight(0, 544))
    }

    // Step 2 of the copies plan: the rules say what is ticked, and a quality is a choice, not a hold.
    private val film = listOf(
        Copy("hd-subs", fileSounds = listOf("English"), fileSubs = listOf("Arabic", "English"), fileHeight = 1080),
        Copy("hd-bare", fileSounds = listOf("English"), fileSubs = emptyList(), fileHeight = 1080),
        Copy("sd-bare", fileSounds = listOf("English"), fileSubs = emptyList(), fileHeight = 720),
        Copy("fr", fileSounds = listOf("French"), fileSubs = listOf("French"), fileHeight = 1080),
    )

    @Test fun thePanelSaysWhatIsTicked() {
        val p = CopyChoice.panel(film, "English")
        assertEquals("English", p.soundNow)
        assertEquals("Arabic", p.subtitlesNow)
        assertEquals("1080p", p.qualityNow)
        assertEquals("hd-subs", p.play.id)
    }

    // The fault of 22 Nov: a quality picked held the film to a file with no subtitles.
    @Test fun aQualityPickedKeepsTheSubtitlesWhereThatQualityHasThem() {
        val p = CopyChoice.panel(film, "English", Picked(quality = "1080p"))
        assertEquals("hd-subs", p.play.id)
        assertEquals(listOf("Off", "Arabic", "English"), values(p.subtitles))
    }

    // A quality with none says so before it is picked, and going back brings the subtitles back.
    @Test fun aQualityWithNoSubtitlesSaysSoAndIsNotATrap() {
        val p = CopyChoice.panel(film, "English")
        assertEquals("no subtitles", p.quality.first { it.value == "720p" }.note)
        assertNull(p.quality.first { it.value == "1080p" }.note)
        val low = CopyChoice.panel(film, "English", Picked(quality = "720p"))
        assertEquals("sd-bare", low.play.id)
        // Since 23 Nov the list stays (rule 7); the copy playing has none, so nothing is ticked but Off.
        assertEquals(listOf("Off", "Arabic", "English"), values(low.subtitles))
        assertEquals("Off", low.subtitlesNow)
        assertEquals("720p", low.qualityNow)
        val back = CopyChoice.panel(film, "English", Picked(quality = "1080p"))
        assertEquals(listOf("Off", "Arabic", "English"), values(back.subtitles))
    }

    // A quality picked for one sound does not block another sound that has no copy of it.
    @Test fun aQualityPickedDoesNotBlockAnotherSound() {
        val copies = listOf(Copy("en-hd", fileSounds = listOf("English"), fileHeight = 1080), Copy("en-sd", fileSounds = listOf("English"), fileHeight = 720),
            Copy("fr-hd", fileSounds = listOf("French"), fileHeight = 1080))
        assertEquals("fr-hd", CopyChoice.panel(copies, "English", Picked(sound = "French", quality = "720p")).play.id)
    }

    // The same picks always give the same panel, whatever was touched before.
    @Test fun theSamePicksGiveTheSamePanel() {
        val a = CopyChoice.panel(film, "English", Picked(sound = "English"))
        val b = CopyChoice.panel(film, "English", Picked(sound = "English"))
        assertEquals(a.play.id, b.play.id)
        assertEquals(values(a.subtitles), values(b.subtitles))
        assertEquals(a.pill, b.pill)
    }

    // What was last played is what the page says and Continue starts (owner, 3 Dec).
    @Test fun thePageFollowsTheLastPlaying() {
        val c = Copy("a", fileSounds = listOf("English", "French"), fileSubs = listOf("English", "French"))
        // The page said French, the player played English with English subtitles.
        val now = CopyChoice.afterPlaying(c, listOf(c), "English", Picked(sound = "French"), "English", "English")
        assertEquals("English", now.sound)
        assertEquals("English", now.subtitles)
        val page = CopyChoice.panel(listOf(c), "English", now)
        assertEquals("English", page.soundNow)
        assertEquals("English", page.subtitlesNow)
        // Over a habit too.
        assertEquals("English", CopyChoice.afterPlaying(c, listOf(c), "English", Picked(habitSound = "French"), "English", "Off").sound)
        // Subtitles turned off in the player stay off.
        assertEquals("Off", CopyChoice.afterPlaying(c, listOf(c), "English", Picked(subtitles = "English"), "English", "Off").subtitles)
        // Left as it opens: nothing is pinned.
        val same = CopyChoice.afterPlaying(c, listOf(c), "English", Picked(), "English", "Off")
        assertNull(same.sound); assertNull(same.subtitles)
        // An episode whose file has no Arabic subtitles does not lose the pick.
        assertEquals("Arabic", CopyChoice.afterPlaying(c, listOf(c), "English", Picked(subtitles = "Arabic"), "English", "Off").subtitles)
        // The copy played has not the sound the page says from another copy: the page follows what was heard.
        val fr = Copy("b", fileSounds = listOf("French"))
        assertEquals("French", CopyChoice.afterPlaying(fr, listOf(c, fr), "English", Picked(sound = "English"), "French", "Off").sound)
    }

    // b21: a quality saved as a code before 4 Dec is read as its word.
    @Test
    fun oldSavedQualityReadsAsWord() {
        assertEquals("1080p", Versions.qualityWord("1080p"))
        assertEquals("720p", Versions.qualityWord("720p"))
        assertEquals("480p", Versions.qualityWord("480p"))
        // Saved for a while as words (4 Dec): read as the real form again.
        assertEquals("1080p", Versions.qualityWord("Full HD"))
        assertEquals("720p", Versions.qualityWord("HD"))
        assertEquals("4K", Versions.qualityWord("4K"))
        assertEquals("4K", Versions.qualityWord("4K"))
        assertEquals(null, Versions.qualityWord(null))
    }
}
