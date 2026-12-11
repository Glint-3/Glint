package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The family TV guide list (LibraryGuides): the signed list's reading and the public-address rule. */
@RunWith(RobolectricTestRunner::class)
class LibraryGuidesTest {

    @Test fun aPublicAddressIsOneWithNoLoginOrKey() {
        assertTrue(LibraryGuides.isPublic("https://epgshare01.online/epgshare01/epg_ripper_AE1.xml.gz"))
        assertTrue(LibraryGuides.isPublic("http://example.com/guide.xml?lang=ar"))
        assertFalse(LibraryGuides.isPublic("http://host.example:8080/xmltv.php?username=a&password=b"))
        assertFalse(LibraryGuides.isPublic("http://host.example/xmltv.php"))
        assertFalse(LibraryGuides.isPublic("https://user:pw@example.com/guide.xml"))
        assertFalse(LibraryGuides.isPublic("https://example.com/guide.xml?token=abc"))
        assertFalse(LibraryGuides.isPublic("https://example.com/guide.xml?x=1&API_KEY=abc"))
        assertFalse(LibraryGuides.isPublic("ftp://example.com/guide.xml"))
        assertFalse(LibraryGuides.isPublic("not an address"))
        assertFalse(LibraryGuides.isPublic("https://example.com/" + "a".repeat(400)))
    }

    @Test fun theListKeepsOrderAndDropsAnythingNotPublic() {
        val g = LibraryGuides.parse("""{"format":1,"key":"daily-1","made":1,"guides":[
            {"url":"https://epgshare01.online/epgshare01/epg_ripper_AE1.xml.gz","name":"epgshare01 · Arabic"},
            {"url":"http://host.example/xmltv.php?username=a&password=b","name":"Provider"},
            {"url":"https://epgshare01.online/epgshare01/epg_ripper_BEIN1.xml.gz","name":"epgshare01 · beIN sports"},
            {"url":"https://epgshare01.online/epgshare01/epg_ripper_AE1.xml.gz","name":"again"},
            {"url":"https://example.com/g.xml","name":""}]}""")
        assertEquals(listOf("epgshare01 · Arabic", "epgshare01 · beIN sports", "example.com"), g.map { it.name })
        assertEquals("https://epgshare01.online/epgshare01/epg_ripper_BEIN1.xml.gz", g[1].url)
    }

    @Test(expected = IllegalArgumentException::class) fun anUnknownFormatIsRefused() {
        LibraryGuides.parse("""{"format":2,"guides":[]}""")
    }

    @Test fun withoutAFamilyCodeThereIsNoListAndNothingIsOffered() {
        val c = org.robolectric.RuntimeEnvironment.getApplication()
        assertTrue(LibraryGuides.addresses(c).isEmpty())
        assertFalse(LibraryGuides.offer(c, "https://example.com/g.xml"))
    }

    @Test fun aChannelKeyIsAShortHashNeverTheName() {
        val k = LibraryGuides.keyOf("lfolder", "name:mbc1@ae")
        assertTrue(Regex("^[0-9a-f]{16}$").matches(k))
        assertEquals(k, LibraryGuides.keyOf("lfolder", "name:mbc1@ae"))
        assertFalse(k.contains("mbc"))
        assertTrue(k != LibraryGuides.keyOf("lfolder", "name:mbc2@ae"))
    }

    @Test fun sharedFixesKeepOnlyWellFormedOnesNewestFirst() {
        val f = LibraryGuides.parseFixes("""{"format":1,"guides":[],"fixes":[
            {"k":"0123456789abcdef","url":"https://epgshare01.online/epgshare01/epg_ripper_AE1.xml.gz","id":"MBC1.ae"},
            {"k":"fedcba9876543210","none":true},
            {"k":"0123456789abcdef","url":"https://example.com/old.xml","id":"Old"},
            {"k":"MBC 1","url":"https://example.com/g.xml","id":"x"},
            {"k":"1111111111111111","url":"http://h.example/xmltv.php?username=a&password=b","id":"x"}]}""")
        assertEquals(listOf("0123456789abcdef", "fedcba9876543210"), f.map { it.k })
        assertEquals("MBC1.ae", f[0].id)
        assertEquals(null, f[1].url)
    }

    @Test fun moreLoginShapesNeverLeaveTheTv() {
        assertFalse(LibraryGuides.isPublic("http://host.example:8080/get.php?username=a&password=b&type=m3u"))
        assertFalse(LibraryGuides.isPublic("http://host.example/panel_api.php"))
        assertFalse(LibraryGuides.isPublic("https://example.com/epg.xml?u=a&p=b"))
        assertFalse(LibraryGuides.isPublic("https://example.com/epg/a8f3k2j9x7q1w5e6r4t2/guide.xml"))
        assertTrue(LibraryGuides.isPublic("https://al7omed.github.io/bein-epg/guide.xml"))
        assertTrue(LibraryGuides.isPublic("https://epgshare01.online/epgshare01/epg_ripper_ALJAZEERA1.xml.gz"))
    }

    @Test fun anotherFamilyGetsOtherKeysAndNoCodeGivesNone() {
        assertTrue(LibraryGuides.keyOf("lfolder1", "name:mbc1@ae") != LibraryGuides.keyOf("lfolder2", "name:mbc1@ae"))
        assertEquals(null, LibraryGuides.keyOf(org.robolectric.RuntimeEnvironment.getApplication(), "name:mbc1@ae"))
    }
}
