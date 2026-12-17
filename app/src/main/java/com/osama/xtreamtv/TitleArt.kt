package com.osama.xtreamtv

import android.content.Context

/**
 * Foundations fd3 (approved 2026-11-17): the one place every screen asks for a title's poster,
 * wide picture, logo, name and story. Before this, each screen wrote its own order ("the
 * provider's poster, else the saved one, else ..." in seven places, slightly different each time).
 *
 * The rules, in order:
 * - Poster: TMDB's official poster when the title is matched (Settings > Posters, on by default),
 *   else the poster saved with the scores, else the provider's, else TMDB's asked once and
 *   remembered, else a name card (never a grey box). Picture servers that keep failing are
 *   skipped ([Posters], fd8).
 * - Wide picture, logo, story: TMDB's, in the copy's language: Arabic for Arabic titles and
 *   Arabic dubbed copies, Turkish for Turkish titles, English for English and every other
 *   language; the title's own language only when nothing else exists ([GlintArt], [Tmdb.art]).
 * - Name: [Versions.shownName] (the provider's name cleaned by the golden-set rules, or the
 *   official name where the provider's is in another script or cut short).
 */
object TitleArt {

    /** The title's name as every screen shows it. */
    fun name(item: StreamItem): String = Versions.shownName(item)

    /**
     * The posters to try, best first, from what is known now (no question asked). TMDB's own poster
     * (asked for when none of these loads) is [art]'s.
     */
    fun posterTries(item: StreamItem, width: Int = 342): List<String> = listOfNotNull(
        Ratings.shownPoster(item, width),
        Ratings.posterFor(item),
        item.image?.takeIf { it.isNotBlank() },
    ).distinct()

    /** The poster to show at once: the first of [posterTries], else TMDB's when already known. */
    fun poster(context: Context, item: StreamItem, width: Int = 342): String? =
        posterTries(item, width).firstOrNull() ?: knownArt(context, item)?.posterUrl

    /** The poster to show at once, without TMDB's (for places that have no context to ask with). */
    fun posterNow(item: StreamItem, width: Int = 342): String? = posterTries(item, width).firstOrNull()

    /** What TMDB's pictures for the title are already known to be, without asking. Null: not known yet. */
    fun knownArt(context: Context, item: StreamItem): GlintArt.Art? =
        if (item.type == ContentType.LIVE) null else runCatching { GlintArt.known(context, item) }.getOrNull()

    /**
     * The title's TMDB pictures and story: known ones at once, else one question (through the
     * background queue), remembered either way. Null when there is nothing, or TMDB can't be asked now.
     */
    suspend fun art(context: Context, item: StreamItem): GlintArt.Art? {
        if (item.type == ContentType.LIVE) return null
        // The known pictures are a read of the library: never on the screen's thread (owner's TV, 17 Dec: Home stood
        // still 6 s when the idle picture frame's read waited for a nearly full disk).
        val known = if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { knownArt(context, item) } else knownArt(context, item)
        known?.let { return it }
        return try {
            GlintArt.find(context, item)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }
}
