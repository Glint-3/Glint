package com.osama.xtreamtv

/**
 * The hero's one line of facts, the same order on every page (approved 2 Dec, mock-ups hero_1..5):
 * kind, year, genre, language, what the page adds ("8 seasons", "Ended"), length; then the quality's badge.
 * Pure rules, so they are unit-tested; [HomeHero] draws them.
 */
object HeroFacts {
    /** A word and the order it gives way in when the line is full: the smallest goes first, 0 never. */
    class Word(val text: String, val gives: Int)

    const val LENGTH = 1
    const val GENRE = 2
    const val YEAR = 3
    const val CRITICS = 4

    /** [kindSaid]: the page itself says Movies or Series. */
    fun line(isSeries: Boolean, kindSaid: Boolean, year: String?, genre: String?, languages: String?, extras: List<Pair<String, Int>>, length: String?): List<Word> {
        val out = ArrayList<Word>()
        if (!kindSaid) out += Word(if (isSeries) "Series" else "Movie", 0)
        year?.takeIf { it.isNotBlank() }?.let { out += Word(it, YEAR) }
        genre?.takeIf { it.isNotBlank() }?.let { out += Word(it, GENRE) }
        language(languages)?.let { out += Word(it, 0) }
        for ((t, gives) in extras) out += Word(t, gives)
        // A series has no length of its own.
        if (!isSeries) length?.takeIf { it.isNotBlank() }?.let { out += Word(it, LENGTH) }
        return out
    }

    /** English alone says nothing; another language, a dub or several are worth a word ("English, French"). */
    fun language(languages: String?): String? {
        val l = languages?.replace("  ·  ", ", ")?.replace(" · ", ", ")?.trim().orEmpty()
        return l.takeIf { it.isNotEmpty() && !it.equals("English", ignoreCase = true) && !it.equals("Original", ignoreCase = true) }
    }

    /** The badge: every quality on a title's page, only 4K and CAM elsewhere. */
    fun badge(quality: String?, titlePage: Boolean): String? = quality?.takeIf { titlePage || it == "4K" || it == "CAM" }

    /** Which words stay when the line has [room]; [widths] with their dots, one per word. */
    fun keep(gives: List<Int>, widths: List<Int>, room: Int): List<Int> {
        val keep = gives.indices.toMutableList()
        while (keep.sumOf { widths[it] } > room) {
            val out = keep.filter { gives[it] > 0 }.minByOrNull { gives[it] } ?: break
            keep.remove(out)
        }
        return keep
    }
}
