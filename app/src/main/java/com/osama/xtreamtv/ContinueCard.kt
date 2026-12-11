package com.osama.xtreamtv

import android.view.View
import android.widget.ImageView
import android.widget.TextView
import coil.load
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Continue watching, ONE piece for Home, Movies and Series (premium pass pp4/pp6, approved 28 Nov; the owner's
 * condition: the card's title size and shape and the hero's resume line the same on all three pages).
 * The card ([item] + [bind], layout item_g_continue_wide) and the hero's resume line ([resumeLine]).
 */
object ContinueCard {

    /** Every Continue watching card is drawn from this layout. */
    val LAYOUT = R.layout.item_g_continue_wide

    /** The card's data from a saved entry; [knownLength] when the file gave no length (Home knows more, 0 otherwise). */
    fun item(e: WatchEntry, knownLength: Long = 0L): StreamItem {
        val length = ContinueRow.lengthToShow(e.position, e.duration, knownLength)
        val counted = if (length != e.duration) e.copy(duration = length) else e
        // The episode's remembered work key is asked only when the entry's own line does not say both numbers.
        val episode = if (e.type != ContentType.SERIES) null
            else ContinueRow.episodeShort(e.subtitle, if (ContinueRow.place(e.subtitle, null) == null) WorkKeys.of(e.key) else null)
        return StreamItem(e.type, e.key, listOfNotNull(e.title, e.subtitle).joinToString("  ·  "), e.image, null, e.ext, null, null,
            note = ContinueRow.line(episode, counted.progressText()), progress = counted.progressFraction(), ratingId = e.seriesId ?: e.id)
    }

    /** Off the screen's thread. The length the library keeps (Home and Movies/Series alike): a film's own minutes; an
     *  episode's runtime in its season's kept list. 0 when none. */
    fun libraryLength(e: WatchEntry): Long {
        if (e.type == ContentType.MOVIE) return (Ratings.db.saved(Ratings.keyOf(ContentType.MOVIE, e.id))?.minutes ?: 0) * 60_000L
        val work = WorkKeys.of(e.key)
        val place = ContinueRow.place(e.subtitle, work) ?: return 0L
        val ref = ContinueRow.showRef(work) ?: e.seriesId?.let { Ratings.refOf(ContentType.SERIES, it) } ?: return 0L
        if (!ref.startsWith("tmdb/show/")) return 0L
        val kept = Ratings.db.seasonEpisodes(ref, place.season) ?: return 0L
        val minutes = TitleExtras.parseSeason(kept.first, place.season).firstOrNull { it.number == place.episode }?.minutes ?: 0
        return minutes * 60_000L
    }

    /** True for the next episode queued after one was finished (its line says "Next"). */
    fun isUpNext(item: StreamItem): Boolean = item.note?.trimEnd()?.endsWith("Next") == true

    /** The card's line: "S3 · E6 · 23 min left", or "E5 · Up next". */
    fun line(item: StreamItem): String {
        val n = item.note ?: return ""
        if (!isUpNext(item)) return n
        val before = n.trimEnd().removeSuffix("Next").trimEnd().trimEnd('·').trim()
        return if (before.isEmpty()) "Up next" else "$before  ·  Up next"
    }

    /** Fills the wide card after the list's own binding (title, line, wide picture or the poster behind it). */
    fun bind(vh: ItemAdapter.VH, item: StreamItem) {
        val v = vh.itemView
        val context = v.context
        vh.title.text = runCatching { Versions.shownName(item.copy(name = item.name.substringBefore("  ·  "))) }.getOrDefault(item.name.substringBefore("  ·  "))
        val upNext = isUpNext(item)
        vh.subtitle.text = line(item)
        v.findViewById<TextView?>(R.id.wide_badge)?.visibility = if (upNext) View.VISIBLE else View.GONE
        // Up next has not been started: no progress line.
        if (upNext) vh.watchProgress?.visibility = View.GONE
        // The picture follows the card's rounded corners (owner, 28 Nov: square picture in a curved border).
        v.findViewById<View?>(R.id.wide_frame)?.let { if (!it.clipToOutline) { it.outlineProvider = android.view.ViewOutlineProvider.BACKGROUND; it.clipToOutline = true } }
        val art = v.findViewById<ImageView?>(R.id.wide_art) ?: return
        // The library keeps a path ("/abc.jpg"): a card-size address (emulator check 28 Nov: the path alone drew nothing).
        val wide = runCatching { GlintArt.known(context, item)?.backdrop }.getOrNull()
            ?.let { p -> if (p.startsWith("/")) "https://image.tmdb.org/t/p/w780$p" else p.takeIf { it.startsWith("http") } }
        val poster = runCatching { Ratings.shownPoster(item) }.getOrNull() ?: item.image
        if (wide != null) {
            vh.image.visibility = View.GONE
            art.alpha = 1f
            art.load(wide) { crossfade(false) }
        } else {
            // No wide picture: the poster read very small and drawn large behind (soft), the poster itself on the right.
            vh.image.visibility = if (poster.isNullOrBlank()) View.GONE else View.VISIBLE
            art.alpha = 0.85f
            if (!poster.isNullOrBlank()) art.load(poster) { crossfade(false); size(24, 36) } else art.setImageDrawable(null)
        }
    }

    /**
     * The hero's resume line for a Continue watching title (pp6 + suggestion A): "S3 · E6 · 23 min left · ends at
     * 22:03" and the progress (0..1); null when the item is not one being watched.
     */
    fun resumeLine(context: android.content.Context, item: StreamItem): Pair<String, Float>? {
        if (!(item.id.startsWith("movie_") || item.id.startsWith("ep_"))) return null
        val note = item.note ?: return null
        if (isUpNext(item)) return line(item) to 0f
        val left = minutesLeft(note)
        val ends = if (left > 0) {
            val f = SimpleDateFormat(if (Prefs(context).clock24) "HH:mm" else "h:mm a", Locale.getDefault())
            "  ·  ends at " + f.format(Date(System.currentTimeMillis() + left * 60_000L))
        } else ""
        return (note + ends) to item.progress.coerceAtLeast(0f)
    }

    /** "1 h 4 min left" -> 64, "2 h left" -> 120, "23 min left" -> 23; 0 when the line gives no time left. */
    internal fun minutesLeft(note: String): Int {
        Regex("(\\d+) h (\\d+) min left").find(note)?.let { return it.groupValues[1].toInt() * 60 + it.groupValues[2].toInt() }
        Regex("(\\d+) h left").find(note)?.let { return it.groupValues[1].toInt() * 60 }
        Regex("(\\d+) min left").find(note)?.let { return it.groupValues[1].toInt() }
        return 0
    }
}
