package com.osama.xtreamtv

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import coil.load
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The title page of Glint 3.0 (approved 18 Nov, tp-movie-first.png; plan items t1-t16). A page you
 * go into: the page bar, then the same picture and words as the hero of Home and Movies (HomeHero:
 * logo, picture, scores and story come from the one library through the art rules), then the page's
 * buttons and quick choices, then its rows.
 *
 * Everything it shows or keeps goes through the rules made in Foundations, never a copy of them:
 * which copy plays ([Versions]), watched, progress and favourites by work ([Prefs], [WorkKeys]),
 * trailers and extras ([TitlePageData], asked through [Jobs]), the page's shape ([TitlePlan]).
 */
class TitleActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(Look.wrap(newBase))

    companion object {
        /** Resting this long on the top of the page starts the muted preview (approved 18 Nov). */
        private const val PREVIEW_AFTER_MS = 3_000L
        /** The highlight rests this long on Play before its film is opened ahead (not on a passing highlight). */
        private const val WARM_AFTER_MS = 1_200L
        /** Subtitles off; the line that opens the rest of the subtitle languages. */
        private const val OFF = "Off"
        private const val MORE = "\u0000more"
        private const val CHANGE_NOTE_MS = 4_000L
        /** Zoomed as Home's previews: a cinema trailer's black bars fall outside the picture. */
        private const val PREVIEW_ZOOM = 1.33f
        /** YouTube writes the video's name for its first seconds: the preview comes in after them. */
        private const val PREVIEW_FADE_IN_MS = 3_000L
        /** From this much of its fade the preview counts as seen: Back closes it first; fainter, Back leaves the page. */
        private const val PREVIEW_SEEN = 0.35f
        private const val EXTRA_TYPE = "type"
        private const val EXTRA_ID = "id"
        private const val EXTRA_NAME = "name"
        private const val EXTRA_IMAGE = "image"
        private const val EXTRA_EXT = "ext"
        private const val EXTRA_RATING = "rating"
        private const val EXTRA_CATEGORY = "category"
        private const val EXTRA_YEAR = "year"
        private const val EXTRA_RATING_ID = "rating_id"
        private const val EXTRA_TRAIL = "trail"
        private const val EXTRA_SURPRISE = "surprise"
        /** Search's top result "Play": a film starts as soon as its copies are known; a series opens on Play. */
        const val EXTRA_PLAY = "play_now"

        /** Surprise me's other picks, waiting for "Another one" (kept while the app runs), and its trail. */
        var surprisePool: ArrayDeque<StreamItem> = ArrayDeque()
        var surpriseTrail: String? = null

        /** Titles this page is for: movies and series. */
        fun handles(item: StreamItem) = item.type == ContentType.MOVIE || item.type == ContentType.SERIES

        fun intent(context: Context, item: StreamItem, trail: String? = null, surprise: Boolean = false): Intent =
            Intent(context, TitleActivity::class.java)
                .putExtra(EXTRA_TYPE, item.type.name)
                .putExtra(EXTRA_ID, item.id)
                .putExtra(EXTRA_NAME, item.name)
                .putExtra(EXTRA_IMAGE, item.image)
                .putExtra(EXTRA_EXT, item.ext)
                .putExtra(EXTRA_RATING, item.rating)
                .putExtra(EXTRA_CATEGORY, item.categoryId)
                .putExtra(EXTRA_YEAR, item.year)
                .putExtra(EXTRA_RATING_ID, item.ratingId)
                .putExtra(EXTRA_TRAIL, trail)
                .putExtra(EXTRA_SURPRISE, surprise)
    }

    private lateinit var api: XtreamApi
    private lateinit var prefs: Prefs
    private lateinit var item: StreamItem
    private lateinit var hero: HomeHero
    private lateinit var buttons: LinearLayout
    private lateinit var quick: LinearLayout
    private lateinit var trailerView: TrailerView
    private lateinit var clock: TextView

    /** Where the title was opened from ("Movies", "Movies  ›  Drama"), the hero's small line. */
    private var trail: String = "Movies"

    /** The provider's file type, once its details are read (it may differ from the list's). */
    private var ext: String? = null
    /** The copies of this film in the playlist, once known ([Versions.of]). */
    private var copies: Versions.CopySet? = null
    /** The trailer to play: the provider's, else TMDB's official one. */
    private var trailer: String? = null
    private val openedAt = android.os.SystemClock.uptimeMillis()

    private val movieKey get() = "movie_${item.id}"
    private val isSeries get() = item.type == ContentType.SERIES
    /** The season tabs and episode row (series only). */
    private var series: TitleSeries? = null

    private val tick = object : Runnable {
        override fun run() {
            clock.text = GlintTopBar.clockText(this@TitleActivity)
            clock.postDelayed(this, 20_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (BuildConfig.GLINT_TEST) MainSampler.register(this)
        TitleOpen.mark("page starts")
        api = Session.api(this) ?: return goToLogin()
        prefs = Prefs(this)
        val id = intent.getStringExtra(EXTRA_ID) ?: return finish()
        item = StreamItem(
            type = if (intent.getStringExtra(EXTRA_TYPE) == ContentType.SERIES.name) ContentType.SERIES else ContentType.MOVIE,
            id = id,
            name = intent.getStringExtra(EXTRA_NAME) ?: "",
            image = intent.getStringExtra(EXTRA_IMAGE),
            categoryId = intent.getStringExtra(EXTRA_CATEGORY),
            ext = intent.getStringExtra(EXTRA_EXT),
            num = null,
            rating = intent.getStringExtra(EXTRA_RATING),
            year = intent.getStringExtra(EXTRA_YEAR),
            ratingId = intent.getStringExtra(EXTRA_RATING_ID),
        )
        ext = item.ext
        Appearance.apply(this)
        setContentView(R.layout.activity_title_glint)
        TitleOpen.mark("page laid out")
        clock = findViewById(R.id.clock)
        buttons = findViewById(R.id.title_buttons)
        quick = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
        trailerView = findViewById(R.id.title_trailer)

        // The top of the page is the hero of Home and Movies, showing this one title at once.
        hero = HomeHero(this, onMain = { series?.playMain() ?: play(0L) }, onDetails = {}, onFavourite = { prefs.toggleFavorite(it) }, isFavourite = { prefs.isFavorite(it) })
        hero.scoreChips = false
        hero.plainFacts = true
        // Opening (t16): Home's still picture stays until this page's words are drawn where Home had
        // them; then the buttons and rows rise in. Set before the hero's first words.
        arrival = TitleOpen.arrive(this, hero, listOf(quick0(), buttons, findViewById(R.id.title_progress)), findViewById(R.id.home_rows))
        // The story's room never changes (22 Nov, measured: an episode with a two-line story lifted
        // the episodes and every row under them by one line, 34 px, and back).
        findViewById<TextView>(R.id.hero_story).minLines = 3
        trail = intent.getStringExtra(EXTRA_TRAIL) ?: if (item.type == ContentType.SERIES) "Series" else "Movies"
        hero.show(HomeHero.Content(item, trail, "Play"), now = true)

        showButtons()
        showScores()
        // The highlight glides along the rows' cards, as on Home and Movies.
        FocusGlide(this)
        // The page moves only by its own smooth landing (owner, 21 Nov: the last row jumped at once:
        // the scroll view's own jump to a highlight below the screen came before the glide).
        findViewById<FocusScrollView>(R.id.home_scroll).selfScroll = true
        // A row above that changes height (the episodes redrawn when TMDB answers) would move the row
        // the highlight is in: it lands again, whole under the small top (20 Nov: lengths peeked).
        findViewById<View>(R.id.home_rows).addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (folded) landingAt?.let { s -> findViewById<android.widget.ScrollView>(R.id.home_scroll).let { sc -> if (sc.scrollY != landTop(s)) sc.post { if (folded) sc.smoothScrollTo(0, landTop(s)) } } }
        }
        // Into the rows: the top folds; back to the buttons: it unfolds.
        window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { _, now ->
            if (copyList != null || menuList != null) return@addOnGlobalFocusChangeListener
            // The quick menu over the page: the page stays as it is behind it (21 Nov: it unfolded
            // with its rows still scrolled, the rows above out of sight).
            if (QuickMenu.of(this)?.isOpen == true || (now != null && !inPage(now))) return@addOnGlobalFocusChangeListener
            // The episodes sit under the buttons in the first view (tp-series-first): no fold for them.
            val onEpisodes = series?.holds(now) == true
            val rows = inRows(now) && !onEpisodes
            fold(rows)
            if (rows) landRow(now)
            else {
                // Back on the buttons, the choices or the episodes: the rows start at their top again,
                // and a landing still waiting is dropped. While the page loads, the highlight can pass
                // through a row for a moment (a button rebuilt under it): its landing then ran after
                // the top had unfolded and left the season tabs and episode pictures scrolled out of
                // sight under it (the TV and the emulator, 21 Nov).
                val sc = findViewById<android.widget.ScrollView>(R.id.home_scroll)
                sc.removeCallbacks(landing)
                landingAt = null
                if (sc.scrollY != 0) sc.smoothScrollTo(0, 0)
            }
            schedulePreview()
        }
        if (isSeries) series = TitleSeries(this, api, prefs, item, section(TitlePlan.RowKind.EPISODES), { buttons.getChildAt(0) }, { refreshMain() }).also { it.withTracks = ::withTracks; it.onInfo = { id, info -> seriesInfos[id] = info }; it.onCopyFailed = ::seriesCopyFailed; it.onCopyOk = { id -> viewerPicked = false; CopyHealth.markOk(healthKey(id)) }; it.onEpisode = ::episodeStory; it.arabicStories = { copies?.let { set -> playCopy()?.let { c -> audioOf(c, set) == "Arabic" } } }; it.onSeasonHold = ::openSeasonList }
        // A tablet or a phone: each episode card's download mark (set before the cards are drawn).
        if (Device.isTouch(this)) series?.let { s ->
            s.onDownloadMark = { ep -> val (url, entry) = s.downloadOf(ep); if (Downloads.of(this, entry.key) == null) download(entry, url) else removeDownload(entry) }
        }
        showLoadingRows()
        loadDetails()
        loadCopies()
        loadTrailer()
        loadRows()
        TitleOpen.mark("page made")
    }

    override fun onResume() {
        super.onResume()
        if (::item.isInitialized) FamilyReports.title("Title", item.name)
        val t0 = android.os.SystemClock.elapsedRealtime()
        tick.run()
        readTracks()
        val t1 = android.os.SystemClock.elapsedRealtime()
        series?.refresh()
        val t2 = android.os.SystemClock.elapsedRealtime()
        // Back from the player: Continue and its time follow what was watched.
        if (::buttons.isInitialized && buttons.childCount > 0) showButtons(keepFocus = true)
        // And the choices above them: what the player learned while it played (a subtitle track's
        // language, read from its words) shows at once (21 Nov: "Subtitles: On" stayed after "Arabic" was learned).
        if (::buttons.isInitialized && copies != null && copyList == null) showQuick(keepFocus = true)
        scheduleWarm()
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintTitle", "resume: tracks ${t1 - t0} ms, episodes ${t2 - t1} ms, buttons ${android.os.SystemClock.elapsedRealtime() - t2} ms")
    }

    override fun onPause() {
        super.onPause()
        clock.removeCallbacks(tick)
        stopPreview()
        // Never reading a copy while one plays: the provider counts each open file as a connection.
        tracksJob?.cancel()
        closeTrailer()
        if (::buttons.isInitialized) buttons.removeCallbacks(warmUp)
        // pp9 (TV, 9 Dec): closing the page let the film opened ahead go in onStop, which runs while the page
        // under it fades back in; a player's release waits for the video decoder (0.2-0.5 s), so the fade
        // stuttered. Closing: it goes now, before the page under it is shown.
        if (isFinishing) PlayerWarm.drop("the page was closed")
    }

    override fun onStart() {
        super.onStart()
        if (Device.isTouch(this)) { Downloads.listen(downloadsChanged); downloadsChanged() }
    }

    override fun onStop() {
        previewedThisVisit = false
        if (Device.isTouch(this)) Downloads.forget(downloadsChanged)
        super.onStop()
        // The film opened ahead and not taken by the player (the page was left another way): let go.
        PlayerWarm.drop("the page was left")
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::hero.isInitialized) hero.stop()
    }

    // ---- Buttons ----

    private fun facts() = TitlePlan.Facts(isSeries = item.type == ContentType.SERIES, hasTrailer = trailer != null,
        fromSurprise = intent.getBooleanExtra(EXTRA_SURPRISE, false) && surprisePool.isNotEmpty())

    /** "Another one": Surprise me's next pick opens in this page's place (Back still returns to where Surprise me was pressed). */
    private fun anotherOne() {
        val next = surprisePool.removeFirstOrNull() ?: return
        startActivity(intent(this, next, surpriseTrail, surprise = true))
        finish()
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
    }

    /** The buttons in the order of [TitlePlan.buttons]; the highlight opens on the first. */
    private fun showButtons(keepFocus: Boolean = false) {
        val focusedIndex = (0 until buttons.childCount).firstOrNull { buttons.getChildAt(it).isFocused }
        buttons.removeAllViews()
        val f = facts()
        for (b in TitlePlan.buttons(f)) {
            val view = when (b) {
                TitlePlan.Button.MAIN -> mainButton(main = TitlePlan.royal(f) == b)
                TitlePlan.Button.TRAILER -> Glint.pill(this, "Trailer", R.drawable.ic_g_trailer, main = TitlePlan.royal(f) == b).apply { setOnClickListener { openTrailer() } }
                TitlePlan.Button.MY_LIST -> myListButton()
                TitlePlan.Button.MORE -> Glint.pill(this, "More", R.drawable.ic_g_more).apply { setOnClickListener { openMore(this) } }
                TitlePlan.Button.ANOTHER_ONE -> Glint.pill(this, "Another one", R.drawable.ic_g_shuffle).apply { setOnClickListener { anotherOne() } }
                TitlePlan.Button.WATCH_FOR_IT -> null
            } ?: continue
            buttons.addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(12) })
        }
        // A tablet or a phone: Download, before More (mock-ups A and B, owner 14 Dec). Never on a TV.
        downloadPill = null
        if (Device.isTouch(this)) downloadButton()?.let { pill ->
            val more = (0 until buttons.childCount).firstOrNull { (buttons.getChildAt(it) as? TextView)?.text == "More" } ?: buttons.childCount
            buttons.addView(pill, more, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(12) })
        }
        // Left and Right stay in the row (20 Nov: Right jumped into the rows while the page unfolded).
        val row = (0 until buttons.childCount).map { buttons.getChildAt(it) }
        for (v in row) v.id = View.generateViewId()
        // Each button's neighbours, named: Right is always the next button, Left the one before.
        for ((i, v) in row.withIndex()) {
            v.nextFocusLeftId = row.getOrNull(i - 1)?.id ?: v.id
            v.nextFocusRightId = row.getOrNull(i + 1)?.id ?: v.id
        }
        val target = if (keepFocus && focusedIndex != null) buttons.getChildAt(focusedIndex.coerceAtMost(buttons.childCount - 1)) else buttons.getChildAt(0)
        if (!keepFocus || focusedIndex != null || currentFocus == null) target?.post { target.requestFocus() }
        // The sound and subtitles pill closes the row, after More.
        (quick.parent as? ViewGroup)?.removeView(quick)
        buttons.addView(quick, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { gravity = android.view.Gravity.CENTER_VERTICAL })
        wirePill()
        showProgressLine()
    }

    /**
     * Under Continue: a thin Royal bar and the real time left ("51 min left"), approved picture C
     * (owner, 23 Nov). Its place is kept when nothing is started, so the rows below never jump.
     */
    private fun showProgressLine() {
        val line = findViewById<View>(R.id.title_progress) ?: return
        val words = findViewById<TextView>(R.id.title_progress_words)
        val fill = findViewById<View>(R.id.title_progress_fill)
        val bar = findViewById<View>(R.id.title_progress_bar)
        val p: Pair<Float?, String>? = series?.mainProgress() ?: run {
            val pos = prefs.position(movieKey)
            if (pos <= 0) return@run null
            val work = WorkKeys.of(movieKey)
            val length = prefs.continueWatching(ContentType.MOVIE).firstOrNull { it.key == movieKey || (work != null && WorkKeys.of(it.key) == work) }?.duration ?: 0L
            if (length > pos) (pos.toFloat() / length).coerceIn(0.03f, 1f) to leftText(length - pos) else null to "Stopped at ${formatDuration(pos)}"
        }
        if (p == null) { line.visibility = View.INVISIBLE; return }
        words.text = p.second
        bar.visibility = if (p.first != null) View.VISIBLE else View.GONE
        p.first?.let { share -> fill.layoutParams = fill.layoutParams.apply { width = (dp(64) * share).toInt() }; fill.requestLayout() }
        line.visibility = View.VISIBLE
    }

    /** Right from the last button reaches the sound pill, Left from it returns; Right on it stays. */
    private fun wirePill() {
        val last = (0 until buttons.childCount).map { buttons.getChildAt(it) }.lastOrNull { it !== quick } ?: return
        if (last.id == View.NO_ID) return
        val pill = quick.getChildAt(0)
        if (pill == null) { last.nextFocusRightId = last.id; return }
        if (pill.id == View.NO_ID) pill.id = View.generateViewId()
        last.nextFocusRightId = pill.id
        pill.nextFocusLeftId = last.id
        pill.nextFocusRightId = pill.id
        pill.nextFocusUpId = pill.id
    }

    /**
     * A series' main button follows its episodes ("Play S1 · E1", "Continue S3 · E9 · 40 min left")
     * by changing its words in place: rebuilding the buttons while the episodes came in let the
     * highlight fall onto the Audio choice above (owner, 21 Nov: the page opened on Audio).
     */
    private fun refreshMain() {
        val s = series ?: return
        // The seasons and the next episode's day may be known now.
        seriesExtras?.let { showSeriesChips(it) }
        checkMatch()
        val main = buttons.getChildAt(0) as? TextView
        if (main == null) { showButtons(keepFocus = true); return }
        main.text = s.mainLabel() ?: "Play"
        showProgressLine()
        if (currentFocus == null || quick.findFocus() != null && !userMoved) main.requestFocus()
    }

    private fun firstFocusable(g: ViewGroup) = (0 until g.childCount).firstOrNull { g.getChildAt(it).isFocusable } ?: -1

    /** The viewer has pressed a key on this page (the page may then move the highlight no more by itself). */
    private var userMoved = false

    /** "2 h 18 min left", "40 min left". */
    private fun leftText(ms: Long): String {
        val m = (ms / 60_000).coerceAtLeast(1)
        return if (m >= 60) lengthText(m.toInt(), long = true) + " left" else "$m min left"
    }

    // The Continue button is plain, like Play (owner, 21 Nov late: the fill inside it read as a smudge).
    // How far in is said by its words and by the line on the episode's picture.

    /** Play, or Continue with the time already watched when this film (any copy of it) was started. */
    private fun mainButton(main: Boolean): View {
        series?.let { s ->
            return Glint.pill(this, s.mainLabel() ?: "Play", R.drawable.ic_g_play_fill, main = main).apply {
                setPadding(dp(30), paddingTop, dp(34), paddingBottom)
                setOnClickListener { s.playMain() }
            }
        }
        val pos = prefs.position(movieKey)
        // The film's length where Continue watching knows it (any copy of the work).
        val work = WorkKeys.of(movieKey)
        val entry = prefs.continueWatching(ContentType.MOVIE).firstOrNull { it.key == movieKey || (work != null && WorkKeys.of(it.key) == work) }
        val length = entry?.duration ?: 0L
        // The time left goes under the button with its bar (approved picture C, 23 Nov).
        val label = if (pos <= 0) "Play" else "Continue"
        return Glint.pill(this, label, R.drawable.ic_g_play_fill, main = main).apply {
            // More room on both sides than the others, so the main action stands out, its symbol
            // kept beside the word as in the approved design (owner, 20 Nov).
            setPadding(dp(30), paddingTop, dp(34), paddingBottom)
            setOnClickListener { play(prefs.position(movieKey)) }
            // b25 (owner, 4 Dec, mock-up 2): hold OK on Continue offers the start, with Cancel first in reach.
            if (pos > 0) setOnLongClickListener { anchor -> openFromStart(anchor); true }
        }
    }

    /** Hold OK on Continue: "Play from the beginning" or Cancel, under the button. */
    private fun openFromStart(anchor: View) {
        closeCopies(refocus = false)
        closeMore(refocus = false)
        val column = GlintList.column(this)
        val lines = listOf(
            Triple(R.drawable.ic_g_replay, "Play from the beginning", null as String?) to { play(-1L) },
            Triple(R.drawable.ic_g_close, "Cancel", null as String?) to {},
        )
        for ((what, action) in lines) {
            val (symbol, text, note) = what
            val line = GlintList.line(this, text, note, symbol = symbol) { closeMore(); action() }
            closeWhenLeft(line, column) { closeMore(refocus = false) }
            GlintList.add(column, line)
        }
        placeUnder(anchor, column, dp(340))
        menuList = column
        menuBack = anchor
        column.getChildAt(1)?.let { v -> v.post { v.requestFocus() } }
    }

    private fun myListButton(): View {
        fun label(on: Boolean) = if (on) "In my list" else "My list"
        val on = prefs.isFavorite(item)
        return Glint.pill(this, label(on), if (on) R.drawable.ic_g_heart_fill else R.drawable.ic_g_heart).apply {
            setOnClickListener {
                val now = prefs.toggleFavorite(item)
                text = label(now)
                Glint.setSymbol(this, if (now) R.drawable.ic_g_heart_fill else R.drawable.ic_g_heart, textColors)
            }
        }
    }

    // ---- Playing ----

    /**
     * Plays the film: from [startMs] in the copy being watched, or from the start in the best copy
     * (its original language first, then the highest quality this TV can play: [Versions.best]).
     */
    private class Target(val url: String, val name: String, val key: String, val startMs: Long, val entry: WatchEntry)

    private fun play(startMs: Long) {
        val t = target(startMs)
        // (A tablet plays its own copy of the film when it has one: [Downloads].)
        startActivity(withTracks(PlayerActivity.vodIntent(this, Downloads.playable(this, t.key) ?: t.url, t.name, t.key, t.startMs, t.entry, askResume = false)))
    }

    // ---- Downloads (tablets and phones only: nothing here is reached on a TV) ----

    private var downloadPill: TextView? = null
    private var downloadKey: String? = null
    private val downloadsChanged: () -> Unit = { dressDownloadPill(); series?.refreshMarks() }

    private fun downloadButton(): View? {
        if (isSeries) {
            // Shown at once; the episodes may still be arriving when it is tapped.
            return Glint.pill(this, "Download", R.drawable.ic_g_download).apply {
                setOnClickListener { if (series?.loaded == true) openDownloadList(this) else MessagePill.say(this@TitleActivity, "The episodes are still loading", R.drawable.ic_g_download) }
            }
        }
        val pill = Glint.pill(this, "Download", R.drawable.ic_g_download)
        pill.setOnClickListener {
            val t = target(0L)
            if (Downloads.of(this, t.key) == null) download(t.entry, t.url) else startActivity(Intent(this, DownloadsActivity::class.java))
        }
        downloadPill = pill
        downloadKey = target(0L).key
        dressDownloadPill()
        return pill
    }

    private fun dressDownloadPill() {
        val pill = downloadPill ?: return
        val d = downloadKey?.let { Downloads.of(this, it) }
        val words = when (d?.state) {
            null -> "Download"
            Downloads.State.DONE -> "Downloaded"
            Downloads.State.RUNNING -> "Downloading ${Downloads.percent(d.done, d.total)}%"
            Downloads.State.QUEUED -> "Waiting its turn"
            Downloads.State.PAUSED -> "Paused"
            Downloads.State.FAILED -> "Try again"
        }
        if (pill.text.toString() != words) pill.text = words
    }

    /** Asks the provider for the size, then queues it: the size is said as it starts, with Undo. */
    private fun download(entry: WatchEntry, url: String) {
        lifecycleScope.launch {
            Downloads.askNotice(this@TitleActivity)
            val size = Downloads.size(url)
            val still = series?.stillFor(entry.key)
            val no = withContext(Dispatchers.IO) { Downloads.add(this@TitleActivity, entry, url, size, still) }
            if (no != null) MessagePill.say(this@TitleActivity, no, R.drawable.ic_g_download)
            else MessagePill.showWithUndo(this@TitleActivity, listOf("Downloading " + (entry.subtitle?.substringBefore("  ") ?: entry.title), Downloads.sizeText(size)).filter { it.isNotEmpty() }.joinToString("  ·  "),
                R.drawable.ic_g_download) { Downloads.remove(this@TitleActivity, entry.key) }
        }
    }

    /** Several at once (a season): queued one after another, one message for all, one Undo. */
    private fun downloadAll(list: List<Pair<String, WatchEntry>>) {
        Downloads.askNotice(this)
        val added = list.filter { (url, entry) -> Downloads.of(this, entry.key) == null && Downloads.add(this, entry, url, -1L, series?.stillFor(entry.key)) == null }
        if (added.isEmpty()) return MessagePill.say(this, if (list.isEmpty()) "Already in Downloads" else "Not enough room on this device", R.drawable.ic_g_download)
        MessagePill.showWithUndo(this, (if (added.size == 1) "1 episode" else "${added.size} episodes") + " added to Downloads", R.drawable.ic_g_download) {
            for ((_, entry) in added) Downloads.remove(this, entry.key)
        }
    }

    /** Removed only when the Undo has passed: a finished download is not lost to one wrong tap. */
    private fun removeDownload(entry: WatchEntry, onUndo: () -> Unit = {}) {
        var undone = false
        MessagePill.showWithUndo(this, "Removing " + (entry.subtitle?.substringBefore("  ") ?: entry.title) + " from Downloads", R.drawable.ic_g_trash) { undone = true; onUndo() }
        buttons.postDelayed({ if (!undone) Downloads.remove(applicationContext, entry.key) }, 5300)
    }

    /** Mock-up B: the whole season, the next one to watch, or a list to tick. */
    private fun openDownloadList(anchor: View, choosing: Boolean = false) {
        val s = series ?: return
        val season = s.shownSeason
        val all = s.episodesOf(season).map { s.downloadOf(it) }
        closeCopies(refocus = false)
        closeMore(refocus = false)
        val column = GlintList.column(this)
        fun add(line: View) { closeWhenLeft(line, column) { closeMore(refocus = false) }; GlintList.add(column, line) }
        if (!choosing) {
            val left = all.filter { Downloads.of(this, it.second.key) == null }
            add(GlintList.line(this, "All of season $season", if (left.size == all.size) "${all.size} episodes" else "${left.size} more of ${all.size}", symbol = R.drawable.ic_g_download) { closeMore(); downloadAll(left) })
            s.nextEpisode()?.let { s.downloadOf(it) }?.takeIf { Downloads.of(this, it.second.key) == null }?.let { (url, entry) ->
                add(GlintList.line(this, "Next to watch", entry.subtitle?.substringBefore("  "), symbol = R.drawable.ic_g_play) { closeMore(); download(entry, url) })
            }
            add(GlintList.line(this, "Choose episodes", "tick the ones you want", symbol = R.drawable.ic_g_check) { openDownloadList(anchor, choosing = true) })
            add(GlintList.line(this, "See Downloads", null, symbol = R.drawable.ic_g_more) { closeMore(); startActivity(Intent(this, DownloadsActivity::class.java)) })
        } else for ((url, entry) in all) {
            var has = Downloads.of(this, entry.key) != null
            lateinit var line: LinearLayout
            // The tick changes in place: the list stays where it was scrolled to.
            line = GlintList.line(this, entry.subtitle ?: entry.title, tickable = true, ticked = has) {
                // A finished one is not lost to a wrong tap: it goes when the Undo has passed (review, 15 Dec).
                if (has && Downloads.of(this, entry.key)?.state == Downloads.State.DONE) removeDownload(entry) { has = true; line.getChildAt(0)?.visibility = View.VISIBLE }
                else if (has) Downloads.remove(this, entry.key) else if (Downloads.add(this, entry, url, -1L, series?.stillFor(entry.key)) != null) { MessagePill.say(this, "Not enough room on this device", R.drawable.ic_g_download); return@line }
                has = !has
                line.getChildAt(0)?.visibility = if (has) View.VISIBLE else View.INVISIBLE
            }
            add(line)
        }
        val free = (getExternalFilesDir("downloads") ?: filesDir).usableSpace
        column.addView(TextView(this).apply {
            androidx.core.widget.TextViewCompat.setTextAppearance(this, R.style.GText_Label)
            text = "${Downloads.sizeText(free)} free  ·  Wi-Fi only  ·  one at a time"
            alpha = 0.6f
            setPadding(dp(14), dp(8), dp(14), dp(6))
        })
        placeUnder(anchor, column, dp(380))
        menuList = column
    }

    /** What Play starts: the copy, its address, where from. The same answer opens the film ahead ([warmUp]). */
    private fun target(startMs: Long): Target {
        val name = Versions.shownName(item)
        // Continue: the copy chosen on this page when one was (a French copy picked after watching the
        // English one), else the copy that was watched, else this card's (code review, 21 Nov: it
        // always took the card's copy, with the chosen copy's sound asked of it).
        val set = copies
        val chosen = if (prefs.chosenAudio(item) != null || prefs.chosenSubtitles(item) != null || prefs.chosenCopy(item) != null) playCopy()?.item else null
        val work = WorkKeys.of(movieKey)
        val watchedId = prefs.continueWatching(ContentType.MOVIE).firstOrNull { it.key == movieKey || (work != null && WorkKeys.of(it.key) == work) }?.id
        val watched = set?.copies?.firstOrNull { it.item.id == watchedId }?.item
        val copy = if (startMs > 0L) chosen ?: watched ?: item else playCopy()?.item ?: item
        @Suppress("NAME_SHADOWING") val startMs = startMs.coerceAtLeast(0L)
        val copyExt = if (copy.id == item.id) ext else copy.ext
        val key = "movie_${copy.id}"
        val entry = WatchEntry(key, ContentType.MOVIE, copy.id, copyExt, name, null, item.image)
        return Target(api.movieUrl(copy.id, copyExt), name, key, startMs, entry)
    }

    /**
     * Instant play: the highlight has rested on Play, so its film is opened ahead ([PlayerWarm]).
     * Not while a copy's file is being read (the provider counts each open file as a connection),
     * and not when films play in another player app.
     */
    private val warmUp = Runnable { warmNow() }
    private fun warmNow() {
        if (isFinishing || !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return
        if (!::buttons.isInitialized || currentFocus !== buttons.getChildAt(0) || prefs.vodPlayer != 0) return
        if (tracksJob?.isActive == true || series?.busy == true) { buttons.postDelayed(warmUp, 1_500); return }
        if (isSeries) { series?.warmMain(); return }
        val t = target(prefs.position(movieKey))
        PlayerWarm.warm(this, t.url, PlayerActivity.vodMime(prefs, t.key), t.name, t.startMs)
    }
    private fun scheduleWarm() {
        if (!::buttons.isInitialized) return
        buttons.removeCallbacks(warmUp)
        if (currentFocus === buttons.getChildAt(0)) buttons.postDelayed(warmUp, WARM_AFTER_MS)
    }

    /** The sound and subtitles picked above the buttons go to the player for this title. */
    private fun withTracks(i: android.content.Intent): android.content.Intent {
        val set = copies ?: return i
        val shown = if (isSeries) series?.copyId?.let { id -> set.copies.firstOrNull { it.item.id == id } } else null
        val now = shown ?: playCopy() ?: return i
        // A dialect ("Arabic (Egyptian)") is its language to the player.
        i.putExtra(PlayerActivity.EXTRA_AUDIO, CopyChoice.base(audioOf(now, set)))
        // The picks in the player are kept under this page's title, so the page agrees with them (review 24 Nov).
        i.putExtra(PlayerActivity.EXTRA_PICK_ID, item.id)
        item.ratingId?.let { i.putExtra(PlayerActivity.EXTRA_PICK_RATING, it) }
        if (subtitlesOf(now).isNotEmpty()) i.putExtra(PlayerActivity.EXTRA_SUBS, subtitleOf(now, set))
        return i
    }

    // ---- Data, off the screen's thread ----

    /** The provider's details: the file type and the picture's height (the quality of this copy). */
    private fun loadDetails() {
        if (item.type != ContentType.MOVIE) return
        lifecycleScope.launch {
            val info = try { withContext(Dispatchers.IO) { api.vodInfo(item.id) } } catch (e: CancellationException) { throw e } catch (e: Exception) { Diag.log("error", "title page: the provider's details could not be read: ${e.javaClass.simpleName}"); null }
            Diag.ready("Title", "page", openedAt)
            askMissingCritics()
            info ?: return@launch
            // No match yet: the running time in this same answer may tell its name's films apart (no new
            // question). The page then shows that film, with the hero's own fade (library session, 25 Nov).
            val picked = withContext(Dispatchers.IO) { runCatching { RatingsFill.linkByMinutesOnPage(item, info.duration) }.getOrNull() }
            if (picked != null) hero.show(HomeHero.Content(item, trail, "Play"), now = true)
            providerPeople = listOfNotNull(info.director?.let { "D:$it" }, info.cast?.let { "C:$it" })
            showCast()
            if (info.ext != null) ext = info.ext
            if (info.height > 0) Versions.noteHeight(this@TitleActivity, item.type, item.id, info.height)
            // The same answer names the copy's picture and often its sound: kept, so its file need not be opened for them.
            if (CopyTracks.saveDetails(this@TitleActivity, item, info.height, info.sound)) saidByDetails(item, info.height)
            // The provider's trailer only while TMDB's is not known (loadTrailer replaces it).
            info.trailer?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("http") }?.let { if (trailer == null) { trailer = it; showButtons(keepFocus = true) } }
        }
    }

    /**
     * The film on screen has an IMDb score and no critics score: MDBList is asked again for it now
     * (it sometimes leaves the critics score out), and the chips follow the answer.
     */
    private suspend fun askMissingCritics() {
        val id = item.ratingId ?: item.id
        val s = Ratings.known(item.type, id) ?: return
        if (s.imdb == null || s.tomatoes != null) return
        // Once a week per title (code review, 21 Nov: every visit spent a provider request and an MDBList lookup).
        val asked = withContext(Dispatchers.IO) { runCatching { Stores.open(this@TitleActivity, "critics_asked") }.getOrNull() }
        val key = "${item.type.name}:$id"
        if (asked != null && System.currentTimeMillis() - asked.getLong(key, 0L) < 7L * 86_400_000) return
        val r = runCatching { Ratings.lookup(Ratings.titleFor(api, item), onScreen = true, fresh = true) }.getOrNull()
        // Counted as asked only when the service answered: a visit whose question failed (no network,
        // the day's limit) kept the title without its critics score for a week (22 Nov: The Matrix
        // kept IMDb 8.7 and no critics score for two days while the service had 83).
        if (r != null) asked?.edit()?.putLong(key, System.currentTimeMillis())?.apply()
        if (r?.tomatoes != null) hero.show(HomeHero.Content(item, trail, "Play"), now = true)
    }

    /** The copies of this film in the playlist ([Versions.of]); the quick line names the one Play starts. */
    private fun loadCopies() {
        lifecycleScope.launch {
            val set = withContext(Dispatchers.IO) {
                // The copies' kept tracks are read here the first time (their store loads off the screen's thread).
                runCatching { CopyTracks.known(this@TitleActivity, item) }
                runCatching { Versions.of(this@TitleActivity, api, item) }.getOrNull()
            }
            // The episodes are read once, from the copy chosen (20 Nov: two reads at once, one for each
            // copy, and the provider dropped one: the episodes vanished).
            if (set == null) { series?.useCopy(item.id); return@launch }
            // Every visit gives every copy a fresh chance: one that did not answer last time is asked
            // again (twice) now, never held as wrong for good (owner, 23 Nov). Within this visit, one
            // that does not answer twice rests.
            for (c in set.copies) CopyHealth.markOk(healthKey(c.item.id))
            copies = set
            // A series plays the copy chosen (its language) for every episode (answer 12).
            if (isSeries) playCopy()?.item?.id?.let { series?.useCopy(it) }
            // The reading starts first: the choices wait for it instead of saying "Unknown".
            readTracks()
            showQuick()
            if (!isSeries && intent.getBooleanExtra(EXTRA_PLAY, false)) {
                intent.removeExtra(EXTRA_PLAY)
                play(prefs.position(movieKey))
            }
        }
    }

    /** The reading of the copies' tracks in progress; stopped when the page leaves the screen (playback). */
    private var tracksJob: kotlinx.coroutines.Job? = null

    /**
     * Each copy not read before is opened for its track list, one at a time ([CopyTracks]): its
     * real sound languages and picture height replace "Unknown" and "Several languages".
     */
    private fun readTracks() {
        val set = copies ?: return
        // A series' files are its episodes: their tracks are read in the player (Player step); its
        // copies' languages are learned from their episodes' names ("|FR| Game of Thrones s01e01").
        if (isSeries) { readSeriesCopies(set); return }
        if (tracksJob?.isActive == true || !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return
        // Not read yet, or read by an earlier reader: once, behind what the page already shows.
        val todo = set.copies.filter { c -> c.item.id !in tracksTried && CopyTracks.known(this, c.item).let { it == null || (!it.current && !it.fromDetails) } }
        if (todo.isEmpty()) return
        // A limit on opening files (copies plan, step 5): the copy about to play first, two in all on one
        // visit; the others keep their guess until they are played or the page is opened again.
        val files = CopyTracks.readOrder(todo.map { it.item.id }, playCopy()?.item?.id).toSet()
        var opened = 0
        tracksJob = lifecycleScope.launch {
            for (c in todo.sortedByDescending { it.item.id in files }) {
                // The provider's own details first (a small answer, no file opened), where this provider gives them.
                if (CopyTracks.known(this@TitleActivity, c.item)?.fromDetails == true) continue
                if (CopyTracks.detailsWorthAsking(this@TitleActivity)) {
                    val said = withContext(Dispatchers.IO) { runCatching { api.vodInfo(c.item.id) }.getOrNull() }
                    if (said != null && CopyTracks.saveDetails(this@TitleActivity, c.item, said.height, said.sound)) {
                        if (said.height > 0) Versions.noteHeight(this@TitleActivity, c.item.type, c.item.id, said.height)
                        saidByDetails(c.item, said.height)
                        continue
                    }
                }
                if (c.item.id !in files || opened >= CopyTracks.FILES_PER_VISIT || !CopyTracks.mayRead(this@TitleActivity, c.item)) continue
                opened++
                val url = api.movieUrl(c.item.id, if (c.item.id == item.id) ext else c.item.ext)
                val t = withContext(Dispatchers.IO) { runCatching { CopyTracks.read(this@TitleActivity, c.item, url) }.getOrNull() }
                // Tried only once it was really read or really failed: leaving for the player in the
                // middle cancels the reading, and the copy is read on return (review, 22 Nov).
                tracksTried.add(c.item.id)
                if (t == null) { CopyTracks.readFailed(this@TitleActivity, c.item); continue }
                val now = copies ?: continue
                copies = if (t.height > 0) Versions.CopySet(now.copies, now.original, now.learned + ("${item.type.name}:${c.item.id}" to t.height)) else now
                if (copyList == null) showQuick(keepFocus = true)
            }
        }
    }

    /**
     * Each copy of a series not known before: its episode list read once, its language taken from the
     * tag its episodes carry, kept with the copies' tracks in the library (owner, 21 Nov: "|FR|" and
     * no French in the choices).
     */
    /** The episode lists the page already has, by copy (the episode row's own answer is used, not asked twice). */
    private val seriesInfos = HashMap<String, SeriesInfo>()

    /** Copies whose file was tried on this page: not tried again when the page returns (code review, 21 Nov). */
    private val tracksTried = HashSet<String>()

    private fun readSeriesCopies(set: Versions.CopySet) {
        if (tracksJob?.isActive == true) return
        // Not read from a file yet (nothing kept, or only the name's tag: no height, no subtitles).
        val todo = set.copies.filter { c -> c.item.id !in tracksTried && CopyTracks.known(this, c.item).let { it == null || (!it.fromDetails && (!it.current || (it.height == 0 && it.subtitles.isEmpty()))) } }
        if (todo.isEmpty()) return
        tracksJob = lifecycleScope.launch {
            var learnedAny = false
            // After the episode row has its own answer: never two episode lists asked at once (the provider dropped one).
            while (series?.busy == true) kotlinx.coroutines.delay(200)
            for (c in todo) {
                tracksTried.add(c.item.id)
                val info = seriesInfos[c.item.id] ?: withContext(Dispatchers.IO) { runCatching { api.seriesInfo(c.item.id) }.getOrNull() } ?: continue
                val first = info.seasons.toSortedMap().values.firstOrNull()?.minByOrNull { it.number ?: Int.MAX_VALUE }
                // The episode list just read already names the first episode's picture and often its sound,
                // on the providers that give them: kept, and its file is not opened (22 Nov). The sound from
                // the episodes' own tag ("|FR|") when the details name none.
                if (first != null && first.height > 0) {
                    // Only what the details themselves name is kept as said by them. An episode name's tag
                    // ("|FR|") can mean French subtitles as well as French sound: it stays a guess (review, 22 Nov).
                    if (CopyTracks.saveDetails(this@TitleActivity, c.item, first.height, first.sound)) {
                        Versions.noteHeight(this@TitleActivity, c.item.type, c.item.id, first.height)
                        saidByDetails(c.item, first.height)
                        continue
                    }
                }
                // What the first episode's file itself says (its sound and subtitle languages, its
                // height) wins: a provider's "|FR|" can mean French subtitles, not French sound
                // (owner, 21 Nov). The tag only when the file names no language.
                val read = first?.let { ep -> withContext(Dispatchers.IO) { runCatching { CopyTracks.read(this@TitleActivity, c.item, api.episodeUrl(ep.id, ep.ext)) }.getOrNull() } }
                if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintTitle", "copy ${c.item.id}: file audio ${read?.audio}, subs ${read?.subtitles?.size}, height ${read?.height}")
                val tracks = when {
                    read != null && read.audio.isNotEmpty() -> read
                    else -> info.seasons.values.flatten().take(6).firstNotNullOfOrNull { EpisodeRow.languageTag(it.title) }
                        ?.let { CopyTracks.Tracks(read?.height ?: 0, listOf(it), read?.subtitles.orEmpty()) } ?: read
                } ?: continue
                CopyTracks.save(this@TitleActivity, c.item, tracks)
                // The height just read counts at once (21 Nov: "Quality: Unknown" stayed until the page was opened again).
                if (tracks.height > 0) copies?.let { now -> copies = Versions.CopySet(now.copies, now.original, now.learned + ("${item.type.name}:${c.item.id}" to tracks.height)) }
                learnedAny = true
            }
            if (copyList == null) showQuick(keepFocus = true)
        }
        // The choices drawn once more when the reading ends (they wait for it, never "Unknown" meanwhile).
        tracksJob?.invokeOnCompletion { runOnUiThread { if (!isFinishing && copyList == null) showQuick(keepFocus = true) } }
    }

    /** A copy's details just said its height: it counts at once, and the choice is drawn again. */
    private fun saidByDetails(copy: StreamItem, height: Int) {
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintTitle", "copy ${copy.id}: details say ${height}p, sound ${CopyTracks.known(this, copy)?.audio}")
        copies?.let { now -> if (height > 0) copies = Versions.CopySet(now.copies, now.original, now.learned + ("${item.type.name}:${copy.id}" to height)) }
        if (::quick.isInitialized && copies != null && copyList == null) showQuick(keepFocus = true)
    }

    /** The copy Play starts from the beginning: the one chosen on this page (kept per work), else the best. */
    private fun playCopy(): Versions.Copy? {
        val set = copies ?: return null
        val id = panelNow()?.play?.id ?: return null
        return set.copies.firstOrNull { it.item.id == id }
    }

    // ---- What to hear and read: one choice, on the tested rules ([CopyChoice], approved 22 Nov) ----

    /** A copy as the rules see it ([ChoiceSource]: the same for this page and the player). */
    private fun choiceCopy(c: Versions.Copy, set: Versions.CopySet): CopyChoice.Copy = ChoiceSource.copy(this, c, set)

    /** A copy of this playlist, for [CopyHealth]. */
    private fun healthKey(id: String) = ChoiceSource.healthKey(this, item.type, id)

    /**
     * A copy's episodes could not be read: it is left aside, the rules choose again without it, and
     * the copy they pick is shown in its place (copies plan, step 1). Null when no other copy can be.
     */
    private fun seriesCopyFailed(id: String): String? {
        CopyHealth.markFailed(healthKey(id))
        val other = CopyHealth.fallback(id, playCopy()?.item?.id) { CopyHealth.isFailed(healthKey(it)) }
        if (other != null) {
            // Said only when the viewer's own pick could not be given: a problem the page solved by
            // itself as it opened is not announced (owner, 22 Nov: nothing was pressed, nothing is wrong).
            if (viewerPicked) showToast(this, "That version isn't answering. Showing another version.", android.widget.Toast.LENGTH_SHORT)
            if (::quick.isInitialized && copyList == null) showQuick(keepFocus = true)
        }
        viewerPicked = false
        return other
    }

    /** True from a pick in the panel until the copy it asked for has answered or failed. */
    private var viewerPicked = false

    // What the viewer picked for this title: a sound, subtitles, and a version when they picked one in
    // the panel (it plays until a sound or subtitles are picked that it does not have); and their habit
    // from other titles, for what this title has no pick of.
    private fun pickedNow() = CopyChoice.Picked(
        sound = prefs.chosenAudio(item), subtitles = prefs.chosenSubtitles(item), copy = prefs.chosenCopy(item),
        habitSound = prefs.habit("sound"), habitSubtitles = prefs.habit("subs"),
    )

    /** Everything the page shows for this title's copies, and the one Play starts. */
    private fun panelNow(): CopyChoice.Panel? {
        val set = copies?.takeIf { it.copies.isNotEmpty() } ?: return null
        return CopyChoice.panel(set.copies.map { choiceCopy(it, set) }, ownLanguage(set), pickedNow(), Versions::playable)
    }

    // ---- Quick choices: audio, version, quality, subtitles (t2; owner 20 Nov) ----
    //
    // Each choice says only what is picked, as the big apps do (owner, 20 Nov late: "English & French"
    // read as both at once): "Audio: English (original)", "Subtitles: Arabic". The list under it
    // holds everything there is.

    private enum class Axis(val word: String) { AUDIO("Sound"), EDITION("Version"), QUALITY("Quality"), SUBTITLES("Subtitles") }

    /** The film's own language ([ChoiceSource.own]). */
    private fun ownLanguage(set: Versions.CopySet): String? = ChoiceSource.own(this, set)

    /**
     * The sound languages a copy is heard in, the film's own first: its file's tracks when read
     * ([CopyTracks]), else what its name and category say ("Italian" for a copy in the Italian films).
     */
    private fun heardIn(c: Versions.Copy, set: Versions.CopySet): List<String> {
        val own = ownLanguage(set)
        val audio = CopyTracks.known(this, c.item)?.audio.orEmpty()
        if (audio.isNotEmpty()) return audio.distinct().sortedWith(compareBy<String>({ it != own }, { it }))
        return when {
            c.lang == Versions.Lang.DUBBED && c.dubIn != null -> listOf(c.dubIn!!)
            c.lang == Versions.Lang.MULTI && c.dubIn != null -> listOfNotNull(own, c.dubIn)
            c.lang == Versions.Lang.DUBBED -> listOf("Arabic")
            c.lang == Versions.Lang.ORIGINAL || c.lang == Versions.Lang.SUBTITLED -> listOf(own ?: "Original")
            else -> listOf(Versions.languageLabel(c.lang, own))
        }
    }

    /** "English (original)" for the film's own language, the others by their name. */
    private fun audioLabel(lang: String, set: Versions.CopySet): String =
        if (lang == ownLanguage(set) && lang != "Original") "$lang (original)" else lang

    /** The sound Play starts with: the one picked on this page when the copy has it, else the film's own. */
    private fun audioOf(now: Versions.Copy, set: Versions.CopySet): String {
        val own = ownLanguage(set)
        val heard = CopyChoice.sounds(choiceCopy(now, set), own)
        val sound = CopyChoice.soundOf(set.copies.map { choiceCopy(it, set) }, own, pickedNow())
        return sound?.takeIf { it in heard } ?: heard.firstOrNull() ?: heardIn(now, set).first()
    }

    private fun editionOf(c: Versions.Copy) = Versions.edition(c.item) ?: "Standard"
    private fun qualityOf(c: Versions.Copy, set: Versions.CopySet) = Versions.qualityLabel(Versions.height(c, set.learned)) ?: "Unknown"

    /** The subtitle tracks inside the copy Play starts (read with its tracks). */
    private fun subtitlesOf(now: Versions.Copy): List<String> = CopyTracks.known(this, now.item)?.subtitles.orEmpty().distinct()

    /**
     * The subtitles Play starts with: the one picked on this page; else Arabic when the sound is not
     * Arabic and the file has Arabic (the owner's order: own sound with Arabic subtitles), else Off.
     */
    private fun subtitleOf(now: Versions.Copy, set: Versions.CopySet): String =
        CopyChoice.subtitlesOf(choiceCopy(now, set), audioOf(now, set), pickedNow())

    /**
     * The copies a version or quality choice picks among: the ones with the sound in use, so a list
     * only offers what exists in it (and, for quality, in the version in use).
     */
    private fun candidates(axis: Axis, set: Versions.CopySet, now: Versions.Copy): List<Versions.Copy> {
        val audio = audioOf(now, set)
        val heard = set.copies.filter { audio in heardIn(it, set) }.ifEmpty { listOf(now) }
        return if (axis == Axis.QUALITY) heard.filter { editionOf(it) == editionOf(now) }.ifEmpty { listOf(now) } else heard
    }

    /** One line of a list: the value it picks, what it says, and a quiet word on its right ("720p only"). */
    private class Line(val value: String, val text: String, val note: String? = null)

    /** The values one can choose on [axis] now, in the order copies are chosen in ([Versions.order]). */
    private fun lines(axis: Axis, set: Versions.CopySet, now: Versions.Copy, all: Boolean = false): List<Line> = when (axis) {
        Axis.AUDIO -> {
            // A language that only comes at a lower quality says so before it is picked (owner, 20 Nov
            // late: never change something without saying so).
            val nowHeight = Versions.height(now, set.learned)
            // The film's own language first, then the others as the copies come (21 Nov: French stood above English (original)).
            val own = ownLanguage(set)
            Versions.order(set.copies, set.learned).flatMap { heardIn(it, set) }.distinct().sortedBy { if (it == own) 0 else 1 }.map { lang ->
                val best = set.copies.filter { lang in heardIn(it, set) }.maxOfOrNull { Versions.height(it, set.learned) } ?: 0
                val label = audioLabel(lang, set)
                val lower = best in 2 until nowHeight && Versions.qualityLabel(best) != Versions.qualityLabel(nowHeight)
                Line(lang, label, if (lower) "${Versions.qualityLabel(best)} only" else null)
            }
        }
        Axis.EDITION, Axis.QUALITY ->
            Versions.order(candidates(axis, set, now), set.learned)
                .map { if (axis == Axis.EDITION) editionOf(it) else qualityOf(it, set) }.distinct().map { Line(it, it) }
        Axis.SUBTITLES -> {
            // Short first (24 languages are a long walk with a remote): Off, Arabic, English, the film's
            // own language and the one in use; the rest behind "More languages".
            val subs = subtitlesOf(now)
            val first = (listOf("Arabic", "English", ownLanguage(set), subtitleOf(now, set)).filterNotNull().filter { it in subs }).distinct()
            val unnamed = if (CopyTracks.UNNAMED in subs) listOf(Line(CopyTracks.UNNAMED, "On", "language not named")) else emptyList()
            val rest = (subs - first.toSet() - CopyTracks.UNNAMED).sorted()
            listOf(Line(OFF, OFF)) + first.filter { it != CopyTracks.UNNAMED }.map { Line(it, it) } + unnamed +
                if (all || rest.size <= 1) rest.map { Line(it, it) } else listOf(Line(MORE, "More languages", "${rest.size}"))
        }
    }

    /**
     * Choosing [value] on [axis]: the best copy with it, keeping what was chosen before where it
     * can (a new sound keeps the version when that sound has it; a quality not there falls back to
     * that sound's best). Subtitles change no copy.
     */
    private fun choose(axis: Axis, value: String, set: Versions.CopySet, now: Versions.Copy) {
        if (axis == Axis.SUBTITLES) { prefs.setChosenSubtitles(item, value); return }
        // Another copy may play now: the one opened ahead is let go.
        PlayerWarm.drop("another copy chosen")
        val pool = when (axis) {
            Axis.AUDIO -> set.copies.filter { value in heardIn(it, set) }
            Axis.EDITION -> candidates(axis, set, now).filter { editionOf(it) == value }
            else -> candidates(axis, set, now).filter { qualityOf(it, set) == value }
        }
        val keep = when (axis) {
            Axis.AUDIO -> pool.filter { editionOf(it) == editionOf(now) }
            Axis.EDITION -> pool.filter { qualityOf(it, set) == qualityOf(now, set) }
            else -> pool
        }.ifEmpty { pool }
        val pick = Versions.best(keep, set.learned) ?: keep.firstOrNull() ?: return
        prefs.setChosenCopy(item, pick.item.id)
        if (axis == Axis.AUDIO) prefs.setChosenAudio(item, value)
        if (isSeries) series?.useCopy(pick.item.id)
        // A quality that changed with the sound or the version is said for a moment (owner, 20 Nov late).
        val was = qualityOf(now, set)
        val becomes = qualityOf(pick, set)
        if (axis != Axis.QUALITY && was != becomes && becomes != "Unknown") {
            changeNote = "Quality changed to $becomes"
            quick.removeCallbacks(clearChangeNote)
            quick.postDelayed(clearChangeNote, CHANGE_NOTE_MS)
        }
    }

    /** "Quality changed to 720p", shown at the end of the choices for a few seconds. */
    private var changeNote: String? = null
    private val clearChangeNote = Runnable { changeNote = null; if (copyList == null) showQuick(keepFocus = true) }

    /**
     * The quick choices above the buttons. What Play starts is always in sight (owner, 20 Nov):
     * audio and quality always, as a button only when there is a choice, else as a plain label; the
     * version only when another edition exists in that sound; subtitles when the file has some.
     * OK opens a list; Up from the buttons reaches them.
     */
    private fun showQuick(keepFocus: Boolean = false) {
        if (copies == null) return
        val hadFocus = keepFocus && quick.findFocus() != null
        quick.removeAllViews()
        val text = panelNow()?.pill
        if (text != null) {
            val pill = Glint.pill(this, text, R.drawable.ic_g_audio)
            val down = androidx.core.content.ContextCompat.getDrawable(this, R.drawable.ic_g_arrow_down)?.mutate()
            down?.setBounds(0, 0, dp(16), dp(16))
            down?.setTintList(pill.textColors)
            pill.compoundDrawablesRelative.let { d -> pill.setCompoundDrawablesRelative(d[0], null, down, null) }
            pill.tag = Axis.AUDIO
            pill.contentDescription = "Sound and subtitles: $text"
            pill.setOnClickListener { openChoice(Axis.AUDIO, pill) }
            quick.addView(pill, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        // In the buttons row: it folds and returns with the row.
        quick.visibility = if (quick.childCount > 0) View.VISIBLE else View.GONE
        wirePill()
        // The pill may have gone (its file read: nothing to choose): the highlight goes to the main button, never nowhere.
        if (hadFocus) (quick.getChildAt(0) ?: buttons.getChildAt(0))?.let { v -> v.post { v.requestFocus() } }
    }

    /** The list of one choice open now (its lines), and which choice it is. */
    private var copyList: View? = null
    private var copyListAxis: Axis? = null

    /**
     * One choice's list, under its pill ([GlintList]: the quick menu's style, the rule for every list
     * that opens from a button). One list open at a time: opening one closes the other, leaving it
     * closes it.
     */
    private val soundPanel by lazy { SoundPanel(this, findViewById(R.id.home_root)) }

    /** The panel of sound, subtitles and versions under its pill ([SoundPanel]; what it shows is the rules' business). */
    private fun openChoice(axis: Axis, anchor: View, all: Boolean = false, focusOn: String? = null) {
        closeCopies(refocus = false)
        closeMore(refocus = false)
        if (copies == null || panelNow() == null) return
        val root = findViewById<android.widget.FrameLayout>(R.id.home_root)
        val at = IntArray(2).also { anchor.getLocationInWindow(it) }
        val rootAt = IntArray(2).also { root.getLocationInWindow(it) }
        soundPanel.watch = { line -> soundPanel.body?.let { body -> closeWhenLeft(line, body) { closeCopies(refocus = false) } } }
        soundPanel.open(at[1] - rootAt[1] + anchor.height + dp(8), at[0] - rootAt[0], focusOn, ::panelNow, onPick = ::picked)
        copyList = soundPanel.body
        copyListAxis = Axis.AUDIO
        choiceBody = soundPanel.body
    }

    /**
     * A line of the panel was pressed. The rules say what the pick means ([CopyChoice.pickSound] and
     * its fellows); the page keeps it, lets a series show that copy's episodes, changes the pill's
     * words in place and has the panel draw its lines again where they are. The panel is not closed
     * and opened again (owner, 22 Nov: a pick flashed the panel and its pill).
     */
    private fun picked(column: String, value: String) {
        val set = copies ?: return
        val before = playCopy()?.item?.id
        val own = ownLanguage(set)
        val next = when (column) {
            SoundPanel.SOUND -> CopyChoice.pickSound(pickedNow(), value)
            SoundPanel.SUBTITLES -> CopyChoice.pickSubtitles(pickedNow(), value)
            else -> {
                // Picked by the viewer: a copy resting after a failure is tried again at once (the app never does that by itself).
                CopyHealth.markOk(healthKey(value))
                CopyChoice.pickVersion(set.copies.map { choiceCopy(it, set) }, own, pickedNow(), value)
            }
        }
        prefs.setChosenAudio(item, next.sound)
        prefs.setChosenSubtitles(item, next.subtitles)
        prefs.setChosenCopy(item, next.copy)
        prefs.setChosenQuality(item, null)
        // The viewer's habit: the same pick on title after title opens the next title (rule 11). The
        // work's own sound is no habit: it is what every title opens in.
        if (column == SoundPanel.SUBTITLES && !value.endsWith("(on the picture)")) prefs.noteHabit("subs", value, item)
        if (column == SoundPanel.SOUND && value != own) prefs.noteHabit("sound", value, item)
        val now = playCopy()?.item?.id
        // Another copy plays now: the one opened ahead is let go, a series shows that copy's episodes.
        if (now != before) { PlayerWarm.drop("another copy chosen"); if (isSeries && now != null) { viewerPicked = true; series?.useCopy(now) } }
        val text = panelNow()?.pill
        val pill = quick.getChildAt(0) as? TextView
        if (text == null || pill == null) {
            // Nothing left to choose: the panel goes, the page's own rule places the highlight.
            closeCopies(refocus = false)
            showQuick()
            (quick.getChildAt(0) ?: buttons.getChildAt(0))?.requestFocus()
            return
        }
        pill.text = text
        pill.contentDescription = "Sound and subtitles: $text"
        refilling = true
        soundPanel.refill(column + value)
        refilling = false
    }

    /** True while the open panel's lines are being drawn again after a pick: the highlight's short absence then closes nothing. */
    private var refilling = false

    /** The open panel of sound and subtitles: the arrows move inside it, never out of it. */
    private var choiceBody: LinearLayout? = null

    /** A list's panel under [anchor], whole lines down to the screen's foot. */
    private fun placeUnder(anchor: View, column: LinearLayout, width: Int) {
        val root = findViewById<android.widget.FrameLayout>(R.id.home_root)
        val at = IntArray(2).also { anchor.getLocationInWindow(it) }
        val rootAt = IntArray(2).also { root.getLocationInWindow(it) }
        val top = at[1] - rootAt[1] + anchor.height + dp(8)
        val (panel, shown) = GlintList.panel(this, column, root.height - top - dp(28))
        root.addView(panel, android.widget.FrameLayout.LayoutParams(width, GlintList.height(this, shown)).apply {
            leftMargin = at[0] - rootAt[0]
            topMargin = top
        })
        GlintList.appear(panel)
    }

    /** Leaving a list (a mouse, or a key the list does not keep) closes it. */
    private fun closeWhenLeft(line: View, column: LinearLayout, close: () -> Unit) {
        line.setOnFocusChangeListener { _, has ->
            if (!has) line.post { if (!refilling && (copyList === column || menuList === column) && column.findFocus() == null && currentFocus != null) close() }
        }
    }

    private fun closeCopies(refocus: Boolean = true): Boolean {
        val list = copyList ?: return false
        val holder = list.parent as? View
        ((holder?.parent) as? ViewGroup)?.removeView(holder)
        copyList = null
        choiceBody = null
        val axis = copyListAxis
        copyListAxis = null
        if (refocus) ((0 until quick.childCount).map { quick.getChildAt(it) }.firstOrNull { it.tag == axis } ?: buttons.getChildAt(0))?.requestFocus()
        return true
    }

    /** The trailer: the provider's YouTube id when it gives one, else TMDB's official trailer from the library. */
    private fun loadTrailer() {
        lifecycleScope.launch {
            val extras = runCatching { TitlePageData.extras(this@TitleActivity, item) }.getOrNull()
            // TMDB's official trailer first, as Home's previews (the provider's link is often a
            // small or narrow upload: 20 Nov, Interstellar's played in a strip); the provider's only without it.
            val video = extras?.videos?.let { list -> TitleRows.pickVideos(list).firstOrNull { it.kind == TitleExtras.Kind.TRAILER } }
            if (video != null && trailer != video.key) { val had = trailer != null; trailer = video.key; if (!had) showButtons(keepFocus = true) }
            // No TMDB answer (no key, or TMDB away): the saved trailer, the library's on a TV with a code only.
            if (video == null && trailer == null) TrailerView.youtubeId(Ratings.trailer(item.type, item.ratingId ?: item.id))?.let { trailer = it; showButtons(keepFocus = true) }
        }
    }

    // ---- Scores in words (tp-movie-first): "8.7 IMDb   73% critics   Won 1 Oscar" ----

    private var scoresText: CharSequence? = null
    private var hasScores = false

    private fun showScores() {
        lifecycleScope.launch {
            // Debug builds only: "8.1|93|Won 2 Oscars" from the computer (adb shell setprop debug.glint.scores ...), for looking at the line.
            val told = if (!BuildConfig.DEBUG) null else withContext(Dispatchers.IO) {
                runCatching { Runtime.getRuntime().exec(arrayOf("getprop", "debug.glint.scores")).inputStream.bufferedReader().readText().trim().split('|').takeIf { it.size == 3 } }.getOrNull()
            }
            // The scores are known at once; the awards are read from the library and come a little later
            // (TV build 227: 1.2 s behind the page's other reading, and the opening waited for them).
            fun fill(awards: String?, late: Boolean = false) {
                val s = Ratings.known(item.type, item.ratingId ?: item.id)
                val line = android.text.SpannableStringBuilder()
                fun number(text: String, color: Int) {
                    val at = line.length
                    line.append(text)
                    line.setSpan(android.text.style.ForegroundColorSpan(color), at, line.length, 0)
                    line.setSpan(android.text.style.AbsoluteSizeSpan(30, true), at, line.length, 0)
                }
                fun word(text: String, color: Int = 0xB3FFFFFF.toInt()) {
                    val at = line.length
                    line.append(text)
                    line.setSpan(android.text.style.ForegroundColorSpan(color), at, line.length, 0)
                    line.setSpan(android.text.style.AbsoluteSizeSpan(16, true), at, line.length, 0)
                }
                (told?.get(0)?.ifEmpty { null } ?: s?.imdb)?.let { number(it, 0xFFF5C518.toInt()); word(" IMDb") }
                (told?.get(1)?.ifEmpty { null } ?: s?.tomatoes)?.let { if (line.isNotEmpty()) word("      "); number("$it%", 0xFFFA5B4B.toInt()); word(" critics") }
                // The biggest prize in its champagne pill, only when there is one (approved 2 Dec).
                val prize = TitleRows.awardPill(awards)
                val box = findViewById<android.widget.FrameLayout>(R.id.title_award)
                box.removeAllViews()
                if (prize != null) box.addView(Glint.awardChip(this@TitleActivity, prize))
                box.visibility = if (prize != null) View.VISIBLE else View.GONE
                if (late && prize != null) { box.alpha = 0f; box.animate().alpha(1f).setDuration(GlintMotion.TITLE_WORDS_MOVE).start() }
                val view = findViewById<TextView>(R.id.title_scores)
                scoresText = line.takeIf { it.isNotEmpty() }
                hasScores = scoresText != null || prize != null
                view.text = line
                view.visibility = if (scoresText != null) View.VISIBLE else View.GONE
                findViewById<View>(R.id.title_scores_row).visibility = if (hasScores && !folded) View.VISIBLE else View.GONE
                TitleOpen.mark("scores in")
                arrival?.ready("scores")
            }
            fill(told?.get(2))
            if (told != null) return@launch
            val awards = withContext(Dispatchers.IO) { runCatching { RatingsExtras.forTitle(item.type, item.ratingId ?: item.id)?.awards }.getOrNull() }
            if (awards != null && !isDestroyed) fill(awards, late = true)
        }
    }

    // ---- The More menu (tp-movie-below inset): the quick menu's lines ----

    private var menuList: View? = null
    /** Where the highlight returns when the list closes, when it is not the More button (a season's list). */
    private var menuBack: View? = null

    /** Hold OK on a season: its short list under its tab (approved 3 Dec). */
    private fun openSeasonList(anchor: View, head: String, lines: List<TitleSeries.SeasonLine>) {
        closeCopies(refocus = false)
        closeMore(refocus = false)
        val column = GlintList.column(this)
        GlintList.add(column, TextView(this).apply {
            androidx.core.widget.TextViewCompat.setTextAppearance(this, R.style.GText_Label)
            text = head
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(dp(14), 0, dp(14), 0)
        })
        for (l in lines) {
            val line = GlintList.line(this, l.text, l.note, symbol = l.symbol) { closeMore(); l.act() }
            closeWhenLeft(line, column) { closeMore(refocus = false) }
            GlintList.add(column, line)
        }
        placeUnder(anchor, column, dp(360))
        menuList = column
        menuBack = anchor
        column.getChildAt(1)?.let { v -> v.post { v.requestFocus() } }
    }

    private fun openMore(anchor: View) {
        val root = findViewById<android.widget.FrameLayout>(R.id.home_root)
        val watched = prefs.isWatched(movieKey)
        val lines = listOfNotNull(
            (Triple(R.drawable.ic_g_replay, "Start over", "from the beginning") to { play(-1L) }).takeIf { !isSeries },
            (Triple(R.drawable.ic_g_check, if (watched) "Mark not watched" else "Mark watched", null) to { prefs.setWatched(movieKey, !watched); showButtons(keepFocus = true) }).takeIf { !isSeries },
            // The whole story, when three lines cut it (owner, 21 Nov: as Apple TV lets you read the rest).
            (Triple(R.drawable.ic_g_info, "Full story", null) to { openStory(anchor) }).takeIf { storyCut() },
            Triple(R.drawable.ic_g_search, "Find this title", "wrong match?") to {
                WrongTitleUi.show(this, lifecycleScope, item.type, item.ratingId ?: item.id, Versions.shownName(item), // Review 10 Dec: the choice was not saved (the saving went with the 2.x page), so the page came back unchanged.
                    onChosen = { ref -> Ratings.chooseMatch(item.type, item.ratingId ?: item.id, ref); recreate() },
                    onNone = { Ratings.markWrong(item.type, item.ratingId ?: item.id); recreate() })
            },
            Triple(R.drawable.ic_g_flag, "Problem with this title", null) to { DiagUi.mark("title page", this, Versions.shownName(item)) },
        )
        closeCopies(refocus = false)
        closeMore(refocus = false)
        val column = GlintList.column(this)
        for ((what, action) in lines) {
            val (symbol, text, note) = what
            val line = GlintList.line(this, text, note, symbol = symbol) { closeMore(); action() }
            closeWhenLeft(line, column) { closeMore(refocus = false) }
            GlintList.add(column, line)
        }
        placeUnder(anchor, column, dp(340))
        menuList = column
        column.getChildAt(0)?.let { v -> v.post { v.requestFocus() } }
    }

    private fun storyCut(): Boolean {
        val story = findViewById<TextView>(R.id.hero_story)
        val layout = story.layout ?: return false
        return story.lineCount > 0 && layout.getEllipsisCount(story.lineCount - 1) > 0
    }

    /** The whole story in the lists' panel under More; Back or any key closes it. */
    private fun openStory(anchor: View) {
        val root = findViewById<android.widget.FrameLayout>(R.id.home_root)
        val column = GlintList.column(this)
        val words = TextView(this).apply {
            androidx.core.widget.TextViewCompat.setTextAppearance(this, R.style.GText_Body)
            text = findViewById<TextView>(R.id.hero_story).text
            setLineSpacing(0f, 1.2f)
            ArabicLines.follow(this)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            isFocusable = true
            textAlignment = View.TEXT_ALIGNMENT_TEXT_START
        }
        column.addView(words)
        val panel = android.widget.FrameLayout(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(20).toFloat(); setColor(0xFF111419.toInt()); setStroke(dp(1), 0x1FFFFFFF) }
            elevation = dp(16).toFloat()
            addView(column)
        }
        val at = IntArray(2).also { buttons.getLocationInWindow(it) }
        val rootAt = IntArray(2).also { root.getLocationInWindow(it) }
        root.addView(panel, android.widget.FrameLayout.LayoutParams(dp(640), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = at[0] - rootAt[0]
            topMargin = at[1] - rootAt[1] + anchor.height + dp(8)
        })
        GlintList.appear(panel)
        menuList = column
        words.post { words.requestFocus() }
    }

    private fun closeMore(refocus: Boolean = true): Boolean {
        val list = menuList ?: return false
        val holder = list.parent as? View
        ((holder?.parent) as? ViewGroup)?.removeView(holder)
        menuList = null
        val back = menuBack
        menuBack = null
        if (refocus && back?.isAttachedToWindow == true) back.requestFocus()
        else if (refocus) (0 until buttons.childCount).map { buttons.getChildAt(it) }.lastOrNull { it !== quick }?.requestFocus()
        return true
    }

    // ---- The muted preview (tp-preview.png): 3 s resting on the top, the trailer plays without sound ----

    private var previewOn = false
    private var previewedThisVisit = false
    private val startPreview = Runnable {
        val key = trailer ?: return@Runnable
        if (folded || copyList != null || menuList != null || findViewById<View>(R.id.trailer_view).visibility == View.VISIBLE) return@Runnable
        if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return@Runnable
        // i2: the same safety rules as Home: screen on, nothing over the page, once per visit.
        val power = getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
        if (!hasWindowFocus() || !power.isInteractive || GlintIdle.asleep || previewedThisVisit) return@Runnable
        previewedThisVisit = true
        val view = findViewById<TrailerView>(R.id.hero_trailer)
        previewOn = true
        view.alpha = 0f
        // Kept out of sight (not only see-through: the video frame showed black over the picture)
        // until it fades in.
        view.visibility = View.INVISIBLE
        view.play(key, muted = true, zoom = PREVIEW_ZOOM, listener = object : TrailerView.Listener {
            override fun onPlaying() {
                // As on Home: in once YouTube's own name across the top has gone (real time).
                view.postDelayed({
                    if (!previewOn) return@postDelayed
                    view.visibility = View.VISIBLE
                    if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintOpen", "preview coming in")
                    view.animate().alpha(1f).setDuration(GlintMotion.TITLE_PREVIEW_IN).start()
                    findViewById<View>(R.id.title_preview_hint).visibility = View.VISIBLE
                }, PREVIEW_FADE_IN_MS)
            }
            override fun onEnded() { view.post { stopPreview() } }
            override fun onFailed(reason: String) { view.post { stopPreview() } }
        })
    }

    /** (Re)starts the 3-second wait for the preview; any move starts it again. */
    private fun schedulePreview() {
        if (arrival?.hold { schedulePreview() } == true) return
        scheduleWarm()
        val root = findViewById<View>(R.id.home_root)
        root.removeCallbacks(startPreview)
        // Only resting on Play or Trailer (owner, 20 Nov): never while choosing a language or quality.
        val f = currentFocus
        val onPlayOrTrailer = f != null && (f === buttons.getChildAt(0) || (f as? TextView)?.text == "Trailer")
        // The Settings switch "Trailer previews" turns this one off too, not only Home's (4 Dec).
        if (!folded && trailer != null && onPlayOrTrailer && prefs.trailerPreviews) root.postDelayed(startPreview, PREVIEW_AFTER_MS)
    }

    private fun stopPreview(): Boolean {
        findViewById<View>(R.id.home_root).removeCallbacks(startPreview)
        if (!previewOn) return false
        previewOn = false
        findViewById<TrailerView>(R.id.hero_trailer).apply { animate().cancel(); stop(); visibility = View.GONE; alpha = 1f }
        findViewById<View>(R.id.title_preview_hint).visibility = View.GONE
        return true
    }

    // ---- Rows (slice 2): Trailers & extras, Cast & crew, Collection, More like this ----

    /** One place per row, made in the approved order up front: a row fills its place when its data comes. */
    private val sections = HashMap<TitlePlan.RowKind, LinearLayout>()

    private fun section(kind: TitlePlan.RowKind): LinearLayout = sections.getOrPut(kind) {
        val column = findViewById<LinearLayout>(R.id.home_rows)
        val order = listOf(TitlePlan.RowKind.EPISODES, TitlePlan.RowKind.TRAILERS, TitlePlan.RowKind.CAST, TitlePlan.RowKind.COLLECTION, TitlePlan.RowKind.MORE_LIKE_THIS)
        for (k in order) if (k !in sections) sections[k] = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }.also { column.addView(it) }
        sections.getValue(kind)
    }

    /**
     * Soft shapes where the rows will be, while their data is on its way (owner's review, 21 Nov: the
     * rows popped in one after another). A row that turns out empty goes away; all of them after 8 s.
     */
    private fun showLoadingRows() {
        val inflater = android.view.LayoutInflater.from(this)
        val kinds = listOfNotNull(TitlePlan.RowKind.EPISODES.takeIf { isSeries }, TitlePlan.RowKind.TRAILERS, TitlePlan.RowKind.CAST)
        for (kind in kinds) {
            val box = section(kind)
            if (box.childCount > 0) continue
            val title = inflater.inflate(R.layout.view_g_row_title, box, false) as TextView
            title.text = if (kind == TitlePlan.RowKind.EPISODES) "Episodes" else TitlePlan.rowTitle(kind, 0).first
            title.visibility = View.VISIBLE
            title.alpha = 0.5f
            box.addView(title)
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(2), dp(12), 0, dp(8)) }
            val round = kind == TitlePlan.RowKind.CAST
            val (w, h) = if (round) dp(110) to dp(110) else dp(264) to dp(149)
            repeat(if (round) 8 else 5) {
                line.addView(View(this).apply {
                    if (round) background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(0x14FFFFFF) }
                    else Glint.skeleton(this)
                }, LinearLayout.LayoutParams(w, h).apply { rightMargin = dp(if (round) 42 else 14) })
            }
            box.addView(line)
            box.tag = "loading"
            box.visibility = View.VISIBLE
        }
        findViewById<View>(R.id.home_rows).postDelayed({
            for (box in sections.values) if (box.tag == "loading") { box.removeAllViews(); box.tag = null; box.visibility = View.GONE }
        }, 8_000)
    }

    /** Fills a row: its title with a quiet count ([TitlePlan.rowTitle]) and its cards. */
    private fun fillRow(kind: TitlePlan.RowKind, count: Int, adapter: androidx.recyclerview.widget.RecyclerView.Adapter<*>, before: String? = null) {
        // Opening (t16): rows filled while the page moves would take its worker; they wait for the end.
        if (arrival?.hold { fillRow(kind, count, adapter, before) } == true) return
        val box = section(kind)
        box.removeAllViews()
        box.tag = null
        if (count == 0) { box.visibility = View.GONE; return }
        val inflater = android.view.LayoutInflater.from(this)
        val (name, plain) = TitlePlan.rowTitle(kind, count)
        val note = if (before != null && plain != null) "$before  ·  $plain" else plain
        val title = inflater.inflate(R.layout.view_g_row_title, box, false) as TextView
        title.text = if (note == null) name else android.text.SpannableStringBuilder(name).apply {
            val at = length
            append("   $note")
            val quiet = android.util.TypedValue()
            if (theme.resolveAttribute(R.attr.appTileCount, quiet, true)) setSpan(android.text.style.ForegroundColorSpan(quiet.data), at, length, 0)
            setSpan(android.text.style.RelativeSizeSpan(0.72f), at, length, 0)
        }
        // The shared row layouts start hidden (Movies shows them when built).
        title.visibility = View.VISIBLE
        box.addView(title)
        val list = inflater.inflate(R.layout.view_g_row, box, false) as androidx.recyclerview.widget.RecyclerView
        list.visibility = View.VISIBLE
        list.layoutManager = RowLayoutManager(this)
        list.adapter = adapter
        box.addView(list)
        box.visibility = View.VISIBLE
    }

    private var providerPeople: List<String> = emptyList()
    private var castShown: List<String>? = null
    private var directors: List<String> = emptyList()
    /** The title's people as the library keeps them (TMDB's cast and directors, with their photos). */
    private var libraryPeople: List<RatingsDb.Person> = emptyList()
    private var personPhotos: Map<String, String> = emptyMap()
    /** TMDB's cast for the title with the characters (kept with its extras in the library). */
    private var tmdbCast: List<TitleExtras.CastMember> = emptyList()
    private var collectionName: String? = null
    /** The films the Collection row shows: More like this does not show them again. */
    private var shownInCollection: Set<StreamItem> = emptySet()

    /**
     * Directors first, then the cast, with their photos: the library's list (TMDB's), else TMDB's
     * directors and the provider's names. A thin line stands between the two.
     */
    private fun showCast() {
        if (arrival?.hold { showCast() } == true) return
        val fromLibrary = libraryPeople.isNotEmpty()
        val dirs = (if (fromLibrary) libraryPeople.filter { it.role == RatingsDb.Detail.DIRECTOR }.map { it.name }
            else directors.ifEmpty { providerPeople.firstOrNull { it.startsWith("D:") }?.removePrefix("D:")?.split(',').orEmpty() })
            .map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val cast = (if (tmdbCast.isNotEmpty()) tmdbCast.map { it.name } else if (fromLibrary) libraryPeople.filter { it.role == RatingsDb.Detail.ACTOR }.map { it.name }
            else providerPeople.firstOrNull { it.startsWith("C:") }?.removePrefix("C:")?.split(',').orEmpty())
            .map { it.trim() }.filter { it.isNotEmpty() && it !in dirs }.distinct().take(20)
        fun photo(name: String) = TitleRows.personPhoto(tmdbCast.firstOrNull { it.name == name }?.photo ?: libraryPeople.firstOrNull { it.name == name }?.photo ?: personPhotos[name])
        // Under each actor, the character they play (as drawn); nothing when it is not known.
        fun part(name: String) = TitleRows.characterShort(tmdbCast.firstOrNull { it.name == name }?.character)
        val people = dirs.map { TitleRows.Person(it, if (isSeries) "Creator" else "Director", photo(it)) } + cast.map { TitleRows.Person(it, part(it), photo(it)) }
        // Drawn again only when something changed, and never under the highlight (code review, 21 Nov:
        // the card in hand was removed and the highlight jumped).
        val sign = people.map { "${it.name}|${it.role}|${it.photo}" }
        if (sign == castShown) return
        if (section(TitlePlan.RowKind.CAST).findFocus() != null) return
        castShown = sign
        fillRow(TitlePlan.RowKind.CAST, people.size, TitleRows.PersonAdapter(people) { p -> startActivity(GlintPersonActivity.intent(this, p.name, p.photo, item)) })
        // The thin line after the directors.
        (section(TitlePlan.RowKind.CAST).getChildAt(1) as? androidx.recyclerview.widget.RecyclerView)
            ?.addItemDecoration(TitleRows.AfterDirectors({ dirs.size }, 0x40FFFFFF, resources.displayMetrics.density))
    }

    /**
     * A series' status among the chips (tp-series-first): "New episode Friday" while one is coming,
     * "Ended" when it is over, and its seasons.
     */
    /** The series' own story while an episode's is shown in its place. */
    private var storyWas: CharSequence? = null

    /** Resting on an episode shows that episode's story in the lines above (null: the series' own again). */
    private fun episodeStory(text: String?) {
        val v = findViewById<TextView>(R.id.hero_story)
        if (text != null) {
            if (storyWas == null) storyWas = v.text
            // From the first episode's story on, the lines keep one height: three lines as the series' own story
            // stands. An episode's story in Arabic letters stood taller, and an episode with no story gave the
            // lines back, so the buttons and rows under them moved from one episode to the next (TV 11 Dec).
            if (!storyPinned && v.height > 0) {
                storyPinned = true
                // The lines already keep room for three (minLines, set when the page opens): that height as it
                // stands. Adding room for a series whose own story is one line made its page 72 px taller on the
                // first episode story (TV 11 Dec, 3.0.1).
                v.layoutParams = v.layoutParams.apply { height = v.height }
            }
            // Arabic letters stand lower in their line than the page's own: a third line of them was cut in half at
            // the lines' one height, whatever the lines' measures said (TV 11 Dec, three tries at measuring it). Such
            // a story is shown alone, on two lines, the second ending in "…"; the episode's name is on its card.
            val arabic = Versions.hasArabic(text)
            v.maxLines = if (arabic) 2 else 3
            v.text = if (arabic) text.substringAfter('\n') else text
        } else storyWas?.let { v.maxLines = 3; v.text = it; storyWas = null }
    }

    /** True once the story lines were given their one height ([episodeStory]). */
    private var storyPinned = false

    private var seriesExtras: TitleExtras.Extras? = null

    private var matchChecked = false

    /**
     * Once the provider's seasons and the matched title's seasons are both known: can they be one
     * show ([MatchFit])? When they cannot, the other titles of that name are asked, and the first
     * one the provider's seasons fit takes its place; the page opens again as that title. A match
     * the owner chose by hand is never touched.
     */
    private fun checkMatch() {
        if (matchChecked || !isSeries) return
        val x = seriesExtras ?: return
        val ours = series?.seasonSizes() ?: return
        matchChecked = true
        val id = item.ratingId ?: item.id
        if (Ratings.how(item.type, id) == Ratings.How.CHOSEN) return
        val now = Ratings.refOf(item.type, id) ?: return
        lifecycleScope.launch {
            val better = withContext(Dispatchers.IO) {
                val genres = runCatching { Ratings.db.saved(Ratings.keyOf(item.type, id)) }.getOrNull()?.genres
                if (!MatchFit.wrong(ours, x.seasons.associate { it.number to it.episodes }, genres)) return@withContext null
                if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintTitle", "match: ${ours.size} seasons, ${ours.values.sum()} episodes here cannot be $now (${x.seasons.size} seasons, kind $genres)")
                val others = runCatching { Tmdb.candidates(item.type, Versions.shownName(item)) }.getOrNull().orEmpty().filter { it.ref != now && !MatchFit.unscripted(it.genres) }
                others.take(3).firstOrNull { c ->
                    val theirs = runCatching { Tmdb.extras(item.type, c.ref, false) }.getOrNull()?.seasons?.associate { it.number to it.episodes }
                    theirs != null && MatchFit.fits(ours, theirs)
                }?.also { c ->
                    Ratings.chooseMatch(item.type, id, c.ref)
                    // Its cast, story, genres and season years come with it.
                    Tmdb.details(item.type, c.ref).found?.let { f -> runCatching { Ratings.db.putWorkDetail(c.ref, f.toDetail()) } }
                }
            }
            if (better == null) return@launch
            Diag.log("match", "a series' match was corrected: its seasons could not be the title it had")
            if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintTitle", "match: corrected to ${better.ref} (${better.year})")
            // Only while this page is the one in front: opened over the player it covered the video (review 10 Dec).
            // The corrected match is saved either way, and the page shows it the next time it opens.
            if (isFinishing || !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return@launch
            // The page again, as the title it is.
            startActivity(intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION))
            finish()
            overridePendingTransition(0, 0)
        }
    }

    private fun showSeriesChips(x: TitleExtras.Extras) {
        seriesExtras = x
        checkMatch()
        val chips = ArrayList<Pair<String, Int>>()
        val now = System.currentTimeMillis()
        // The same day the dimmed card at the end of the episodes says (TMDB's season list), else TMDB's "next episode".
        val airAt = series?.nextAirAt()?.takeIf { it > 0 }
            ?: x.next?.airDate?.let { runCatching { java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(it) }.getOrNull() }?.time ?: 0L
        // The seasons that can be watched; one TMDB lists beyond them is said as what it is (owner,
        // 21 Nov: "3 seasons" with two in the playlist).
        val have = series?.takeIf { it.loaded }?.lastSeason
        val further = if (have == null) null else x.seasons.filter { it.number > have }.minByOrNull { it.number }
        val status = EpisodeRow.statusLine(airAt, now)
        // The next episode is of a season the playlist does not have (TV 4 Dec, Dexter: Resurrection: "New episode
        // Sunday" beside "1 season" read as if season 1 went on, while season 2 was five episodes in).
        val beyond = x.next?.takeIf { have != null && it.season > have }
        when {
            beyond != null -> chips += EpisodeRow.notHereYet(beyond.season, beyond.episode, status) to 5
            status != null -> chips += status to 0
            further != null -> chips += (if (further.airYear > 0) "Season ${further.number}  ·  ${further.airYear}" else "Season ${further.number} announced") to 5
            // m8: complete, with the year it ended (its last season's year).
            x.status == "Ended" || x.status == "Canceled" -> chips += (x.seasons.maxOfOrNull { it.airYear }?.takeIf { it > 0 }?.let { "Ended $it" } ?: "Ended") to 5
        }
        val n = series?.takeIf { it.loaded }?.seasonCount ?: 0
        // m8: seasons and the episodes you can watch, in one chip ("3 seasons · 30 episodes").
        val eps = series?.seasonSizes()?.values?.sum() ?: 0
        val seasonsWord = if (n == 1) "1 season" else "$n seasons"
        if (n > 0) chips += (if (eps > 0) "$seasonsWord  ·  ${if (eps == 1) "1 episode" else "$eps episodes"}" else seasonsWord) to 6
        if (chips == hero.extraChips) return
        hero.extraChips = chips
        hero.show(HomeHero.Content(item, trail, "Play"), now = true)
    }

    /** The rows' data, off the screen's thread; each row comes as soon as its own data is there. */
    private fun loadRows() {
        lifecycleScope.launch {
            val extras = runCatching { TitlePageData.extras(this@TitleActivity, item) }.getOrNull()
            if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintTitle", "extras: ref ${TitlePageData.refOf(item)?.substringBefore('/')}, ${extras?.videos?.size ?: -1} videos, ${extras?.directors?.size ?: -1} directors")
            // No story yet (a TV with a family code only): the family library's, when it has one.
            if (findViewById<TextView>(R.id.hero_story).text.isNullOrBlank() && storyWas == null) {
                runCatching { TitlePageData.libraryStory(this@TitleActivity, item) }.getOrNull()?.let { s ->
                    val v = findViewById<TextView>(R.id.hero_story)
                    if (v.text.isNullOrBlank()) { v.text = s; v.visibility = View.VISIBLE }
                }
            }
            if (extras != null) {
                directors = extras.directors
                tmdbCast = extras.cast
                if (isSeries) showSeriesChips(extras)
                collectionName = extras.collection
                showCast()
                val videos = TitleRows.pickVideos(extras.videos).map { v -> TitleRows.Wide(v.name, v.kind.label, TitleRows.youtubePicture(v.key), v.key) }
                pageVideos = videos
                // The Trailer button and the preview play the row's first trailer.
                videos.firstOrNull { it.subtitle == TitleExtras.Kind.TRAILER.label }?.let { first -> val had = trailer != null; trailer = first.key; if (!had) showButtons(keepFocus = true) }
                fillRow(TitlePlan.RowKind.TRAILERS, videos.size, TitleRows.WideAdapter(videos) { v -> openTrailer(v.key) })
            }
        }
        lifecycleScope.launch {
            // The saved cast and director, at once (before the provider answers).
            val key = Ratings.keyOf(item.type, item.ratingId ?: item.id)
            val saved = withContext(Dispatchers.IO) { runCatching { Ratings.db.saved(key) }.getOrNull() }
            savedFacts = saved
            withContext(Dispatchers.IO) {
                libraryPeople = runCatching { Ratings.db.peopleOf(key) }.getOrDefault(emptyList())
                personPhotos = runCatching { Ratings.db.personPhotos(libraryPeople.filter { it.photo == null }.map { it.name }) }.getOrDefault(emptyMap())
            }
            if (libraryPeople.isNotEmpty()) showCast()
            if (providerPeople.isEmpty() && saved != null) {
                providerPeople = listOfNotNull(saved.director?.let { "D:$it" }, saved.cast?.let { "C:$it" })
                showCast()
            }
            val all = withContext(Dispatchers.IO) { runCatching { Session.all(api, item.type) }.getOrDefault(emptyList()) }
            if (all.isEmpty()) return@launch
            val collection = withContext(Dispatchers.Default) { runCatching { collectionOf(all) }.getOrDefault(emptyList()) }
            val years = HashMap(withContext(Dispatchers.IO) { collection.associate { s -> s.id to (runCatching { Ratings.db.saved(Ratings.keyOf(s.type, s.ratingId ?: s.id)) }.getOrNull()?.year ?: 0) } })
            // The whole film series, the ones not in the playlist dimmed (answer 6, owner 21 Nov).
            val whole = if (isSeries) collection else withContext(Dispatchers.IO) { runCatching { wholeCollection(collection, years, all) }.getOrDefault(collection) }
            shownInCollection = if (whole.size >= 2) whole.toSet() else emptySet()
            if (whole.size >= 2) fillRow(TitlePlan.RowKind.COLLECTION, whole.size, collectionAdapter(whole, years), collectionName?.removeSuffix(" Collection"))
            val watchedKeys = prefs.watchedKeys()
            val recs = runCatching { TitlePageData.recommended(this@TitleActivity, item) }.getOrDefault(emptyList())
            val alike = withContext(Dispatchers.Default) {
                runCatching { Taste.moreLikeThis(this@TitleActivity, item, all, emptySet(), { s -> WorkKeys.watched(watchedKeys, (if (isSeries) "ep_" else "movie_") + s.id) }, recommendedRefs = recs) }.getOrDefault(emptyList())
            }.filter { it.id != item.id && it !in collection && it !in shownInCollection }
            if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintTitle", "rows: ${all.size} titles, collection ${collection.size}, alike ${alike.size}, people ${providerPeople.size}")
            if (alike.size >= 3) fillRow(TitlePlan.RowKind.MORE_LIKE_THIS, alike.size, posterAdapter(alike))
        }
    }

    /**
     * The films of this film's series in the playlist (TMDB's collection, kept with each work in the
     * library), one card per work, in story order (by year).
     */
    private fun collectionOf(all: List<StreamItem>): List<StreamItem> {
        val ref = TitlePageData.refOf(item) ?: return emptyList()
        val series = Ratings.db.langAndSeries()
        val coll = series[ref]?.second?.takeIf { it > 0 } ?: return emptyList()
        val byRef = LinkedHashMap<String, StreamItem>()
        for (s in all) {
            val r = Ratings.refOf(s.type, s.ratingId ?: s.id)?.takeIf { it.startsWith("tmdb/") } ?: continue
            if (series[r]?.second == coll && r !in byRef) byRef[r] = if (r == ref) item else s
        }
        val years = HashMap<String, Int>()
        for (r in byRef.keys) years[r] = Ratings.db.saved(Ratings.keyOf(item.type, byRef.getValue(r).let { it.ratingId ?: it.id }))?.year ?: 0
        return byRef.entries.sortedBy { years[it.key]?.takeIf { y -> y > 0 } ?: Int.MAX_VALUE }.map { it.value }
    }

    /**
     * The film series as TMDB lists it, in story order: the playlist's copy where it has one, else a
     * card standing for the film ("tmdb:<id>", opening its not-in-playlist page). Off the screen's thread.
     */
    private suspend fun wholeCollection(have: List<StreamItem>, years: HashMap<String, Int>, all: List<StreamItem>): List<StreamItem> {
        val ref = TitlePageData.refOf(item) ?: return have
        val coll = Ratings.db.langAndSeries()[ref]?.second?.takeIf { it > 0 } ?: return have
        val parts = TitlePageData.collectionParts(this, coll)
        if (parts.size < 2) return have
        val byRef = HashMap(have.associateBy { s -> if (s.id == item.id) ref else Ratings.refOf(s.type, s.ratingId ?: s.id) })
        // Each film looked for in the whole playlist too: by its match in the library, else by its
        // name and year (21 Nov: all three Lord of the Rings films are in the playlist, two showed
        // "Not in playlist" because the library had not kept their film series yet).
        val wanted = parts.map { "tmdb/movie/${it.tmdb}" }.toSet() - byRef.keys
        if (wanted.isNotEmpty()) for (s in all) {
            val r = Ratings.refOf(s.type, s.ratingId ?: s.id) ?: continue
            if (r in wanted && r !in byRef) byRef[r] = s
        }
        // The playlist by plain name, built once and only for the names wanted.
        val wantedNames = parts.filter { "tmdb/movie/${it.tmdb}" !in byRef }.map { TitleRows.plainName(it.name) }.filter { it.isNotEmpty() }.toSet()
        val byName = HashMap<String, ArrayList<StreamItem>>()
        if (wantedNames.isNotEmpty()) for (s in all) {
            val k = TitleRows.plainName(Versions.shownName(s))
            if (k in wantedNames) byName.getOrPut(k) { ArrayList() }.add(s)
        }
        fun named(p: TitlePageData.Part): StreamItem? {
            val list = byName[TitleRows.plainName(p.name)] ?: return null
            return list.getOrNull(TitleRows.nameMatch(list.map { it.year?.take(4)?.toIntOrNull() }, p.year))
        }
        return parts.map { p ->
            byRef["tmdb/movie/${p.tmdb}"]?.also { s -> if ((years[s.id] ?: 0) == 0) years[s.id] = p.year }
                ?: named(p)?.also { s -> years[s.id] = p.year }
                ?: StreamItem(ContentType.MOVIE, "tmdb:${p.tmdb}", p.name, Tmdb.cardPosterUrl(p.poster), null, null, null, null,
                year = p.year.takeIf { it > 0 }?.toString(), tmdb = p.tmdb).also { years[it.id] = p.year }
        }
    }

    /** The film series' posters with a line under each: "2014 · You are here" / "In your playlist". */
    private fun collectionAdapter(items: List<StreamItem>, years: Map<String, Int>) = ItemAdapter(
        grid = true,
        onClick = { _, s -> if (s.id != item.id) startActivity(if (Trending.isPlaceholder(s)) MissingTitleActivity.intent(this, s, collectionName ?: "Collection") else TitlePages.intent(this, s)) },
        onLongClick = null,
        layout = R.layout.item_g_poster_line,
        onBindExtra = { vh, s ->
            val year = years[s.id]?.takeIf { it > 0 }?.toString()
            val missing = Trending.isPlaceholder(s)
            vh.itemView.findViewById<TextView>(R.id.subtitle)?.text = if (s.id == item.id) "You are here" else listOfNotNull(year, if (missing) "Not in playlist" else "In playlist").joinToString("  ·  ")
            // A film the playlist doesn't have reads quieter, still there so the series reads whole.
            (vh.itemView as? ViewGroup)?.getChildAt(0)?.alpha = if (missing) 0.45f else 1f
        },
    ).apply { submit(items) }

    /** A row of Home's posters; OK opens that title's page. */
    private fun posterAdapter(items: List<StreamItem>) = ItemAdapter(
        grid = true,
        onClick = { _, s -> if (s.id != item.id) startActivity(TitlePages.intent(this, s, "${Versions.shownName(item)}  \u203a  More like this")) },
        onLongClick = null,
        layout = R.layout.item_g_poster,
    ).apply {
        favorites = prefs.favoriteIds(item.type)
        submit(items)
    }

    // ---- The page glides (approved tp-movie-below): in the rows, the top folds to the trail and the name ----

    private var folded = false
    /** The written name's small line while folded (hidden then), to put back. */
    private var smallLineWas: Int? = null

    /** The parts of the top that fold away while the highlight is in the rows. */
    private fun foldingParts(): List<View> = listOf(R.id.title_scores_row, R.id.hero_chips, R.id.hero_story, R.id.title_buttons, R.id.title_progress).map { findViewById(it) }

    private fun fold(on: Boolean) {
        if (folded == on) return
        folded = on
        val page = findViewById<ViewGroup>(R.id.title_page)
        android.transition.TransitionManager.beginDelayedTransition(page, android.transition.AutoTransition().setDuration(GlintMotion.FOLD))
        for (v in foldingParts()) {
            if (v.id == R.id.title_scores_row && !hasScores) continue
            // The line under Continue keeps its own rule when shown again (shown, or its place kept).
            if (v.id == R.id.title_progress) { if (on) v.visibility = View.GONE else showProgressLine(); continue }
            v.visibility = if (on) View.GONE else View.VISIBLE
        }
        // The name goes small, with one line of facts beside it (tp-movie-below).
        val name = findViewById<View>(R.id.hero_name)
        // A logo goes small as a picture; a written name goes to one line of title size, its small
        // line above hidden (20 Nov: a two-line written name was cut in half in the small top).
        val logo = findViewById<View>(R.id.hero_logo).visibility == View.VISIBLE
        val small = findViewById<TextView>(R.id.hero_title_small)
        val big = findViewById<TextView>(R.id.hero_title)
        if (on && !logo) {
            smallLineWas = small.visibility
            small.visibility = View.GONE
            big.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.g_text_title))
            big.ellipsize = android.text.TextUtils.TruncateAt.END
        } else if (!on && smallLineWas != null) {
            small.visibility = smallLineWas ?: View.GONE
            smallLineWas = null
            big.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.g_text_display))
            big.ellipsize = null
        }
        name.layoutParams = name.layoutParams.apply {
            height = if (on) (if (logo) dp(40) else ViewGroup.LayoutParams.WRAP_CONTENT) else dp(64)
            // A small logo as wide as itself, so the facts sit right beside it (20 Nov: "2021" floated far off).
            width = if (on) (if (logo) logoWidth(dp(40)) else dp(420)) else dp(520)
        }
        findViewById<TextView>(R.id.title_facts).apply { text = factsLine(); visibility = if (on && text.isNotEmpty()) View.VISIBLE else View.GONE }
    }

    /** The logo's own width at [height] (its picture's shape), so the facts sit right beside it. */
    private fun logoWidth(height: Int): Int {
        val d = findViewById<android.widget.ImageView>(R.id.hero_logo).drawable ?: return dp(160)
        if (d.intrinsicWidth <= 0 || d.intrinsicHeight <= 0) return dp(160)
        return (height.toLong() * d.intrinsicWidth / d.intrinsicHeight).toInt().coerceIn(dp(60), dp(220))
    }

    /** "2014  ·  2 h 49 min  ·  8.7 IMDb" for the small top in the rows. */
    private var savedFacts: RatingsDb.Saved? = null

    private fun factsLine(): String {
        val s = savedFacts
        val mins = s?.minutes ?: 0
        // A series says its seasons, not an episode's length ("2011  ·  8 seasons  ·  9.2 IMDb").
        val seasons = series?.seasonCount ?: 0
        return listOfNotNull(
            (s?.year?.takeIf { it > 0 }?.toString() ?: item.year?.takeIf { it.isNotBlank() }),
            if (isSeries) (if (seasons == 1) "1 season" else if (seasons > 1) "$seasons seasons" else null)
            else lengthText(mins, long = true),
            Ratings.known(item.type, item.ratingId ?: item.id)?.imdb?.let { "$it IMDb" },
        ).joinToString("  ·  ")
    }

    private var landingAt: View? = null

    /** Where a row lands: its place in the column plus the column's own place in the scroll (its top gap). */
    private fun landTop(section: View) = section.top + ((section.parent as? View)?.top ?: 0)
    private val landing = Runnable { if (folded) landingAt?.let { s -> findViewById<android.widget.ScrollView>(R.id.home_scroll).let { sc -> if (sc.scrollY != landTop(s)) sc.smoothScrollTo(0, landTop(s)) } } }

    /** The row the highlight is in lands whole under the small top, never half a row (owner, 20 Nov). */
    private fun landRow(v: View?) {
        val column = findViewById<LinearLayout>(R.id.home_rows)
        var p: View? = v
        while (p != null && p.parent !== column) p = p.parent as? View
        val section = p ?: return
        val scroll = findViewById<android.widget.ScrollView>(R.id.home_scroll)
        // After the scroll view's own move to the highlight (it would leave the row above peeking), and
        // once more when the top has finished folding (20 Nov: the cards' second lines of the row above,
        // "Trailer" and "Clip", stayed under the small top).
        scroll.removeCallbacks(landing)
        landingAt = section
        // Room under the last rows, so every row can land at the top (20 Nov: near the end of the
        // page the scroll stopped short and the row above peeked under the small top).
        // Measured against the whole screen: the scroll area is still growing while the top folds.
        val room = (findViewById<View>(R.id.home_root).height - section.height).coerceAtLeast(0)
        if (column.paddingBottom < room) column.setPadding(column.paddingLeft, column.paddingTop, column.paddingRight, room)
        // Only while the top is still folded for this row (see the focus listener).
        scroll.postDelayed({ if (folded && landingAt === section) scroll.smoothScrollTo(0, landTop(section)) }, 60)
        scroll.postDelayed(landing, 300)
    }

    /** The highlight is on this page itself (not in a panel laid over it). */
    private fun inPage(v: View): Boolean {
        val page = findViewById<View>(R.id.title_page)
        var p: View? = v
        while (p != null) { if (p === page) return true; p = p.parent as? View }
        return false
    }

    /** The highlight is in the rows (in the scrolling part under the buttons). */
    private fun inRows(v: View?): Boolean {
        val scroll = findViewById<View>(R.id.home_scroll)
        var p: View? = v
        while (p != null) { if (p === scroll) return true; p = p.parent as? View }
        return false
    }

    /** The first row shown (Up from it unfolds the top). */
    private fun firstRow(): androidx.recyclerview.widget.RecyclerView? = findViewById<LinearLayout>(R.id.home_rows).let { column ->
        (0 until column.childCount).map { column.getChildAt(it) }.filter { it.visibility == View.VISIBLE }
            .firstNotNullOfOrNull { (it as? ViewGroup)?.let { box -> (0 until box.childCount).map { i -> box.getChildAt(i) }.firstOrNull { c -> c is androidx.recyclerview.widget.RecyclerView } as? androidx.recyclerview.widget.RecyclerView } }
    }

    // ---- The trailer view inside the page (approved 18 Nov, tp-trailer.png) ----

    /** The page's videos (Trailers & extras), in their row's order. */
    private var pageVideos: List<TitleRows.Wide> = emptyList()
    private var playingAt = -1
    private var trailerPaused = false
    /** Where the highlight was when the view opened (it goes back there on Back). */
    private var beforeTrailer: View? = null
    private var trailerAdapter: TitleRows.WideAdapter? = null

    /** Opens the view on [key] (or the page's trailer), with the other videos in a row under it. */
    private fun openTrailer(key: String? = null) {
        val id = key ?: trailer ?: return
        val list = pageVideos.ifEmpty { listOf(TitleRows.Wide("Trailer", "Trailer", TitleRows.youtubePicture(id), id)) }
        val at = list.indexOfFirst { it.key == id }.takeIf { it >= 0 } ?: 0
        val shown = if (list.any { it.key == id }) list else listOf(TitleRows.Wide("Trailer", "Trailer", TitleRows.youtubePicture(id), id)) + list
        pageVideos = shown
        beforeTrailer = currentFocus
        findViewById<TextView>(R.id.trailer_trail).text = "\u200E${Versions.shownName(item)}  \u203a  Trailers & extras\u200E"
        val row = findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.trailer_row)
        row.layoutManager = RowLayoutManager(this)
        trailerAdapter = TitleRows.WideAdapter(shown, mark = { i -> if (i == playingAt) "Playing" else if (i == playingAt + 1) "Next" else null }) { v ->
            playVideo(shown.indexOfFirst { it.key == v.key })
        }
        row.adapter = trailerAdapter
        // Behind the video: the page itself, blurred once, under a dark veil (as drawn). Android 10
        // has no blur of its own: a small snapshot of the page, scaled up again, is soft enough.
        val viewBox = findViewById<View>(R.id.trailer_view)
        blurredPage { soft ->
            if (viewBox.visibility != View.VISIBLE) return@blurredPage
            viewBox.background = android.graphics.drawable.LayerDrawable(arrayOf(
                android.graphics.drawable.BitmapDrawable(resources, soft).apply { isFilterBitmap = true },
                android.graphics.drawable.ColorDrawable(0xB3080A0E.toInt()),
            ))
        }
        viewBox.visibility = View.VISIBLE
        findViewById<View>(R.id.title_page).alpha = 0f
        playVideo(at)
        findViewById<View>(R.id.trailer_frame).post { findViewById<View>(R.id.trailer_frame).requestFocus() }
    }

    /** Plays the video at [i] in the view; when it ends, the next one starts by itself (the last one closes the view). */
    private fun playVideo(i: Int) {
        val v = pageVideos.getOrNull(i) ?: return
        playingAt = i
        findViewById<TextView>(R.id.trailer_name).text = v.title
        findViewById<TextView>(R.id.trailer_count).text = if (pageVideos.size > 1) "${i + 1} of ${pageVideos.size}" else ""
        trailerAdapter?.notifyDataSetChanged()
        val cover = findViewById<android.widget.ImageView>(R.id.trailer_cover)
        cover.visibility = View.VISIBLE
        cover.load(v.picture) { crossfade(true) }
        findViewById<View>(R.id.trailer_time).visibility = View.GONE
        trailerPaused = false
        trailerView.play(v.key, muted = false, zoom = 1.02f, listener = object : TrailerView.Listener {
            // The cover goes once YouTube's own name and buttons have gone (they show for its first
            // seconds: the same wait as Home's previews).
            override fun onPlaying() { cover.postDelayed({ if (playingAt == i) cover.animate().alpha(0f).setDuration(GlintMotion.TRAILER_COVER_OUT).withEndAction { cover.visibility = View.GONE; cover.alpha = 1f }.start() }, PREVIEW_FADE_IN_MS) }
            override fun onTime(seconds: Float, length: Float) {
                if (playingAt != i || length <= 0f) return
                findViewById<View>(R.id.trailer_time).visibility = View.VISIBLE
                findViewById<TextView>(R.id.trailer_now).text = clockOf(seconds)
                findViewById<TextView>(R.id.trailer_length).text = clockOf(length)
                findViewById<android.widget.ProgressBar>(R.id.trailer_line).progress = (seconds / length * 1000).toInt()
            }
            override fun onEnded() {
                trailerView.post { if (playingAt == i) { if (i + 1 < pageVideos.size) playVideo(i + 1) else closeTrailer() } }
            }
        })
    }

    /**
     * The whole page (picture and words) as a small, soft picture: drawn at 1/12 of its size, then
     * once more at half of that, so scaling it up blurs it. Null when the page has no size yet.
     */
    private fun blurredPage(done: (android.graphics.Bitmap) -> Unit) {
        // The window as it is on screen, copied by the system (its pictures live on the graphics
        // chip, which a drawn snapshot cannot read: 20 Nov, the blur stayed empty). Android 8 and later.
        if (android.os.Build.VERSION.SDK_INT < 26) return
        val root = findViewById<View>(R.id.home_root)
        if (root.width <= 0 || root.height <= 0) return
        val w = (root.width / 12).coerceAtLeast(1)
        val h = (root.height / 12).coerceAtLeast(1)
        val small = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        runCatching {
            android.view.PixelCopy.request(window, small, { result ->
                if (result != android.view.PixelCopy.SUCCESS) return@request
                val smaller = android.graphics.Bitmap.createScaledBitmap(small, (w / 2).coerceAtLeast(1), (h / 2).coerceAtLeast(1), true)
                done(android.graphics.Bitmap.createScaledBitmap(smaller, w, h, true))
            }, android.os.Handler(android.os.Looper.getMainLooper()))
        }
    }

    /** "1:46" from seconds. */
    private fun clockOf(seconds: Float): String { val t = seconds.toInt().coerceAtLeast(0); return "%d:%02d".format(t / 60, t % 60) }

    private fun closeTrailer(): Boolean {
        val view = findViewById<View>(R.id.trailer_view) ?: return false
        if (view.visibility != View.VISIBLE) return false
        trailerView.stop()
        view.visibility = View.GONE
        findViewById<View>(R.id.title_page).alpha = 1f
        playingAt = -1
        (beforeTrailer?.takeIf { it.isAttachedToWindow } ?: buttons.getChildAt(0))?.requestFocus()
        return true
    }

    // ---- Keys ----

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // x7: Play on the remote plays the title (its main button), wherever the highlight is.
        if (MediaKeys.isPlay(event.keyCode) && choiceBody == null) {
            if (event.action == KeyEvent.ACTION_UP && event.repeatCount == 0) buttons.getChildAt(0)?.performClick()
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN) userMoved = true
        // Sound and subtitles open: Up, Down, Left and Right move between its lines and lists.
        choiceBody?.let { body ->
            val dir = when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> View.FOCUS_UP
                KeyEvent.KEYCODE_DPAD_DOWN -> View.FOCUS_DOWN
                KeyEvent.KEYCODE_DPAD_LEFT -> View.FOCUS_LEFT
                KeyEvent.KEYCODE_DPAD_RIGHT -> View.FOCUS_RIGHT
                else -> 0
            }
            if (dir != 0) {
                // The highlight may have been taken out of the panel by the page itself (a redraw behind
                // it) a moment before the panel closes: asking for its neighbour inside the panel then
                // stopped the app ("must be a descendant", 22 Nov on the emulator). The panel is closed
                // and the key goes to the page.
                val f = currentFocus
                var inside = false
                var up: View? = f
                while (up != null) { if (up === body) { inside = true; break }; up = up.parent as? View }
                if (!inside && refilling) return true
                if (!inside) closeCopies(refocus = f == null)
                else {
                    if (event.action == KeyEvent.ACTION_DOWN) runCatching { android.view.FocusFinder.getInstance().findNextFocus(body, f, dir) }.getOrNull()?.requestFocus()
                    return true
                }
            }
        }
        // The seasons panel and the episode row's own keys (five at a time, Left slides in the seasons).
        if (series?.onKey(event) == true) return true
        if (event.action == KeyEvent.ACTION_DOWN && copyList == null && menuList == null) {
            val f = currentFocus
            // Down from any button lands on the season shown (owner, 21 Nov).
            if (event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN && (f?.parent === buttons || f?.parent === quick) && series?.loaded == true && series?.focusShownTab() == true) return true
        }
        // Any other key stops the preview; the highlight stays where it was (tp-preview.png).
        if (event.action == KeyEvent.ACTION_DOWN && previewOn && event.keyCode != KeyEvent.KEYCODE_BACK &&
            !((event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER) && currentFocus.let { (it as? TextView)?.text == "Trailer" })) stopPreview()
        if (event.action == KeyEvent.ACTION_DOWN) when (event.keyCode) {
            KeyEvent.KEYCODE_BACK -> {
                if (closeCopies() || closeTrailer()) return true
                // Deep in the rows, Back goes up to the main button first (as the remote table says).
                if (closeMore()) return true
                // A preview still loading out of sight is stopped and Back goes on: the TV (5 Dec) swallowed
                // a Back this way, 3 s after coming back from the player, with nothing seen to close.
                // Seen means really seen (6 Dec): in the first moments of its fade the preview is on the page but still
                // too faint to notice, and a Back just then closed "nothing" and stayed on the page (emulator, 10 s in).
                val previewSeen = findViewById<View>(R.id.hero_trailer).let { it.visibility == View.VISIBLE && it.alpha >= PREVIEW_SEEN }
                if (BuildConfig.GLINT_TEST && previewOn) android.util.Log.i("GlintOpen", "Back with the preview ${if (previewSeen) "seen: closes it" else "not seen yet: leaves"}")
                if (stopPreview() && previewSeen) return true
                if (inRows(currentFocus)) {
                    fold(false)
                    findViewById<android.widget.ScrollView>(R.id.home_scroll).scrollTo(0, 0)
                    buttons.getChildAt(0)?.let { b -> b.post { b.requestFocus() } }
                    return true
                }
                // Leaving: the opening in reverse (t16).
                if (!leaving) { leaving = true; TitleOpen.leave(this, listOf(quick0(), buttons, findViewById(R.id.title_progress), findViewById(R.id.home_rows))) }
                return true
            }
            // The list of copies keeps the highlight: up and down only.
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> if (copyList != null || menuList != null) return true
            KeyEvent.KEYCODE_DPAD_UP -> if (copyList == null) firstRow()?.takeIf { row -> currentFocus?.let { f -> f.parent === row } == true }?.let {
                // A series: Up from the first row goes to the episodes (owner, 21 Nov), the top unfolding.
                if (series?.focusEpisodes() == true) { fold(false); return true }
                // Up from the first row: the top unfolds and the highlight goes to the main button.
                fold(false)
                buttons.getChildAt(0)?.let { b -> b.post { b.requestFocus() } }
                return true
            }
        }
        if (event.action == KeyEvent.ACTION_DOWN) when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> (copyList ?: menuList)?.let { list ->
                val i = (0 until (list as ViewGroup).childCount).firstOrNull { list.getChildAt(it).isFocused } ?: 0
                val next = if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP) i - 1 else i + 1
                list.getChildAt(next.coerceIn(0, list.childCount - 1))?.requestFocus()
                GlintList.showLine(list as LinearLayout, next.coerceIn(0, list.childCount - 1))
                return true
            }
            // INFO opens the quick menu (search, settings and the rest): pages you go into have no top bar.
            KeyEvent.KEYCODE_INFO, KeyEvent.KEYCODE_MENU -> { QuickMenu.of(this)?.toggle(); return true }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> if (previewOn && currentFocus.let { (it as? TextView)?.text == "Trailer" }) {
                // OK during the preview on Trailer: its sound, in the trailer view. On every other button,
                // Play first of all, the preview stops and the button does its own job (owner, 21 Nov:
                // OK on Play opened the trailer; Play always plays).
                val key = trailer
                stopPreview()
                key?.let { openTrailer(it) }
                return true
            } else if (currentFocus?.id == R.id.trailer_frame) {
                trailerPaused = !trailerPaused
                if (trailerPaused) trailerView.pause() else trailerView.resume()
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private var leaving = false
    private var arrival: TitleOpen.Arrival? = null
    private fun quick0(): View = findViewById(R.id.title_quick)

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
