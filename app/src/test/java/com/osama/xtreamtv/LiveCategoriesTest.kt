package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveCategoriesTest {

    @Test fun qualityAndServerWordsGo() {
        assertEquals("beIN SPORT", LiveCategories.cleanName("beIN SPORT FHD"))
        assertEquals("beIN Sports", LiveCategories.cleanName("beIN Sports Vega"))
        assertEquals("beIN Sports", LiveCategories.cleanName("beIN Sports Low"))
        assertEquals("HD", LiveCategories.cleanName("HD"))            // nothing else left: the name stays
    }

    @Test fun mergesOnlyWhatDiffersByQuality() {
        val cats = listOf(
            Triple("1", "beIN SPORT FHD", listOf("a", "b")),
            Triple("2", "beIN SPORT HD", listOf("b", "c")),
            Triple("3", "beIN Sports Vega", listOf("d")),
            Triple("4", "beIN Sports English", listOf("e")),
            Triple("5", "beIN MEDIA HD", listOf("f")),
            Triple("6", "beIN MEDIA FHD", listOf("f", "g")),
            Triple("7", "beIN Sports Xtra", listOf("h")),
        )
        val m = LiveCategories.merge(cats)
        assertEquals(listOf("beIN SPORT", "beIN Sports English", "beIN MEDIA", "beIN Sports Xtra"), m.map { it.second })
        assertEquals(listOf("a", "b", "c", "d"), m[0].third)          // Sport + Sports + Vega: one, each channel once
        assertEquals("1", m[0].first)                                  // the first one's place and id
        assertEquals(listOf("f", "g"), m[2].third)
    }

    @Test fun categoriesGoAToZ() {
        val names = listOf("Sports 10", "beIN Sport", "Arabic News", "sports 2", "Émirats", "أفلام", "Kids", "Sports 1")
        val order = LiveCategories.aToZ(names).map { names[it] }
        assertEquals(listOf("Arabic News", "beIN Sport", "Émirats", "Kids", "Sports 1", "sports 2", "Sports 10", "أفلام"), order)
        val cats = listOf(Triple("1", "Zee", listOf("a")), Triple("2", "Apple", listOf("b")))
        assertEquals(listOf("2", "1"), LiveCategories.sorted(cats).map { it.first })
    }

    @Test fun categoryNamesWithoutCodes() {
        fun shown(raw: String) = LiveCategories.shownName(raw) { CategoryMap.read(it, ContentType.LIVE).name }
        assertEquals("Africa Dstv", shown("AF| DSTV"))
        assertEquals("Albania Films", shown("AL| ALBANIA FILMS"))
        assertEquals("UK Sports", shown("UK| SPORTS"))
        assertEquals("United Kingdom", shown("UK| UNITED KINGDOM"))
        assertEquals("Greece TV", shown("GR| GREECETV"))
        assertEquals("Canada French", shown("CAN| CANADA | FRENCH"))
        assertEquals("Shahid TV", shown("AR| SHAHID TV"))
        assertEquals("Alkass", shown("ALKASS SD&HD&FHD"))
    }

    @Test fun vegaIsACopy() {
        assertEquals(Channels.read("beIN Sport 2").key, Channels.read("beIN Sport 2 Vega").key)
    }

    @Test fun gluedQualityMarksAreCopies() {
        assertEquals(Channels.read("beIN SPORTS 1Xtra").key, Channels.read("beIN SPORTS 1Xtra HD720").key)
        assertEquals(Channels.read("KSA SPORTS 2").key, Channels.read("KSA SPORTS2FHD").key)
        // A mark glued in front of the channel number (4 Dec, the owner's TV): one channel, the name without it.
        assertEquals(Channels.read("beIN Sport HD 1").key, Channels.read("beIN Sport SD1").key)
        assertEquals("beIN Sport 1", Channels.read("beIN Sport SD1").name)
        assertEquals(480, Channels.read("beIN Sport SD1").height)
        assertEquals("beIN Xtra 1", Channels.read("beIN Xtra SD1").name)
        assertEquals(Channels.read("beIN Sport 1").key, Channels.read("beIN Sport 1 Q").key)
        assertEquals("canal q", Channels.read("Canal Q").key)
    }

    @Test fun cleanNames() {
        assertEquals("beIN Sport Max 5", Channels.clean("BeIN SPORT Max5"))
        assertEquals("beIN Sports Xtra 1", Channels.clean("beIN SPORTS 1Xtra"))
        assertEquals("KSA Sports 2", Channels.clean("KSA SPORTS2"))
        assertEquals("MBC 1", Channels.clean("MBC1"))
        assertEquals("2M", Channels.clean("2M"))
    }

    @Test fun aCountryAddedToANameIsAWord() {
        val copies = listOf(Channels.Source("a", "Af | DSTV: Travel Channel HD"), Channels.Source("r", "Ro: Travel Channel"), Channels.Source("p", "PL: Travel Channel"))
        assertEquals(setOf("Travel Channel Africa", "Travel Channel Romania", "Travel Channel Poland"), Channels.group(copies) { _, _ -> true }.map { it.name }.toSet())
        // A name that already says its country gets nothing added.
        val libya = listOf(Channels.Source("l", "Ly| Libya Sport 2 HD"), Channels.Source("p", "Ps| Libya Sport 2"))
        assertTrue(Channels.group(libya) { _, _ -> true }.any { it.name == "Libya Sport 2" })
    }

    @Test fun untaggedMajorityStaysApartFromATaggedFeed() {
        val copies = (1..9).map { Channels.Source("a$it", "beIN Sport 1") } + listOf(Channels.Source("f1", "beIN Sport 1 FR"), Channels.Source("f2", "FR: beIN Sport 1"))
        val g = Channels.group(copies) { _, _ -> true }
        assertEquals(2, g.size)
        assertEquals(setOf("beIN Sport 1", "beIN Sport 1 French"), g.map { it.name }.toSet())
        assertEquals(9, g.first { it.region == null }.copies.size)
        // A few untagged copies still join the country most copies name.
        val few = listOf(Channels.Source("u1", "Discovery"), Channels.Source("k1", "UK: Discovery"), Channels.Source("k2", "UK: Discovery HD"))
        assertEquals(1, Channels.group(few) { _, _ -> true }.size)
    }
}
