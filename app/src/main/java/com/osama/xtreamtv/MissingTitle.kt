package com.osama.xtreamtv

import android.content.Context

/**
 * A title the playlist does not have (approved 20 Nov, tp-not-in-playlist.png): opened from a Top 10
 * card marked "not yet" or from a film of a collection the playlist lacks. Its page is
 * [MissingTitleActivity]; the rules it follows are here, apart from the screen, so they are unit tested.
 *
 * "Watch for it": the title is kept in the library (store [WATCH_STORE], one-library rule) by its
 * TMDB reference. When the playlist gets it, it stands first in "New since your last visit" for
 * [ARRIVED_KEEP_MS], then leaves the list by itself.
 */
object MissingTitle {

    /** The library's store of titles watched for: TMDB reference -> 0 while waiting, else when it arrived. */
    const val WATCH_STORE = "watch_for"

    /** An arrived title stays first in "New since your last visit" this long. */
    const val ARRIVED_KEEP_MS = 7 * 86_400_000L

    /** The quiet note where Play would be (a note, not a button). */
    const val NOTE = "Not in your playlist yet"

    /** The TMDB reference of a title ("tmdb/movie/603", "tmdb/show/84773"). */
    fun ref(type: ContentType, tmdbId: String): String = "tmdb/${if (type == ContentType.MOVIE) "movie" else "show"}/$tmdbId"

    /** The small line above the name when opened from Top 10: "Home  ›  Top 10 this week  ·  #1 in series". */
    fun top10Trail(rank: Int?, isSeries: Boolean): String {
        val place = rank?.takeIf { it > 0 }?.let { "  ·  #$it in ${if (isSeries) "series" else "movies"}" }.orEmpty()
        return "Home  ›  Top 10 this week$place"
    }

    /** The small line when opened from a film's collection row: "The Godfather  ›  The Godfather Collection". */
    fun collectionTrail(from: String?, collection: String?): String =
        listOfNotNull(from?.trim()?.takeIf { it.isNotEmpty() }, collection?.trim()?.takeIf { it.isNotEmpty() } ?: "Collection").joinToString("  ›  ")

    /** "en" -> "English"; null when the code is not a language. */
    fun languageName(code: String?): String? {
        val c = code?.trim()?.lowercase()?.takeIf { it.length in 2..3 && it.all(Char::isLetter) } ?: return null
        val name = java.util.Locale(c).getDisplayLanguage(java.util.Locale.ENGLISH)
        return name.takeIf { it.isNotBlank() && !it.equals(c, ignoreCase = true) }
    }

    /**
     * The chips under the scores, as drawn: "Series", "English", "Action & Adventure", "2022",
     * "2 seasons" (a movie: its length, "2h 49m"). Unknown ones are left out.
     */
    fun chips(isSeries: Boolean, language: String?, genres: String?, year: Int, seasons: Int, minutes: Int): List<String> = listOfNotNull(
        if (isSeries) "Series" else "Movie",
        language?.takeIf { it.isNotBlank() },
        genres?.split(',')?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() },
        year.takeIf { it > 0 }?.toString(),
        if (isSeries) seasons.takeIf { it > 0 }?.let { if (it == 1) "1 season" else "$it seasons" }
        else minutes.takeIf { it > 0 }?.let { if (it >= 60) "${it / 60}h ${it % 60}m" else "${it}m" },
    )

    // ---- Watch for it ----

    /**
     * The watch list after a look at the playlist: a title waiting (0) that [have] now holds is
     * marked arrived [now]; an arrived one older than [ARRIVED_KEEP_MS] leaves the list.
     */
    fun arrivals(watch: Map<String, Long>, have: Set<String>, now: Long): Map<String, Long> {
        val out = LinkedHashMap<String, Long>()
        for ((ref, at) in watch) {
            when {
                at <= 0L && ref in have -> out[ref] = now
                at <= 0L -> out[ref] = 0L
                now - at <= ARRIVED_KEEP_MS -> out[ref] = at
            }
        }
        return out
    }

    /** The titles watched for that have arrived, first in [fresh]; each title once. */
    fun <T> waitedFirst(arrived: List<T>, fresh: List<T>, key: (T) -> String?): List<T> {
        val keys = arrived.mapNotNullTo(HashSet()) { key(it) }
        return arrived + fresh.filter { f -> key(f)?.let { it !in keys } ?: true }
    }

    fun isWatching(context: Context, ref: String): Boolean = Stores.open(context, WATCH_STORE).contains(ref)

    /** Watch for [ref] (on) or stop (off). */
    fun setWatching(context: Context, ref: String, on: Boolean) {
        val sp = Stores.open(context, WATCH_STORE)
        if (on) sp.edit().putLong(ref, 0L).apply() else sp.edit().remove(ref).apply()
    }

    /**
     * For "New since your last visit": the playlist's titles watched for that have arrived, one card
     * per work, the list kept up to date in the library. Off the screen's thread.
     */
    internal fun arrivedCards(context: Context, all: List<StreamItem>, d: RatingsDb.TasteData?): List<StreamItem> {
        val sp = Stores.open(context, WATCH_STORE)
        val watch = sp.all.mapNotNull { (k, v) -> (v as? Long)?.let { k to it } }.toMap()
        if (watch.isEmpty()) return emptyList()
        val byRef = LinkedHashMap<String, StreamItem>()
        for (s in all) {
            val r = Taste.refOf(d, s) ?: continue
            if (r in watch && r !in byRef) byRef[r] = s
        }
        val now = System.currentTimeMillis()
        val next = arrivals(watch, byRef.keys, now)
        if (next != watch) {
            val e = sp.edit()
            for (k in watch.keys - next.keys) e.remove(k)
            for ((k, v) in next) if (watch[k] != v) e.putLong(k, v)
            e.apply()
        }
        return next.filterValues { it > 0L }.keys.mapNotNull { byRef[it] }
    }
}
