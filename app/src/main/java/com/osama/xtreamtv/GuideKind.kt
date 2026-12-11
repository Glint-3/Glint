package com.osama.xtreamtv

/**
 * A programme's type for its colour edge (sport, news, movie, kids): the same on the TV guide's boxes and on
 * the Live TV page's "Next" lines (owner, 27 Nov). The channel's category and name first, then the programme's
 * own words; none when unsure (owner, 26 Nov answer 3).
 */
object GuideKind {

    // Whole words for the short ones (review 27 Nov: "\b" in a plain string was a backspace, so "A vs B" was never sport).
    private val SPORT = Regex("""(?i)sport|football|soccer|\bmatch|league|\bcup\b|\bvs?\.?\s|premier|\bliga\b|\bnba\b|\bufc\b|tennis|\bgolf\b|\bf1\b|racing|دوري|مباراة|كأس|رياضة|الرياضية""")
    private val NEWS = Regex("(?i)news|bulletin|akhbar|ikhbar|headlines|أخبار|اخبار|نشرة|الإخبارية")
    private val MOVIE = Regex("(?i)movie|film|cinema|aflam|أفلام|افلام|فيلم|سينما")
    private val KIDS = Regex("(?i)kids|cartoon|toon|junior|spacetoon|baraem|jeem|majid|أطفال|اطفال|كرتون")

    private fun of(text: String) = when {
        KIDS.containsMatchIn(text) -> GuideGridView.Kind.KIDS
        SPORT.containsMatchIn(text) -> GuideGridView.Kind.SPORT
        NEWS.containsMatchIn(text) -> GuideGridView.Kind.NEWS
        MOVIE.containsMatchIn(text) -> GuideGridView.Kind.MOVIE
        else -> null
    }

    fun of(category: String?, channel: String, title: String): GuideGridView.Kind? =
        of(category.orEmpty() + " " + channel) ?: of(title)

    /** "Sport", "News", "Movie", "Kids". */
    fun word(k: GuideGridView.Kind) = k.name.lowercase().replaceFirstChar { it.uppercase() }
}

/**
 * "Match - Competition - Round" (owner, 27 Nov: the long titles were cut): the match is the name shown on lines
 * and boxes; the rest goes under it on the pages that have room. A title with no such parts stays whole.
 */
object ProgrammeTitle {
    private val PARTS = Regex("""\s+[-–|]\s+""")

    fun split(raw: String): Pair<String, String> {
        // A dash or bar left hanging at either end ("NFL Extra -") is not part of the name.
        val t = raw.trim().trim('-', '–', '|', ' ').ifEmpty { raw.trim() }
        val parts = t.split(PARTS).map { it.trim() }.filter { it.isNotEmpty() }
        return if (parts.size >= 2 && parts[0].length >= 4) parts[0] to parts.drop(1).joinToString("  ·  ") else t to ""
    }

    fun name(t: String) = split(t).first
}
