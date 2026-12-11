package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GuideFixesTest {

    private val u = "https://guide.invalid/a.xml.gz"
    private val all = listOf(
        GuideFixes.GuideChannel(u, "beIN_SPORTS2_DIGITAL_Mono_AR.bein", listOf("beIN_SPORTS2_DIGITAL_Mono_AR"), 46),
        GuideFixes.GuideChannel(u, "beIN_SPORTS3_DIGITAL_Mono_AR.bein", listOf("beIN_SPORTS3_DIGITAL_Mono_AR"), 55),
        GuideFixes.GuideChannel(u, "beIN_SPORTS2_DIGITAL_Mono_EN.bein", listOf("beIN_SPORTS2_DIGITAL_Mono_EN"), 0),
        GuideFixes.GuideChannel(u, "MBC1.ae", listOf("MBC 1"), 40),
        GuideFixes.GuideChannel(u, "beINSportsHD.ae", listOf("beIN Sports HD"), 90),
        GuideFixes.GuideChannel(u, "ar:.سبيستون.ae", listOf("ar: سبيستون"), 30),
    )

    @Test fun suggestsTheSameNumberFirstWithProgrammesFirst() {
        // "beIN Sport 2 Vega": the provider's label "Vega" stopped the automatic link; the chooser still offers beIN 2.
        val s = GuideFixes.suggest("beIN Sport 2 Vega", all)
        assertEquals("beIN_SPORTS2_DIGITAL_Mono_AR.bein", s.first().id)
        assertTrue(s.none { it.id.startsWith("beIN_SPORTS3") })     // another number: never offered
        // The same number first (the empty twin after its full one), a channel with no number after them.
        assertEquals(listOf("beIN_SPORTS2_DIGITAL_Mono_AR.bein", "beIN_SPORTS2_DIGITAL_Mono_EN.bein", "beINSportsHD.ae"), s.take(3).map { it.id })
    }

    @Test fun searchFindsArabicNamesByEnglishWords() {
        assertEquals(listOf("ar:.سبيستون.ae"), GuideFixes.search("spacetoon", all).map { it.id })
        assertEquals(listOf("MBC1.ae"), GuideFixes.search("mbc", all).map { it.id })
        assertTrue(GuideFixes.search("m", all).isEmpty())            // one letter: nothing yet
    }

    @Test fun shownNamesAreTidy() {
        assertEquals("beIN SPORTS 2", GuideFixes.shownName(all[0]))
    }
}
