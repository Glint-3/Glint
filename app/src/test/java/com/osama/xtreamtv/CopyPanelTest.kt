package com.osama.xtreamtv

import com.osama.xtreamtv.CopyChoice.Copy
import com.osama.xtreamtv.CopyChoice.Picked
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The panel of 23 Nov: Sound, Subtitles, Version (rules 7 to 11 of [CopyChoice]). */
class CopyPanelTest {
    // "Chernobyl" as the second playlist holds it.
    private val a = Copy("A", fileSounds = listOf("English"), fileSubs = emptyList(), fileHeight = 720)
    private val b = Copy("B", fileSounds = listOf("French", "English"), fileSubs = listOf("French"), fileHeight = 720)
    private val chernobyl = listOf(a, b)
    private fun values(l: List<CopyChoice.Line>) = l.map { it.value }

    // Rule 7: the page opens on the English copy, and the Subtitles list is already there.
    @Test fun theSubtitlesListIsThereFromTheStart() {
        val p = CopyChoice.panel(chernobyl, "English")
        assertEquals("A", p.play.id)
        assertEquals(listOf("Off", "French"), values(p.subtitles))
        assertEquals("Off", p.subtitlesNow)
        assertEquals("English", p.pill)
    }

    // One press: French subtitles under English moves to the copy that has them.
    @Test fun subtitlesPickedMoveToTheCopyThatHasThem() {
        val p = CopyChoice.panel(chernobyl, "English", CopyChoice.pickSubtitles(Picked(), "French"))
        assertEquals("B", p.play.id)
        assertEquals("English", p.soundNow)
        assertEquals("French", p.subtitlesNow)
        assertEquals(listOf("Off", "French"), values(p.subtitles))
    }

    // Rule 8: Off gives back the copy the page opened on, and the list stays.
    @Test fun offGivesBackTheCopyThePageOpenedOn() {
        val french = CopyChoice.pickSubtitles(Picked(), "French")
        val off = CopyChoice.panel(chernobyl, "English", CopyChoice.pickSubtitles(french, "Off"))
        assertEquals("A", off.play.id)
        assertEquals("Off", off.subtitlesNow)
        assertEquals(listOf("Off", "French"), values(off.subtitles))
    }

    // The owner's whole sequence of 22 Nov: no pick removes a list.
    @Test fun noPickRemovesAList() {
        var picked = Picked()
        for (step in listOf("s:French", "t:French", "s:English", "t:Off")) {
            picked = if (step.startsWith("s:")) CopyChoice.pickSound(picked, step.drop(2)) else CopyChoice.pickSubtitles(picked, step.drop(2))
            val p = CopyChoice.panel(chernobyl, "English", picked)
            assertEquals(step, listOf("English", "French"), values(p.sound))
            assertEquals(step, listOf("Off", "French"), values(p.subtitles))
            assertEquals(step, 2, p.versions.size)
        }
    }

    // Rule 9: versions named by what makes them different, the one playing ticked.
    @Test fun versionsAreNamedByWhatMakesThemDifferent() {
        val p = CopyChoice.panel(chernobyl, "English")
        // Design 2: the name is the sound (the work's own first), the note the subtitles, the badge the quality.
        assertEquals(listOf("English", "English + French"), p.versions.map { it.label })
        assertEquals(listOf("no subtitles", "French subtitles"), p.versions.map { it.note })
        assertEquals(listOf("720p", "720p"), p.versions.map { it.badge })
        assertEquals("A", p.versionNow)
    }

    // Copies that differ only in quality are named by it.
    @Test fun copiesThatDifferOnlyInQualityAreNamedByIt() {
        val copies = listOf(Copy("hd", fileSounds = listOf("English"), fileSubs = emptyList(), fileHeight = 1080), Copy("sd", fileSounds = listOf("English"), fileSubs = emptyList(), fileHeight = 720))
        val v = CopyChoice.panel(copies.reversed(), "English").versions
        // The best picture first, whatever order the playlist holds them in.
        assertEquals(listOf("1080p", "720p"), v.map { it.badge })
        assertEquals(listOf("English", "English"), v.map { it.label })
    }

    // A picture this TV cannot play is dimmed and says so; it is still there to see.
    @Test fun aPictureTheTvCannotPlaySaysSo() {
        val copies = listOf(Copy("uhd", fileSounds = listOf("English"), fileSubs = listOf("Arabic"), fileHeight = 2160), Copy("hd", fileSounds = listOf("English"), fileSubs = emptyList(), fileHeight = 1080))
        val p = CopyChoice.panel(copies, "English", canPlay = { it < 2000 })
        assertEquals("hd", p.play.id)
        assertEquals(listOf(true, false), p.versions.map { it.dim })
        assertEquals("Arabic subtitles  \u00b7  not on this TV", p.versions[0].note)
    }

    // Copies the app cannot tell apart are Version 1 and Version 2.
    @Test fun twinsAreNumbered() {
        val copies = listOf(Copy("1", hintSounds = listOf("English")), Copy("2", hintSounds = listOf("English")))
        assertEquals(listOf("Version 1", "Version 2"), CopyChoice.panel(copies, "English").versions.map { it.label })
    }

    // Two pairs of twins of the same sound (Pulp Fiction, 27 Nov: two read, two not read) count on: 1 to 4, never "Version 1" twice.
    @Test fun twoPairsOfTwinsCountOn() {
        val copies = listOf(
            Copy("r1", fileSounds = listOf("English"), fileSubs = emptyList(), fileHeight = 720), Copy("r2", fileSounds = listOf("English"), fileSubs = emptyList(), fileHeight = 720),
            Copy("u1", hintSounds = listOf("English")), Copy("u2", hintSounds = listOf("English")),
        )
        assertEquals(listOf("Version 1", "Version 2", "Version 3", "Version 4"), CopyChoice.panel(copies, "English").versions.map { it.label })
    }

    // No Version column when the two lists already say everything.
    @Test fun noVersionsWhenTheListsSayEverything() {
        val copies = listOf(Copy("en", fileSounds = listOf("English"), fileSubs = listOf("Arabic")), Copy("ar", fileSounds = listOf("Arabic"), fileSubs = emptyList()))
        assertTrue(CopyChoice.panel(copies, "English").versions.isEmpty())
        assertTrue(CopyChoice.panel(listOf(a), "English").versions.isEmpty())
    }

    // A version picked plays, until a sound or subtitles are picked that it does not have.
    @Test fun aVersionPickedPlaysUntilAnotherPickNeedsAnother() {
        val onB = CopyChoice.pickVersion(chernobyl, "English", Picked(), "B")
        val p = CopyChoice.panel(chernobyl, "English", onB)
        assertEquals("B", p.play.id); assertEquals("English", p.soundNow); assertEquals("Off", p.subtitlesNow)
        // Version A under French subtitles: it has none, so the subtitles are let go, not the version.
        val onA = CopyChoice.pickVersion(chernobyl, "English", CopyChoice.pickSubtitles(Picked(), "French"), "A")
        assertEquals("A", CopyChoice.panel(chernobyl, "English", onA).play.id)
        assertNull(onA.subtitles)
        // A version with another sound only: the sound follows it.
        val fr = Copy("F", fileSounds = listOf("French"), fileSubs = emptyList(), fileHeight = 720)
        assertEquals("French", CopyChoice.pickVersion(listOf(a, fr), "English", CopyChoice.pickSound(Picked(), "English"), "F").sound)
        // Picking a sound afterwards lets the version go.
        assertNull(CopyChoice.pickSound(onB, "French").copy)
    }

    // Rule 10: a copy marked as having Arabic on its picture says so and counts as having Arabic.
    @Test fun aCopyMarkedOnThePictureSaysSo() {
        val marked = Copy("A", fileSounds = listOf("English"), fileSubs = emptyList(), fileHeight = 720, onPicture = "Arabic")
        val p = CopyChoice.panel(listOf(marked, b), "English")
        assertEquals("A", p.play.id)
        assertEquals("Arabic (on the picture)", p.subtitlesNow)
        assertEquals("Arabic on the picture", p.versions.first { it.value == "A" }.note)
        assertEquals("on the picture", p.subtitles.first { it.value == "Arabic (on the picture)" }.note)
        assertEquals("English  \u00b7  Arabic on the picture", p.pill)
        // Picking it from the other copy comes back to the marked one.
        val back = CopyChoice.pickSubtitles(CopyChoice.pickSubtitles(Picked(), "French"), "Arabic (on the picture)")
        assertEquals("A", CopyChoice.panel(listOf(marked, b), "English", back).play.id)
    }

    // Rule 11: the habit opens a new title; this title's own pick still wins.
    @Test fun theHabitOpensANewTitle() {
        val p = CopyChoice.panel(chernobyl, "English", Picked(habitSubtitles = "French"))
        assertEquals("B", p.play.id); assertEquals("French", p.subtitlesNow)
        // Off on this title: off, on the copy the page opened on (with the habit, that is B).
        val off = CopyChoice.panel(chernobyl, "English", Picked(subtitles = "Off", habitSubtitles = "French"))
        assertEquals("B", off.play.id); assertEquals("Off", off.subtitlesNow)
        assertEquals("French", CopyChoice.panel(chernobyl, "English", Picked(habitSound = "French")).soundNow)
        // A habit this title cannot give changes nothing.
        assertEquals("Off", CopyChoice.panel(chernobyl, "English", Picked(habitSubtitles = "German")).subtitlesNow)
        assertFalse(CopyChoice.panel(chernobyl, "English", Picked(habitSound = "German")).soundNow == "German")
    }

    // Rule 12: "Game of Thrones" on the second playlist, measured 23 Nov. Entry 1 carries the 2021
    // special's year: it is not the default; English comes from entry 2 at the same 1080p.
    @Test fun aDoubtfulCopyIsNotTheDefault() {
        val one = Copy("1", fileSounds = listOf("English"), fileSubs = emptyList(), fileHeight = 1080, doubtful = true)
        val two = Copy("2", fileSounds = listOf("English", "French"), fileSubs = listOf("French", "English"), fileHeight = 1080)
        val three = Copy("3", fileSounds = listOf("French"), fileSubs = emptyList(), fileHeight = 720)
        val p = CopyChoice.panel(listOf(one, two, three), "English")
        assertEquals("2", p.play.id)
        assertEquals("English", p.soundNow)
        // Listed last, and it says why; the viewer can still pick it.
        assertEquals("1", p.versions.last().value)
        assertTrue(p.versions.last().note!!.endsWith("label looks wrong"))
        assertEquals("1", CopyChoice.panel(listOf(one, two, three), "English", CopyChoice.pickVersion(listOf(one, two, three), "English", Picked(), "1")).play.id)
        // The only copy with a sound still plays it.
        assertEquals("1", CopyChoice.panel(listOf(one, three), "English").play.id)
    }

    // A copy that did not answer stays in the Version list, last and dimmed, saying so; it is never the default.
    @Test fun aRestingCopyStaysInTheList() {
        val one = Copy("1", fileSounds = listOf("English"), fileSubs = emptyList(), fileHeight = 1080, failed = true)
        val two = Copy("2", fileSounds = listOf("English", "French"), fileSubs = listOf("French"), fileHeight = 1080)
        val p = CopyChoice.panel(listOf(one, two), "English")
        assertEquals("2", p.play.id)
        assertEquals(listOf("2", "1"), p.versions.map { it.value })
        assertEquals("not answering right now", p.versions.last().note)
        assertTrue(p.versions.last().dim)
    }
}
