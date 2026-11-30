package com.osama.xtreamtv

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Trending this week (Package 3, approved 2026-11-13): TMDB's list of the week, asked once a day and
 * kept on the TV, with IMDb / Tomatoes / trailer for the titles the playlist doesn't have (one MDBList
 * batch per kind). Which ones the playlist has is worked out on the TV each time Home draws the row.
 */
object Trending {

    /** One title of the list, with what is known for the info page. */
    class Entry(val trend: Tmdb.Trend, val rank: Int, val imdb: String?, val tomatoes: Int?, val trailer: String?)

    private const val DAY_MS = 24 * 3600 * 1000L

    private fun sp(context: Context) = Stores.open(context, "trending")

    /** [kind]: "all" (mixed), "movie" or "tv". The saved list when less than a day old, else a fresh one. Off the main thread. */
    fun list(context: Context, kind: String): List<Entry> {
        val sp = sp(context)
        val savedAt = sp.getLong("at_$kind", 0L)
        val saved = sp.getString("list_$kind", null)?.let { parse(it) }.orEmpty()
        if (saved.isNotEmpty() && System.currentTimeMillis() - savedAt < DAY_MS) return saved
        val fresh = runCatching { Tmdb.trending(kind) }.getOrNull()
        if (fresh.isNullOrEmpty()) return saved
        // Scores and trailers in one request per kind (only the ids; nothing goes to the notebook).
        val scores = HashMap<String, Ratings.Entry>()
        for (type in listOf(ContentType.MOVIE, ContentType.SERIES)) {
            val ids = fresh.filter { it.type == type }.map { it.id }
            if (ids.isNotEmpty()) runCatching { Ratings.scoresForTmdb(type, ids) }.getOrNull()?.forEach { (id, e) -> scores["${type.name}:$id"] = e }
        }
        val entries = fresh.mapIndexed { i, t ->
            val e = scores["${t.type.name}:${t.id}"]
            Entry(t, i + 1, e?.imdb, e?.tomatoes, e?.trailer)
        }
        sp.edit().putString("list_$kind", toJson(entries)).putLong("at_$kind", System.currentTimeMillis()).apply()
        keepRanks(context, kind, entries)
        Diag.log("ratings", "trending ($kind): ${entries.size} titles from TMDB, scores for ${scores.size}")
        return entries
    }

    // ---- Rank changes (approved 2026-11-13): NEW, up N, down N, or the same, since last week ----

    private fun day(at: Long = System.currentTimeMillis()) = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date(at))

    /** Today's places of [kind]'s list, kept with the last 8 days' (one set per day). */
    private fun keepRanks(context: Context, kind: String, entries: List<Entry>) {
        val sp = sp(context)
        val all = runCatching { JSONObject(sp.getString("ranks_$kind", null) ?: "{}") }.getOrDefault(JSONObject())
        val today = JSONObject()
        for (e in entries) today.put("${e.trend.type.name}:${e.trend.id}", e.rank)
        all.put(day(), today)
        // Only the last 8 days.
        val keep = all.keys().asSequence().toList().sortedDescending().take(8).toSet()
        for (k in all.keys().asSequence().toList()) if (k !in keep) all.remove(k)
        sp.edit().putString("ranks_$kind", all.toString()).apply()
    }

    /**
     * How [e] moved in [kind]'s list since the oldest day kept within the last week (at least a day
     * ago): "NEW", "▲3", "▼2" or "–". Null while there is no earlier day yet (the first day).
     */
    fun change(context: Context, kind: String, e: Entry): String? {
        val all = runCatching { JSONObject(sp(context).getString("ranks_$kind", null) ?: return null) }.getOrNull() ?: return null
        val today = day()
        val weekAgo = day(System.currentTimeMillis() - 7 * DAY_MS)
        val then = all.keys().asSequence().filter { it < today && it >= weekAgo }.minOrNull() ?: return null
        val old = all.optJSONObject(then) ?: return null
        val before = old.optInt("${e.trend.type.name}:${e.trend.id}", 0)
        return when {
            before <= 0 -> "NEW"
            before > e.rank -> "▲${before - e.rank}"
            before < e.rank -> "▼${e.rank - before}"
            else -> "–"
        }
    }

    /** Every saved week list (mixed, movies, series), without asking anyone: for the rows drawn at start. */
    fun saved(context: Context): List<Entry> {
        val sp = sp(context)
        return listOf("all", "movie", "tv").flatMap { k -> sp.getString("list_$k", null)?.let { parse(it) }.orEmpty() }
    }

    private fun toJson(list: List<Entry>): String {
        val a = JSONArray()
        for (e in list) a.put(JSONObject().put("type", e.trend.type.name).put("id", e.trend.id).put("name", e.trend.name).put("year", e.trend.year)
            .put("poster", e.trend.poster).put("plot", e.trend.plot).put("genres", e.trend.genres).put("rank", e.rank)
            .put("imdb", e.imdb).put("rt", e.tomatoes ?: -1).put("trailer", e.trailer))
        return a.toString()
    }

    private fun parse(text: String): List<Entry> = runCatching {
        val a = JSONArray(text)
        (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            fun str(k: String) = o.optString(k).takeIf { it.isNotBlank() && it != "null" }
            val type = runCatching { ContentType.valueOf(o.optString("type")) }.getOrNull() ?: return@mapNotNull null
            Entry(Tmdb.Trend(type, str("id") ?: return@mapNotNull null, str("name") ?: return@mapNotNull null, str("year"), str("poster"), str("plot"), str("genres")),
                o.optInt("rank"), str("imdb"), o.optInt("rt", -1).takeIf { it >= 0 }, str("trailer"))
        }
    }.getOrDefault(emptyList())

    /** A card for a title the playlist doesn't have (it can't play; OK opens the info page). */
    fun placeholder(e: Entry): StreamItem = StreamItem(
        e.trend.type, "tmdb:${e.trend.id}", e.trend.name, Tmdb.cardPosterUrl(e.trend.poster), null, null, null, null,
        year = e.trend.year, genre = e.trend.genres, plot = e.trend.plot, tmdb = e.trend.id,
    )

    fun isPlaceholder(s: StreamItem) = s.id.startsWith("tmdb:")
}
