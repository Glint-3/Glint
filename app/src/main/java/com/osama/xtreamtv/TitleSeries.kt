package com.osama.xtreamtv

import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import coil.load
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The series part of a title's page (slice 3, approved 18 Nov: tp-series-first, tp-series-long,
 * tp-series-left-panel, tp-series-one-season): season tabs and one row of episode cards under the
 * buttons, five at a time with "6 – 10 of 30"; Left at the first tab or first card slides in every
 * season (quick menu style, with counts); the main button continues the exact episode. The rules
 * are in [EpisodeRow] (unit tested); this draws them.
 */
class TitleSeries(
    private val activity: AppCompatActivity,
    private val api: XtreamApi,
    private val prefs: Prefs,
    private val item: StreamItem,
    /** The page's place for the episodes (first under the buttons). */
    private val box: LinearLayout,
    /** Where Up from the season tabs goes (the main button). */
    private val upTarget: () -> View?,
    /** The main button's words changed (data came, or back from watching). */
    private val onMainChanged: () -> Unit,
) {
    private fun dp(v: Int) = (v * activity.resources.displayMetrics.density).toInt()

    private var seasons: Map<Int, List<Episode>> = emptyMap()
    private var extras: TitleExtras.Extras? = null
    /** The season shown in the row, and the set of five shown. */
    private var shown = 0
    private var set = 0
    private var row: EpisodeRow.Row? = null
    /** The episodes of the season shown, in the row's order. */
    private var eps: List<Episode> = emptyList()

    /** How many other seasons have their first pictures fetched ahead. */
    private val AHEAD_SEASONS = 9

    private val tabs = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private val counter = TextView(activity).apply {
        androidx.core.widget.TextViewCompat.setTextAppearance(this, R.style.GText_Body)
        // Body size and brighter: it says where you are in the season (owner, 21 Nov).
        setTextSize(TypedValue.COMPLEX_UNIT_PX, activity.resources.getDimension(R.dimen.g_text_body))
        setTextColor(0xD9FFFFFF.toInt())
    }
    private val cards = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }

    /** The copy of the series whose episodes are shown and played (its language: the quick choices). */
    var copyId: String = item.id
        private set

    /** The copy whose episodes are on screen now (the last one that answered); null before any did. */
    private var shownCopy: String? = null

    /**
     * A copy's episodes could not be read: the page says which other copy to show in its place
     * (one that has not failed), or null when there is none. [onCopyOk]: a copy answered.
     */
    var onCopyFailed: (String) -> String? = { null }
    var onCopyOk: (String) -> Unit = {}

    // ---- Lent to the player's Episodes shelf (approved picture player-10, owner 23 Nov) ----

    /**
     * In the player's shelf: Left on the first episode or the first season stays where it is (no
     * seasons panel slides in: the owner, 23 Nov, "right and left not repeat the episodes or switch
     * to a new season"); the episode playing says so; a press is the player's to act on.
     */
    var playerMode = false

    /** The id of the episode playing now, for its "Playing" mark. */
    var playingId: () -> String? = { null }

    /** A card was pressed in the player's shelf; true when the player took it (it then plays nothing itself). */
    var onPick: ((Episode) -> Boolean)? = null

    /** The highlight onto the episode with [id]: its season shown, its set of five in sight. */
    fun focusEpisode(id: String): Boolean {
        val ep = seasons.values.flatten().firstOrNull { it.id == id } ?: return focusEpisodes()
        show(ep.season, focusCard = false)
        val i = eps.indexOfFirst { it.id == id }.coerceAtLeast(0)
        set = i / EpisodeRow.SET
        drawSet(i % EpisodeRow.SET)
        return true
    }

    /** Another copy chosen (another language): its episodes, from the start of the same season. */
    fun useCopy(id: String) {
        if (id == copyId && (loaded || loading)) return
        // Another version may read in another language: its episodes' details are asked for again.
        if (id != copyId) { tmdb.clear(); asked.clear(); tmdbAnswered.clear() }
        copyId = id
        load()
    }

    /**
     * True when the version chosen on the page is heard in Arabic, false when in another language, null when the
     * page does not know: the episodes' stories are asked for in that language (TV 11 Dec: the Turkish version of a
     * series whose card has an Arabic name showed Arabic episode stories).
     */
    var arabicStories: () -> Boolean? = { null }

    /** The story to show while the highlight rests on an episode (null: the series' own again). */
    var onEpisode: (String?) -> Unit = {}

    private fun storyOf(index: Int, c: EpisodeRow.Card): String? {
        val ep = eps.getOrNull(index) ?: return null
        // The provider's own story where TMDB's episodes are not this copy's, or where it reads as the rest of the
        // page does: one written in Arabic letters among TMDB's English ones is left out (TV 11 Dec).
        val own = ep.plot?.takeIf { otherCut(ep.season) || !Versions.hasArabic(it) }
        val story = (tmdbOf(ep, index)?.story ?: own)?.trim()?.takeIf { it.length > 20 } ?: return null
        return "S${ep.season} · E${c.number}  ·  ${c.title}\n$story"
    }

    /** The provider's answer about the series (its first episode, for the copy's quality). */
    var onInfo: (String, SeriesInfo) -> Unit = { _, _ -> }

    /** Adds the sound and subtitles picked on the page to the player's intent (set by the page). */
    var withTracks: (android.content.Intent) -> android.content.Intent = { it }

    val loaded get() = seasons.isNotEmpty()
    val seasonCount get() = seasons.size
    val lastSeason get() = seasons.keys.maxOrNull() ?: 0

    /** The provider's seasons, by number to their episodes; null until they are read. */
    fun seasonSizes(): Map<Int, Int>? = if (loaded) seasons.mapValues { it.value.size } else null

    // ---- Data ----

    private var loading = false
    private var loadJob: kotlinx.coroutines.Job? = null
    /** The copy already asked a second time after it did not answer. */
    private var secondTry: String? = null

    fun load() {
        loading = true
        // One reading at a time: an older one still under way is let go, so its late answer can
        // neither be shown as this copy's nor say "not loading" while this one still is.
        loadJob?.cancel()
        loadJob = activity.lifecycleScope.launch {
            val wanted = copyId
            // One more try after a moment: the provider sometimes drops a request (an empty answer).
            var info: SeriesInfo? = null
            for (attempt in 0..1) {
                info = try { withContext(Dispatchers.IO) { api.seriesInfo(wanted) } } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    if (BuildConfig.GLINT_TEST) android.util.Log.w("GlintTitle", "series info failed: ${e.javaClass.simpleName}")
                    null
                }
                if (info != null || wanted != copyId) break
                kotlinx.coroutines.delay(800)
            }
            loading = false
            if (wanted != copyId) return@launch
            // One card per episode: some providers list an episode twice (two files of it): 21 Nov,
            // season 3 showed "Valar Dohaeris" twice and "20 episodes".
            val got = info?.seasons?.filterValues { it.isNotEmpty() }.orEmpty()
                .mapValues { (_, list) -> list.distinctBy { it.number ?: it.id } }.toSortedMap()
            if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintTitle", "series: ${got.size} seasons, ${got.values.sumOf { it.size }} episodes" + if (info == null) " (no answer)" else "")
            if (got.isEmpty() && info == null && secondTry != wanted) {
                // No answer at all: asked once more, two seconds later, before the copy is called failed
                // (owner, 23 Nov: "you checked one time or more?" -- it was once; this provider often
                // refuses a first question and answers the second).
                secondTry = wanted
                kotlinx.coroutines.delay(2_000)
                if (wanted == copyId) load()
                return@launch
            }
            if (got.isEmpty()) {
                // This copy did not answer (or holds nothing): one copy's failure must not break the
                // page. Another copy that works takes its place; the episodes on screen stay until then.
                val other = onCopyFailed(wanted)
                if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintTitle", "series: that copy did not answer; falling to ${if (other == null) "none" else if (other == shownCopy) "the copy on screen" else "another copy"}")
                if (other != null && other == shownCopy && seasons.isNotEmpty()) { copyId = other; failed = false; onMainChanged(); return@launch }
                if (other != null) { copyId = other; load(); return@launch }
                // None to fall to. What is on screen (another copy's episodes) stays; with nothing on screen, the page says so.
                if (seasons.isNotEmpty() && shownCopy != null) { copyId = shownCopy!!; onMainChanged(); return@launch }
                showFailed(); onMainChanged(); return@launch
            }
            seasons = got
            shownCopy = wanted
            secondTry = null
            failed = false
            onCopyOk(wanted)
            info?.let { onInfo(wanted, it) }
            withContext(Dispatchers.IO) { runCatching { WorkKeys.rememberEpisodes(wanted, seasons) } }
            extras = runCatching { TitlePageData.extras(activity, item) }.getOrNull()
            seasons.keys.maxOrNull()?.let { askTmdb(it) }
            try {
                build()
                show(continueSeason(), focusCard = false)
                onMainChanged()
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                if (BuildConfig.GLINT_TEST) android.util.Log.e("GlintTitle", "series row failed", e)
            }
        }
    }

    /** Back from watching: the marks, the set and the main button follow what was watched. */
    fun refresh() {
        if (!loaded) return
        show(shown, focusCard = false, keepSet = true)
        onMainChanged()
    }

    private fun key(ep: Episode) = "ep_${ep.id}"

    /** TMDB's episodes of each season (names, pictures, lengths), kept in the library ([TitlePageData.season]). */
    private val tmdb = HashMap<Int, List<TitleExtras.Episode>>()
    private val asked = HashSet<Int>()

    private fun tmdbOf(ep: Episode, i: Int): TitleExtras.Episode? =
        if (otherCut(ep.season)) null else tmdb[ep.season]?.firstOrNull { it.number == (ep.number ?: (i + 1)) }

    /**
     * True when this copy cuts the season into other episodes than TMDB's: a dubbed copy's 80 short episodes
     * of a season TMDB lists as 16 long ones. Episode 3 there is not TMDB's episode 3, so TMDB's names, pictures,
     * lengths and stories are not put on it (TV 11 Dec: the dubbed copy carried the original's episode stories).
     */
    private fun otherCut(season: Int): Boolean {
        val theirs = tmdb[season]?.size ?: return false
        val ours = seasons[season]?.size ?: return false
        return theirs > 0 && ours > theirs + 3 && ours * 2 >= theirs * 3
    }

    /** Asks TMDB for [season] once; the row is drawn again when it answers. [then]: run once its episodes are known. */
    /** Seasons TMDB has answered for (with pictures or not). */
    private val tmdbAnswered = HashSet<Int>()

    /** This title's TMDB record, once: while TMDB has not answered for a season, the provider's pictures wait. */
    private val tmdbRef by lazy { runCatching { TitlePageData.refOf(item) }.getOrNull() }

    private fun askTmdb(season: Int, then: (() -> Unit)? = null) {
        if (!asked.add(season)) return
        activity.lifecycleScope.launch {
            val list = runCatching { TitlePageData.season(item, season, arabicStories()) }.getOrDefault(emptyList())
            tmdbAnswered.add(season)
            if (list.isEmpty()) {
                // TMDB has nothing for this season: the provider's pictures, which waited, are drawn now.
                if (season == shown) redrawKeepingFocus(season)
                return@launch
            }
            tmdb[season] = list
            if (season == shown) redrawKeepingFocus(season)
            onMainChanged()
            then?.invoke()
        }
    }

    /**
     * The season shown is drawn again (its details just arrived) with the highlight where it was, or
     * where it was about to land: an answer coming between two sets of five left it on Play (TV 11 Dec).
     */
    private fun redrawKeepingFocus(season: Int) {
        val at = (0 until cards.childCount).firstOrNull { cards.getChildAt(it).isFocused } ?: owedFocus
        show(season, focusCard = false, keepSet = true)
        if (at >= 0) cards.getChildAt(at.coerceIn(0, (cards.childCount - 1).coerceAtLeast(0)))?.requestFocus()
        if (held && !cards.isFocused) release()
    }

    /** True while the row itself holds the highlight for cards being replaced. */
    private var held = false

    private fun release() { held = false; cards.isFocusable = false }

    /** The card a set just drawn still owes the highlight to (-1: none). */
    private var owedFocus = -1

    private fun minutes(ep: Episode): Int {
        val parts = ep.duration?.trim()?.split(':')?.map { it.trim().toIntOrNull() ?: -1 }
        val own = when (parts?.size) { 3 -> parts[0] * 60 + parts[1]; 2 -> parts[0]; else -> 0 }.coerceAtLeast(0)
        if (own > 0) return own
        val i = seasons[ep.season]?.indexOf(ep) ?: 0
        return tmdbOf(ep, i)?.minutes ?: 0
    }

    private fun input(ep: Episode, i: Int): EpisodeRow.In {
        val k = key(ep)
        val watched = prefs.isWatched(k)
        val pos = prefs.position(k)
        val len = minutes(ep) * 60_000L
        val left = if (!watched && pos > 0) (if (len > pos) ((len - pos + 59_999) / 60_000).toInt() else 1) else 0
        val isNew = ep.added > 0 && System.currentTimeMillis() / 1000 - ep.added < 7 * 86_400
        // The provider's name when it is a real one, else TMDB's ("Winter Is Coming"); its picture, else TMDB's.
        val t = tmdbOf(ep, i)
        // TMDB's name first, the provider's only when TMDB has none (owner, 23 Nov: as the pictures).
        val name = EpisodeRow.realName(t?.name) ?: EpisodeRow.realName(ep.title)
        // TMDB's still first, the provider's only when TMDB has none (owner, 23 Nov: measured on "Game of
        // Thrones", the provider had put the 2021 special's pictures on the real episodes 1 and 2).
        // The same order as posters (Foundations: TMDB first).
        // While TMDB has not answered for this season, the provider's picture waits: drawing it first
        // showed a wrong picture for a moment before TMDB's came (owner, 23 Nov, the "polish point").
        val waitTmdb = tmdbRef != null && ep.season !in tmdbAnswered
        val picture = t?.still?.let { "https://image.tmdb.org/t/p/w300$it" } ?: if (waitTmdb) null else ep.image
        // Test builds: where each episode's picture comes from, and which library record the page reads.
        if (BuildConfig.GLINT_TEST && i < 3) android.util.Log.i("GlintTitle", "episode picture S${ep.season}E${ep.number}: " +
            (if (t?.still != null) "TMDB's" else if (waitTmdb) "waiting for TMDB" else if (ep.image != null) "the provider's" else "none") + " | copy $copyId, page reads ${TitlePageData.refOf(item)}")
        return EpisodeRow.In(ep.number ?: (i + 1), name, picture, minutes(ep), watched, left, isNew)
    }

    /** The season of the episode being watched (Continue watching), else the first. */
    private fun continueSeason(): Int {
        val w = prefs.continueWatching(ContentType.SERIES).firstOrNull { it.seriesId == copyId || it.seriesId == item.id }
        val ep = w?.let { e -> seasons.values.flatten().firstOrNull { it.id == e.id } }
        val at = ep?.season?.takeIf { it in seasons } ?: seasons.keys.first()
        // A season seen to its end goes on to the next one (its button offered its last episode again, 3 Dec).
        return EpisodeRow.seasonToPlay(at, seasons.keys.sorted()) { s -> seasons[s].orEmpty().let { l -> l.isNotEmpty() && l.all { prefs.isWatched(key(it)) } } }
    }

    /** "Fri 20 Nov" for the next episode of [season] when TMDB gives a date still to come. */
    private fun nextOf(season: Int): EpisodeRow.Next? {
        val last = seasons[season]?.mapIndexed { i, e -> e.number ?: (i + 1) }?.maxOrNull() ?: return null
        val list = tmdb[season] ?: return null
        return EpisodeRow.nextCard(last, list.map { it.number to it.airDate }, System.currentTimeMillis())
    }

    /** The day the next episode comes (of the playlist's last season), for the status chip; 0 when none is ahead. */
    fun nextAirAt(): Long = seasons.keys.maxOrNull()?.let { nextOf(it)?.airAt } ?: 0L

    private fun coming(season: Int): Pair<Int, String>? {
        nextOf(season)?.let { return it.number to it.line }
        if (tmdb[season] != null) return null
        val n = extras?.next ?: return null
        if (n.season != season) return null
        val date = runCatching { java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(n.airDate ?: "") }.getOrNull() ?: return null
        if (date.time < System.currentTimeMillis() - 86_400_000) return null
        return n.episode to java.text.SimpleDateFormat("EEE d MMM", java.util.Locale.getDefault()).format(date)
    }

    private fun rowOf(season: Int): Pair<List<Episode>, EpisodeRow.Row> {
        val list = (seasons[season] ?: emptyList()).withIndex().sortedBy { it.value.number ?: (it.index + 1) }.map { it.value }
        // The episode still to come: its name and picture from TMDB when TMDB has them already (owner, 23 Nov:
        // "Dexter: Resurrection" episode 5 showed only its number), dimmed as before.
        val next = coming(season)
        val t = next?.let { c -> tmdb[season]?.firstOrNull { it.number == c.first } }
        return list to EpisodeRow.build(list.mapIndexed { i, e -> input(e, i) }, next, EpisodeRow.realName(t?.name), t?.still?.let { "https://image.tmdb.org/t/p/w300$it" })
    }

    // ---- The main button ----

    /** The line under Continue: the share watched and "40 min left"; null when nothing is started. */
    fun mainProgress(): Pair<Float?, String>? {
        if (failed || !loaded) return null
        val s = continueSeason()
        val (list, row) = rowOf(s)
        val c = row.cards.getOrNull(row.focus)?.takeIf { it.mark == EpisodeRow.Mark.STARTED } ?: return null
        val words = c.line ?: return null
        val ep = list.firstOrNull { (it.number ?: 0) == c.number } ?: return null to words
        val pos = prefs.position(key(ep))
        val left = words.substringBefore(" ").toLongOrNull()?.times(60_000L) ?: return null to words
        return (if (pos > 0) (pos.toFloat() / (pos + left)).coerceIn(0.03f, 1f) else null) to words
    }

    /** "Continue S3 · E9", "Play S3 · E10", or null before the episodes are known. */
    fun mainLabel(): String? {
        if (failed) return "Try again"
        if (!loaded) return null
        val s = continueSeason()
        return EpisodeRow.mainButton(s, rowOf(s).second)
    }

    /** The episodes could not be read: said in their place; OK on the main button asks again (code review, 21 Nov). */
    private fun showFailed() {
        box.removeAllViews()
        box.tag = null
        val (head, line) = if (Net.online(activity)) "The episodes can't be loaded now" to "The provider isn't answering. Try again in a moment." else "No internet on this TV" to "Check the Wi-Fi. What is saved on this TV still works."
        box.addView(GlintState.problem(activity, head, line) { playMain() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        box.visibility = View.VISIBLE
        failed = true
    }

    private var failed = false

    /** The episode list is being asked for now (the page waits for it before asking for another copy's). */
    val busy get() = loading

    fun playMain() {
        if (!loaded && !loading) { failed = false; load(); onMainChanged(); return }
        if (!loaded) return
        val (list, r) = rowOf(continueSeason())
        list.getOrNull(r.focus)?.let { play(it) }
    }

    /** Instant play: the episode the main button starts is opened ahead ([PlayerWarm]). */
    fun warmMain() {
        if (!loaded) return
        val (list, r) = rowOf(continueSeason())
        val ep = list.getOrNull(r.focus) ?: return
        val k = key(ep)
        val start = if (prefs.isWatched(k)) 0L else prefs.position(k)
        PlayerWarm.warm(activity, api.episodeUrl(ep.id, ep.ext), PlayerActivity.vodMime(prefs, k), Versions.shownName(item), start)
    }

    private fun play(ep: Episode) {
        val name = Versions.shownName(item)
        val k = key(ep)
        val start = if (prefs.isWatched(k)) 0L else prefs.position(k)
        // The player uses this for the next and previous episode and its episode list.
        Session.seriesQueue = SeriesQueue(copyId, name, item.image, seasons.values.flatten())
        // Said cleanly everywhere it shows (Continue watching, the quick menu, the player):
        // "S1 E1  Winter Is Coming", never the file's name ("|FR| Game of Thrones s01e01").
        val i = seasons[ep.season]?.indexOf(ep) ?: 0
        val number = ep.number ?: (i + 1)
        val epName = EpisodeRow.realName(tmdbOf(ep, i)?.name) ?: EpisodeRow.realName(ep.title)
        val label = "S${ep.season} E$number" + (epName?.let { "  $it" } ?: "")
        val entry = WatchEntry(k, ContentType.SERIES, ep.id, ep.ext, name, label, item.image, seriesId = copyId)
        // (A tablet plays its own copy of the episode when it has one: [Downloads].)
        activity.startActivity(withTracks(PlayerActivity.vodIntent(activity, Downloads.playable(activity, k) ?: api.episodeUrl(ep.id, ep.ext), "$name  ·  $label", k, start, entry, askResume = false)))
    }

    // ---- Downloads (tablets and phones only: nothing here is reached on a TV) ----

    /** A tap on an episode card's download mark. */
    var onDownloadMark: ((Episode) -> Unit)? = null
    val shownSeason get() = shown
    fun episodesOf(season: Int): List<Episode> = seasons[season].orEmpty()
    /** The episode the main button would play. */
    fun nextEpisode(): Episode? { if (!loaded) return null; val (list, r) = rowOf(continueSeason()); return list.getOrNull(r.focus) }

    /** The picture of the episode with this key (TMDB's, else the provider's), for its download. */
    fun stillFor(k: String): String? {
        for ((_, list) in seasons) for ((i, ep) in list.withIndex()) if (key(ep) == k)
            return tmdbOf(ep, i)?.still?.let { "https://image.tmdb.org/t/p/w300$it" } ?: ep.image
        return null
    }

    /** An episode's address and its name everywhere ("S1 E3  Name"), as [play] says it. */
    fun downloadOf(ep: Episode): Pair<String, WatchEntry> {
        val i = seasons[ep.season]?.indexOf(ep) ?: 0
        val number = ep.number ?: (i + 1)
        val epName = EpisodeRow.realName(tmdbOf(ep, i)?.name) ?: EpisodeRow.realName(ep.title)
        val label = "S${ep.season} E$number" + (epName?.let { "  $it" } ?: "")
        return api.episodeUrl(ep.id, ep.ext) to WatchEntry(key(ep), ContentType.SERIES, ep.id, ep.ext, Versions.shownName(item), label, item.image, seriesId = copyId)
    }

    private class Mark(val ep: Episode, val icon: ImageView, val words: TextView)
    private val marks = ArrayList<Mark>()

    private fun addMark(card: View, ep: Episode) {
        val frame = (card as ViewGroup).getChildAt(0) as FrameLayout
        val box = FrameLayout(activity).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xD90E1118.toInt()) }
            isClickable = true
            contentDescription = "Download"
            setOnClickListener { onDownloadMark?.invoke(ep) }
        }
        val icon = ImageView(activity)
        val words = TextView(activity).apply { gravity = Gravity.CENTER; setTextColor(0xFFF2F4F8.toInt()); setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f); maxLines = 1 }
        box.addView(icon, FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER))
        box.addView(words, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // Big enough for a finger (the circle is drawn, the touch area is the whole box).
        frame.addView(box, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.TOP or Gravity.END).apply { topMargin = dp(6); rightMargin = dp(6) })
        val m = Mark(ep, icon, words)
        marks.add(m)
        dressMark(m)
    }

    private fun dressMark(m: Mark) {
        val d = Downloads.of(activity, key(m.ep))
        val running = d?.state == Downloads.State.RUNNING
        m.words.text = if (running) "${Downloads.percent(d!!.done, d.total)}%" else ""
        m.icon.visibility = if (running) View.GONE else View.VISIBLE
        m.icon.setImageResource(when (d?.state) {
            null -> R.drawable.ic_g_download
            Downloads.State.DONE -> R.drawable.ic_g_check
            Downloads.State.QUEUED -> R.drawable.ic_g_clock
            Downloads.State.PAUSED -> R.drawable.ic_g_pause
            Downloads.State.FAILED -> R.drawable.ic_g_refresh
            Downloads.State.RUNNING -> 0
        })
    }

    /** A download moved on: the cards' marks say so. */
    fun refreshMarks() { for (m in marks) dressMark(m) }

    // ---- Drawing ----

    private fun build() {
        box.removeAllViews()
        box.tag = null
        // Built again for another copy: the tabs and the counter leave their old line first
        // (21 Nov: choosing English failed here and the episodes vanished).
        (tabs.parent as? ViewGroup)?.removeView(tabs)
        (counter.parent as? ViewGroup)?.removeView(counter)
        (cards.parent as? ViewGroup)?.removeView(cards)
        // The other rows run to the screen's edge; the episodes are five whole cards inside the margin.
        box.setPadding(0, 0, activity.resources.getDimensionPixelSize(R.dimen.g_edge), 0)
        // More air above the seasons than between the buttons: where to go, apart from what to do (owner, 21 Nov).
        val head = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(16), dp(8), 0) }
        head.addView(tabs, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(counter)
        box.addView(head)
        box.addView(cards, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        box.visibility = View.VISIBLE
    }

    private fun seasonIns(): List<EpisodeRow.SeasonIn> = seasons.map { (n, list) ->
        val year = extras?.seasons?.firstOrNull { it.number == n }?.airYear ?: 0
        val watchedAll = list.all { prefs.isWatched(key(it)) }
        // "New" only for an episode of the last 7 days not yet watched or started: watching it takes the
        // word away (owner, 23 Nov: it stayed for the whole week after the episode was seen).
        val hasNew = list.any { it.added > 0 && System.currentTimeMillis() / 1000 - it.added < 7 * 86_400 &&
            !prefs.isWatched(key(it)) && prefs.position(key(it)) <= 0 }
        EpisodeRow.SeasonIn(n, list.size, year, watchedAll, hasNew)
    }

    /** Shows [season]: its tab lit, its row on the set of the episode to continue. */
    private fun show(season: Int, focusCard: Boolean, keepSet: Boolean = false) {
        val changed = season != shown
        shown = season
        askTmdb(season)
        val (list, r) = rowOf(season)
        eps = list
        row = r
        if (!keepSet || changed) set = r.firstSet
        set = set.coerceIn(0, (r.sets - 1).coerceAtLeast(0))
        drawTabs()
        drawSet(if (focusCard) r.focus - set * EpisodeRow.SET else -1)
        if (changed) { cards.alpha = 0f; cards.animate().alpha(1f).setDuration(GlintMotion.EPISODES_IN).setInterpolator(GlintMotion.ARRIVE).start() }
        // Not measured yet (the data came before the first layout): drawn again at its real width.
        if (box.width == 0) box.post { drawTabs(); drawSet(-1) }
    }

    private fun drawTabs() {
        val focusedSeason = (0 until tabs.childCount).map { tabs.getChildAt(it) }.firstOrNull { it.isFocused }?.tag
        tabs.removeAllViews()
        val all = seasonIns()
        // As many whole tabs as the row holds, measured (owner, 21 Nov: four, then "All 8 seasons",
        // with room to spare), the "All N seasons" chip only when they do not all fit.
        val width = (if (box.width > 0) box.width - box.paddingLeft - box.paddingRight else activity.resources.displayMetrics.widthPixels - dp(96)) - dp(150)
        val layout = EpisodeRow.seasons(all, shown, fitting(all, width))
        when (layout) {
            is EpisodeRow.Seasons.Label -> tabs.addView(TextView(activity).apply {
                androidx.core.widget.TextViewCompat.setTextAppearance(this, R.style.GText_Body)
                text = layout.text
            })
            is EpisodeRow.Seasons.Tabs -> {
                for ((n, label0) in layout.tabs) tabs.addView(tab(tabWords(label0, all.firstOrNull { it.number == n }?.hasNew == true), n == shown).apply {
                    tag = n
                    setOnClickListener { show(n, focusCard = false) }
                    if (onSeasonHold != null) setOnLongClickListener { v -> seasonList(n, v); true }
                    // Resting on a tab shows its season (the row follows the highlight).
                    setOnFocusChangeListener { v, has -> scaleOnFocus.onFocusChange(v, has); if (has && n != shown && !holdTabs && panelColumn == null) v.post { if (v.isFocused && !holdTabs) { show(n, focusCard = false); tabs.findViewWithTag<View>(n)?.requestFocus() } } }
                })
                layout.more?.let { more -> tabs.addView(tab(more, false).apply { tag = "all"; setOnClickListener { openPanel() } }) }
            }
        }
        val up = upTarget()
        for (i in 0 until tabs.childCount) tabs.getChildAt(i).apply { id = View.generateViewId(); if (up != null) nextFocusUpId = up.id.takeIf { it != View.NO_ID } ?: View.NO_ID }
        focusedSeason?.let { t -> tabs.findViewWithTag<View>(t)?.requestFocus() }
        counter.text = counterWords(row?.counter(set))
    }

    /** Hold OK on a season (approved 3 Dec): the page shows this short list under its tab. */
    var onSeasonHold: ((View, String, List<SeasonLine>) -> Unit)? = null

    class SeasonLine(val symbol: Int, val text: String, val note: String?, val act: () -> Unit)

    private fun seasonList(season: Int, tab: View) {
        val list = seasons[season]?.takeIf { it.isNotEmpty() } ?: return
        val keys = list.map { key(it) }
        val all = keys.all { prefs.isWatched(it) }
        fun follow() {
            holdTabs = true
            show(season, focusCard = false, keepSet = true)
            tabs.findViewWithTag<View>(season)?.requestFocus()
            tabs.post { holdTabs = false }
            onMainChanged()
        }
        onSeasonHold?.invoke(tab, "Season $season", listOf(
            SeasonLine(R.drawable.ic_g_check, if (all) "Mark season not watched" else "Mark season watched", if (list.size == 1) "1 episode" else "${list.size} episodes") {
                val before = prefs.setWatchedAll(keys, !all)
                if (all) set = 0
                follow()
                MessagePill.showWithUndo(activity, "Season $season marked " + (if (all) "not watched" else "watched"), R.drawable.ic_g_check) { prefs.restoreWatched(before); follow() }
            },
            // Every episode as if not seen, from the first one.
            SeasonLine(R.drawable.ic_g_replay, "Start the season over", null) {
                val places = keys.associateWith { prefs.position(it) }.filterValues { it > 0 }
                val before = prefs.setWatchedAll(keys, false)
                places.keys.forEach { prefs.savePosition(it, 0) }
                set = 0
                follow()
                MessagePill.showWithUndo(activity, "Season $season starts over", R.drawable.ic_g_replay) {
                    prefs.restoreWatched(before)
                    places.forEach { (k, at) -> prefs.savePosition(k, at) }
                    follow()
                }
            },
        ))
    }

    /** The shown season's year, then the episodes in sight ("2011 · Episodes 1 – 5 of 10"). */
    private fun counterWords(sets: String?): String {
        val year = extras?.seasons?.firstOrNull { it.number == shown }?.airYear ?: 0
        // One season: its label already says how many episodes it has.
        val count = sets ?: if (seasons.size > 1) seasons[shown]?.size?.let { if (it == 1) "1 episode" else "$it episodes" }.orEmpty() else ""
        return EpisodeRow.counterLine(year, count)
    }

    /** How many tabs fit whole in [width], counting the "All N seasons" chip when not all fit. */
    private fun fitting(all: List<EpisodeRow.SeasonIn>, width: Int): Int {
        fun w(text: String) = tab(text, false).let { it.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED); it.measuredWidth + dp(12) }
        val widths = all.sortedBy { it.number }.map { w(tabWords(EpisodeRow.tabLabel(it), it.hasNew).toString()) }
        if (widths.sum() <= width) return all.size
        val chip = w("All ${all.size} seasons")
        // The widest tabs, to be sure any window of that many fits.
        val sorted = widths.sortedDescending()
        var n = 0; var used = chip
        while (n < sorted.size && used + sorted[n] <= width) { used += sorted[n]; n++ }
        return (n + 1).coerceAtLeast(2)
    }

    /** A tab's words, with a small "New" badge for a season that has new episodes. */
    private fun tabWords(label: String, hasNew: Boolean): CharSequence = if (!hasNew) label else android.text.SpannableString("$label  New").apply {
        setSpan(Badge(activity.resources.displayMetrics.density), label.length + 2, length, 0)
    }

    /**
     * "New" as a small rounded badge inside a line of text, drawn whole and centred on the line
     * (owner, 21 Nov: smaller text beside the name looked cut). It takes the text's own colour, so
     * it reads on the lit tab and on the quiet ones.
     */
    private class Badge(private val d: Float) : android.text.style.ReplacementSpan() {
        /** The room the line gave it: the box is drawn inside it, whatever the text measures when drawn (TV 11 Dec: its right end was cut). */
        private var room = 0
        private fun small(p: android.graphics.Paint) = android.graphics.Paint(p).apply { textSize = p.textSize * 0.82f }
        override fun getSize(p: android.graphics.Paint, text: CharSequence, start: Int, end: Int, fm: android.graphics.Paint.FontMetricsInt?): Int =
            kotlin.math.ceil(small(p).measureText(text, start, end) + 16 * d + 8 * d + 4 * d).toInt().also { room = it }
        override fun draw(c: android.graphics.Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, p: android.graphics.Paint) {
            val s = small(p)
            val left = x + 8 * d
            // Never past the room it measured, less the line's own thickness.
            val w = minOf(s.measureText(text, start, end) + 16 * d, room - 8 * d - 2 * d)
            val mid = (top + bottom) / 2f
            val h = s.textSize + 8 * d
            val box = android.graphics.RectF(left, mid - h / 2, left + w, mid + h / 2)
            val line = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = p.color; style = android.graphics.Paint.Style.STROKE; strokeWidth = 1.2f * d; alpha = 200 }
            c.drawRoundRect(box, h / 2, h / 2, line)
            val fm = s.fontMetrics
            s.textAlign = android.graphics.Paint.Align.CENTER
            c.drawText(text, start, end, left + w / 2, mid - (fm.ascent + fm.descent) / 2, s)
        }
    }

    /**
     * A season tab: plain words, not a button's shape (owner, 21 Nov: season pills under the
     * buttons read as a second row of buttons). The season shown is white and a little heavier,
     * with a line in the accent colour under it; the others are grey. The highlight is the
     * page's own white pill with dark words.
     */
    private fun tab(text: CharSequence, lit: Boolean): TextView = TextView(activity).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_PX, activity.resources.getDimension(R.dimen.g_text_body))
        typeface = androidx.core.content.res.ResourcesCompat.getFont(activity, if (lit) R.font.glint_sans_medium else R.font.glint_sans_regular)
        includeFontPadding = false
        maxLines = 1
        gravity = Gravity.CENTER
        isFocusable = true
        isClickable = true
        // Its own highlight: none of the app's general glow under it.
        setTag(R.id.focus_fx, true)
        setTextColor(android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
            intArrayOf(0xFF0B0D12.toInt(), if (lit) 0xFFFFFFFF.toInt() else 0xFF8A93A6.toInt())))
        val side = dp(16)
        setPadding(side, dp(9), side, dp(11))
        val white = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(999).toFloat(); setColor(0xF2FFFFFF.toInt()) }
        val rest: android.graphics.drawable.Drawable = if (!lit) android.graphics.drawable.ColorDrawable(0) else
            android.graphics.drawable.LayerDrawable(arrayOf(android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(2).toFloat(); setColor(activity.themeColor(R.attr.appAccent)) })).apply {
                setLayerGravity(0, Gravity.BOTTOM)
                setLayerHeight(0, dp(3))
                setLayerInsetLeft(0, side)
                setLayerInsetRight(0, side)
            }
        background = android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), white)
            addState(intArrayOf(), rest)
        }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(10) }
    }

    /** The five cards of the set shown; [focusAt] gets the highlight (-1: none). */
    /**
     * Under a finger (a tablet or a phone) a swipe along the episodes brings the next five or the five before:
     * what Right on the last card and Left on the first do with a remote.
     */
    private val swipe by lazy {
        android.view.GestureDetector(activity, object : android.view.GestureDetector.SimpleOnGestureListener() {
            override fun onFling(e1: android.view.MotionEvent?, e2: android.view.MotionEvent, vx: Float, vy: Float): Boolean {
                val r = row ?: return false
                val dx = e2.rawX - (e1?.rawX ?: return false)
                val dy = e2.rawY - e1.rawY
                if (kotlin.math.abs(dx) < dp(60) || kotlin.math.abs(dx) < kotlin.math.abs(dy) * 1.5f) return false
                if (dx < 0 && set < r.sets - 1) { set++; drawSet(0); return true }
                if (dx > 0 && set > 0) { set--; drawSet(0); return true }
                return false
            }
        })
    }
    private val swipeTouch = View.OnTouchListener { _, e -> swipe.onTouchEvent(e) }

    private fun drawSet(focusAt: Int) {
        val r = row ?: return
        val touch = Device.isTouch(activity)
        if (touch) { cards.isClickable = true; cards.setOnTouchListener(swipeTouch) }
        // The highlight is in the cards about to be replaced: the row itself holds it meanwhile, so it never
        // leaves for the Play button and back (TV 11 Dec: it travelled for a moment at every next five).
        if (cards.hasFocus()) { cards.setTag(R.id.focus_fx, true); cards.isFocusable = true; held = cards.requestFocus() }
        cards.removeAllViews()
        marks.clear()
        val gap = dp(12)
        val edge = activity.resources.getDimensionPixelSize(R.dimen.g_edge)
        val total = if (box.width > 0) box.width - box.paddingLeft - box.paddingRight else activity.resources.displayMetrics.widthPixels - edge * 2
        val w = (total - gap * (EpisodeRow.SET - 1)) / EpisodeRow.SET
        val inflater = LayoutInflater.from(activity)
        r.set(set).forEachIndexed { i, c ->
            val index = set * EpisodeRow.SET + i
            val v = inflater.inflate(R.layout.item_g_wide, cards, false)
            v.layoutParams = LinearLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = if (i < EpisodeRow.SET - 1) gap else 0; leftMargin = 0 }
            dress(v, c, w)
            TitleRows.roundPicture(v)
            if (touch) v.setOnTouchListener(swipeTouch)
            if (touch && onDownloadMark != null) eps.getOrNull(index)?.takeIf { c.mark != EpisodeRow.Mark.COMING }?.let { addMark(v, it) }
            v.setOnFocusChangeListener { fv, has ->
                scaleOnFocus.onFocusChange(fv, has)
                if (has) onEpisode(storyOf(index, c)) else cards.post { if (cards.findFocus() == null) onEpisode(null) }
            }
            v.setOnClickListener { eps.getOrNull(index)?.takeIf { c.mark != EpisodeRow.Mark.COMING }?.let { if (onPick?.invoke(it) != true) play(it) } }
            // Long OK marks it watched or not watched (the remote table).
            v.setOnLongClickListener {
                val ep = eps.getOrNull(index)?.takeIf { c.mark != EpisodeRow.Mark.COMING } ?: return@setOnLongClickListener true
                val to = !prefs.isWatched(key(ep))
                prefs.setWatchedAll(listOf(key(ep)), to)
                fun follow() {
                    show(shown, focusCard = false, keepSet = true)
                    cards.getChildAt(i)?.requestFocus()
                    onMainChanged()
                }
                follow()
                // b25 (owner, 4 Dec): with Undo, as every hold that changes something.
                MessagePill.showWithUndo(activity, "Episode ${c.number} marked " + (if (to) "watched" else "not watched"), R.drawable.ic_g_check) {
                    prefs.setWatchedAll(listOf(key(ep)), !to)
                    follow()
                }
                true
            }
            v.id = View.generateViewId()
            cards.addView(v)
        }
        fetchAhead(w)
        // Up from a card goes to the season tab shown.
        val tab = tabs.findViewWithTag<View>(shown) ?: tabs.getChildAt(0)
        for (i in 0 until cards.childCount) cards.getChildAt(i).nextFocusUpId = tab?.id ?: View.NO_ID
        counter.text = counterWords(r.counter(set))
        owedFocus = -1
        if (focusAt >= 0) cards.getChildAt(focusAt.coerceIn(0, cards.childCount - 1))?.let { v ->
            // At once where the row held the highlight; else once the card is on the screen.
            if (held && v.requestFocus()) { release(); return }
            owedFocus = focusAt
            v.post { if (v.isAttachedToWindow) { owedFocus = -1; v.requestFocus() }; release() }
        }
        // Held with no card named: whoever drew gives it to a card ([redrawKeepingFocus]); never left on the row.
        if (held && (focusAt < 0 || cards.childCount == 0)) cards.post { if (held) { if (cards.isFocused) cards.getChildAt(0)?.requestFocus(); release() } }
    }

    private fun pictureKey(url: String) = "episode:$url"

    private var fetchedAhead = false

    /**
     * Once the first season is drawn and the page has settled, the other seasons are made ready,
     * the nearest first: their episodes' names and pictures asked (a season not asked before was
     * drawn twice when shown, first without pictures and again when the answer came: the blink
     * the owner saw, 22 Nov), then the pictures each opens on fetched into memory. Moving to a
     * season then draws it once, whole. A few hundred kB for a long series, once per page.
     */
    private fun fetchAhead(w: Int) {
        if (fetchedAhead || seasons.size < 2 || w <= 0) return
        fetchedAhead = true
        cards.postDelayed({
            if (activity.isFinishing) return@postDelayed
            val near = seasons.keys.filter { it != shown }.sortedBy { kotlin.math.abs(it - shown) }.take(AHEAD_SEASONS)
            for ((n, season) in near.withIndex()) cards.postDelayed({
                if (activity.isFinishing) return@postDelayed
                if (tmdb[season] != null || season in asked) fetchPictures(season) else askTmdb(season) { fetchPictures(season) }
            }, n * 250L)
        }, 1_500)
    }

    /** The pictures [season] opens on, into memory at their own size (a card asks for no more than that). */
    private fun fetchPictures(season: Int) {
        if (activity.isFinishing || season == shown) return
        val r = runCatching { rowOf(season).second }.getOrNull() ?: return
        val loader = coil.Coil.imageLoader(activity)
        var n = 0
        for (c in r.set(r.firstSet)) {
            val url = c.picture ?: continue
            loader.enqueue(coil.request.ImageRequest.Builder(activity).data(url).memoryCacheKey(pictureKey(url)).size(coil.size.Size.ORIGINAL).build())
            n++
        }
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintTitle", "episode pictures fetched ahead: season $season, $n pictures")
    }

    /** One card as drawn: its picture or its big number, and its mark. */
    private fun dress(v: View, c: EpisodeRow.Card, w: Int) {
        val frame = (v as ViewGroup).getChildAt(0) as FrameLayout
        frame.layoutParams = frame.layoutParams.apply { height = w * 9 / 16 }
        val inner = frame.getChildAt(0) as FrameLayout
        v.findViewById<View>(R.id.wide_symbol).visibility = View.GONE
        val image = v.findViewById<ImageView>(R.id.image)
        if (c.picture != null) {
            val asked = android.os.SystemClock.elapsedRealtime()
            // The same key the pictures fetched ahead are kept under ([fetchAhead]): one already in
            // memory is drawn at once, with no dark moment and no fade (owner, 22 Nov: the
            // pictures blinked on every change of season).
            image.load(c.picture) {
                memoryCacheKey(pictureKey(c.picture))
                crossfade(true)
                if (BuildConfig.GLINT_TEST) listener(onSuccess = { _, r -> android.util.Log.i("GlintTitle", "episode picture: ${r.dataSource.name.lowercase()} after ${android.os.SystemClock.elapsedRealtime() - asked} ms") })
            }
        } else image.setImageDrawable(null)
        if (c.picture == null) inner.addView(TextView(activity).apply {
            text = c.number.toString()
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 34f)
            typeface = androidx.core.content.res.ResourcesCompat.getFont(activity, R.font.glint_sans_regular)
            setTextColor(0xE6FFFFFF.toInt())
            includeFontPadding = false
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START).apply { leftMargin = dp(14); topMargin = dp(10) })
        val ep = eps.firstOrNull { (it.number ?: 0) == c.number }
        val mins = ep?.let { minutes(it) } ?: 0
        val length = lengthText(mins, long = true)
        when (c.mark) {
            EpisodeRow.Mark.WATCHED -> inner.addView(ImageView(activity).apply {
                setImageResource(R.drawable.ic_g_check)
                imageTintList = android.content.res.ColorStateList.valueOf(0xCCFFFFFF.toInt())
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(dp(1), 0x99FFFFFF.toInt()) }
                setPadding(dp(4), dp(4), dp(4), dp(4))
            }, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(10), dp(10)) })
            EpisodeRow.Mark.STARTED -> ep?.let { e ->
                val pos = prefs.position(key(e))
                val share = if (mins > 0) (pos.toFloat() / (mins * 60_000L)).coerceIn(0.03f, 1f) else 0.5f
                inner.addView(ProgressLine(activity, share, activity.themeColor(R.attr.appAccent), activity.resources.displayMetrics.density),
                    FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(14), Gravity.BOTTOM))
            }
            EpisodeRow.Mark.UP_NEXT -> v.findViewById<TextView>(R.id.wide_mark).apply {
                text = "Up next"; visibility = View.VISIBLE
                layoutParams = (layoutParams as FrameLayout.LayoutParams).apply { gravity = Gravity.TOP or Gravity.END }
            }
            // A word on the picture, as the Top 10's marks (owner, 21 Nov: the white dot said nothing).
            EpisodeRow.Mark.NEW -> v.findViewById<TextView>(R.id.wide_mark).apply { text = "New"; visibility = View.VISIBLE }
            EpisodeRow.Mark.COMING -> v.alpha = 0.5f
            EpisodeRow.Mark.NONE -> {}
        }
        // In the player's shelf the episode playing says so, whatever else it is.
        if (ep != null && ep.id == playingId()) v.findViewById<TextView>(R.id.wide_mark).apply {
            text = "Playing"; visibility = View.VISIBLE
            layoutParams = (layoutParams as FrameLayout.LayoutParams).apply { gravity = Gravity.TOP or Gravity.START }
        }
        // A watched episode's picture steps back; its tick and "Watched" say why.
        image.alpha = if (c.mark == EpisodeRow.Mark.WATCHED) 0.5f else 1f
        // Its number with its name (owner, 21 Nov: nothing said which episodes these were).
        v.findViewById<TextView>(R.id.title).text = if (c.picture != null || c.mark == EpisodeRow.Mark.COMING) EpisodeRow.numbered(c.number, c.title) else c.title
        v.findViewById<TextView>(R.id.subtitle).text = when (c.mark) {
            EpisodeRow.Mark.WATCHED -> "Watched"
            EpisodeRow.Mark.STARTED -> c.line
            // "New" is said once, on the picture.
            EpisodeRow.Mark.NEW -> length
            EpisodeRow.Mark.COMING -> c.line
            else -> length
        }.orEmpty()
    }

    /** The thin line at the foot of a started episode's picture: Royal for what was watched. */
    private class ProgressLine(context: android.content.Context, private val share: Float, color: Int, private val d: Float) : View(context) {
        private val track = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { this.color = 0x59FFFFFF }
        private val fill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        override fun onDraw(c: android.graphics.Canvas) {
            val left = 12 * d; val right = width - 12 * d; val y = height - 7 * d; val r = 1.5f * d
            c.drawRoundRect(left, y - r, right, y + r, r, r, track)
            c.drawRoundRect(left, y - r, left + (right - left) * share, y + r, r, r, fill)
        }
    }

    // ---- Keys: the row turns five at a time; Left at the start slides in the seasons ----

    /** The highlight is on the episodes (the tabs or a card): the top does not fold for them. */
    fun holds(v: View?): Boolean {
        var p: View? = v
        while (p != null) { if (p === box) return true; p = p.parent as? View }
        return false
    }

    /** The highlight onto the season shown (Down from the buttons, owner 21 Nov). */
    fun focusShownTab(): Boolean {
        val t = tabs.findViewWithTag<View>(shown) ?: tabs.getChildAt(0)?.takeIf { it.isFocusable } ?: return focusEpisodes()
        t.requestFocus()
        return true
    }

    /** The highlight onto the episode row: the episode to continue when it is in sight, else the first. */
    fun focusEpisodes(): Boolean {
        val r = row ?: return false
        if (cards.childCount == 0) return false
        val at = (r.focus - set * EpisodeRow.SET).takeIf { it in 0 until cards.childCount } ?: 0
        val v = cards.getChildAt(at) ?: return false
        v.post { v.requestFocus() }
        return true
    }

    fun onKey(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return false
        if (panelColumn != null) return panelKey(event)
        val f = activity.currentFocus ?: return false
        val r = row ?: return false
        val inCards = f.parent === cards
        val inTabs = f.parent === tabs
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (inCards && cards.indexOfChild(f) == cards.childCount - 1) {
                    if (set < r.sets - 1) { set++; drawSet(0) }
                    // The end of the row: the highlight stays (owner, 21 Nov: it jumped to another row).
                    return true
                }
                if (inTabs && tabs.indexOfChild(f) == tabs.childCount - 1) return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (inCards && cards.indexOfChild(f) == 0) {
                    if (set > 0) { set--; drawSet(EpisodeRow.SET - 1); return true }
                    if (seasons.size > 1 && !playerMode) { openPanel(); return true }
                    return true
                }
                if (inTabs && tabs.indexOfChild(f) == 0) { if (seasons.size > 1 && !playerMode) openPanel(); return true }
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> if (inTabs) {
                // Down from the tabs lands on the episode to continue when it is in sight.
                val at = (r.focus - set * EpisodeRow.SET).takeIf { it in 0 until cards.childCount } ?: 0
                cards.getChildAt(at)?.requestFocus(); return true
            }
        }
        return false
    }

    // ---- The seasons panel (tp-series-left-panel): the quick menu's style, with counts ----

    private var panelRoot: View? = null
    private var panelColumn: LinearLayout? = null

    private fun openPanel() {
        if (seasons.size < 2 || panelColumn != null) return
        // Where Left was pressed: the highlight goes back there (answer 7).
        fromCards = activity.currentFocus?.parent === cards
        val root = activity.findViewById<FrameLayout>(R.id.home_root)
        // The quick menu's dark over the whole screen, deeper towards the column (here on the left).
        val scrim = FrameLayout(activity).apply {
            isClickable = true
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0xF005060A.toInt(), 0xD905060A.toInt(), 0x8F05060A.toInt()))
        }
        val side = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.resources.getDimensionPixelSize(R.dimen.g_edge) - dp(14), dp(66), 0, dp(24))
        }
        val head = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(14), 0, dp(18), dp(12)) }
        head.addView(TextView(activity).apply { androidx.core.widget.TextViewCompat.setTextAppearance(this, R.style.GText_Label); text = "Seasons" }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(TextView(activity).apply { androidx.core.widget.TextViewCompat.setTextAppearance(this, R.style.GText_Label); alpha = 0.7f; text = "${Versions.shownName(item).take(22)}  ·  ${seasons.size}" })
        side.addView(head)
        val column = GlintList.column(activity)
        var focus: View? = null
        for (s in seasonIns()) {
            val words = if (s.year > 0) "Season ${s.number}   ${s.year}" else "Season ${s.number}"
            val line = GlintList.line(activity, words, EpisodeRow.panelCount(s), tickable = true, ticked = s.finished) {
                // The season first, the highlight onto it, and only then the list away: removing the
                // list first let the highlight fall on another tab, which showed that season instead
                // (owner, 21 Nov: a season already among the tabs did nothing).
                holdTabs = true
                show(s.number, focusCard = false)
                val target = if (fromCards) cards.getChildAt(0) else tabs.findViewWithTag<View>(s.number)
                target?.requestFocus()
                closePanel(back = false)
                target?.requestFocus()
                tabs.post { holdTabs = false }
            }
            // The season shown carries the categories list's thin Royal mark.
            line.addView(View(activity).apply {
                background = GradientDrawable().apply { cornerRadius = dp(2).toFloat(); setColor(activity.themeColor(R.attr.appAccent)) }
                visibility = if (s.number == shown) View.VISIBLE else View.INVISIBLE
            }, 0, LinearLayout.LayoutParams(dp(3), dp(18)).apply { rightMargin = dp(10) })
            GlintList.add(column, line)
            if (s.number == shown) focus = line
        }
        val room = root.height - dp(66 + 24 + 40)
        val (panel, lines) = GlintList.panel(activity, column, room)
        panel.background = null
        panel.elevation = 0f
        side.addView(panel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, GlintList.height(activity, lines)))
        scrim.addView(side, FrameLayout.LayoutParams(dp(288) + side.paddingLeft, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START))
        root.addView(scrim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        panelRoot = scrim
        panelColumn = column
        // It slides in from the left, the side it lives on.
        scrim.alpha = 0f
        scrim.animate().alpha(1f).setDuration(GlintMotion.SCRIM_IN).start()
        side.translationX = -dp(48).toFloat()
        side.animate().translationX(0f).setDuration(GlintMotion.SEASONS_IN).setInterpolator(GlintMotion.ARRIVE).start()
        val first = focus ?: column.getChildAt(0)
        first?.post { first.requestFocus(); GlintList.showLine(column, column.indexOfChild(first)) }
    }

    /** Closes the panel; the highlight returns to where Left was pressed. */
    private var fromCards = false
    /** While a season chosen in the list settles, a tab taking the highlight does not switch seasons. */
    private var holdTabs = false

    fun closePanel(back: Boolean = true): Boolean {
        val p = panelRoot ?: return false
        (p.parent as? ViewGroup)?.removeView(p)
        panelRoot = null
        panelColumn = null
        if (back) (if (fromCards) cards.getChildAt(0) else tabs.findViewWithTag<View>(shown) ?: tabs.getChildAt(0))?.requestFocus()
        return true
    }

    private fun panelKey(event: KeyEvent): Boolean {
        val column = panelColumn ?: return false
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                val i = (0 until column.childCount).firstOrNull { column.getChildAt(it).isFocused } ?: 0
                val next = (if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP) i - 1 else i + 1).coerceIn(0, column.childCount - 1)
                column.getChildAt(next)?.requestFocus()
                GlintList.showLine(column, next)
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_BACK -> { closePanel(); return true }
            KeyEvent.KEYCODE_DPAD_LEFT -> return true
        }
        return false
    }
}
