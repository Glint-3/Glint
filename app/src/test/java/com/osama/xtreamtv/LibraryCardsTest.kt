package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

/** Film details by number: a reply of several gzip members read as one text, and each line checked (6 Dec 2026). */
@RunWith(RobolectricTestRunner::class)
class LibraryCardsTest {
    private fun gz(text: String): ByteArray = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(text.toByteArray(Charsets.UTF_8)) } }.toByteArray()

    private val base = """{"id":"m603","y":1999,"n":["The Matrix"]}"""
    private val newer = """{"card":{"id":"s1399","y":2011,"n":["Game of Thrones"]}}"""
    private val gone = """{"id":"m77","gone":1}"""

    @Test fun severalMembersReadAsOne() {
        val reply = gz("$base\n$gone\n") + gz("$newer\n")
        assertEquals(listOf(base, gone, newer), LibraryCards.linesOf(reply))
        assertEquals(emptyList<String>(), LibraryCards.linesOf(ByteArray(0)))
    }

    @Test fun baseCardTakenOnlyWithTheListsCheckValue() {
        val right = Format2.cardCheck(base)
        assertTrue(LibraryCards.verdict(base) { if (it == "m603") right else null } is LibraryCards.Verdict.Base)
        assertTrue(LibraryCards.verdict(base) { "0000000000000000" } is LibraryCards.Verdict.Mismatched)
        assertTrue(LibraryCards.verdict(base) { null } is LibraryCards.Verdict.Mismatched)
        // One letter changed on the way: refused.
        assertTrue(LibraryCards.verdict(base.replace("1999", "1998")) { right } is LibraryCards.Verdict.Mismatched)
    }

    @Test fun newerGoneAndBrokenLines() {
        assertTrue(LibraryCards.verdict(newer) { null } is LibraryCards.Verdict.Newer)
        assertTrue(LibraryCards.verdict(gone) { null } is LibraryCards.Verdict.Gone)
        assertTrue(LibraryCards.verdict("not json") { null } is LibraryCards.Verdict.Broken)
        assertTrue(LibraryCards.verdict("""{"id":"x9"}""") { null } is LibraryCards.Verdict.Broken)
        assertTrue(LibraryCards.verdict("""{"card":{"id":"m"}}""") { null } is LibraryCards.Verdict.Broken)
    }
}
