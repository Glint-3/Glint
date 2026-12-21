package com.osama.xtreamtv

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A title's wide picture (backdrop) and logo from TMDB, remembered on the TV so each title is
 * asked about once. Only the two picture addresses are kept; the pictures themselves are loaded
 * (and cached, within the picture limit) when a screen shows them.
 *
 * Needs the title's TMDB id (found by the ratings fill) and a TMDB key. Without either, the
 * screens fall back by themselves: the name in text, the poster blurred.
 */
object GlintArt {

    class Art(val backdrop: String?, val logo: String?, val poster: String? = null, val story: String? = null) {
        val backdropUrl get() = Tmdb.backdropUrl(backdrop)
        val logoUrl get() = Tmdb.logoUrl(logo)
        val posterUrl get() = Tmdb.cardPosterUrl(poster)
    }

    private const val NONE = "-"
    private val memory = HashMap<String, Art?>()

    /**
     * The art rules' version (fd3). Pictures chosen under older rules are asked again. 8: the logo
     * rule of 17 Nov (Arabic, Turkish, else English).
     */
    const val RULES = 8

    /** After a library restore: what was remembered as "no pictures" is looked up again. */
    fun forget() = synchronized(memory) { memory.clear() }

    private fun toArt(r: RatingsDb.ArtRow): Art? = if (r.backdrop == null && r.logo == null && r.poster == null) null else Art(r.backdrop, r.logo, r.poster, r.story)

    /** From the library; else from the old store in the settings (moved into the library as it is read). */
    private fun saved(context: Context, ref: String): Pair<Boolean, Art?> {
        runCatching { Ratings.db.art(ref) }.getOrNull()?.takeIf { it.rules >= RULES }?.let { return true to toArt(it) }
        val old = store(context).getString(ref, null) ?: return false to null
        val art = parse(old)
        runCatching { Ratings.db.putArt(ref, RatingsDb.ArtRow(art?.backdrop, art?.logo, art?.poster, art?.story, RULES)) }
        return true to art
    }

    private fun store(context: Context) = context.applicationContext.getSharedPreferences("glint_art_v7", Context.MODE_PRIVATE)

    private fun hasArabic(text: String) = text.any { it in '؀'..'ۿ' }

    private fun parse(saved: String): Art? {
        if (saved == NONE) return null
        val parts = saved.split('|')
        fun part(i: Int) = parts.getOrNull(i)?.ifEmpty { null }
        return Art(part(0), part(1), part(2), part(3))
    }

    /** What is already known for this title, without asking anyone. Null: nothing known (yet). */
    fun known(context: Context, item: StreamItem): Art? {
        val ref = refOf(item) ?: return null
        synchronized(memory) { if (memory.containsKey(ref)) return withStory(context, item, memory[ref]) }
        fun read(): Pair<Boolean, Art?> = saved(context, ref).also { (has, art) -> if (has) synchronized(memory) { memory[ref] = art } }
        // On the screen's thread the library is read on another one and waited for a moment only (owner's TV, 17 Dec:
        // this read stood 4 to 6 s behind the daily update on a nearly full disk, and the screen with it). Late: "not
        // known yet" now, and remembered for the next ask.
        val (has, art) = if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) read() else {
            // A read still going after its wait: nothing more is waited for until it is back (ten cards must not wait in turn).
            if (late?.isDone == false) return null
            val app = context.applicationContext
            val asked = runCatching { reader.submit(java.util.concurrent.Callable { saved(app, ref).also { (h, a) -> if (h) synchronized(memory) { memory[ref] = a } } }) }.getOrNull() ?: return null
            runCatching { asked.get(SCREEN_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS) }.getOrNull() ?: run { late = asked; return null }
        }
        if (!has) return null
        return withStory(context, item, art)
    }

    /** How long the screen's thread waits for the library's answer about a title's pictures. */
    private const val SCREEN_WAIT_MS = 120L
    @Volatile private var late: java.util.concurrent.Future<*>? = null
    private val reader = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "art-known").apply { isDaemon = true } }

    /**
     * The copy's language decides the logo and story: a dubbed copy (it is on its own: with the
     * original in the playlist, the original is the card) or an Arabic show gets the Arabic ones;
     * the original audio (also with Arabic subtitles) gets the original's (owner, 2026-11-14).
     * Each language is remembered apart.
     */
    /** True when [item]'s page reads in Arabic (its story): the same rule for an episode's story (TitlePageData.season). */
    fun arabicWords(item: StreamItem): Boolean = arabic(item)

    private fun arabic(item: StreamItem): Boolean {
        if (!hasArabic(item.name)) return false
        // A subtitled copy ("… مترجم") is the original language with Arabic subtitles: the
        // original's logo and story (owner, 2026-11-14: Arcane showed its Arabic name).
        val lang = Versions.copy(item).lang
        if (lang == Versions.Lang.SUBTITLED || lang == Versions.Lang.MULTI) return false
        if (lang == Versions.Lang.DUBBED) return true
        if ("${item.type.name}:${item.ratingId ?: item.id}" in Versions.dubbedCopies) return true
        // Its name says nothing. Beside a copy marked dubbed (by its name or its category), it is
        // the original, only named in Arabic by the provider: the original's logo and story.
        val ref = baseRef(item) ?: return true
        return ref !in Versions.dubbedBeside
    }

    // Owner, 28 Nov: a dubbed copy changes nothing in the pictures: the work's own poster, logo and wide picture.
    private fun refOf(item: StreamItem): String? = baseRef(item)

    /** An Arabic copy keeps its Arabic story (when the TV has it) over the work's own pictures. */
    private fun withStory(context: Context, item: StreamItem, art: Art?, read: Boolean = false): Art? {
        if (art == null || !arabic(item)) return art
        val key = (baseRef(item) ?: return art) + "|ar"
        // From memory only on the screen's thread (Home, 28 Nov: one library read for each Arabic-named card slowed the
        // start); read from the library only off it ([find]).
        val ar = synchronized(memory) { if (memory.containsKey(key)) memory[key] else null }
            ?: if (read) saved(context, key).second?.also { synchronized(memory) { memory[key] = it } } else null
        val story = ar?.story?.takeIf { hasArabic(it) } ?: return art
        return Art(art.backdrop, art.logo, art.poster, story)
    }

    private fun baseRef(item: StreamItem): String? {
        if (item.type == ContentType.LIVE) return null
        // A trending title that isn't in the playlist carries its TMDB id in its own id.
        if (item.id.startsWith("tmdb:")) return "tmdb/${if (item.type == ContentType.MOVIE) "movie" else "show"}/${item.id.removePrefix("tmdb:")}"
        return Ratings.refOf(item.type, item.ratingId ?: item.id)?.takeIf { it.startsWith("tmdb/") }
    }

    /**
     * The title's pictures: from the TV if known, else one question to TMDB (off the main thread),
     * remembered either way. Null when there is nothing to show or TMDB can't be asked now.
     */
    suspend fun find(context: Context, item: StreamItem): Art? {
        val ref = refOf(item) ?: return null
        synchronized(memory) { if (memory.containsKey(ref)) return withStory(context, item, memory[ref], read = true) }
        withContext(Dispatchers.IO) { saved(context, ref) }.let { (has, art) -> if (has) { synchronized(memory) { memory[ref] = art }; return withStory(context, item, art, read = true) } }
        val base = baseRef(item) ?: return null
        // Through the background queue (fd6): on-screen questions first, TMDB's pace kept; offline it
        // fails at once (as before). A screen that closes takes its question out of the queue.
        val found = try {
            Jobs.run("tmdb art", Jobs.Priority.ON_SCREEN, Jobs.Service.TMDB) { withContext(Dispatchers.IO) { Tmdb.art(item.type, base, false) } }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return null // Not answered: ask again another time.
        val story = found.story?.replace('|', '/')?.replace('\n', ' ')
        val art = Art(found.backdrop, found.logo, found.poster, story).takeIf { it.backdrop != null || it.logo != null || it.poster != null }
        withContext(Dispatchers.IO) { runCatching { Ratings.db.putArt(ref, RatingsDb.ArtRow(art?.backdrop, art?.logo, art?.poster, art?.story, RULES)) } }
        synchronized(memory) { memory[ref] = art }
        return withStory(context, item, art, read = true)
    }
}
