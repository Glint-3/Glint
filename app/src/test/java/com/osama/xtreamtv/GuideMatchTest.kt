package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GuideMatchTest {

    /** Our channel as the Live TV grouping makes it, from a provider name. */
    private fun ours(name: String): GuideMatch.Ours {
        val f = Channels.read(name)
        return GuideMatch.Ours("name:${f.key}" + (f.region?.let { "@$it" } ?: ""), f.key, f.region)
    }

    private fun linkOf(result: Map<String, List<GuideMatch.Link>>, o: GuideMatch.Ours): Pair<String, GuideMatch.Link>? =
        result.entries.firstNotNullOfOrNull { (id, links) -> links.firstOrNull { it.guideId == o.guideId && it.rank == 0 }?.let { id to it } }

    private val guide = listOf(
        GuideMatch.Theirs(0, "MBC1.ae", listOf("MBC 1")),
        GuideMatch.Theirs(0, "beINSports1.qa", listOf("beIN Sports 1 HD")),
        GuideMatch.Theirs(0, "beINSportsEnglish1.qa", listOf("beIN Sports English 1")),
        GuideMatch.Theirs(0, "AlJazeera.Arabic.net", listOf("Al Jazeera Arabic")),
        GuideMatch.Theirs(0, "AbuDhabiSports1.ae", listOf("Abu Dhabi Sports 1")),
        GuideMatch.Theirs(0, "NickJr.ro", listOf("Nick Jr")),
        GuideMatch.Theirs(0, "Eurosport2.de", listOf("Eurosport 2")),
    )

    @Test fun providersShortMarkInFront() {
        // Owner, 4 Dec: "L: Roya" and "L: Jordan Sports" had no guide although the family guide lists both.
        assertEquals(Channels.read("Roya TV").key, Channels.read("L: Roya TV").key)
        assertEquals(null, Channels.read("L: Roya").region)
        assertEquals("AR", Channels.read("AR: Roya").region)            // a country label still says the country
        // More of the owner's marks (4 Dec): gone from the name; a country one still says the country.
        assertEquals(Channels.read("Family Box Info").key, Channels.read("Local: Family Box Info 4K").key)
        assertEquals(Channels.read("Cartoon Network").key, Channels.read("Kids | VIP: Cartoon Network HD").key)
        assertEquals("PS", Channels.read("Ps| Nablus Live").region)
        assertEquals("nablus live", Channels.read("Ps| Nablus Live").key)
        assertEquals(Channels.read("7+").key, Channels.read("Sw: 7+ FHD").key)
        assertEquals("TELEMAX", Channels.read("Arg: TELEMAX :)").name)
        val theirs = listOf(GuideMatch.Theirs(1, "RoyaTV.jo", listOf("Roya TV HD")), GuideMatch.Theirs(1, "JordanSport.jo", listOf("Jordan Sport HD")))
        val r = ours("L: Roya"); val j = ours("L: Jordan Sports")
        val m = GuideMatch.match(listOf(r, j), theirs)
        assertEquals("1|RoyaTV.jo", linkOf(m, r)!!.first)
        assertEquals("1|JordanSport.jo", linkOf(m, j)!!.first)
    }

    @Test fun arabicFileTwinsAndForeignChannels() {
        // Owner's family guide, 4 Dec: "en:" says English titles, not an English channel; ".ae" on TRT World is the file's.
        val theirs = listOf(
            GuideMatch.Theirs(0, "en:.Abu.Dhabi.Sports.1.ae", listOf("en: Abu Dhabi Sports 1")),
            GuideMatch.Theirs(0, "TRT.World.ae", listOf("TRT World")),
        )
        val ad = ours("AR: Abu Dhabi Sports 1"); val trt = ours("TR: TRT World")
        val m = GuideMatch.match(listOf(ad, trt), theirs)
        assertEquals("0|en:.Abu.Dhabi.Sports.1.ae", linkOf(m, ad)!!.first)
        assertEquals("0|TRT.World.ae", linkOf(m, trt)!!.first)
        // Arabic programmes stay with Arabic channels: the French France 24 does not take the Arabic one's.
        val f24 = ours("FR: France 24")
        assertEquals(null, linkOf(GuideMatch.match(listOf(f24), listOf(GuideMatch.Theirs(0, "France24.Arabic.ae", listOf("France 24 Arabic")))), f24))
    }

    @Test fun theFirstOfANumberedSet() {
        val k1 = ours("EG: Al Kahera Wal Nas 1"); val k2 = ours("EG: Al Kahera Wal Nas 2")
        val m = GuideMatch.match(listOf(k1, k2), listOf(GuideMatch.Theirs(0, "AlKaheraWalNas.eg", listOf("Al Kahera Wal Nas"))))
        assertEquals("0|AlKaheraWalNas.eg", linkOf(m, k1)!!.first)
        assertEquals(null, linkOf(m, k2))      // the second one is another channel
    }

    @Test fun exactName() {
        val o = ours("AR: MBC 1 FHD")
        val (id, link) = linkOf(GuideMatch.match(listOf(o), guide), o)!!
        assertEquals("0|MBC1.ae", id)
        assertEquals(GuideMatch.How.EXACT, link.how)
    }

    @Test fun gluedAndFillerWords() {
        val o = ours("AR| MBC1 HD")
        assertEquals("0|MBC1.ae", linkOf(GuideMatch.match(listOf(o), guide), o)!!.first)
        val j = ours("AR: AlJazeera")
        assertEquals("0|AlJazeera.Arabic.net", linkOf(GuideMatch.match(listOf(j), guide), j)!!.first)
    }

    @Test fun arabicBeinIsNotEnglishBein() {
        val o = ours("AR: beIN Sports 1 FHD")
        assertEquals("0|beINSports1.qa", linkOf(GuideMatch.match(listOf(o), guide), o)!!.first)
        val en = ours("beIN Sports English 1")
        assertEquals("0|beINSportsEnglish1.qa", linkOf(GuideMatch.match(listOf(en), guide), en)!!.first)
    }

    @Test fun alias() {
        val o = ours("AR: AD Sports 1 HD")
        val (id, link) = linkOf(GuideMatch.match(listOf(o), guide), o)!!
        assertEquals("0|AbuDhabiSports1.ae", id)
        assertEquals(GuideMatch.How.ALIAS, link.how)
    }

    @Test fun countryCheckStopsAWrongFeed() {
        // An Arabic Nick Jr must not take the Romanian guide; a German Eurosport is not the French one.
        val nick = ours("AR: Nick Jr")
        assertNull(linkOf(GuideMatch.match(listOf(nick), guide), nick))
        val fr = ours("FR: Eurosport 2")
        assertNull(linkOf(GuideMatch.match(listOf(fr), guide), fr))
        val de = ours("DE: Eurosport 2")
        assertEquals("0|Eurosport2.de", linkOf(GuideMatch.match(listOf(de), guide), de)!!.first)
    }

    @Test fun timeshiftCopyTakesTheMainGuideLater() {
        val o = ours("AR: MBC 1 +2")
        val (id, link) = linkOf(GuideMatch.match(listOf(o), guide), o)!!
        assertEquals("0|MBC1.ae", id)
        assertEquals(GuideMatch.How.TIMESHIFT, link.how)
        assertEquals(7200L, link.shiftSeconds)
    }

    @Test fun earlierAddressWinsATie() {
        val two = guide + GuideMatch.Theirs(1, "MBC1.alt", listOf("MBC 1"))
        val first = listOf(GuideMatch.Theirs(1, "MBC1.alt", listOf("MBC 1"))) + guide
        val o = ours("AR: MBC 1")
        assertEquals("0|MBC1.ae", linkOf(GuideMatch.match(listOf(o), two), o)!!.first)
        assertEquals("0|MBC1.ae", linkOf(GuideMatch.match(listOf(o), first), o)!!.first)
    }

    @Test fun neverAGuess() {
        // "close enough" spelling is never used: OTV is not MTV.
        val o = ours("LB: OTV")
        assertNull(linkOf(GuideMatch.match(listOf(o), guide + GuideMatch.Theirs(0, "MTV.lb", listOf("MTV Lebanon"))), o))
    }

    @Test fun loginAddressesStayOnTheTv() {
        assertTrue(GuideSources.hasLogin("http://host.invalid:8080/xmltv.php?username=a&password=b"))
        assertTrue(GuideSources.hasLogin("https://user:pw@host.invalid/guide.xml"))
        assertTrue(!GuideSources.hasLogin("https://epgshare01.online/epgshare01/epg_ripper_AE1.xml.gz"))
    }

    @Test fun fileLikeGuideNames() {
        // epgshare01's beIN file names its channels like files (27 Nov).
        assertEquals("beIN SPORTS 6", GuideMatch.tidyName("beIN_SPORTS6_DIGITAL_Mono-d-1_AR"))
        assertEquals("beINSPORTS 8", GuideMatch.tidyName("logos-_beINSPORTS8_AR"))
        assertEquals("beIN SPORTS XTRA 04", GuideMatch.tidyName("beIN_SPORTS_XTRA_04_bein.com_AR"))
        val guide6 = listOf(GuideMatch.Theirs(0, "beIN_SPORTS6_DIGITAL_Mono-d-1_AR.bein", listOf("beIN_SPORTS6_DIGITAL_Mono-d-1_AR")))
        val o = ours("beIN Sport HD6")
        assertEquals("0|beIN_SPORTS6_DIGITAL_Mono-d-1_AR.bein", linkOf(GuideMatch.match(listOf(o), guide6), o)!!.first)
    }

    @Test fun arabicOnlyGuideNames() {
        assertEquals("rotana cinema masr", GuideMatch.latinOf("ar: روتانا سينما مصر"))
        assertEquals("abu dhabi sports 1", GuideMatch.latinOf("ar: أبوظبي الرياضية 1"))
        assertNull(GuideMatch.latinOf("ar: كلمة غير معروفة"))      // an unknown word: no guess
        val g = listOf(GuideMatch.Theirs(0, "ar:.سبيستون.ae", listOf("ar: سبيستون")))
        val o = ours("AR: Spacetoon")
        assertEquals("0|ar:.سبيستون.ae", linkOf(GuideMatch.match(listOf(o), g), o)!!.first)
    }

    @Test fun arabicTitlesFirstWhenChosen() {
        val twins = listOf(GuideMatch.Theirs(0, "MBC1.ae", listOf("MBC 1")), GuideMatch.Theirs(0, "ar:.إم.بي.سي.1.ae", listOf("ar: MBC 1")))
        val o = ours("AR: MBC 1")
        assertEquals("0|ar:.إم.بي.سي.1.ae", linkOf(GuideMatch.match(listOf(o), twins, preferArabic = true), o)!!.first)
        assertEquals("0|MBC1.ae", linkOf(GuideMatch.match(listOf(o), twins, preferArabic = false), o)!!.first)
        // The other twin is kept as the second choice (used when the first has no programmes).
        val all = GuideMatch.match(listOf(o), twins).values.flatten().filter { it.guideId == o.guideId }
        assertEquals(listOf(0, 1), all.map { it.rank }.sorted())
        // beIN's _AR / _EN twins are titles' languages, not two countries: both fit an Arabic channel.
        val bein = listOf(GuideMatch.Theirs(0, "b_EN", listOf("beIN_SPORTS1_DIGITAL_Mono_EN")), GuideMatch.Theirs(0, "b_AR", listOf("beIN_SPORTS1_DIGITAL_Mono_AR")))
        val b = ours("AR: beIN Sports 1")
        assertEquals("0|b_AR", linkOf(GuideMatch.match(listOf(b), bein, true), b)!!.first)
        assertEquals("0|b_EN", linkOf(GuideMatch.match(listOf(b), bein, false), b)!!.first)
    }

    @Test fun englishFeedNamedEn() {
        val g = listOf(GuideMatch.Theirs(0, "8C1EC4FC", listOf("beIN SPORTS EN 1")))
        val o = ours("beIN Sport English 1")
        assertEquals("0|8C1EC4FC", linkOf(GuideMatch.match(listOf(o), g), o)!!.first)
    }

    @Test fun fillerSchedulesAreNotUsed() {
        // TV walk, 4 Dec: one made-up schedule copied onto different channels of the public Gulf file.
        val g = listOf(
            GuideMatch.Theirs(0, "Al.Nas.ae", listOf("Al Nas")),
            GuideMatch.Theirs(0, "Misr.Quran.Kareem.ae", listOf("Misr Quran Kareem")),
            GuideMatch.Theirs(0, "Alfath.TV.ae", listOf("Alfath TV")),
            GuideMatch.Theirs(0, "MBC1.ae", listOf("MBC 1")),
            GuideMatch.Theirs(0, "MBC1.ae@SD", listOf("MBC 1 SD")),      // one channel listed twice: keeps it
            GuideMatch.Theirs(0, "Closed.A.ae", listOf("Channel A")),     // too few to call filler
            GuideMatch.Theirs(0, "Closed.B.ae", listOf("Channel B")),
            GuideMatch.Theirs(0, "Rotana.Cinema.ae", listOf("Rotana Cinema")),
        )
        val lists = mapOf(
            "0|Al.Nas.ae" to (42L to 153), "0|Misr.Quran.Kareem.ae" to (42L to 153), "0|Alfath.TV.ae" to (42L to 153),
            "0|MBC1.ae" to (7L to 105), "0|MBC1.ae@SD" to (7L to 105),
            "0|Closed.A.ae" to (9L to 2), "0|Closed.B.ae" to (9L to 2),
            "0|Rotana.Cinema.ae" to (42L to 152),
        )
        assertEquals(setOf("0|Al.Nas.ae", "0|Misr.Quran.Kareem.ae", "0|Alfath.TV.ae"), GuideMatch.fillers(g, lists))
    }

    @Test fun arabicTitlesCopyWinsWhenFoundOnlyOneWay() {
        // 4 Dec: Saudia Quran took "Saudi.Quran.TV.HD.ae" (filler) though the Arabic-titles copy is the real one.
        val arabicName = "ar: القرآن الكريم السعودية"
        val g = listOf(
            GuideMatch.Theirs(0, "Saudi.Quran.TV.HD.ae", listOf("Saudi Quran TV HD")),
            GuideMatch.Theirs(0, "en:.Saudi.Quran.ae", listOf("en: Saudi Quran")),
            GuideMatch.Theirs(0, "ar:.sq.ae", listOf(arabicName)),
        )
        val o = ours("AR: Saudia Quran")
        assertEquals("0|ar:.sq.ae", linkOf(GuideMatch.match(listOf(o), g, true), o)!!.first)
        // Arabic titles off: the English-titles copy first.
        assertEquals("0|en:.Saudi.Quran.ae", linkOf(GuideMatch.match(listOf(o), g, false), o)!!.first)
    }
}
