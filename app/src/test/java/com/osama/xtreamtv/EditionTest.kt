package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The edition a copy's name says ([Versions.edition]): the third quick choice on a title's page. */
class EditionTest {

    private fun ed(name: String) = Versions.edition(StreamItem(type = ContentType.MOVIE, id = "1", name = name, image = null, categoryId = null, ext = null, num = null, rating = null))

    @Test fun editionsAreRead() {
        assertEquals("Director's cut", ed("Blade Runner Director's Cut 1982"))
        assertEquals("Director's cut", ed("Kingdom of Heaven (Directors Cut)"))
        assertEquals("Final cut", ed("Blade Runner - The Final Cut"))
        assertEquals("Extended", ed("The Lord of the Rings Extended Edition"))
        assertEquals("Unrated", ed("Step Brothers UNRATED"))
        assertEquals("IMAX", ed("Dune Part Two IMAX 4K"))
        assertEquals("Remastered", ed("Titanic Remastered"))
    }

    @Test fun aNameThatOnlyLooksLikeOneIsNot() {
        assertNull(ed("The Cut"))
        assertNull(ed("Extendedly Yours"))
        assertNull(ed("Heat 1995 1080p"))
    }

    private fun copy(id: String, h: Int, lang: Versions.Lang, dubIn: String? = null) =
        Versions.Copy(StreamItem(type = ContentType.MOVIE, id = id, name = "x", image = null, categoryId = null, ext = null, num = null, rating = null), h, lang, dubIn)

    @Test fun theOriginalLanguageComesFirstThenItsBestQuality() {
        val order = Versions.order(listOf(
            copy("multi", 1080, Versions.Lang.MULTI),
            copy("it", 2160, Versions.Lang.DUBBED, "Italian"),
            copy("ar", 1080, Versions.Lang.DUBBED),
            copy("orig720", 720, Versions.Lang.ORIGINAL),
            copy("orig1080", 1080, Versions.Lang.ORIGINAL),
            copy("sub", 1080, Versions.Lang.SUBTITLED),
        ), emptyMap()).map { it.item.id }
        assertEquals(listOf("orig1080", "orig720", "sub", "multi", "ar", "it"), order)
    }

    @Test fun aDubSaysItsLanguage() {
        assertEquals("Italian dubbed", Versions.labelOf(copy("it", 0, Versions.Lang.DUBBED, "Italian"), "English"))
        assertEquals("Arabic dubbed", Versions.labelOf(copy("ar", 0, Versions.Lang.DUBBED), "English"))
        assertEquals("English", Versions.labelOf(copy("o", 0, Versions.Lang.ORIGINAL), "English"))
        assertEquals("English & French", Versions.labelOf(copy("m", 0, Versions.Lang.MULTI, "French"), "English"))
        assertEquals("Several languages", Versions.labelOf(copy("m", 0, Versions.Lang.MULTI), "English"))
    }
}
