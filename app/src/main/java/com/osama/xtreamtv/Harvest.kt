package com.osama.xtreamtv

import org.json.JSONArray
import org.json.JSONObject

/**
 * One library for all playlists, stage one (approved 2026-11-19).
 *
 * The library has three shelves:
 * - A, film facts, by TMDB number (tables `works`, `art`, `extras`): the same for every playlist.
 * - B, matching clues (tables `poster_clue`, `name_clue`): "this poster file is this film",
 *   "this name is this film". They work on any provider, in any language.
 * - C, provider links (table `titles`): "title 299952 of this playlist is this film".
 *
 * Here: ONE question to TMDB per film brings everything (details, cast, keywords, trailers and
 * extras, every poster, logo and wide picture, the Arabic title and story, alternative titles,
 * the IMDb number), and [read] sorts it onto the shelves. Before, a film was asked three times
 * (details, pictures, trailers), the last two only when its title came on screen.
 *
 * [read] is plain (no Android, no database) so it is unit tested; [store] writes it.
 */
object Harvest {

    /** What one request asks for beside the details. */
    const val APPEND = "credits,keywords,videos,images,translations,alternative_titles,external_ids"

    // Pictures are asked in every language (no "include_image_language", and no "language", so TMDB
    // sends them all): a provider shows a film's poster in any of them. (TV, 2026-11-20: of 300
    // titles a question identified, 39 were films the library already had, every one with a TMDB
    // poster file the library did not hold; 19 languages had been asked.)

    /** The harvest's version: a film read under an older one is asked once more. 2: posters in every language. */
    const val VERSION = 2

    /**
     * The version of the name rule ([nameKey]: Versions.clean + TextRules.fold). The shared library's
     * keys are made with the app's own rule on the laptop (keeper/keys.py reads this number); a TV whose
     * number differs from the library's takes no name keys from it (posters and facts only).
     * RAISE IT on purpose whenever a key could change: NameRuleTest fails until it is raised.
     */
    const val NAME_RULE_VERSION = 1

    class Art(val backdrop: String?, val logo: String?, val poster: String?, val story: String?)

    class Read(
        /** Every poster file name of the film (no folder, no ".jpg"): the poster clues. */
        val posterFiles: List<String>,
        /** Every name the film is known by: its title, original title, Arabic title, alternative titles. */
        val names: List<String>,
        val year: Int,
        val imdb: String?,
        /** The film's average score at TMDB times ten; 0 when it has none. */
        val rating: Int,
        val arabicTitle: String?,
        /** The pictures and story as the art rules choose them, for an ordinary copy and for an Arabic one. */
        val art: Art,
        val artArabic: Art,
        /** Trailers and extras, directors, a series' status, next episode and seasons. */
        val extras: TitleExtras.Extras,
    )

    private fun file(path: String?) = path?.takeIf { it.startsWith("/") }?.substringAfterLast('/')?.substringBeforeLast('.')?.takeIf { it.length >= 16 }

    private fun list(a: JSONArray?): List<JSONObject> = if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it) }

    private fun lang(o: JSONObject) = o.optString("iso_639_1").takeIf { it.isNotEmpty() && it != "null" }

    /** The art rules (fd3), from the pictures of one answer. [wanted]: the logo's languages, best first. */
    private fun choose(images: JSONObject?, wanted: List<String>, story: String?): Art {
        // A wide scene picture: one without words first, voted before unvoted, then the widest.
        val wide = list(images?.optJSONArray("backdrops")).filter { it.optDouble("aspect_ratio", 1.78) in 1.6..1.9 }
        val backdrop = wide.maxWithOrNull(
            compareBy<JSONObject> { if (lang(it) == null) 1 else 0 }
                .thenBy { if (it.optInt("vote_count", 0) > 0) 1 else 0 }
                .thenBy { it.optDouble("vote_average", 0.0) }
                .thenBy { it.optInt("width", 0) },
        )?.optString("file_path")
        val logos = list(images?.optJSONArray("logos")).filter { it.optString("file_path").endsWith(".png") }
        val logo = wanted.firstNotNullOfOrNull { w -> logos.filter { lang(it) == w }.maxByOrNull { it.optDouble("vote_average", 0.0) } }?.optString("file_path")
        val posters = list(images?.optJSONArray("posters"))
        val poster = (wanted + listOf("en")).firstNotNullOfOrNull { w -> posters.filter { lang(it) == w }.maxByOrNull { it.optDouble("vote_average", 0.0) } }
            ?.optString("file_path") ?: posters.firstOrNull()?.optString("file_path")
        fun ok(p: String?) = p?.takeIf { it.startsWith("/") }
        return Art(ok(backdrop), ok(logo), ok(poster), story?.trim()?.takeIf { it.isNotEmpty() })
    }

    private fun hasArabic(s: String) = s.any { it in '؀'..'ۿ' }

    /** Sorts TMDB's answer for one film or series. Null when it is not an answer. */
    fun read(body: String, isSeries: Boolean, now: Long): Read? {
        val o = runCatching { JSONObject(body) }.getOrNull() ?: return null
        if (!o.has("id")) return null
        val images = o.optJSONObject("images")
        val own = o.optString("original_language").takeIf { it.length in 2..3 }

        val posterFiles = LinkedHashSet<String>()
        file(o.optString("poster_path"))?.let { posterFiles.add(it) }
        for (p in list(images?.optJSONArray("posters"))) file(p.optString("file_path"))?.let { posterFiles.add(it) }

        // Names: the title, the original title, every translation's title, every alternative title.
        val names = LinkedHashSet<String>()
        fun name(s: String?) { s?.trim()?.takeIf { it.length >= 2 && it != "null" }?.let { names.add(it) } }
        name(o.optString("title")); name(o.optString("name")); name(o.optString("original_title")); name(o.optString("original_name"))
        var arabicTitle: String? = null
        var arabicStory: String? = null
        for (t in list(o.optJSONObject("translations")?.optJSONArray("translations"))) {
            val data = t.optJSONObject("data") ?: continue
            val title = data.optString("title").ifBlank { data.optString("name") }
            name(title)
            if (t.optString("iso_639_1") == "ar") {
                if (arabicTitle == null && title.isNotBlank()) arabicTitle = title.trim()
                if (arabicStory == null) arabicStory = data.optString("overview").trim().takeIf { it.isNotEmpty() }
            }
        }
        val alt = o.optJSONObject("alternative_titles")
        for (t in list(alt?.optJSONArray("titles")) + list(alt?.optJSONArray("results"))) name(t.optString("title"))
        if (arabicTitle == null) arabicTitle = names.firstOrNull { hasArabic(it) }

        val year = (o.optString("release_date").ifBlank { o.optString("first_air_date") }).take(4).toIntOrNull() ?: 0
        val imdb = listOf(o.optJSONObject("external_ids")?.optString("imdb_id"), o.optString("imdb_id")).firstOrNull { it != null && it.startsWith("tt") }

        // The logo's language (owner, 2026-11-17): Arabic for an Arabic title or dubbed copy, Turkish
        // for a Turkish one, English for an English one and every other language; its own only last.
        val story = o.optString("overview").takeIf { it.isNotBlank() && it != "null" }
        val ordinary = when (own) {
            "ar" -> listOf("ar", "en")
            "tr" -> listOf("tr", "en")
            else -> listOfNotNull("en", own?.takeIf { it != "en" })
        }
        val art = choose(images, ordinary, story)
        // An Arabic copy's story only when it is in Arabic (else none: the hero keeps the provider's).
        val artArabic = choose(images, listOf("ar", "en"), arabicStory?.takeIf { hasArabic(it) } ?: story?.takeIf { hasArabic(it) })

        val langs = if (own == "ar") listOf("ar", "en") else if (own == "tr") listOf("tr", "en") else listOfNotNull("en", own?.takeIf { it != "en" })
        val extras = TitleExtras.parse(body, isSeries, langs, now)
        val rating = o.optDouble("vote_average", 0.0).let { if (it.isNaN()) 0 else Math.round(it * 10).toInt() }
        return Read(posterFiles.toList(), names.toList(), year, imdb, rating, arabicTitle, art, artArabic, extras)
    }

    /** The clue a name files under: its kind and its cleaned and folded form. (The year is kept beside it.) */
    fun nameKey(kind: String, name: String): String? {
        val folded = TextRules.fold(Versions.clean(name, null))
        if (folded.count { it.isLetterOrDigit() } < 2) return null
        return "$kind|$folded"
    }

    /** A picture's file name when its address is TMDB's own (image.tmdb.org, or TMDB's "/t/p/" path on a mirror), else null. */
    fun tmdbPosterFileOf(url: String?): String? = url?.takeIf { "tmdb.org" in it || "/t/p/" in it }?.let { posterFileOf(it) }

    /** A provider picture's file name when it has the form of TMDB's files, else null. */
    fun posterFileOf(url: String?): String? {
        val f = url?.takeIf { it.isNotBlank() }?.substringBefore('?')?.substringAfterLast('/')?.substringBeforeLast('.') ?: return null
        return f.takeIf { it.length in 20..40 && it.all { c -> c.isLetterOrDigit() } }
    }

    private val YEAR = Regex("(19|20)[0-9]{2}")

    /** Measured on the bench before it is kept (see MatchBenchTest). */
    @Volatile var VETO_BY_CATEGORY = true

    /** A film a name points at: its year, and how sure the name is (RatingsDb.CLUE_...). */
    class NameHit(val ref: String, val year: Int, val sure: Int, /** The film's average score at TMDB times ten; 0 when unknown. */ val rating: Int = 0)

    /**
     * A provider's own rating for a title, when it is worth comparing: "6.7" is (a copy of TMDB's
     * average), "6" or "7.0" is not (rounded: it fits half of all films).
     */
    fun providerRating(text: String?): Double? {
        val v = text?.trim()?.toDoubleOrNull() ?: return null
        return v.takeIf { it > 0 && it <= 10 && kotlin.math.abs(it * 10 - Math.round(it) * 10.0) > 0.001 }
    }

    /**
     * The one place a title is matched against the clues. The app asks the library ([lookup]); the
     * test bench on the computer asks its own tables (MatchBenchTest): the same rules either way,
     * so what the bench measures is what the TV does. Null when the clues do not decide.
     *
     * In this order (measured on the bench, 2026-11-20, against the providers' own film numbers):
     * 1. The poster file, when it is one of TMDB's: it decides alone.
     * 2. A name with its year (one off either way allowed), when one film has it. The name is read
     *    as it is, then the other ways ([Versions.otherReadings]).
     * 3. A name with no year, in a category whose name states the year: as 2, with that year.
     * 4. A name with no year anywhere: only when ONE film in the library has that name, and the
     *    name is sure (TMDB's own, of a well known film). Never a guess between two films of one
     *    name: taking the best known of them was wrong 5 to 9 times in 100.
     * 5. A name several films share, with the provider's own rating for the title: see below.
     * What 3, 4 and 5 decide is "likely" and is checked afterwards against the provider's own film number.
     */
    fun decide(
        type: ContentType, name: String?, yearText: String?, posterFile: String?, hintYears: IntRange?,
        poster: (String) -> String?, names: (String) -> List<NameHit>, rating: Double? = null,
    ): Pair<String, String>? {
        val kind = if (type == ContentType.MOVIE) "MOVIE" else "SERIES"
        posterFile?.let(poster)?.takeIf { kindOf(it) == kind }?.let { return it to "poster" }
        if (name == null) return null
        val (clean, written) = Versions.cleaned(name, yearText)
        val year = written ?: yearText?.let { YEAR.find(it)?.value?.toIntOrNull() }
        val readings = ArrayList<Pair<String, Int?>>()
        readings.add(clean to year)
        val hits = HashMap<String, List<NameHit>>()
        fun of(n: String): List<NameHit> { val k = nameKey(kind, n) ?: return emptyList(); return hits.getOrPut(k) { names(k) } }
        // The name as it is written comes first. Its other readings ("Cherry 2000" as "Cherry" of
        // 2000, "Escape Plan 1" as "Escape Plan") only when the library knows no film by the name
        // as written (code check, 2026-11-20).
        if (of(clean).isEmpty()) for ((n, y) in Versions.otherReadings(clean)) readings.add(n to (y ?: year))
        for ((n, y) in readings) {
            if (y == null) continue
            val refs = of(n).filter { it.year in y - 1..y + 1 }.map { it.ref }.distinct()
            if (refs.size == 1) return refs[0] to "name and year"
        }
        if (hintYears != null) for ((n, y) in readings) {
            if (y != null) continue
            val refs = of(n).filter { it.year in hintYears }.map { it.ref }.distinct()
            if (refs.size == 1) return refs[0] to "name and category"
        }
        for ((n, y) in readings) {
            if (y != null) continue
            val all = of(n)
            val refs = all.map { it.ref }.distinct()
            if (refs.size == 1 && all.any { it.sure >= RatingsDb.CLUE_TMDB }) {
                // The category states years and the one film of that name is from long before them:
                // more likely a newer film of the same name the library does not know yet.
                val y0 = all.first().year
                if (VETO_BY_CATEGORY && hintYears != null && y0 > 0 && y0 < hintYears.first - 3) return null
                return refs[0] to "name"
            }
        }
        // 5. Several films of that name, and the provider's own rating for the title: the one film
        //    whose average is within 0.15 of it, when every other is 0.6 away or more (and known).
        if (rating != null) for ((n, y) in readings) {
            if (y != null) continue
            val all = of(n).distinctBy { it.ref }
            if (all.size < 2) continue
            val near = all.filter { it.rating > 0 && kotlin.math.abs(it.rating / 10.0 - rating) <= 0.15 }
            val restFar = all.all { it in near || (it.rating > 0 && kotlin.math.abs(it.rating / 10.0 - rating) >= 0.6) }
            if (near.size == 1 && restFar) return near[0].ref to "name and rating"
        }
        return null
    }

    /**
     * Several films of one name, and the provider's running time for this title ([minutes], from its
     * details): the one film within [near] minutes of it, when every other film of that name is [far]
     * minutes away or more (and its length is known). Only for a title [decide] left unmatched; never
     * refuses a match (a provider's file is often far from the film's length: bench 25 Nov, 34 right
     * films for 7 wrong). Bench, 1,466 films of the own-picture provider: +58 right, 0 really wrong
     * (the 3 counted wrong were the provider's own wrong number). No time: no pick.
     */
    fun pickByMinutes(
        type: ContentType, name: String?, yearText: String?, minutes: Int,
        names: (String) -> List<NameHit>, minutesOf: (String) -> Int, near: Int = MINUTES_NEAR, far: Int = MINUTES_FAR,
    ): String? {
        if (minutes <= 0 || name == null) return null
        val kind = if (type == ContentType.MOVIE) "MOVIE" else "SERIES"
        val (clean, written) = Versions.cleaned(name, yearText)
        val year = written ?: yearText?.let { YEAR.find(it)?.value?.toIntOrNull() }
        if (year != null) return null  // a year decides first (decide's "name and year")
        val readings = ArrayList<String>()
        readings.add(clean)
        fun of(n: String): List<NameHit> { val k = nameKey(kind, n) ?: return emptyList(); return names(k) }
        if (of(clean).isEmpty()) for ((n, y) in Versions.otherReadings(clean)) if (y == null) readings.add(n)
        for (n in readings) {
            val all = of(n).distinctBy { it.ref }
            if (all.size < 2) continue
            val len = all.associate { it.ref to minutesOf(it.ref) }
            val close = all.filter { h -> len[h.ref]!!.let { it > 0 && kotlin.math.abs(minutes - it) <= near } }
            val restFar = all.all { h -> h in close || len[h.ref]!!.let { it > 0 && kotlin.math.abs(minutes - it) >= far } }
            if (close.size == 1 && restFar) return close[0].ref
        }
        return null
    }

    const val MINUTES_NEAR = 3
    const val MINUTES_FAR = 15

    /**
     * One title looked up in the clues as they are this moment (the library itself, never all read
     * into memory): when the queue is made, and again just before a question would go to the
     * provider or to TMDB, so no question is spent on a title the library has learned meanwhile.
     */
    fun lookup(type: ContentType, name: String?, yearText: String?, image: String?, hintYears: IntRange? = null, rating: String? = null): Pair<String, String>? {
        return decide(type, name, yearText, posterFileOf(image), hintYears, Clues::poster, Clues::names, providerRating(rating))
    }

    /** The teaching's version: a playlist taught under an older one teaches once more. */
    private const val TEACH = 1

    /**
     * The other playlists teach the library at once, from the lists the TV already keeps of them:
     * each of their matched titles gives its poster file and its name as clues. Nobody is asked
     * anything. Done once per playlist. Returns how many titles taught.
     */
    fun teachFromSavedLists(app: android.content.Context, active: String): Int {
        val sp = Stores.open(app, "ratings_fill")
        var taught = 0
        for (p in Prefs(app).playlists()) {
            if (p.id == active || sp.getInt("taught_${p.id}", 0) >= TEACH) continue
            val refOf = runCatching { Ratings.db.tasteRefs(p.id).refOf }.getOrDefault(emptyMap())
            if (refOf.isEmpty()) continue
            val api = XtreamApi(p.toAccount(), app.cacheDir)
            var read = 0
            for (type in listOf(ContentType.MOVIE, ContentType.SERIES)) {
                val list = runCatching { api.savedList(type) }.getOrNull() ?: continue
                read++
                val unsure = runCatching { Ratings.db.likelyIds(p.id, type) }.getOrDefault(HashSet())
                val rows = ArrayList<RatingsDb.Taught>()
                for (item in list) {
                    if (item.id in unsure) continue
                    val ref = refOf["${type.name}:${item.id}"] ?: continue
                    if (ref.startsWith("tmdb/")) rows.add(learned(item, ref))
                }
                runCatching { Ratings.db.putLearned(rows, RatingsDb.CLUE_PROVIDER) }
                taught += rows.size
            }
            if (read == 2) sp.edit().putInt("taught_${p.id}", TEACH).apply()
        }
        return taught
    }

    /** What a matched provider title teaches: its own poster file and its own name are clues for the next playlist. */
    internal fun learned(item: StreamItem, ref: String): RatingsDb.Taught {
        val kind = kindOf(ref)
        val (clean, written) = Versions.cleaned(item.name, item.year)
        val year = written ?: item.year?.let { YEAR.find(it)?.value?.toIntOrNull() }
        // Its picture only when the address is TMDB's own: a provider's own file, of whatever name,
        // may be one placeholder shown on a thousand titles (code check, 2026-11-20).
        return RatingsDb.Taught(ref, tmdbPosterFileOf(item.image), nameKey(kind, clean), year ?: 0)
    }

    /** "MOVIE" or "SERIES" for a work's reference. */
    fun kindOf(ref: String) = if (ref.startsWith("tmdb/movie/") || ref.startsWith("imdb/movie/")) "MOVIE" else "SERIES"

    /**
     * Onto the shelves. A: the art rows and extras (so no screen asks TMDB again for this film; the extras only of
     * a page that was opened: any other page asks when it is opened, or when the highlight rests on it).
     * B: every poster file and every name as clues, sure (they come from TMDB itself).
     */
    fun store(ref: String, r: Read) {
        val db = Ratings.db
        val posters = Clues.postersToKeep(ref, r.posterFiles)   // read before the write begins
        runCatching { db.inOneGo { storeParts(db, ref, r, posters) } }
    }

    private fun storeParts(db: RatingsDb, ref: String, r: Read, posters: List<String>) {
        runCatching {
            db.putArt(ref, RatingsDb.ArtRow(r.art.backdrop, r.art.logo, r.art.poster, r.art.story?.replace('|', '/')?.replace('\n', ' '), GlintArt.RULES))
            db.putArt("$ref|ar", RatingsDb.ArtRow(r.artArabic.backdrop, r.artArabic.logo, r.artArabic.poster, r.artArabic.story?.replace('|', '/')?.replace('\n', ' '), GlintArt.RULES))
        }
        runCatching {
            val nextAir = r.extras.next?.airDate?.let { d -> LibraryImport.dayMs(d) }   // no java.time on Android 6-7 (library review R9, 28 Nov)
            db.putExtras(ref, TitleExtras.toJson(r.extras), r.extras.at, r.extras.status, nextAir, r.extras.seasons.size, ahead = true)
        }
        val kind = kindOf(ref)
        val names = r.names.mapNotNull { nameKey(kind, it) }.distinct()
        runCatching { db.putClues(ref, posters, names, r.year, RatingsDb.CLUE_TMDB, VERSION, r.rating) }
    }
}
