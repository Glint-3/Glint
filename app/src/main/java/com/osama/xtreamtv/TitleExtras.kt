package com.osama.xtreamtv

import org.json.JSONArray
import org.json.JSONObject

/**
 * Title page data (step 4 foundations, 2026-11-18): what a title's page shows beyond its pictures,
 * asked from TMDB once per title and kept on the TV:
 * - trailers and extras (teasers, behind the scenes, clips), best first, in the title's language rule;
 * - directors (a series: its creators) for the people row, before the cast;
 * - a series' status ("Returning", "Ended"), its next episode with the date, and its seasons;
 * - a season's episodes with their own pictures, names, stories and dates (asked when it is shown).
 *
 * The parsing is plain (no Android) so it is unit tested; asking and keeping is in [TitlePageData].
 */
object TitleExtras {

    class Video(val key: String, val name: String, val kind: Kind, val official: Boolean, val lang: String?)

    enum class Kind(val label: String) {
        TRAILER("Trailer"), TEASER("Teaser"), FEATURETTE("Featurette"), BEHIND("Behind the scenes"), CLIP("Clip"), OTHER("Extra");
        companion object {
            fun of(type: String): Kind = when (type) {
                "Trailer" -> TRAILER; "Teaser" -> TEASER; "Featurette" -> FEATURETTE
                "Behind the Scenes" -> BEHIND; "Clip" -> CLIP; else -> OTHER
            }
        }
    }

    class NextEpisode(val season: Int, val episode: Int, val name: String?, val airDate: String?)

    class CastMember(val name: String, val character: String?, val photo: String?)

    class Season(val number: Int, val episodes: Int, val airYear: Int, val name: String?)

    class Extras(
        val videos: List<Video>,
        val directors: List<String>,
        /** TMDB's words: "Returning Series", "Ended", "Canceled", "In Production"; null for a movie. */
        val status: String?,
        val next: NextEpisode?,
        val seasons: List<Season>,
        val at: Long,
        /** The cast as TMDB lists it (in billing order): name, the character, the photo's path. */
        val cast: List<CastMember> = emptyList(),
        /** The film series it belongs to ("The Godfather Collection"), for the Collection row's title. */
        val collection: String? = null,
        /** Kept before the cast was kept: asked once more. */
        val withCast: Boolean = true,
    ) {
        /** For the facts line: "New episode Fri 22 Nov", "Ended", "Returning"; null when nothing to say. */
        fun statusChip(today: java.time.LocalDate): String? {
            next?.airDate?.let { d ->
                val date = runCatching { java.time.LocalDate.parse(d) }.getOrNull()
                if (date != null && !date.isBefore(today)) {
                    val days = java.time.temporal.ChronoUnit.DAYS.between(today, date)
                    val f = java.time.format.DateTimeFormatter.ofPattern(if (days < 7) "EEEE" else "EEE d MMM", java.util.Locale.ENGLISH)
                    return if (days == 0L) "New episode today" else "New episode ${date.format(f)}"
                }
            }
            return when (status) {
                "Ended" -> "Ended"
                "Canceled" -> "Cancelled"
                "Returning Series" -> "Returning"
                else -> null
            }
        }
    }

    class Episode(val season: Int, val number: Int, val name: String?, val story: String?, val still: String?, val airDate: String?, val minutes: Int)

    /** The order of videos: official trailers, trailers, teasers, featurettes, behind the scenes, clips; then by language. */
    fun order(videos: List<Video>, langs: List<String>): List<Video> =
        videos.sortedWith(compareBy<Video>({ v -> langs.indexOf(v.lang).let { if (it < 0) langs.size else it } }, { it.kind.ordinal }, { !it.official }))
            .let { sorted ->
                // Trailers first whatever their language (the Trailer button plays the first).
                val trailers = sorted.filter { it.kind == Kind.TRAILER }
                trailers + sorted.filter { it.kind != Kind.TRAILER }
            }
            .distinctBy { it.key }

    /**
     * TMDB's details answer with `append_to_response=videos,credits` (a movie or a series). [langs]:
     * the languages wanted for videos, best first ([Tmdb.art]'s rule: Arabic titles ar then en,
     * Turkish tr then en, others en then their own).
     */
    fun parse(body: String, isSeries: Boolean, langs: List<String>, now: Long): Extras {
        val o = JSONObject(body)
        val videos = ArrayList<Video>()
        o.optJSONObject("videos")?.optJSONArray("results")?.let { arr ->
            for (i in 0 until arr.length()) {
                val v = arr.optJSONObject(i) ?: continue
                if (v.optString("site") != "YouTube" || v.optString("key").isBlank()) continue
                videos.add(Video(v.optString("key"), v.optString("name").ifBlank { "Trailer" }, Kind.of(v.optString("type")), v.optBoolean("official"),
                    v.optString("iso_639_1").takeIf { it.isNotBlank() && it != "null" }))
            }
        }
        val directors = ArrayList<String>()
        if (isSeries) o.optJSONArray("created_by")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.optString("name")?.takeIf { it.isNotBlank() }?.let(directors::add) }
        o.optJSONObject("credits")?.optJSONArray("crew")?.let { a ->
            for (i in 0 until a.length()) {
                val c = a.optJSONObject(i) ?: continue
                if (c.optString("job") == "Director") c.optString("name").takeIf { it.isNotBlank() }?.let(directors::add)
            }
        }
        val next = if (!isSeries) null else o.optJSONObject("next_episode_to_air")?.let {
            NextEpisode(it.optInt("season_number"), it.optInt("episode_number"), it.optString("name").takeIf { s -> s.isNotBlank() && s != "null" },
                it.optString("air_date").takeIf { s -> s.length >= 10 })
        }
        val seasons = ArrayList<Season>()
        if (isSeries) o.optJSONArray("seasons")?.let { a ->
            for (i in 0 until a.length()) {
                val s = a.optJSONObject(i) ?: continue
                val n = s.optInt("season_number", -1)
                if (n <= 0) continue // "Specials" (season 0) is not a season in the tabs
                seasons.add(Season(n, s.optInt("episode_count"), s.optString("air_date").take(4).toIntOrNull() ?: 0, s.optString("name").takeIf { it.isNotBlank() }))
            }
        }
        val cast = ArrayList<CastMember>()
        o.optJSONObject("credits")?.optJSONArray("cast")?.let { a ->
            for (i in 0 until minOf(a.length(), 24)) {
                val c = a.optJSONObject(i) ?: continue
                val name = c.optString("name").takeIf { it.isNotBlank() && it != "null" } ?: continue
                cast.add(CastMember(name, c.optString("character").takeIf { it.isNotBlank() && it != "null" }, c.optString("profile_path").takeIf { it.startsWith("/") }))
            }
        }
        val collection = if (isSeries) null else o.optJSONObject("belongs_to_collection")?.optString("name")?.takeIf { it.isNotBlank() && it != "null" }
        return Extras(order(videos, langs), directors.distinct().take(4), if (isSeries) o.optString("status").takeIf { it.isNotBlank() } else null, next, seasons, now, cast, collection)
    }

    /** TMDB's season answer (`/tv/{id}/season/{n}`): its episodes. */
    fun parseSeason(body: String, season: Int): List<Episode> {
        val arr = JSONObject(body).optJSONArray("episodes") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.map { e ->
            Episode(season, e.optInt("episode_number"), e.optString("name").takeIf { it.isNotBlank() && it != "null" },
                e.optString("overview").takeIf { it.isNotBlank() }, e.optString("still_path").takeIf { it.startsWith("/") },
                e.optString("air_date").takeIf { it.length >= 10 }, e.optInt("runtime"))
        }
    }

    /** A season's answer cut down to what the page uses (TMDB's carries every guest star: often 100 KB). */
    fun compactSeason(body: String): String {
        val arr = JSONObject(body).optJSONArray("episodes") ?: JSONArray()
        val out = JSONArray()
        for (i in 0 until arr.length()) {
            val e = arr.optJSONObject(i) ?: continue
            out.put(JSONObject().put("episode_number", e.optInt("episode_number")).put("name", e.optString("name")).put("overview", e.optString("overview").take(600))
                .put("still_path", e.optString("still_path")).put("air_date", e.optString("air_date")).put("runtime", e.optInt("runtime")))
        }
        return JSONObject().put("episodes", out).toString()
    }

    // ---- Kept in the library (table `extras`, as JSON) ----

    fun toJson(x: Extras): String = JSONObject().apply {
        put("at", x.at)
        put("status", x.status ?: JSONObject.NULL)
        put("directors", JSONArray(x.directors))
        put("videos", JSONArray().apply { x.videos.forEach { v -> put(JSONObject().put("k", v.key).put("n", v.name).put("t", v.kind.name).put("o", v.official).put("l", v.lang ?: "")) } })
        x.next?.let { put("next", JSONObject().put("s", it.season).put("e", it.episode).put("n", it.name ?: "").put("d", it.airDate ?: "")) }
        put("seasons", JSONArray().apply { x.seasons.forEach { s -> put(JSONObject().put("n", s.number).put("c", s.episodes).put("y", s.airYear).put("t", s.name ?: "")) } })
        put("cast", JSONArray().apply { x.cast.forEach { c -> put(JSONObject().put("n", c.name).put("c", c.character ?: "").put("p", c.photo ?: "")) } })
        x.collection?.let { put("coll", it) }
    }.toString()

    fun fromJson(text: String): Extras? = runCatching {
        val o = JSONObject(text)
        val v = o.optJSONArray("videos") ?: JSONArray()
        val s = o.optJSONArray("seasons") ?: JSONArray()
        val d = o.optJSONArray("directors") ?: JSONArray()
        val c = o.optJSONArray("cast")
        Extras(
            (0 until v.length()).map { v.getJSONObject(it) }.map { Video(it.getString("k"), it.optString("n"), Kind.valueOf(it.optString("t", "OTHER")), it.optBoolean("o"), it.optString("l").ifBlank { null }) },
            (0 until d.length()).map { d.getString(it) },
            o.optString("status").takeIf { it.isNotBlank() && it != "null" },
            o.optJSONObject("next")?.let { NextEpisode(it.optInt("s"), it.optInt("e"), it.optString("n").ifBlank { null }, it.optString("d").ifBlank { null }) },
            (0 until s.length()).map { s.getJSONObject(it) }.map { Season(it.optInt("n"), it.optInt("c"), it.optInt("y"), it.optString("t").ifBlank { null }) },
            o.optLong("at"),
            (0 until (c?.length() ?: 0)).map { c!!.getJSONObject(it) }.map { CastMember(it.optString("n"), it.optString("c").ifBlank { null }, it.optString("p").ifBlank { null }) },
            o.optString("coll").ifBlank { null },
            withCast = c != null,
        )
    }.getOrNull()

    /** How long kept answers stay good: a running series' next episode changes, a movie's videos rarely. */
    fun fresh(x: Extras, now: Long): Boolean {
        // Kept before the cast was kept (20 Nov): asked once more, so the page has the characters.
        if (!x.withCast) return false
        val age = now - x.at
        return if (x.status == "Returning Series" || x.next != null) age < 24L * 3600_000 else age < 14L * 24 * 3600_000
    }
}
