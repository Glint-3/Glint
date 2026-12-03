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
import androidx.recyclerview.widget.RecyclerView
import coil.load
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The page of a title the playlist does not have (approved 20 Nov, tp-not-in-playlist.png): opened
 * from a Top 10 card marked "not yet" and from a collection's film the playlist lacks.
 *
 * The same page as a title in the playlist ([TitleActivity]: its layout, the hero of Home with the
 * picture, name, scores and story, its rows and its trailer view), but nothing to play and no copy
 * choices: a quiet "Not in your playlist yet" where Play would be, Trailer as the main button, then
 * "Watch for it" ([MissingTitle]); rows: Trailers & extras, Cast & crew, "Similar, in your playlist
 * now" ([TitlePlan] with inPlaylist = false). Everything comes from TMDB by the title's TMDB id and
 * is kept in the library ([TitlePageData], [RatingsDb]).
 */
class MissingTitleActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(Look.wrap(newBase))

    companion object {
        private const val PREVIEW_AFTER_MS = 3_000L
        private const val PREVIEW_ZOOM = 1.33f
        private const val PREVIEW_FADE_IN_MS = 3_000L
        private const val EXTRA_TYPE = "type"
        private const val EXTRA_TMDB = "tmdb"
        private const val EXTRA_NAME = "name"
        private const val EXTRA_IMAGE = "image"
        private const val EXTRA_YEAR = "year"
        private const val EXTRA_GENRE = "genre"
        private const val EXTRA_PLOT = "plot"
        private const val EXTRA_IMDB = "imdb"
        private const val EXTRA_TOMATOES = "tomatoes"
        private const val EXTRA_TRAIL = "trail"
        private const val CHIP_TAG = "missing_chip"

        /** A card standing for a title the playlist does not have ("tmdb:<id>"). */
        fun handles(item: StreamItem) = Trending.isPlaceholder(item) && item.type != ContentType.LIVE

        fun intent(context: Context, item: StreamItem, trail: String? = null, imdb: String? = null, tomatoes: Int? = null): Intent =
            Intent(context, MissingTitleActivity::class.java)
                .putExtra(EXTRA_TYPE, item.type.name)
                .putExtra(EXTRA_TMDB, item.tmdb ?: item.id.removePrefix("tmdb:"))
                .putExtra(EXTRA_NAME, item.name)
                .putExtra(EXTRA_IMAGE, item.image)
                .putExtra(EXTRA_YEAR, item.year)
                .putExtra(EXTRA_GENRE, item.genre)
                .putExtra(EXTRA_PLOT, item.plot)
                .putExtra(EXTRA_IMDB, imdb)
                .putExtra(EXTRA_TOMATOES, tomatoes ?: -1)
                .putExtra(EXTRA_TRAIL, trail)

        /** A Top 10 card marked "not yet": its page, saying why it is there. */
        fun fromTop10(context: Context, item: StreamItem, e: Trending.Entry?): Intent =
            intent(context, item, MissingTitle.top10Trail(e?.rank, item.type == ContentType.SERIES), e?.imdb, e?.tomatoes)
    }

    private lateinit var api: XtreamApi
    private lateinit var prefs: Prefs
    private lateinit var item: StreamItem
    private lateinit var ref: String
    private lateinit var hero: HomeHero
    private lateinit var buttons: LinearLayout
    private lateinit var trailerView: TrailerView
    private lateinit var clock: TextView
    private var trail: String = ""

    /** The trailer: TMDB's official one, from the library. */
    private var trailer: String? = null
    private var imdb: String? = null
    private var tomatoes: Int? = null
    private var saved: RatingsDb.Saved? = null
    private var seasons = 0
    private var language: String? = null
    private val openedAt = android.os.SystemClock.uptimeMillis()

    private val tick = object : Runnable {
        override fun run() {
            clock.text = GlintTopBar.clockText(this@MissingTitleActivity)
            clock.postDelayed(this, 20_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        api = Session.api(this) ?: return goToLogin()
        prefs = Prefs(this)
        val tmdb = intent.getStringExtra(EXTRA_TMDB)?.takeIf { it.isNotBlank() } ?: return finish()
        val type = if (intent.getStringExtra(EXTRA_TYPE) == ContentType.SERIES.name) ContentType.SERIES else ContentType.MOVIE
        item = StreamItem(
            type = type, id = "tmdb:$tmdb", name = intent.getStringExtra(EXTRA_NAME) ?: "", image = intent.getStringExtra(EXTRA_IMAGE),
            categoryId = null, ext = null, num = null, rating = null,
            year = intent.getStringExtra(EXTRA_YEAR), genre = intent.getStringExtra(EXTRA_GENRE), plot = intent.getStringExtra(EXTRA_PLOT), tmdb = tmdb,
        )
        ref = MissingTitle.ref(type, tmdb)
        imdb = intent.getStringExtra(EXTRA_IMDB)
        tomatoes = intent.getIntExtra(EXTRA_TOMATOES, -1).takeIf { it >= 0 }
        Appearance.apply(this)
        setContentView(R.layout.activity_title_glint)
        clock = findViewById(R.id.clock)
        buttons = findViewById(R.id.title_buttons)
        trailerView = findViewById(R.id.title_trailer)

        hero = HomeHero(this, onMain = { openTrailer() }, onDetails = {}, onFavourite = { false }, isFavourite = { false })
        hero.scoreChips = false
        trail = intent.getStringExtra(EXTRA_TRAIL) ?: MissingTitle.NOTE
        hero.show(HomeHero.Content(item, trail, "Trailer", R.drawable.ic_g_trailer, details = false, favourite = false), now = true)
        keepChips()

        showButtons()
        showScores()
        FocusGlide(this)
        window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { _, now ->
            // The quick menu over the page: the page stays as it is behind it (as on a title's page).
            if (QuickMenu.of(this)?.isOpen == true) return@addOnGlobalFocusChangeListener
            val rows = inRows(now)
            fold(rows)
            if (rows) landRow(now)
            schedulePreview()
        }
        loadFacts()
        loadExtras()
        loadSimilar()
        Diag.log("ui", "not-in-playlist page opened${Diag.title(item.name)}")
    }

    override fun onResume() {
        super.onResume()
        tick.run()
    }

    override fun onPause() {
        super.onPause()
        clock.removeCallbacks(tick)
        stopPreview()
        closeTrailer()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::hero.isInitialized) hero.stop()
    }

    // ---- The note and the buttons ----

    private fun facts(similar: Int = 0) = TitlePlan.Facts(isSeries = item.type == ContentType.SERIES, inPlaylist = false, hasTrailer = trailer != null, moreLikeThis = similar)

    /** The quiet note where Play would be: a symbol and words, never focused. */
    private fun note(): TextView = TextView(this).apply {
        text = MissingTitle.NOTE
        androidx.core.widget.TextViewCompat.setTextAppearance(this, R.style.GText_Body)
        setTextColor(0xCCFFFFFF.toInt())
        includeFontPadding = false
        gravity = android.view.Gravity.CENTER_VERTICAL
        isFocusable = false
        compoundDrawablePadding = dp(10)
        Glint.setSymbol(this, R.drawable.ic_g_info, textColors)
    }

    /** The note, then the buttons in the order of [TitlePlan.buttons]; the highlight opens on the first. */
    private fun showButtons(keepFocus: Boolean = false) {
        val focusedIndex = (0 until buttons.childCount).firstOrNull { buttons.getChildAt(it).isFocused }
        buttons.removeAllViews()
        buttons.gravity = android.view.Gravity.CENTER_VERTICAL
        buttons.addView(note(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(24) })
        val f = facts()
        for (b in TitlePlan.buttons(f)) {
            val main = TitlePlan.royal(f) == b
            val view = when (b) {
                TitlePlan.Button.TRAILER -> Glint.pill(this, "Trailer", R.drawable.ic_g_play_fill, main = main).apply {
                    setPadding(dp(30), paddingTop, dp(34), paddingBottom)
                    setOnClickListener { openTrailer() }
                }
                TitlePlan.Button.WATCH_FOR_IT -> watchButton(main)
                else -> null
            } ?: continue
            buttons.addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(12) })
        }
        val row = (0 until buttons.childCount).map { buttons.getChildAt(it) }.filter { it.isFocusable }
        for (v in row) v.id = View.generateViewId()
        for ((i, v) in row.withIndex()) {
            v.nextFocusLeftId = row.getOrNull(i - 1)?.id ?: v.id
            v.nextFocusRightId = row.getOrNull(i + 1)?.id ?: v.id
        }
        val target = if (keepFocus && focusedIndex != null) buttons.getChildAt(focusedIndex.coerceAtMost(buttons.childCount - 1))?.takeIf { it.isFocusable } ?: row.firstOrNull() else row.firstOrNull()
        if (!keepFocus || focusedIndex != null || currentFocus == null) target?.post { target.requestFocus() }
    }

    private fun firstButton(): View? = (0 until buttons.childCount).map { buttons.getChildAt(it) }.firstOrNull { it.isFocusable }

    /** Watch for it: we tell you when it arrives (it stands first in "New since your last visit"). */
    private fun watchButton(main: Boolean): View {
        fun label(on: Boolean) = if (on) "Watching for it" else "Watch for it"
        fun symbol(on: Boolean) = if (on) R.drawable.ic_g_check else R.drawable.ic_g_bell
        val on = MissingTitle.isWatching(this, ref)
        return Glint.pill(this, label(on), symbol(on), main = main).apply {
            setOnClickListener {
                val now = !MissingTitle.isWatching(this@MissingTitleActivity, ref)
                MissingTitle.setWatching(this@MissingTitleActivity, ref, now)
                text = label(now)
                Glint.setSymbol(this, symbol(now), textColors)
                MessagePill.show(this@MissingTitleActivity,
                    if (now) "When it arrives, it shows first in New since your last visit" else "No longer watching for it", android.widget.Toast.LENGTH_LONG)
            }
        }
    }

    // ---- Facts: scores, chips, the folded line ----

    /** Scores in words, as on the title page: "6.8 IMDb   82% critics". */
    private fun showScores() {
        val line = android.text.SpannableStringBuilder()
        fun part(text: String, color: Int, size: Int) {
            val at = line.length
            line.append(text)
            line.setSpan(android.text.style.ForegroundColorSpan(color), at, line.length, 0)
            line.setSpan(android.text.style.AbsoluteSizeSpan(size, true), at, line.length, 0)
        }
        imdb?.let { part(it, 0xFFF5C518.toInt(), 30); part(" IMDb", 0xB3FFFFFF.toInt(), 16) }
        tomatoes?.let { if (line.isNotEmpty()) part("      ", 0xB3FFFFFF.toInt(), 16); part("$it%", 0xFFFA5B4B.toInt(), 30); part(" critics", 0xB3FFFFFF.toInt(), 16) }
        val view = findViewById<TextView>(R.id.title_scores)
        view.text = line
        view.visibility = if (line.isNotEmpty() && !folded) View.VISIBLE else View.GONE
    }

    private var chips: List<String>? = null

    /** The chips row is the hero's: it may redraw its own; ours come back at once. */
    private fun keepChips() {
        val row = findViewById<ViewGroup>(R.id.hero_chips).getChildAt(0) as? ViewGroup ?: return
        row.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
            override fun onChildViewAdded(parent: View, child: View) { if (child.tag != CHIP_TAG && chips != null) parent.post { drawChips() } }
            override fun onChildViewRemoved(parent: View, child: View) {}
        })
    }

    private fun drawChips() {
        val list = chips ?: return
        val row = findViewById<ViewGroup>(R.id.hero_chips).getChildAt(0) as? ViewGroup ?: return
        // The same words with dots as every hero (2 Dec), in one view.
        val words = list.joinToString("   \u00b7   ")
        if (row.childCount == 1 && row.getChildAt(0).tag == CHIP_TAG && (row.getChildAt(0) as? TextView)?.text?.toString() == words) return
        row.removeAllViews()
        row.addView(TextView(this).apply {
            tag = CHIP_TAG
            text = words
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.g_text_label) * 1.1f)
            typeface = androidx.core.content.res.ResourcesCompat.getFont(this@MissingTitleActivity, R.font.glint_sans_regular)
            includeFontPadding = false
            maxLines = 1
            setTextColor(0xFFC9CFDB.toInt())
            setPadding(0, dp(4), 0, dp(4))
        }, ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(4) })
    }

    private fun showChips() {
        val s = saved
        chips = MissingTitle.chips(item.type == ContentType.SERIES, language, s?.genres ?: item.genre, s?.year ?: item.year?.take(4)?.toIntOrNull() ?: 0, seasons, s?.minutes ?: 0)
        drawChips()
    }

    /**
     * What TMDB says about the work (year, length, genres, language, people), kept in the library:
     * read from it, asked once when not complete. Scores: the card's, else the library's, else one
     * question to MDBList.
     */
    private fun loadFacts() {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                if (!runCatching { Ratings.db.isComplete(ref) }.getOrDefault(false) && Tmdb.hasKey) {
                    val found = runCatching {
                        Jobs.run("tmdb details", Jobs.Priority.ON_SCREEN, Jobs.Service.TMDB) { Tmdb.details(item.type, ref) }
                    }.getOrNull()?.found
                    if (found != null) runCatching { Ratings.db.putWorkDetail(ref, found.toDetail()) }
                }
                saved = runCatching { Ratings.db.savedWork(ref) }.getOrNull()
                language = MissingTitle.languageName(runCatching { Ratings.db.originalLanguage(ref) }.getOrNull())
                if (imdb == null && tomatoes == null) {
                    val (i, t) = runCatching { Ratings.db.workScores(ref) }.getOrDefault(null to null)
                    imdb = i; tomatoes = t
                    if (i == null && t == null) runCatching { Ratings.scoresForTmdb(item.type, listOf(item.tmdb!!)) }.getOrNull()?.values?.firstOrNull()?.let { imdb = it.imdb; tomatoes = it.tomatoes }
                }
            }
            Diag.ready("MissingTitle", "page", openedAt)
            showScores()
            showChips()
            directorsKnown()
        }
    }

    // ---- Rows: Trailers & extras, Cast & crew, Similar, in your playlist now ----

    private val sections = HashMap<TitlePlan.RowKind, LinearLayout>()

    private fun section(kind: TitlePlan.RowKind): LinearLayout = sections.getOrPut(kind) {
        val column = findViewById<LinearLayout>(R.id.home_rows)
        // The approved order, made up front: a row fills its place when its data comes.
        val order = TitlePlan.rows(TitlePlan.Facts(isSeries = item.type == ContentType.SERIES, inPlaylist = false, videos = 1, people = 1, moreLikeThis = 1))
        for (k in order) if (k !in sections) sections[k] = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }.also { column.addView(it) }
        sections.getValue(kind)
    }

    private fun fillRow(kind: TitlePlan.RowKind, count: Int, adapter: RecyclerView.Adapter<*>) {
        val box = section(kind)
        box.removeAllViews()
        if (count == 0) { box.visibility = View.GONE; return }
        val inflater = android.view.LayoutInflater.from(this)
        val (name, note) = TitlePlan.rowTitle(kind, count)
        val title = inflater.inflate(R.layout.view_g_row_title, box, false) as TextView
        title.text = if (note == null) name else android.text.SpannableStringBuilder(name).apply {
            val at = length
            append("   $note")
            val quiet = android.util.TypedValue()
            if (theme.resolveAttribute(R.attr.appTileCount, quiet, true)) setSpan(android.text.style.ForegroundColorSpan(quiet.data), at, length, 0)
            setSpan(android.text.style.RelativeSizeSpan(0.72f), at, length, 0)
        }
        title.visibility = View.VISIBLE
        box.addView(title)
        val list = inflater.inflate(R.layout.view_g_row, box, false) as RecyclerView
        list.visibility = View.VISIBLE
        list.layoutManager = RowLayoutManager(this)
        list.adapter = adapter
        box.addView(list)
        box.visibility = View.VISIBLE
    }

    private var directors: List<String> = emptyList()
    private var cast: List<TitleExtras.CastMember> = emptyList()
    private var directorPhotos: Map<String, String> = emptyMap()

    /** Directors first (their photos from the library), then the cast with the characters they play. */
    private fun showCast() {
        val dirs = directors.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val actors = cast.filter { it.name.isNotBlank() && it.name !in dirs }.distinctBy { it.name }.take(20)
        val people = dirs.map { TitleRows.Person(it, "Director", TitleRows.personPhoto(directorPhotos[it])) } +
            actors.map { TitleRows.Person(it.name, it.character?.substringBefore(" / ").orEmpty(), TitleRows.personPhoto(it.photo)) }
        fillRow(TitlePlan.RowKind.CAST, people.size, TitleRows.PersonAdapter(people) { p -> startActivity(GlintPersonActivity.intent(this, p.name, p.photo, item)) })
        (section(TitlePlan.RowKind.CAST).getChildAt(1) as? RecyclerView)
            ?.addItemDecoration(TitleRows.AfterDirectors({ dirs.size }, 0x40FFFFFF, resources.displayMetrics.density))
    }

    /** The directors' photos, from the library (TMDB's details answer keeps them). */
    private fun directorsKnown() {
        if (directors.isEmpty()) return
        lifecycleScope.launch {
            directorPhotos = withContext(Dispatchers.IO) { runCatching { Ratings.db.personPhotos(directors) }.getOrDefault(emptyMap()) }
            if (directorPhotos.isNotEmpty()) showCast()
        }
    }

    /** Trailers, extras and people from TMDB by the title's id (kept in the library). */
    private fun loadExtras() {
        lifecycleScope.launch {
            val extras = runCatching { TitlePageData.extras(this@MissingTitleActivity, item) }.getOrNull() ?: return@launch
            directors = extras.directors
            cast = extras.cast
            seasons = extras.seasons.count { it.number > 0 }
            showChips()
            showCast()
            directorsKnown()
            val videos = TitleRows.pickVideos(extras.videos).map { v -> TitleRows.Wide(v.name, v.kind.label, TitleRows.youtubePicture(v.key), v.key) }
            pageVideos = videos
            val first = videos.firstOrNull { it.subtitle == TitleExtras.Kind.TRAILER.label } ?: videos.firstOrNull()
            if (first != null && trailer == null) { trailer = first.key; showButtons(keepFocus = true) }
            fillRow(TitlePlan.RowKind.TRAILERS, videos.size, TitleRows.WideAdapter(videos) { v -> openTrailer(v.key) })
        }
    }

    /** Titles like this one that the playlist has now: OK opens (and plays) them today. */
    private fun loadSimilar() {
        lifecycleScope.launch {
            val all = withContext(Dispatchers.IO) { runCatching { Session.all(api, item.type) }.getOrDefault(emptyList()) }
            if (all.isEmpty()) return@launch
            val watchedKeys = prefs.watchedKeys()
            val key = if (item.type == ContentType.MOVIE) "movie_" else "series_"
            val alike = withContext(Dispatchers.Default) {
                runCatching { Taste.moreLikeThis(this@MissingTitleActivity, item, all, emptySet(), { s -> WorkKeys.watched(watchedKeys, "$key${s.id}") }) }.getOrDefault(emptyList())
            }
            if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintTitle", "missing: ${all.size} titles, similar ${alike.size}")
            if (TitlePlan.RowKind.SIMILAR_IN_PLAYLIST !in TitlePlan.rows(facts(alike.size))) return@launch
            fillRow(TitlePlan.RowKind.SIMILAR_IN_PLAYLIST, alike.size, ItemAdapter(
                grid = true,
                onClick = { _, s -> startActivity(DetailsActivity.intent(this@MissingTitleActivity, s)) },
                onLongClick = null,
                layout = R.layout.item_g_poster,
            ).apply {
                favorites = prefs.favoriteIds(item.type)
                submit(alike)
            })
        }
    }

    // ---- The page glides: in the rows, the top folds to the trail and the name ----

    private var folded = false

    private fun fold(on: Boolean) {
        if (folded == on) return
        folded = on
        val page = findViewById<ViewGroup>(R.id.title_page)
        android.transition.TransitionManager.beginDelayedTransition(page, android.transition.AutoTransition().setDuration(GlintMotion.FOLD))
        for (id in listOf(R.id.title_scores, R.id.hero_chips, R.id.hero_story, R.id.title_buttons)) {
            val v = findViewById<View>(id)
            if (id == R.id.title_scores && imdb == null && tomatoes == null) continue
            v.visibility = if (on) View.GONE else View.VISIBLE
        }
        val name = findViewById<View>(R.id.hero_name)
        name.layoutParams = name.layoutParams.apply { height = dp(if (on) 40 else 64); width = dp(if (on) 160 else 520) }
        findViewById<TextView>(R.id.title_facts).apply { text = factsLine(); visibility = if (on && text.isNotEmpty()) View.VISIBLE else View.GONE }
    }

    /** "2022  ·  2 seasons  ·  6.8 IMDb" for the small top in the rows. */
    private fun factsLine(): String {
        val s = saved
        val mins = s?.minutes ?: 0
        return listOfNotNull(
            (s?.year?.takeIf { it > 0 }?.toString() ?: item.year?.take(4)),
            if (item.type == ContentType.SERIES) seasons.takeIf { it > 0 }?.let { if (it == 1) "1 season" else "$it seasons" }
            else if (mins >= 60) "${mins / 60} h ${mins % 60} min" else if (mins > 0) "$mins min" else null,
            imdb?.let { "$it IMDb" },
        ).joinToString("  ·  ")
    }

    private fun landRow(v: View?) {
        val column = findViewById<LinearLayout>(R.id.home_rows)
        var p: View? = v
        while (p != null && p.parent !== column) p = p.parent as? View
        val section = p ?: return
        val scroll = findViewById<android.widget.ScrollView>(R.id.home_scroll)
        scroll.postDelayed({ scroll.smoothScrollTo(0, section.top) }, 60)
    }

    private fun inRows(v: View?): Boolean {
        val scroll = findViewById<View>(R.id.home_scroll)
        var p: View? = v
        while (p != null) { if (p === scroll) return true; p = p.parent as? View }
        return false
    }

    private fun firstRow(): RecyclerView? = findViewById<LinearLayout>(R.id.home_rows).let { column ->
        (0 until column.childCount).map { column.getChildAt(it) }.filter { it.visibility == View.VISIBLE }
            .firstNotNullOfOrNull { (it as? ViewGroup)?.let { box -> (0 until box.childCount).map { i -> box.getChildAt(i) }.firstOrNull { c -> c is RecyclerView } as? RecyclerView } }
    }

    // ---- The muted preview: 3 s resting on Trailer, it plays without sound behind the words ----

    private var previewOn = false
    private val startPreview = Runnable {
        val key = trailer ?: return@Runnable
        if (folded || findViewById<View>(R.id.trailer_view).visibility == View.VISIBLE) return@Runnable
        if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return@Runnable
        val view = findViewById<TrailerView>(R.id.hero_trailer)
        previewOn = true
        view.alpha = 0f
        view.visibility = View.INVISIBLE
        view.play(key, muted = true, zoom = PREVIEW_ZOOM, listener = object : TrailerView.Listener {
            override fun onPlaying() {
                view.postDelayed({
                    if (!previewOn) return@postDelayed
                    view.visibility = View.VISIBLE
                    view.animate().alpha(1f).setDuration(GlintMotion.TITLE_PREVIEW_IN).start()
                    findViewById<View>(R.id.title_preview_hint).visibility = View.VISIBLE
                }, PREVIEW_FADE_IN_MS)
            }
            override fun onEnded() { view.post { stopPreview() } }
            override fun onFailed(reason: String) { view.post { stopPreview() } }
        })
    }

    private fun onTrailerButton(v: View?) = (v as? TextView)?.text == "Trailer"

    private fun schedulePreview() {
        val root = findViewById<View>(R.id.home_root)
        root.removeCallbacks(startPreview)
        if (!folded && trailer != null && onTrailerButton(currentFocus)) root.postDelayed(startPreview, PREVIEW_AFTER_MS)
    }

    private fun stopPreview(): Boolean {
        findViewById<View>(R.id.home_root).removeCallbacks(startPreview)
        if (!previewOn) return false
        previewOn = false
        findViewById<TrailerView>(R.id.hero_trailer).apply { animate().cancel(); stop(); visibility = View.GONE; alpha = 1f }
        findViewById<View>(R.id.title_preview_hint).visibility = View.GONE
        return true
    }

    // ---- The trailer view inside the page (tp-trailer.png), as on the title page ----

    private var pageVideos: List<TitleRows.Wide> = emptyList()
    private var playingAt = -1
    private var trailerPaused = false
    private var beforeTrailer: View? = null
    private var trailerAdapter: TitleRows.WideAdapter? = null

    private fun openTrailer(key: String? = null) {
        val id = key ?: trailer ?: return
        val single = TitleRows.Wide("Trailer", "Trailer", TitleRows.youtubePicture(id), id)
        val shown = if (pageVideos.any { it.key == id }) pageVideos else listOf(single) + pageVideos
        pageVideos = shown
        beforeTrailer = currentFocus
        findViewById<TextView>(R.id.trailer_trail).text = "‎${item.name}  ›  Trailers & extras‎"
        val row = findViewById<RecyclerView>(R.id.trailer_row)
        row.layoutManager = RowLayoutManager(this)
        trailerAdapter = TitleRows.WideAdapter(shown, mark = { i -> if (i == playingAt) "Playing" else if (i == playingAt + 1) "Next" else null }) { v ->
            playVideo(shown.indexOfFirst { it.key == v.key })
        }
        row.adapter = trailerAdapter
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
        playVideo(shown.indexOfFirst { it.key == id }.coerceAtLeast(0))
        findViewById<View>(R.id.trailer_frame).post { findViewById<View>(R.id.trailer_frame).requestFocus() }
    }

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

    /** The page as a small, soft picture behind the video (Android 8 and later). */
    private fun blurredPage(done: (android.graphics.Bitmap) -> Unit) {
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

    private fun clockOf(seconds: Float): String { val t = seconds.toInt().coerceAtLeast(0); return "%d:%02d".format(t / 60, t % 60) }

    private fun closeTrailer(): Boolean {
        val view = findViewById<View>(R.id.trailer_view) ?: return false
        if (view.visibility != View.VISIBLE) return false
        trailerView.stop()
        view.visibility = View.GONE
        findViewById<View>(R.id.title_page).alpha = 1f
        playingAt = -1
        (beforeTrailer?.takeIf { it.isAttachedToWindow } ?: firstButton())?.requestFocus()
        return true
    }

    // ---- Keys ----

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val ok = event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER
        if (event.action == KeyEvent.ACTION_DOWN && previewOn && event.keyCode != KeyEvent.KEYCODE_BACK && !(ok && onTrailerButton(currentFocus))) stopPreview()
        if (event.action == KeyEvent.ACTION_DOWN) when (event.keyCode) {
            KeyEvent.KEYCODE_BACK -> {
                if (closeTrailer() || stopPreview()) return true
                if (inRows(currentFocus)) {
                    fold(false)
                    findViewById<android.widget.ScrollView>(R.id.home_scroll).scrollTo(0, 0)
                    firstButton()?.let { b -> b.post { b.requestFocus() } }
                    return true
                }
            }
            KeyEvent.KEYCODE_DPAD_UP -> firstRow()?.takeIf { row -> currentFocus?.let { f -> f.parent === row } == true }?.let {
                fold(false)
                firstButton()?.let { b -> b.post { b.requestFocus() } }
                return true
            }
            KeyEvent.KEYCODE_INFO, KeyEvent.KEYCODE_MENU -> { QuickMenu.of(this)?.toggle(); return true }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> if (previewOn && onTrailerButton(currentFocus)) {
                // OK during the preview: the trailer with its sound, in the trailer view.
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

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
