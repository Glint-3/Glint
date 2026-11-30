package com.osama.xtreamtv

/**
 * Does the title a series was matched to fit what the provider really holds? Rules only: no
 * screen, no Android (owner, 22 Nov: a provider's "Game of Thrones", eight seasons, was matched to
 * a two-episode reunion special of 2021 because the provider gave that entry the year 2021).
 *
 * A provider cannot hold more of a show than exists. It often holds less (missing episodes, a
 * season not added yet), numbers a whole show as one season, or carries a few doubles and
 * specials: none of that counts. Only clearly MORE does.
 *  - Seasons: more than the title has, plus one.
 *  - Episodes: more than twice what the title has, plus five.
 * Both together are a wrong match. One of them is, when the title is talk, news or reality only
 * (a kind no eight-season drama is). The provider's year is never used here: it caused the fault.
 */
object MatchFit {
    private val UNSCRIPTED = setOf("talk", "news", "reality")

    /** True when a title's genres ("Talk", "Reality, Talk") are only talk, news or reality. */
    fun unscripted(genres: String?): Boolean {
        val g = genres?.split(',', '/')?.map { it.trim().lowercase() }?.filter { it.isNotEmpty() }.orEmpty()
        return g.isNotEmpty() && g.all { it in UNSCRIPTED }
    }

    /** Seasons by number to their episodes, specials (season 0) left out. */
    private fun real(seasons: Map<Int, Int>) = seasons.filter { it.key > 0 && it.value > 0 }

    fun moreSeasons(ours: Map<Int, Int>, theirs: Map<Int, Int>): Boolean = real(ours).size > real(theirs).size + 1

    fun moreEpisodes(ours: Map<Int, Int>, theirs: Map<Int, Int>): Boolean = real(ours).values.sum() > real(theirs).values.sum() * 2 + 5

    /**
     * True when [ours] (the provider's seasons) cannot be the title whose seasons are [theirs].
     * Nothing known of either side: not wrong (there is nothing to judge by).
     */
    fun wrong(ours: Map<Int, Int>, theirs: Map<Int, Int>, theirGenres: String?): Boolean {
        if (real(ours).isEmpty() || real(theirs).isEmpty()) return false
        val seasons = moreSeasons(ours, theirs)
        val episodes = moreEpisodes(ours, theirs)
        return (seasons && episodes) || ((seasons || episodes) && unscripted(theirGenres))
    }

    /** A title the provider's seasons can be: it has seasons, and the provider holds no more than it. */
    fun fits(ours: Map<Int, Int>, theirs: Map<Int, Int>): Boolean =
        real(theirs).isNotEmpty() && !moreSeasons(ours, theirs) && !moreEpisodes(ours, theirs)
}
