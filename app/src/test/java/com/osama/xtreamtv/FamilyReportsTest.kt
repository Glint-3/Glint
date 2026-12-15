package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The family problem report's plain parts (FamilyReports): the fault's name, the stack, and nothing private in them. */
class FamilyReportsTest {

    private fun frame(cls: String, method: String, line: Int = 10) = StackTraceElement(cls, method, cls.substringAfterLast('.') + ".kt", line)

    private fun error(message: String, vararg frames: StackTraceElement): Throwable =
        IllegalStateException(message).apply { stackTrace = arrayOf(*frames) }

    @Test fun signatureNamesTheFirstFrameOfGlintsOwnCode() {
        val e = error("boom", frame("android.os.Handler", "dispatch"), frame("com.osama.xtreamtv.PlayerActivity", "onStop"), frame("com.osama.xtreamtv.Other", "x"))
        assertEquals("IllegalStateException@PlayerActivity.onStop", FamilyReports.sig(e))
    }

    @Test fun signatureLeavesOutInnerClassParts() {
        val e = error("boom", frame("com.osama.xtreamtv.HomeActivity\$load\$1", "invokeSuspend"))
        assertEquals("IllegalStateException@HomeActivity.invokeSuspend", FamilyReports.sig(e))
    }

    @Test fun stackPutsGlintsLinesFirst() {
        val e = error("boom", frame("android.os.Looper", "loop", 1), frame("com.osama.xtreamtv.TitleActivity", "show", 412))
        val lines = FamilyReports.stackOf(e).trim().lines()
        assertEquals("TitleActivity.show(TitleActivity.kt:412)", lines.first())
        assertTrue(lines.any { it.startsWith("Looper.loop") })
    }

    @Test fun stackStaysWithinTheLimit() {
        val frames = (1..400).map { frame("com.osama.xtreamtv.Deep$it", "call", it) }.toTypedArray()
        assertTrue(FamilyReports.stackOf(error("deep", *frames)).length <= 4000)
    }

    @Test fun clearedNoteIsTriedAgainOnlyWhenTheLibraryDidNotAnswerOrFailed() {
        assertTrue(FamilyReports.clearedTriesAgain(0))
        assertTrue(FamilyReports.clearedTriesAgain(500))
        assertTrue(FamilyReports.clearedTriesAgain(503))
        assertFalse(FamilyReports.clearedTriesAgain(200))
        assertFalse(FamilyReports.clearedTriesAgain(400))
        assertFalse(FamilyReports.clearedTriesAgain(404))
        assertFalse(FamilyReports.clearedTriesAgain(429))
    }

    @Test fun exitReasonsHaveTheirWords() {
        assertEquals("ANR", FamilyReports.exitWord(6))
        assertEquals("LOW_MEMORY", FamilyReports.exitWord(3))
        assertEquals("UNKNOWN", FamilyReports.exitWord(99))
    }

    /** Every text of a report goes through Redact: a message with an address, a login and the library code leaves nothing of them. */
    @Test fun nothingPrivateLeavesInAMessage() {
        val message = "Failed to connect to provider.example.com:8080 for http://provider.example.com/live/someone/secret123/55.ts code ABCDEFGH from 192.0.2.7"
        val clean = Redact.clean(message, listOf("someone", "secret123", "ABCDEFGH"))
        for (bad in listOf("provider.example.com", "someone", "secret123", "ABCDEFGH", "192.0.2.7", "http://")) assertFalse("$bad left in: $clean", clean.contains(bad))
    }
}
