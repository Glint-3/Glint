package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadsTest {
    private fun item(key: String, state: Downloads.State) =
        Downloads.Item(key, "", WatchEntry(key, ContentType.MOVIE, key, "mp4", key, null, null), "", 100, 0, state)

    @Test fun oneAtATimeInTheOrderAsked() {
        val list = listOf(item("a", Downloads.State.DONE), item("b", Downloads.State.PAUSED), item("c", Downloads.State.QUEUED), item("d", Downloads.State.QUEUED))
        assertEquals("c", Downloads.next(list)?.key)
        // The one already being fetched is finished before the next is taken.
        assertEquals("d", Downloads.next(listOf(item("c", Downloads.State.QUEUED), item("d", Downloads.State.RUNNING)))?.key)
        assertNull(Downloads.next(listOf(item("a", Downloads.State.DONE), item("b", Downloads.State.FAILED))))
    }

    @Test fun wifiOnlyAndAHotspotWaitsUntilAllowed() {
        assertEquals(Downloads.Net.NONE, Downloads.net(wifi = false, notMetered = true, allowed = true))
        assertEquals(Downloads.Net.OK, Downloads.net(wifi = true, notMetered = true, allowed = false))
        assertEquals(Downloads.Net.HOTSPOT, Downloads.net(wifi = true, notMetered = false, allowed = false))
        assertEquals(Downloads.Net.OK, Downloads.net(wifi = true, notMetered = false, allowed = true))
    }

    @Test fun theSizeFromAOneByteAnswer() {
        assertEquals(1234L, Downloads.sizeFrom(206, "bytes 0-0/1234", 1))
        assertEquals(-1L, Downloads.sizeFrom(206, "bytes 0-0/*", 1))
        assertEquals(5000L, Downloads.sizeFrom(200, null, 5000))
        assertEquals(-1L, Downloads.sizeFrom(403, null, 10))
    }

    @Test fun refusedWhenTheDeviceHasNoRoom() {
        val gb = 1024L * 1024 * 1024
        assertNull(Downloads.refusal(1 * gb, 10 * gb))
        assertNotNull(Downloads.refusal(2 * gb, 2 * gb + 100))
        // A size the provider did not say: only with clear room to spare.
        assertNull(Downloads.refusal(-1, 5 * gb))
        assertNotNull(Downloads.refusal(-1, Downloads.SPARE))
    }

    @Test fun wordsAndNames() {
        assertEquals(34, Downloads.percent(34, 100))
        assertEquals(0, Downloads.percent(10, -1))
        assertEquals("1.5 GB", Downloads.sizeText(1536L * 1024 * 1024))
        assertEquals("190 MB", Downloads.sizeText(190L * 1024 * 1024))
        assertEquals("ep_12_3.mkv", Downloads.fileName("ep_12/3", "mkv"))
        assertEquals("movie_7.mp4", Downloads.fileName("movie_7", null))
        assertEquals("Paused at 50%", Downloads.status(item("a", Downloads.State.PAUSED).also { it.done = 50 }))
    }
}
