package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.StringReader

class XmlTvTest {

    private fun read(xml: String, max: Long = 10_000_000): Triple<List<XmlTv.Channel>, List<XmlTv.Programme>, XmlTv.Counts> {
        val ch = ArrayList<XmlTv.Channel>(); val pr = ArrayList<XmlTv.Programme>()
        val c = XmlTv.read(StringReader(xml), max, { ch.add(it) }, { pr.add(it) })
        return Triple(ch, pr, c)
    }

    private val sample = """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE tv SYSTEM "xmltv.dtd">
<!-- a comment <programme> inside -->
<tv generator-info-name="test">
  <channel id="MBC1.ae">
    <display-name lang="en">MBC 1</display-name>
    <display-name lang="ar">إم بي سي 1</display-name>
    <icon src="http://example.invalid/mbc1.png"/>
  </channel>
  <channel id="beINSports1.qa"><display-name>beIN Sports 1 HD</display-name></channel>
  <programme start="20261127180000 +0300" stop="20261127193000 +0300" channel="MBC1.ae">
    <title lang="en">News &amp; Weather</title>
    <title lang="ar">الأخبار</title>
    <desc>Today&apos;s &#x41;&#66; report</desc>
    <category>News</category>
  </programme>
  <programme start="20261127193000 +0300" stop="20261127193000 +0300" channel="MBC1.ae"><title>Zero length</title></programme>
  <programme start="20261127150000" stop="20261127170000" channel="beINSports1.qa"><title><![CDATA[Match <live>]]></title></programme>
  <programme start="bad" stop="20261127170000" channel="beINSports1.qa"><title>Bad time</title></programme>
</tv>"""

    @Test fun readsChannelsAndProgrammes() {
        val (ch, pr, c) = read(sample)
        assertEquals(listOf("MBC1.ae", "beINSports1.qa"), ch.map { it.id })
        assertEquals(listOf("MBC 1", "إم بي سي 1"), ch[0].names)
        assertEquals(2, pr.size)
        assertEquals(2, c.channels)
        val news = pr[0]
        assertEquals("News & Weather", news.title)              // the first title only
        assertEquals("Today's AB report", news.description)
        assertEquals("News", news.category)
        assertEquals(5400L, news.end - news.start)
        assertEquals("Match <live>", pr[1].title)
    }

    @Test fun timesWithZones() {
        // 18:00 at +03:00 is 15:00 UTC; with no zone the time is UTC.
        assertEquals(XmlTv.time("20261127150000"), XmlTv.time("20261127180000 +0300"))
        assertEquals(XmlTv.time("20261127150000"), XmlTv.time("202611271500 +0000"))
        assertEquals(XmlTv.time("20261127150000")!! + 3600, XmlTv.time("20261127150000 -0100"))
        assertEquals(1_795_791_600L, XmlTv.time("20261127150000"))
        assertNull(XmlTv.time("2026"))
        assertNull(XmlTv.time("20261327150000"))
    }

    @Test fun commentsEndingWithExtraDashesAndManyInARow() {
        // "--->" closes a comment (review 27 Nov), and thousands of comments in a row do not deepen the stack.
        val many = "<!--x-->".repeat(20_000)
        val xml = """<tv>$many<!-- a ---><channel id="x"><display-name>Name</display-name></channel><!-- b --></tv>"""
        val (ch, _, _) = read(xml)
        assertEquals(listOf("x"), ch.map { it.id })
    }

    @Test fun neverUsesTheFilesOwnEntities() {
        val xml = """<!DOCTYPE tv [ <!ENTITY big "AAAAAAAAAA"> <!ENTITY ext SYSTEM "file:///etc/passwd"> ]>
<tv><channel id="x"><display-name>&ext;&big;Name</display-name></channel></tv>"""
        val (ch, _, _) = read(xml)
        assertEquals(listOf("&ext;&big;Name"), ch[0].names)
    }

    @Test fun stopsAtTheLimit() {
        val (_, pr, c) = read(sample, max = 300)
        assertTrue(c.stoppedAtLimit)
        assertTrue(pr.isEmpty())
    }

    @Test fun brokenFileGivesWhatCameBefore() {
        val (ch, pr, _) = read(sample.substringBefore("<programme start=\"20261127150000\"") + "<programme start=\"2026")
        assertEquals(2, ch.size)
        assertEquals(1, pr.size)
    }
}
