package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class LibraryCodeTest {
    @Test fun aCodeIsReadHoweverItIsWritten() {
        assertEquals("7Q4KM3XP", LibraryCode.normalize("glint 7q4k-m3xp"))
        assertEquals("7Q4KM3XP", LibraryCode.normalize("7Q4KM3XP"))
        assertEquals("7Q4KM3XP", LibraryCode.normalize(" GLINT 7Q4K - M3XP "))
    }

    @Test fun lookAlikeLettersAndWrongLengthsAreNotCodes() {
        assertNull(LibraryCode.normalize("O0O0O0O0"))
        assertNull(LibraryCode.normalize("1I1I1I1I"))
        assertNull(LibraryCode.normalize("7Q4KM3X"))
        assertNull(LibraryCode.normalize("7Q4KM3XPA"))
        assertNull(LibraryCode.normalize(null))
        assertFalse(LibraryCode.allowed('O'))
        assertTrue(LibraryCode.allowed('m'))
    }

    @Test fun theFolderIsTheSameAsTheKeepersOne() {
        // From keeper/libcode.py folder_of (25 Nov).
        assertEquals("ldaf92a56c970074cddacf5b5", LibraryCode.folderOf("7Q4KM3XP"))
        assertEquals("l51c4bcd8f8606334fd1bb519", LibraryCode.folderOf("AAAAAAAA"))
        assertEquals("l8be2e08ad57ac8e039cf022d", LibraryCode.folderOf("23456789"))
    }

    @Test fun theCodeIsShownInTwoGroups() {
        assertEquals("7Q4K-M3XP", LibraryCode.shown("7Q4KM3XP"))
    }

    private val manifest = """
        {"format": 1, "version": 2, "name_rule": 1, "made": "x", "unknown_key": {"a": 1},
         "counts": {"films": 91451, "series": 47213},
         "scores_published": true,
         "match": ["match/00.aaaaaaaa.tsv.gz"], "show": ["show/00.bbbbbbbb.jsonl.gz"],
         "scores": "scores.cccccccc.jsonl.gz", "names": "names.dddddddd.json.gz", "seasons_popular": null,
         "sizes": {"match/00.aaaaaaaa.tsv.gz": [100, "${"a".repeat(64)}"],
                   "show/00.bbbbbbbb.jsonl.gz": [200, "${"b".repeat(64)}"],
                   "scores.cccccccc.jsonl.gz": [30, "${"c".repeat(64)}"],
                   "names.dddddddd.json.gz": [40, "${"d".repeat(64)}"]}}
    """.trimIndent()

    @Test fun aManifestIsReadAndUnknownKeysAreIgnored() {
        val m = LibraryFetch.parseManifest(manifest)
        assertEquals(2, m.version)
        assertEquals(1, m.nameRule)
        assertEquals(listOf("match/00.aaaaaaaa.tsv.gz", "show/00.bbbbbbbb.jsonl.gz", "scores.cccccccc.jsonl.gz", "names.dddddddd.json.gz"), m.firstDownload)
        assertEquals(370L, m.firstBytes)
        assertNull(m.seasonsPopular)
        assertTrue(m.scoresPublished)
        assertEquals(91451L, m.counts["films"])
    }

    @Test fun aFormatThisAppDoesNotKnowIsRefused() {
        val e = runCatching { LibraryFetch.parseManifest(manifest.replace("\"format\": 1", "\"format\": 2")) }.exceptionOrNull()
        assertTrue(e is LibraryFetch.Problem && e.kind == LibraryFetch.Problem.Kind.UNKNOWN_FORMAT)
    }

    @Test fun onlyPlainPathsAreFetched() {
        assertTrue(LibraryFetch.safePath("match/00.aaaaaaaa.tsv.gz"))
        assertFalse(LibraryFetch.safePath("../secret"))
        assertFalse(LibraryFetch.safePath("/etc/x"))
        assertFalse(LibraryFetch.safePath("a?b=c"))
    }

    @Test fun aStoppedDownloadResumesWhereItStopped() {
        assertEquals(0L, LibraryFetch.resumeFrom(0, 100))
        assertEquals(40L, LibraryFetch.resumeFrom(40, 100))
        assertEquals(0L, LibraryFetch.resumeFrom(100, 100))  // whole but unchecked: fetched again
        assertEquals(0L, LibraryFetch.resumeFrom(150, 100))  // longer than the file: wrong, fetched again
    }

    @Test fun leftoversOfOtherFilesAreRemoved() {
        val dir = Files.createTempDirectory("lib").toFile()
        try {
            File(dir, "match").mkdirs()
            File(dir, "match/00.aaaaaaaa.tsv.gz.part").writeText("x")
            File(dir, "match/00.old.tsv.gz").writeText("x")
            File(dir, "match/00.old.tsv.gz.part").writeText("x")
            LibraryFetch.tidy(dir, setOf("match/00.aaaaaaaa.tsv.gz"))
            assertTrue(File(dir, "match/00.aaaaaaaa.tsv.gz.part").exists())
            assertFalse(File(dir, "match/00.old.tsv.gz").exists())
            assertFalse(File(dir, "match/00.old.tsv.gz.part").exists())
        } finally { dir.deleteRecursively() }
    }

    @Test fun theChecksumIsSha256() {
        val f = File.createTempFile("lib", ".bin")
        try {
            f.writeText("abc")
            assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", LibraryFetch.sha256(f))
        } finally { f.delete() }
    }

    @Test fun theKeyboardHasEveryCodeLetterOnceAndNothingElse() {
        val keys = GlintLibraryActivity.KEY_ROWS.joinToString("")
        assertEquals(LibraryCode.ALPHABET.toList().sorted(), keys.toList().sorted())
        assertEquals("QWERTYUP", GlintLibraryActivity.KEY_ROWS[1])
    }

    @Test fun leftAndRightPastARowsEndStayOnTheSameRow() {
        val a = GlintLibraryActivity
        // the owner's example: Z (first of the last row) + Left lands on Delete (its last key), and back
        val last = a.KEY_ROWS.lastIndex
        assertEquals(8, a.rowKeys(last))   // Z X C V B N M Delete
        assertEquals(7, a.sideKey(0, a.rowKeys(last), right = false))
        assertEquals(0, a.sideKey(7, a.rowKeys(last), right = true))
        for (r in a.KEY_ROWS.indices) {
            val n = a.rowKeys(r)
            assertEquals("row $r: Right from its last key", 0, a.sideKey(n - 1, n, right = true))
            assertEquals("row $r: Left from its first key", n - 1, a.sideKey(0, n, right = false))
            for (i in 1 until n - 1) {   // inside a row, one step as before
                assertEquals(i + 1, a.sideKey(i, n, right = true))
                assertEquals(i - 1, a.sideKey(i, n, right = false))
            }
        }
    }

    @Test fun theWorkingLineSaysWhatIsHappeningWithNumbers() {
        val t = LibraryJob.Step.TAKING_IN
        assertEquals("Reading your playlist · 12,000 of 29,434 titles", LibraryNote.lineFor(LibraryJob.State(t, prepDone = 12000, prepAll = 29434, stage = "keys")))
        assertEquals("Matching with the family library", LibraryNote.lineFor(LibraryJob.State(t, films = 14200, stage = "match")))
        assertEquals("Adding posters, scores and details · 9,000 of 23,019 titles", LibraryNote.lineFor(LibraryJob.State(t, prepDone = 9000, prepAll = 23019, stage = "write")))
        // never a count above its total, never two units side by side (build 92: "25,000 of 23,019")
        assertEquals("Adding posters, scores and details · 23,019 of 23,019 titles", LibraryNote.lineFor(LibraryJob.State(t, prepDone = 25000, prepAll = 23019, stage = "write")))
        assertEquals("Finishing · 50%", LibraryNote.lineFor(LibraryJob.State(t, prepDone = 12656, prepAll = 25312, stage = "clues")))
        // carrying on after a stop begins with the code checked again: the note stays up through it (emulator check 28 Nov)
        assertEquals("Downloading · 8 of 68 MB", LibraryNote.lineFor(LibraryJob.State(LibraryJob.Step.DOWNLOADING, 8L * 1_048_576, 68L * 1_048_576)))
        assertEquals("Downloading · 68 of 68 MB", LibraryNote.lineFor(LibraryJob.State(LibraryJob.Step.DOWNLOADING, 90L * 1_048_576, 68L * 1_048_576)))
        assertEquals("Getting your titles ready", LibraryNote.lineFor(LibraryJob.State(LibraryJob.Step.TAKING_IN)))
        assertEquals("Checking the code", LibraryNote.lineFor(LibraryJob.State(LibraryJob.Step.CHECKING)))
        for (st in listOf(LibraryJob.Step.CHECKING, LibraryJob.Step.FOUND, LibraryJob.Step.DOWNLOADING, LibraryJob.Step.TAKING_IN)) assertTrue(LibraryNote.working(LibraryJob.State(st)))
        for (st in listOf(LibraryJob.Step.IDLE, LibraryJob.Step.READY, LibraryJob.Step.PROBLEM)) assertFalse(LibraryNote.working(LibraryJob.State(st)))
        assertEquals("Finishing · 99%", LibraryNote.lineFor(LibraryJob.State(t, prepDone = 30000, prepAll = 25312, stage = "clues")))
    }
}
