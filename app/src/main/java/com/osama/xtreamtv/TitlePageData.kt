package com.osama.xtreamtv

import android.content.Context
import kotlinx.coroutines.launch

/**
 * The one place the title page asks for its data (step 4 foundations, 2026-11-18): trailers and
 * extras, directors, a series' status, next episode and seasons, and a season's episodes with their
 * own pictures. Kept in the one library (tables `extras` and `season_episodes`, version 10), asked
 * from TMDB through the background queue when missing or old. Off the screen's thread.
 */
object TitlePageData {

    private val memory = android.util.LruCache<String, TitleExtras.Extras>(200)

    /** The work's TMDB reference for a title, or null when it is not matched. */
    fun refOf(item: StreamItem): String? {
        if (item.id.startsWith("tmdb:")) return "tmdb/${if (item.type == ContentType.MOVIE) "movie" else "show"}/${item.id.removePrefix("tmdb:")}"
        return Ratings.refOf(item.type, item.ratingId ?: item.id)?.takeIf { it.startsWith("tmdb/") }
    }

    private fun arabic(item: StreamItem): Boolean = Versions.hasArabic(item.name) && Versions.copy(item).lang != Versions.Lang.SUBTITLED

    /** What is kept for the title, without asking (null: nothing kept yet). */
    fun known(item: StreamItem): TitleExtras.Extras? {
        val ref = refOf(item) ?: return null
        memory.get(ref)?.let { return it }
        val row = runCatching { Ratings.db.extras(ref) }.getOrNull() ?: return null
        return TitleExtras.fromJson(row.first)?.also { memory.put(ref, it) }
    }

    /** The title's extras: kept ones when still fresh, else one question to TMDB (saved in the library). */
    /** Off the screen's thread: the library is read and written here (code review, 21 Nov). */
    suspend fun extras(context: Context, item: StreamItem): TitleExtras.Extras? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { extrasOff(context, item) }

    private suspend fun extrasOff(context: Context, item: StreamItem, priority: Jobs.Priority = Jobs.Priority.ON_SCREEN): TitleExtras.Extras? {
        val ref = refOf(item) ?: return null
        val kept = known(item)
        if (kept != null && TitleExtras.fresh(kept, System.currentTimeMillis())) return kept
        val asked = if (!Tmdb.usable) null else kotlinx.coroutines.withTimeoutOrNull(TMDB_WAIT_MS) {
            try {
                Jobs.run("tmdb extras", priority, Jobs.Service.TMDB) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Tmdb.extras(item.type, ref, arabic(item)) }
                }
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                throw e
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        }
        // No key, TMDB away or slower than 4 s: the family library's page (the same reader: it keeps TMDB's names).
        val found = asked ?: libraryExtras(context, item, ref) ?: return kept // Not answered now: what was kept, even if old.
        val nextAir = found.next?.airDate?.let { d -> LibraryImport.dayMs(d) }   // no java.time on Android 6-7 (review 28 Nov)
        runCatching { Ratings.db.putExtras(ref, TitleExtras.toJson(found), found.at, found.status, nextAir, found.seasons.size) }
        memory.put(ref, found)
        return found
    }

    private var warming: kotlinx.coroutines.Job? = null

    /**
     * b26 "prepare on highlight": when the highlight rests on a title in Home or Movies/Series, its page's
     * data (trailers, seasons, next episode) is fetched behind, so OK opens a full page at once. Only after a
     * longer rest than the hero's own, one title at a time (a new rest cancels the last), at the queue's
     * lowest priority, and never when what is kept is still fresh.
     */
    fun warm(context: Context, item: StreamItem, scope: kotlinx.coroutines.CoroutineScope) {
        warming?.cancel()
        warming = scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            kotlinx.coroutines.delay(WARM_AFTER_MS)
            if (refOf(item) == null) return@launch
            // Almost no room left on the TV (SpaceGuard): the page fetches its data when it is opened instead.
            if (SpaceGuard.critical()) return@launch
            val kept = known(item)
            if (kept != null && TitleExtras.fresh(kept, System.currentTimeMillis())) return@launch
            runCatching { extrasOff(context.applicationContext, item, Jobs.Priority.REST) }
            if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintWarm", "title page prepared on highlight")
        }
    }

    /** The rest before a highlighted title's page is prepared (the hero waits less: it only shows a picture). */
    private const val WARM_AFTER_MS = 900L

    /** How long a keyed TV waits for TMDB before the family library's page answers (main's review, 27 Nov). */
    private const val TMDB_WAIT_MS = 4_000L

    /** The languages a title page wants for videos (Tmdb.extras' rule: ar -> ar,en; tr -> tr,en; else en, its own). */
    private fun langsOf(ref: String, arabic: Boolean): List<String> {
        val own = runCatching { Ratings.db.originalLanguage(ref) }.getOrNull()?.takeIf { it.length in 2..3 }
        return when {
            arabic || own == "ar" -> listOf("ar", "en")
            own == "tr" -> listOf("tr", "en")
            else -> listOfNotNull("en", own?.takeIf { it != "en" })
        }
    }

    /** The title's extras from the family library's page (a TV with a family code), or null. Its story is kept too. */
    private fun libraryExtras(context: Context, item: StreamItem, ref: String): TitleExtras.Extras? {
        val page = LibraryPages.page(context.applicationContext, ref) ?: return null
        val ar = arabic(item)
        LibraryPages.story(page, ar)?.let { story -> runCatching { Ratings.db.fillArtStory(if (ar) "$ref|ar" else ref, story.replace('|', '/').replace('\n', ' ')) }; runCatching { GlintArt.forget() } }
        return runCatching { TitleExtras.parse(page.toString(), ref.startsWith("tmdb/show/"), langsOf(ref, ar), System.currentTimeMillis()) }.getOrNull()
    }

    /** The family library's story for [item] (shown when the page had none yet), or null. Off the screen thread. */
    suspend fun libraryStory(context: Context, item: StreamItem): String? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val ref = refOf(item) ?: return@withContext null
        val ar = arabic(item)
        LibraryPages.page(context.applicationContext, ref)?.let { LibraryPages.story(it, ar) }
            // Kept, so Home's hero and the next visit have it at once (as the page's extras keep theirs).
            ?.also { story -> runCatching { Ratings.db.fillArtStory(if (ar) "$ref|ar" else ref, story.replace('|', '/').replace('\n', ' ')) }; runCatching { GlintArt.forget() } }
    }

    /** One season's episodes with their own pictures and names (kept a week; a running season a day). */
    /**
     * TMDB's recommendations for [item] (what people who watched it also watched), as library refs in
     * TMDB's order, kept in the library ("title_recs", two weeks): "More like this" puts the ones in
     * the playlist first (owner, 21 Nov).
     */
    /** Off the screen's thread: the library is read and written here (code review, 21 Nov). */
    suspend fun recommended(context: Context, item: StreamItem): List<String> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { recommendedOff(context, item) }

    private suspend fun recommendedOff(context: Context, item: StreamItem): List<String> {
        val ref = refOf(item)?.takeIf { it.startsWith("tmdb/") } ?: return emptyList()
        val store = Stores.open(context, "title_recs")
        val kept = store.getString(ref, null)
        val keptAt = kept?.substringBefore('\n')?.toLongOrNull() ?: 0L
        fun parse(v: String) = v.substringAfter('\n').split(',').filter { it.isNotBlank() }
        if (kept != null && System.currentTimeMillis() - keptAt < 14L * 86_400_000) return parse(kept)
        val body = try {
            Jobs.run("tmdb recommendations", Jobs.Priority.ON_SCREEN, Jobs.Service.TMDB) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Tmdb.recommendations(ref) }
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null }
            ?: LibraryPages.page(context.applicationContext, ref)?.let { LibraryPages.recommendations(it) }
            ?: return kept?.let(::parse).orEmpty()
        val kind = if (ref.startsWith("tmdb/show/")) "show" else "movie"
        val refs = runCatching {
            val a = org.json.JSONObject(body).optJSONArray("results") ?: org.json.JSONArray()
            (0 until a.length()).map { "tmdb/$kind/" + a.getJSONObject(it).optInt("id") }.filter { !it.endsWith("/0") }
        }.getOrDefault(emptyList())
        runCatching { store.edit().putString(ref, "${System.currentTimeMillis()}\n" + refs.joinToString(",")).apply() }
        return refs
    }

    /** One film of a film series, as TMDB lists it. */
    class Part(val tmdb: String, val name: String, val year: Int, val poster: String?)

    /**
     * The films of TMDB collection [coll] in story order, kept in the library ("title_collections",
     * two weeks): the collection row shows the ones the playlist does not have too (answer 6).
     */
    /** Off the screen's thread: the library is read and written here (code review, 21 Nov). */
    suspend fun collectionParts(context: Context, coll: Int): List<Part> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { collectionPartsOff(context, coll) }

    private suspend fun collectionPartsOff(context: Context, coll: Int): List<Part> {
        if (coll <= 0) return emptyList()
        val store = Stores.open(context, "title_collections")
        fun parse(json: String): List<Part> = runCatching {
            val a = org.json.JSONArray(json)
            (0 until a.length()).map { i -> a.getJSONObject(i).let { o -> Part(o.getString("id"), o.getString("n"), o.optInt("y"), o.optString("p").ifBlank { null }) } }
        }.getOrDefault(emptyList())
        val kept = store.getString("c$coll", null)
        val keptAt = kept?.substringBefore('\n')?.toLongOrNull() ?: 0L
        if (kept != null && System.currentTimeMillis() - keptAt < 14L * 86_400_000) return parse(kept.substringAfter('\n'))
        val body = try {
            Jobs.run("tmdb collection", Jobs.Priority.ON_SCREEN, Jobs.Service.TMDB) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Tmdb.collection(coll) }
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null }
            ?: return kept?.let { parse(it.substringAfter('\n')) }.orEmpty()
        val parts = runCatching {
            val a = org.json.JSONObject(body).optJSONArray("parts") ?: org.json.JSONArray()
            (0 until a.length()).map { a.getJSONObject(it) }.filter { it.optString("release_date").isNotBlank() }.map { o ->
                Part(o.optInt("id").toString(), o.optString("title"), o.optString("release_date").take(4).toIntOrNull() ?: 0, o.optString("poster_path").takeIf { it.startsWith("/") })
            }.sortedBy { it.year }
        }.getOrDefault(emptyList())
        val json = org.json.JSONArray().apply { parts.forEach { p -> put(org.json.JSONObject().put("id", p.tmdb).put("n", p.name).put("y", p.year).put("p", p.poster ?: "")) } }
        runCatching { store.edit().putString("c$coll", "${System.currentTimeMillis()}\n$json").apply() }
        return parts
    }

    /** Off the screen's thread: the library is read and written here (code review, 21 Nov). */
    suspend fun season(item: StreamItem, season: Int, arabic: Boolean? = null): List<TitleExtras.Episode> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { seasonOff(item, season, arabic) }

    private suspend fun seasonOff(item: StreamItem, season: Int, arabic: Boolean?): List<TitleExtras.Episode> {
        val ref = refOf(item)?.takeIf { it.startsWith("tmdb/show/") } ?: return emptyList()
        // The episodes' stories in the language of the page's own story (TV 11 Dec: a Turkish series the provider
        // names in Arabic showed its own story in English and its episodes' in Arabic). Each language is kept apart;
        // an answer kept in Arabic under the plain name, from before, is asked again.
        // [arabic]: said by the series page from the version chosen there (its sound); else by the card's own rule.
        val ar = arabic ?: runCatching { GlintArt.arabicWords(item) }.getOrDefault(false)
        val keep = if (ar) "$ref|ar" else ref
        val kept = runCatching { Ratings.db.seasonEpisodes(keep, season) }.getOrNull()
            ?.takeIf { ar || !Versions.hasArabic(it.first) }
        val running = known(item)?.next?.season == season
        val maxAge = if (running) 86_400_000L else 7 * 86_400_000L
        if (kept != null && System.currentTimeMillis() - kept.second < maxAge) return TitleExtras.parseSeason(kept.first, season)
        val body = try {
            Jobs.run("tmdb season", Jobs.Priority.ON_SCREEN, Jobs.Service.TMDB) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Tmdb.seasonEpisodes(ref, season, ar) }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: LibraryPages.season(Ratings.appContext, ref, season)
            ?: return kept?.let { TitleExtras.parseSeason(it.first, season) }.orEmpty()
        val compact = runCatching { TitleExtras.compactSeason(body) }.getOrNull() ?: return emptyList()
        runCatching { Ratings.db.putSeasonEpisodes(keep, season, compact, System.currentTimeMillis()) }
        return TitleExtras.parseSeason(compact, season)
    }
}
