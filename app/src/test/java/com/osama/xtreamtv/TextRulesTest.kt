package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** One rule for comparing, sorting and searching names (fd12): English, Arabic and Turkish. */
class TextRulesTest {

    // ---- fold -----------------------------------------------------------------------------------

    @Test
    fun foldEnglish() {
        assertEquals("the godfather part ii", TextRules.fold("The Godfather: Part II"))
        assertEquals("spider man no way home", TextRules.fold("Spider-Man: No Way Home"))
        assertEquals("oceans eleven", TextRules.fold("Ocean's Eleven"))
        assertEquals("oceans eleven", TextRules.fold("Ocean’s Eleven"))
        assertEquals("fast and furious", TextRules.fold("Fast & Furious"))
        assertEquals("wall e", TextRules.fold("  WALL·E  "))
        assertEquals("s w a t", TextRules.fold("S.W.A.T."))
        assertEquals("", TextRules.fold(" ... "))
        assertEquals("", TextRules.fold(""))
    }

    @Test
    fun foldAccents() {
        assertEquals("amelie", TextRules.fold("Amélie"))
        assertEquals("amelie", TextRules.fold("Amélie"))   // the accent written as its own sign
        assertEquals("strasse", TextRules.fold("Straße"))
        assertEquals("leon", TextRules.fold("LÉON"))
        assertEquals("smorrebrod", TextRules.fold("Smørrebrød"))
        assertEquals("москва", TextRules.fold("Москва"))
    }

    @Test
    fun foldTurkish() {
        assertEquals("istanbul kirmizisi", TextRules.fold("İstanbul Kırmızısı"))
        assertEquals("istanbul", TextRules.fold("ISTANBUL"))
        assertEquals("isik", TextRules.fold("IŞIK"))
        assertEquals("isik", TextRules.fold("ışık"))
        assertEquals("cukur", TextRules.fold("Çukur"))
        assertEquals("dirilis ertugrul", TextRules.fold("Diriliş: Ertuğrul"))
        assertEquals("oyle bir gecer zaman ki", TextRules.fold("Öyle Bir Geçer Zaman Ki"))
        assertEquals("istanbul", TextRules.fold("i̇stanbul"))   // what lower-casing İ leaves behind
        assertTrue(TextRules.same("İSTANBUL", "istanbul"))
    }

    @Test
    fun foldArabic() {
        assertEquals("الرساله", TextRules.fold("الرِّسَالَة"))          // small marks go, ة as ه
        assertEquals("احمد", TextRules.fold("أحمد"))
        assertEquals("اسماعيل", TextRules.fold("إسماعيل"))
        assertEquals("ادم", TextRules.fold("آدم"))
        assertEquals("مستشفي", TextRules.fold("مستشفى"))                // ى as ي
        assertEquals("محمد", TextRules.fold("محـــمد"))                  // the stretch line
        assertEquals("الجزء 2", TextRules.fold("الجزء ٢"))
        assertEquals("الرساله", TextRules.fold("‏الرسالة‎"))   // unseen direction marks
        assertEquals("باب الحاره 10", TextRules.fold("باب الحارة: ١٠"))
        assertEquals("كتاب", TextRules.fold("کتاب"))                // the Persian kaf
        assertEquals("لا", TextRules.fold("ﻻ"))                     // lam and alef joined as one sign
        assertTrue(TextRules.same("أَحْمَد", "احمد"))
    }

    // ---- sortKey --------------------------------------------------------------------------------

    @Test
    fun sortOrder() {
        val names = listOf(
            "Zodiac", "The Godfather", "الرسالة", "A Beautiful Mind", "101 Dalmatians", "An Education", "Fast Five",
            "2 Fast 2 Furious", "أحمد", "10 Things I Hate About You", "Çukur", "İstanbul", "باب الحارة",
        )
        assertEquals(
            listOf(
                "2 Fast 2 Furious", "10 Things I Hate About You", "101 Dalmatians",
                "A Beautiful Mind", "Çukur", "An Education", "Fast Five", "The Godfather", "İstanbul", "Zodiac",
                "أحمد", "باب الحارة", "الرسالة",
            ),
            TextRules.sorted(names) { it },
        )
        assertEquals(TextRules.sorted(names) { it }, names.sortedWith { a, b -> TextRules.compare(a, b) })
    }

    @Test
    fun numbersByValue() {
        assertEquals(
            listOf("Rocky", "Rocky 2", "Rocky 010", "Rocky 10", "Rocky 100", "Rocky Balboa"),
            TextRules.sorted(listOf("Rocky 100", "Rocky Balboa", "Rocky 10", "Rocky", "Rocky 010", "Rocky 2")) { it },
        )
        assertEquals(listOf("الجزء ٢", "الجزء 10"), TextRules.sorted(listOf("الجزء 10", "الجزء ٢")) { it })
    }

    @Test
    fun articlesNotCounted() {
        assertEquals(TextRules.sortKey("Godfather"), TextRules.sortKey("The Godfather"))
        assertEquals(TextRules.sortKey("رسالة"), TextRules.sortKey("الرسالة"))
        // Only in front, and only when a name is left.
        assertEquals("the", TextRules.sortKey("The"))
        assertEquals("a", TextRules.sortKey("A"))
        assertEquals("them", TextRules.sortKey("Them!"))
        assertEquals("anna", TextRules.sortKey("Anna"))
        assertEquals("الي", TextRules.sortKey("إلى"))   // a short word that only looks like "ال"
    }

    // ---- letterOf -------------------------------------------------------------------------------

    @Test
    fun letters() {
        assertEquals("G", TextRules.letterOf("The Godfather"))
        assertEquals("B", TextRules.letterOf("A Beautiful Mind"))
        assertEquals("C", TextRules.letterOf("Çukur"))
        assertEquals("I", TextRules.letterOf("İstanbul"))
        assertEquals("I", TextRules.letterOf("ışık"))
        assertEquals("S", TextRules.letterOf("Şahsiyet"))
        assertEquals("O", TextRules.letterOf("Öyle Bir Geçer Zaman Ki"))
        assertEquals("E", TextRules.letterOf("Éternité"))
        assertEquals("W", TextRules.letterOf("\"Wuthering Heights\""))
        assertEquals("#", TextRules.letterOf("300"))
        assertEquals("#", TextRules.letterOf("Москва"))
        assertEquals("#", TextRules.letterOf("..."))
        assertEquals("#", TextRules.letterOf(""))
    }

    @Test
    fun arabicLetters() {
        assertEquals("ر", TextRules.letterOf("الرسالة"))
        assertEquals("ا", TextRules.letterOf("أحمد"))
        assertEquals("ا", TextRules.letterOf("إلى"))
        assertEquals("ا", TextRules.letterOf("آدم"))
        assertEquals("ب", TextRules.letterOf("باب الحارة"))
        assertEquals("ك", TextRules.letterOf("گرگ"))
        assertEquals("ي", TextRules.letterOf("ئيس"))
        // A name with Arabic in it is filed by its Arabic part, as the strip did before.
        assertEquals("ب", TextRules.letterOf("Bayoumi Afandi بيومي افندي"))
        for (name in listOf("الرسالة", "أحمد", "Zodiac", "300")) {
            val l = TextRules.letterOf(name)
            assertTrue(l, l == "#" || l in TextRules.LATIN_LETTERS || l in TextRules.ARABIC_LETTERS)
        }
        assertEquals(28, TextRules.ARABIC_LETTERS.size)
    }

    // ---- matches and score ----------------------------------------------------------------------

    @Test
    fun matchesWordStarts() {
        assertTrue(TextRules.matches("god", "The Godfather"))
        assertTrue(TextRules.matches("GODFATHER the", "The Godfather"))
        assertTrue(TextRules.matches("way spider", "Spider-Man: No Way Home"))
        assertTrue(TextRules.matches("fast and", "Fast & Furious"))
        assertTrue(TextRules.matches("oceans", "Ocean's Eleven"))
        assertFalse(TextRules.matches("father", "The Godfather"))
        assertFalse(TextRules.matches("spider cat", "Spider-Man: No Way Home"))
        assertFalse(TextRules.matches("", "The Godfather"))
        assertFalse(TextRules.matches(" - ", "The Godfather"))
    }

    @Test
    fun matchesTurkishAndArabic() {
        assertTrue(TextRules.matches("istanbul", "İstanbul Kırmızısı"))
        assertTrue(TextRules.matches("kirmizi", "İstanbul Kırmızısı"))
        assertTrue(TextRules.matches("KIRMIZISI ist", "İstanbul Kırmızısı"))
        assertTrue(TextRules.matches("ISIK", "Işık"))
        assertTrue(TextRules.matches("dirilis", "Diriliş: Ertuğrul"))
        assertTrue(TextRules.matches("احمد", "أحمد حلمي"))
        assertTrue(TextRules.matches("أحمد", "احمد حلمي"))
        assertTrue(TextRules.matches("رسالة", "الرسالة"))        // typed without "ال"
        assertTrue(TextRules.matches("حاره باب", "باب الحارة"))
        assertTrue(TextRules.matches("الرساله", "الرِّسَالَة"))
        assertFalse(TextRules.matches("سالة", "الرسالة"))
    }

    @Test
    fun scoreLevels() {
        assertEquals(TextRules.EXACT, TextRules.score("the godfather", "The Godfather"))
        assertEquals(TextRules.EXACT, TextRules.score("godfather", "The Godfather"))
        assertEquals(TextRules.EXACT, TextRules.score("رسالة", "الرسالة"))
        assertEquals(TextRules.STARTS, TextRules.score("godf", "The Godfather"))
        assertEquals(TextRules.STARTS, TextRules.score("the godfather", "The Godfather Part II"))
        assertEquals(TextRules.WORD, TextRules.score("part godfather", "The Godfather Part II"))
        assertEquals(TextRules.WORD, TextRules.score("kirmizi", "İstanbul Kırmızısı"))
        assertEquals(TextRules.INSIDE, TextRules.score("father", "The Godfather"))
        assertEquals(TextRules.INSIDE, TextRules.score("spiderman", "Spider-Man: No Way Home"))
        assertEquals(TextRules.INSIDE, TextRules.score("swat", "S.W.A.T."))
        assertEquals(TextRules.NONE, TextRules.score("xyz", "The Godfather"))
        assertEquals(TextRules.NONE, TextRules.score("", "The Godfather"))
        assertEquals(TextRules.NONE, TextRules.score("god", ""))
        // The better of two names: the provider's Arabic one and the official English one.
        val q = TextRules.query("message")
        assertEquals(TextRules.STARTS, TextRules.score(q, "الرسالة", "Message, The"))
        assertEquals(TextRules.NONE, TextRules.score(q, "الرسالة", null))
    }

    @Test
    fun searchOrder() {
        val names = listOf("Oh My God", "Godzilla", "The Demigod", "God", "The Godfather", "Zodiac", "Gods of Egypt")
        assertEquals(
            listOf("God", "Godzilla", "The Godfather", "Gods of Egypt", "Oh My God", "The Demigod"),
            TextRules.search(names, "god", name = { it }),
        )
        assertEquals(
            listOf("God", "Godzilla", "The Godfather", "Gods of Egypt", "Oh My God"),
            TextRules.search(names, "god", inside = false, name = { it }),
        )
        assertEquals(emptyList<String>(), TextRules.search(names, "  ", name = { it }))
    }

    // ---- memory and speed -----------------------------------------------------------------------

    @Test
    fun cacheIsBounded() {
        val before = TextRules.cacheLimit
        try {
            TextRules.clearCache()
            TextRules.cacheLimit = 500
            for (i in 0 until 5000) { TextRules.fold("Name $i"); TextRules.sortKey("Name $i") }
            assertTrue("kept ${TextRules.cached()}", TextRules.cached() <= 500)
            assertEquals("name 4999", TextRules.fold("Name 4999"))
        } finally {
            TextRules.cacheLimit = before
            TextRules.clearCache()
        }
    }

    /** 30,000 made-up names (the same every run), about a third each English, Arabic and Turkish. */
    private fun library(seed: Long, count: Int = 30_000): List<String> {
        val en = listOf("The", "A", "Night", "Last", "Return", "of", "King", "Dark", "Summer", "Story", "City", "Lost", "House", "Fast", "Man", "Woman", "Love", "War", "Secret", "Ocean's", "Spider-Man:", "Part", "II", "Rise", "Legend")
        val ar = listOf("الرسالة", "باب", "الحارة", "أحمد", "ليالي", "الحلمية", "مسلسل", "الجزء", "حكاية", "بنت", "إسمها", "ذات", "الهيبة", "عروس", "بيروت", "رأفت", "الهجّان", "مدرسة", "الحب", "قصة", "آخر", "الزير", "سالم", "ضيعة", "ضايعة")
        val tr = listOf("İstanbul", "Kırmızısı", "Diriliş", "Ertuğrul", "Kuruluş", "Osman", "Çukur", "Aşk", "Işık", "Gönül", "Dağı", "Yalı", "Çapkını", "Kızılcık", "Şerbeti", "Öyle", "Bir", "Geçer", "Zaman", "Ki", "Güneşi", "Beklerken", "Sen", "Çal", "Kapımı")
        val r = java.util.Random(seed)
        val out = LinkedHashSet<String>(count * 2)
        while (out.size < count) {
            val words = when (out.size % 3) { 0 -> en; 1 -> ar; else -> tr }
            val sb = StringBuilder()
            repeat(2 + r.nextInt(4)) { if (sb.isNotEmpty()) sb.append(' '); sb.append(words[r.nextInt(words.size)]) }
            if (r.nextInt(3) == 0) sb.append(' ').append(1 + r.nextInt(12))
            if (r.nextInt(4) == 0) sb.append(" (").append(1960 + r.nextInt(66)).append(')')
            if (!out.add(sb.toString())) out.add(sb.append(' ').append(out.size).toString())
        }
        return out.toList()
    }

    private inline fun ms(work: () -> Unit): Double {
        val t = System.nanoTime()
        work()
        return (System.nanoTime() - t) / 1_000_000.0
    }

    @Test
    fun speedOn30000Names() {
        val warm = library(1)
        val names = library(2)
        assertEquals(30_000, names.size)
        TextRules.clearCache()
        // The very first run on a fresh start (it includes the computer getting ready).
        val first = ms { for (n in warm) TextRules.foldNow(n) }
        repeat(3) { for (n in warm) TextRules.foldNow(n) }
        val fold = ms { for (n in names) TextRules.foldNow(n) }
        val foldKept = ms { for (n in names) TextRules.fold(n) }
        val foldAgain = ms { for (n in names) TextRules.fold(n) }
        val keys = ms { for (n in names) TextRules.sortKey(n) }
        var sorted = emptyList<String>()
        val sort = ms { sorted = TextRules.sorted(names) { it } }
        val letters = ms { for (n in names) TextRules.letterOf(n) }
        var hits = 0
        val search = ms { for (q in listOf("ist", "the king", "رسالة", "kirmizi", "حاره باب")) hits += TextRules.search(names, q, name = { it }).size }
        TextRules.clearCache()
        val searchCold = ms { hits += TextRules.search(names, "godfather", name = { it }).size }

        assertEquals(30_000, sorted.size)
        assertTrue(hits > 0)
        for (i in 1 until sorted.size) assertTrue(TextRules.compare(sorted[i - 1], sorted[i]) <= 0)

        val report = buildString {
            append("TextRules on 30,000 names (${names.sumOf { it.length } / names.size} letters on average), this computer\n")
            append(String.format(java.util.Locale.ROOT, "fold, first run after start      %8.1f ms\n", first))
            append(String.format(java.util.Locale.ROOT, "fold, 30,000 new names           %8.1f ms\n", fold))
            append(String.format(java.util.Locale.ROOT, "fold, new names, kept in memory  %8.1f ms\n", foldKept))
            append(String.format(java.util.Locale.ROOT, "fold, the same names again       %8.1f ms\n", foldAgain))
            append(String.format(java.util.Locale.ROOT, "sortKey, 30,000 names            %8.1f ms\n", keys))
            append(String.format(java.util.Locale.ROOT, "A to Z of the whole list         %8.1f ms\n", sort))
            append(String.format(java.util.Locale.ROOT, "letterOf, 30,000 names           %8.1f ms\n", letters))
            append(String.format(java.util.Locale.ROOT, "one search, names in memory      %8.1f ms (average of 5)\n", search / 5))
            append(String.format(java.util.Locale.ROOT, "one search, nothing in memory    %8.1f ms\n", searchCold))
        }
        println(report)
        runCatching { java.io.File("build/reports").apply { mkdirs() }.resolve("text-rules-timing.txt").writeText(report) }
        // Generous: a slow shared computer on GitHub must pass too. A TV is 10 to 20 times slower than a PC.
        assertTrue("folding 30,000 names took $fold ms", fold < 3000)
        TextRules.clearCache()
    }

    @Test fun anArabicNameKeepsTheNumbersBesideItInOrder() {
        assertEquals("12  ·  News One  ·  Sport", TextRules.line(listOf("12", "News One", "Sport")))
        assertEquals("", TextRules.line(emptyList()))
        // Read as the screen reads it: the line runs left to right, and the hours stay in order.
        val name = "الأخبار"
        val line = TextRules.line(listOf(name, "16:00 – 18:00", "5 min left"))
        assertTrue(java.text.Bidi(line, java.text.Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT).baseIsLeftToRight())
        val bidi = java.text.Bidi(line, java.text.Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT)
        for (c in "16:00 – 18:00".indices) assertEquals(0, bidi.getLevelAt(line.indexOf("16:00") + c) % 2)
        assertEquals(name, TextRules.own(name).trim('⁨', '⁩'))
    }
}
