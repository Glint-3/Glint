package com.osama.xtreamtv

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.zip.GZIPInputStream

/** Step 2 (21 Dec): what the family dashboard may ask of a TV, and the full report that travels. */
class FamilySwitchesTest {
    @Test
    fun onlyKnownSwitchesAreTaken() {
        val a = FamilySwitches.parse("""{"ok":true,"set":[{"name":"pause_background"},{"name":"open_address","url":"http://x"},{"name":"detailed_reports","until":2000}],"ask":"a1-7"}""")!!
        assertEquals(setOf("pause_background", "detailed_reports"), a.set.keys)
        assertEquals("a1-7", a.ask)
        assertTrue(FamilySwitches.isOn(a.set, "pause_background", 9_999_999))
        assertTrue(FamilySwitches.isOn(a.set, "detailed_reports", 1999))
        assertFalse(FamilySwitches.isOn(a.set, "detailed_reports", 2000))
        assertFalse(FamilySwitches.isOn(a.set, "light_mode", 0))
    }

    @Test
    fun anAnswerThatSaysNothingChangesNothing() {
        // The keeper of today answers "ok" or "later": the TV keeps what it has.
        for (t in listOf(null, "", "ok", "later", "<html></html>", "{\"ok\":true}")) assertNull(t, FamilySwitches.parse(t))
        // An empty list is an answer: everything goes off.
        assertTrue(FamilySwitches.parse("""{"set":[]}""")!!.set.isEmpty())
        assertNull(FamilySwitches.parse("""{"set":[],"ask":null}""")!!.ask)
        assertNull(FamilySwitches.parse("""{"set":[],"ask":"a b\nc"}""")!!.ask)
    }

    @Test
    fun aReportSaysWhichSwitchesAct() {
        assertFalse(JSONObject(LibraryUpdate.reportBody("id", "", 1, 2, 3, 4, 5, 0, "3.2.0", 12)).has("sw"))
        assertEquals(1, JSONObject(LibraryUpdate.reportBody("id", "", 1, 2, 3, 4, 5, 0, "3.2.0", 12, sw = JSONArray(listOf("light_mode")))).getJSONArray("sw").length())
    }

    @Test
    fun theFullReportGoesWhenItIsDue() {
        val day = 86_400_000L
        fun due(ask: String? = null, detailed: Boolean = false, daily: String? = null, since: Long = 10 * day, now: Long = 11 * day, done: String? = null) =
            FullReport.due(ask, detailed, "2026-12-21", daily, since, now, "3.2.0", done)
        assertNull(due())
        assertEquals("a1", due(ask = "a1", detailed = true))
        assertEquals("daily", due(detailed = true, daily = "2026-12-20"))
        assertNull(due(detailed = true, daily = "2026-12-21"))
        assertEquals("update", due(now = 13 * day))
        assertNull(due(now = 13 * day, done = "3.2.0"))
        assertNull("the version's first day is not known yet", due(since = 0))
    }

    @Test
    fun nothingPrivateLeaves() {
        val secrets = listOf("my.server.example:8080", "my.server.example", "user name+1", "p@ss/word", "ABCDEFGH")
        val text = "App 3.2.0\n#1  12-21 10:00:00  net  host my.server.example:8080 failed\n#2  12-21 10:00:01  net  user name+1 and p@ss/word\n#3  12-21 10:00:02  ui  Home"
        val ready = FullReport.ready(text, secrets)
        assertNotNull(ready)
        assertFalse(FullReport.holds(ready!!, secrets))
        assertTrue("the rest stays as Share shows it", ready.contains("#3  12-21 10:00:02  ui  Home"))
        // Written as in an address, the cleaning does not know it: found, so nothing is sent.
        for (hidden in listOf("p%40ss%2Fword", "user+name%2B1", "user%20name%2B1")) {
            assertTrue(hidden, FullReport.holds("#4  x $hidden y", secrets))
            assertNull(hidden, FullReport.ready("#4  x $hidden y", secrets))
        }
        assertFalse(FullReport.holds("Home shown 3.1 s", listOf("", "ab")))
    }

    @Test
    fun aLongReportLosesItsOldestEntries() {
        val r = java.util.Random(1)
        val text = "Full report\nApp 3.2.0\n" + (1..4000).joinToString("\n") { "#$it  ui  ${r.nextLong()}${r.nextLong()}" }
        val packed = FullReport.pack(text, 40_000)
        assertTrue(packed.size <= 40_000)
        val back = GZIPInputStream(packed.inputStream()).bufferedReader().readText()
        assertTrue(back.startsWith("Full report\nApp 3.2.0\n("))
        assertTrue(back.contains("#4000  ") && !back.contains("\n#1  "))
        assertEquals("short", GZIPInputStream(FullReport.pack("short", 40_000).inputStream()).bufferedReader().readText())
    }

    @Test
    fun theMiddleStartIsTheDaysNumber() {
        assertNull(FamilyReports.middle(emptyList()))
        assertEquals(3000L, FamilyReports.middle(listOf(9000, 3000, 2000)))
        assertEquals(3000L, FamilyReports.middle(listOf(4000, 3000)))
    }

    /** A freeze that never ended: the note is read back whole, and a broken one is dropped. */
    @Test fun stuckNoteIsReadBack() {
        assertEquals(Triple(1797869627016L, "Home", "A.b:1 < C.d:2"), stuckNote("1797869627016\tHome\tA.b:1 < C.d:2"))
        assertNull(stuckNote("x\tHome\tA"))
        assertNull(stuckNote("1797869627016\tHome"))
        assertNull(stuckNote(""))
    }
}
