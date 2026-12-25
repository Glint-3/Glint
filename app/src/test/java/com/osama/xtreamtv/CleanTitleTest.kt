package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Test

/** Clean titles drop the release year only when it is the year, never a number that is part of the name. */
class CleanTitleTest {
    @Test
    fun yearThatMatchesGoes() {
        assertEquals("Interstellar", Versions.clean("Interstellar 2014", "2014"))
        assertEquals("Memento", Versions.clean("Memento 2000", "2001"))
        assertEquals("Memento", Versions.clean("Memento (2000)", "2000-10-11"))
        assertEquals("Dune", Versions.clean("Dune - 2021", "2021"))
    }

    @Test
    fun numberInTheNameStays() {
        assertEquals("Blade Runner 2049", Versions.clean("Blade Runner 2049", "2017"))
        assertEquals("Wonder Woman 1984", Versions.clean("Wonder Woman 1984", "2020"))
        assertEquals("1917", Versions.clean("1917", "2019"))
        assertEquals("2012", Versions.clean("2012", "2009"))
    }

    @Test
    fun codeInLookAlikeBarsGoes() {
        assertEquals("House of the Dragon", Versions.clean("IFRI House of the Dragon", "2022"))
        assertEquals("House of the Dragon", Versions.clean("|FR| House of the Dragon", "2022"))
        assertEquals("House of the Dragon", Versions.clean("ǀFRǀ House of the Dragon", "2022"))
        assertEquals("House of the Dragon", Versions.clean("｜FR｜ House of the Dragon", "2022"))
        assertEquals("ITIS Something", Versions.clean("ITIS Something", null))
    }

    @Test
    fun versionTagGoes() {
        assertEquals("The Odyssey", Versions.clean("The Odyssey v.3", null))
        assertEquals("The Odyssey", Versions.clean("The Odyssey V2", null))
        assertEquals("V for Vendetta", Versions.clean("V for Vendetta", null))
    }

    @Test
    fun cutShortNamesUseTheFullOne() {
        assertEquals(true, Versions.cutShort("The Lord of the Rings", "The Lord of the Rings: The Two Towers"))
        assertEquals(false, Versions.cutShort("The Lord of the Rings: The Two Towers", "The Lord of the Rings: The Two Towers"))
        assertEquals(false, Versions.cutShort("Dune", "Dune"))
        assertEquals(false, Versions.cutShort("It", "It Follows"))
    }

    @Test
    fun yearUnknownOnlyBracketsGo() {
        assertEquals("Memento", Versions.clean("Memento (2000)", null))
        assertEquals("Wonder Woman 1984", Versions.clean("Wonder Woman 1984", null))
    }

    /** The short cut for names with nothing to tidy gives what the rules give: 300,000 names put together from tags, words and signs. */
    @Test fun theShortCutChangesNoAnswer() {
        val words = ("the of The Dune Heat It Ali A I M HD hd Hd SD 4K UHD CAM cam c a m C.A.M ca web Web WEB-DL blu-ray Blu ray dolby vision IMAX hdr DV multi Multi " +
            "dub Dub Dubbed Redubbed dublaj Dublin arabic Arabic sub Sub Subway subbed altyazili türkçe Türkce tr TR EN en EG AR ARA VIP HBO OSN IFRI IARI III II King's director's cut Director's " +
            "Cut extended Extended edition version unrated Uncut theatrical dual audio amp & &amp; Café Élan ñandú straße ıssız 2 3D 1917 (2019) 2023 [EN] (EN) |EN| | - – : , ! ? . _ ★ x265 v2 remux final " +
            "فيلم مسلسل عربي تركي مدبلج مترجم نسخة بالمصري الاصلية أصلية بيومي أفندي Война 鬼 vostfr VF vff doc proper custom").split(' ')
        val signs = listOf(" ", " ", " ", " ", " ", " ", "  ", "-", ": ", ", ", " - ", ".", "", "'", "\t")
        val r = java.util.Random(25); var short = 0; var tidied = 0
        repeat(300_000) {
            val b = StringBuilder()
            repeat(1 + r.nextInt(5)) { i -> if (i > 0) b.append(signs[r.nextInt(signs.size)]); b.append(words[r.nextInt(words.size)]) }
            val name = b.toString()
            if (Versions.nothingToTidy(name)) {
                short++
                for (y in listOf(null, "2023")) org.junit.Assert.assertEquals("[$name] $y", name to null, Versions.cleanedNow(name, y))
            } else tidied++
        }
        org.junit.Assert.assertTrue("$short short, $tidied tidied", short > 20_000 && tidied > 20_000)
    }
}
