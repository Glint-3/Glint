package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.IOException

/** Made-up addresses: none of these are real. */
class ProblemTest {
    private val raw = listOf(
        java.net.ConnectException("Failed to connect to iptv.example-provider.com/203.0.113.20:8080"),
        java.net.UnknownHostException("Unable to resolve host \"iptv.example-provider.com\": No address associated with hostname"),
        java.net.SocketTimeoutException("failed to connect to /10.0.0.5 (port 8080) after 15000ms"),
        IOException("unexpected end of stream on http://iptv.example-provider.com:8080/..."),
        IOException("Access denied by server (HTTP 403)"),
        IOException("Server error (HTTP 500)"),
        org.json.JSONException("Value <html of type java.lang.String"),
        IllegalStateException("http://iptv.example-provider.com/get.php?username=a&password=b"),
        IOException(null as String?),
    )

    private fun assertClean(text: String) {
        for (bad in listOf("example-provider", "8080", "http", "203.0.113", "10.0.0", "password=", "html", "java."))
            assertFalse("\"$bad\" left in: $text", text.contains(bad, ignoreCase = true))
        assertFalse("empty", text.isBlank())
    }

    @Test fun neverTheRawError() { for (e in raw) for (online in listOf(true, false)) assertClean(Problem.words(e, online)) }

    @Test fun ownNeverShowsAnAddress() { for (e in raw.filter { "HTTP" !in it.message.orEmpty() && it !is org.json.JSONException }) assertEquals("fallback", Problem.own(e, "fallback")) }

    @Test fun ownKeepsGlintsSentences() = assertEquals("That isn't a Glint backup file.", Problem.own(IOException("That isn't a Glint backup file."), "x"))

    @Test fun aFullTvIsSaidInPlainWords() {
        for (e in listOf(
            RuntimeException("database or disk is full (code 13 SQLITE_FULL)"),
            IOException("write failed: ENOSPC (No space left on device)"),
            IllegalStateException("The backup couldn't be made", IOException("No space left on device")),
        )) assertEquals(Problem.NO_ROOM, Problem.own(e, "fallback"))
        assertFalse(Problem.noRoom(IOException("That isn't a Glint backup file.")))
    }

    @Test fun roomForABackupWithTheLibrary() {
        val mb = 1_048_576L
        assertEquals(0L, BackupFormat.roomForLibrary(0))
        assertEquals(440 * mb, BackupFormat.roomForLibrary(260 * mb))   // the TV of 11 Dec had 300 MB free: refused before it starts
        assertEquals(83 * mb, BackupFormat.roomForLibrary(22 * mb))
    }

    @Test fun noInternetComesFirst() = assertEquals("No internet on this TV. Check the Wi-Fi.", Problem.words(raw[0], online = false))
}
