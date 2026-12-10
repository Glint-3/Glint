package com.osama.xtreamtv

import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import coil.load
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class HomeActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: android.content.Context) = super.attachBaseContext(Look.wrap(newBase))

    private lateinit var api: XtreamApi
    private var glide: FocusGlide? = null
    private var homeShown = false
    private val afterHomeShown = ArrayList<() -> Unit>()

    /**
     * The "Library ready" note, once Home is on screen and settled: after the start screen's hand-off when
     * there is one, else once Home is drawn (a Home opened from its saved rows has no hand-off); at most
     * 8 s later in any case. Only while Home is in front (not over the player).
     */
    private fun showLibraryNoteWhenSettled(films: Int, since: Long) {
        if (isFinishing) return
        val waited = android.os.SystemClock.uptimeMillis() - since
        val settled = homeShown || (cover == null && waited > GlintMotion.NOTE_SETTLE_MIN) || waited > GlintMotion.NOTE_WAIT_MAX
        if (!settled) { window.decorView.postDelayed({ showLibraryNoteWhenSettled(films, since) }, GlintMotion.NOTE_LOOK_EVERY); return }
        window.decorView.postDelayed({
            if (!isFinishing && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) LibraryNote.show(this, films)
        }, GlintMotion.NOTE_AFTER)
    }

    /** [run] now if Home is on screen, else as soon as it is (after the start screen has handed over). */
    private fun whenHomeShown(run: () -> Unit) {
        if (homeShown) window.decorView.post { run() } else afterHomeShown += run
    }
    private lateinit var prefs: Prefs
    private lateinit var accountView: TextView
    private lateinit var expiryWarning: TextView
    private lateinit var clock: TextView
    /** One download per full list, shared by the tile counts and "Recently added". */
    private val allLists = HashMap<ContentType, Deferred<List<StreamItem>>>()
    private val clockTicker = object : Runnable {
        override fun run() {
            clock.text = GlintTopBar.clockText(this@HomeActivity)
            // Next tick right after the minute changes.
            clock.postDelayed(this, 60_000L - System.currentTimeMillis() % 60_000L + 50)
        }
    }
    private lateinit var continueAdapter: ItemAdapter
    private lateinit var channelsAdapter: ItemAdapter
    private lateinit var favoritesAdapter: ItemAdapter
    private lateinit var recentAdapter: ItemAdapter
    private lateinit var recentSeriesAdapter: ItemAdapter
    private lateinit var topRatedAdapter: ItemAdapter
    private lateinit var topSeriesAdapter: ItemAdapter
    /** The Favorites row's title with its Movies / Series switch (1.1A, concept F). */
    private var favSwitch: LinearLayout? = null
    /** The Favourites row's Movies / Series tabs (inside [favSwitch], beside the row's title). */
    private var favTabs: LinearLayout? = null

    /** Home rows: key -> (title view id, row view id). */
    private val homeRows = mapOf(
        "new" to (R.id.row_new_title to R.id.row_new),
        "continue" to (R.id.row_continue_title to R.id.row_continue),
        "favorites" to (R.id.row_favorites_title to R.id.row_favorites),
        "top_movies" to (R.id.row_top_rated_title to R.id.row_top_rated),
        "top_series" to (R.id.row_top_series_title to R.id.row_top_series),
        "channels" to (R.id.row_channels_title to R.id.row_channels),
        "recent_movies" to (R.id.row_recent_title to R.id.row_recent),
        "recent_series" to (R.id.row_recent_series_title to R.id.row_recent_series),
        "picked" to (R.id.row_picked_title to R.id.row_picked),
        "fresh" to (R.id.row_fresh_title to R.id.row_fresh),
        "trending" to (R.id.row_trending_title to R.id.row_trending),
    )
    private lateinit var newAdapter: ItemAdapter
    /** V1: background follows the highlighted poster (null when off). */
    private var backdrop: FocusBackdrop? = null
    /** V3: rotating banner at the top. */
    private var featuredItems: List<Pair<String, StreamItem>> = emptyList()
    private var featuredIndex = 0
    private val rotateFeatured = object : Runnable {
        override fun run() {
            if (featuredItems.size > 1) showFeatured(featuredIndex + 1)
            findViewById<View?>(R.id.featured)?.postDelayed(this, 7_000)
        }
    }
    private var expiryShown = false
    /** Layout and colour this screen was built with; rebuilt when Settings changes them. */
    private var builtLook = ""

    /** When the screen opened (diagnostics: how long its content took to be ready). */
    private val openedAt = android.os.SystemClock.uptimeMillis()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        api = Session.api(this) ?: return goToLogin()
        StartSpeed.mark("home created")
        prefs = Prefs(this)
        Appearance.apply(this)
        builtLook = lookKey()
        builtVersion = Appearance.lookVersion
        // Glint: one Home (the five old layouts are gone).
        setContentView(R.layout.activity_home_glint)
        // The rows move only by Home's own smooth landing: the scroll view's own jump to a highlight
        // below the screen made the last row arrive at once (owner, 21 Nov).
        findViewById<FocusScrollView>(R.id.home_scroll).selfScroll = true
        GlintTopBar.quietWhenDeep(this)
        GlintTopBar.stayOnUp(this)
        setupTopBar()
        // Arriving from the library page with the library taken in: a short note, once Home is shown.
        intent.getIntExtra(GlintLibraryActivity.EXTRA_READY, -1).takeIf { it >= 0 }?.let { films ->
            intent.removeExtra(GlintLibraryActivity.EXTRA_READY)
            showLibraryNoteWhenSettled(films, android.os.SystemClock.uptimeMillis())
        }
        accountView = findViewById(R.id.account)
        expiryWarning = findViewById(R.id.expiry_warning)
        clock = findViewById(R.id.clock)
        ProviderNote.follow(this)
        findViewById<TextView>(R.id.version).text = "Version ${Glint.version}"

        val tiles = mapOf(
            R.id.tile_live to ContentType.LIVE,
            R.id.tile_movies to ContentType.MOVIE,
            R.id.tile_series to ContentType.SERIES,
        )
        for ((id, type) in tiles) {
            val tile = findViewById<View>(id)
            tile.setOnClickListener {
                backFromTab = true
                // Movies and Series open their rows page (3.0 step 3), Live TV its own page (26 Nov).
                PageFade.leave(this, R.id.tile_home) {
                    startActivity(if (type == ContentType.LIVE) LiveActivity.intent(this) else CatalogActivity.intent(this, type))
                    @Suppress("DEPRECATION")
                    overridePendingTransition(0, 0)
                }
            }
        }
        findViewById<View>(R.id.tile_search).apply {
            setOnClickListener { startActivity(Intent(this@HomeActivity, SearchActivity::class.java)) }
        }
        val openPlaylists = View.OnClickListener {
            Session.clear()
            startActivity(PlaylistsActivity.manageIntent(this))
            finish()
        }
        playlistsAction = openPlaylists
        setupDock()
        setupTabBar()
        findViewById<View>(R.id.logout).setOnClickListener(openPlaylists)
        findViewById<View>(R.id.settings_button).setOnClickListener { PinLock.guardSettings(this) { startActivity(Intent(this, SettingsActivity::class.java)) } }
        // The TV keeps the remote's Menu button for itself: this opens the quick drawer instead.
        findViewById<View?>(R.id.more_button)?.setOnClickListener { openDrawer() }
        findViewById<View?>(R.id.tile_more)?.setOnClickListener { openDrawer() }
        findViewById<View>(R.id.playlist_chip).setOnClickListener(openPlaylists)
        findViewById<View>(R.id.refresh_lists).setOnClickListener { refreshLists() }
        findViewById<View>(R.id.check_updates).setOnClickListener { Updates.checkNow(this, lifecycleScope) }
        hideBottomOfHome()
        pinPageEdges()
        setupFavoritesSwitch()
        addSuggestionRows()
        applyRowOrder()
        setupFocusMap()
        // Opening: the highlight waits for the first poster instead of resting on the Home tab for
        // a moment and jumping (TV, 2026-11-14). The bar takes it again once a poster has it, or
        // after 3 s (an empty playlist has no posters).
        findViewById<android.view.ViewGroup?>(R.id.top_bar)?.let { bar ->
            bar.descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
            bar.postDelayed({ bar.descendantFocusability = android.view.ViewGroup.FOCUS_AFTER_DESCENDANTS }, 3_000)
        }
        // Rebuilt in another layout: the restored highlight may sit on a view this layout hides.
        findViewById<View>(android.R.id.content).post {
            if (currentFocus?.isShown != true) landOnHero()
        }

        // Named: as a trailing lambda it became the new onBindExtra and asked "Remove…?" on every
        // draw of the row (2026-11-07).
        continueAdapter = row(R.id.row_continue, ContinueCard.LAYOUT, { _, item -> resume(item.id) },
            onLongClick = { _, item ->
                confirmRemoveProgress(this, prefs, item) {
                    // The other copies of the same title go with it: one of them would come up as the card otherwise.
                    continueBehind[item.id]?.forEach { prefs.removeProgress(it) }
                    askedByUser(); loadLocalRows()
                }
            },
            onBindExtra = { vh, item -> ContinueCard.bind(vh, item) })
        channelsAdapter =row(R.id.row_channels, R.layout.item_g_channel, { index, _ ->
            Session.zapList = channelsAdapter.items
            Session.zapTitle = "Favourites"
            startActivity(PlayerActivity.liveIntent(this, index))
        })
        favoritesAdapter = row(R.id.row_favorites, R.layout.item_g_poster, { _, item -> openTitle(item) },
            // Long-press on Home: remove from favorites, after asking (owner, 2026-11-07). In Movies,
            // Series and More like this a long-press adds or removes straight away.
            // Hold OK removes at once, as on every row (owner, 28 Nov): only this row and the marks change (it asked
            // first and then drew every row again: the posters flashed).
            onLongClick = ::toggleHomeFavorite,
            onBindExtra = { vh, item ->
                // 1.1E: a followed series with an episode due within two weeks says when.
                if (item.type == ContentType.SERIES) RatingsExtras.cardLine(RatingsExtras.saved(item.type, item.id))?.let { line ->
                    vh.subtitle.text = line
                    vh.subtitle.setTextColor(0xFF9FD8B8.toInt())
                    vh.subtitle.visibility = View.VISIBLE
                }
            })
        recentAdapter = row(R.id.row_recent, R.layout.item_g_poster, { _, item -> openTitle(item) }, onLongClick = ::toggleHomeFavorite)
        recentSeriesAdapter = row(R.id.row_recent_series, R.layout.item_g_poster, { _, item -> openTitle(item) }, onLongClick = ::toggleHomeFavorite)
        // New episodes of your series: the Series page's own card (owner, 23 Nov: "make the home row like
        // series"), and OK plays the new episode.
        newAdapter = row(R.id.row_new, R.layout.item_g_new_episode, { _, item ->
            val e = freshById[item.id] ?: return@row openTitle(item)
            resumeWatching(WatchEntry("ep_${e.episodeId}", ContentType.SERIES, e.episodeId, e.ext, e.name, e.label, e.image, seriesId = e.seriesId), api)
        }, onLongClick = ::toggleHomeFavorite, onBindExtra = ::bindNewEpisode)
        topRatedAdapter = row(R.id.row_top_rated, R.layout.item_g_poster, { _, item -> openTitleOrMore(item) }, onLongClick = ::toggleHomeFavorite)
        topSeriesAdapter = row(R.id.row_top_series, R.layout.item_g_poster, { _, item -> openTitleOrMore(item) }, onLongClick = ::toggleHomeFavorite)
        freshAdapter = row(R.id.row_fresh, R.layout.item_g_poster, { _, item ->
            if (item.id.startsWith("more:")) {
                startActivity(if (item.type == ContentType.LIVE) Intent(this, BrowseActivity::class.java).putExtra(BrowseActivity.EXTRA_TYPE, item.type.name).putExtra(BrowseActivity.EXTRA_NEWEST_FIRST, true) else CatalogActivity.intent(this, item.type))
            } else openTitle(item)
        }, onLongClick = ::toggleHomeFavorite)
        pickedAdapter = row(R.id.row_picked, R.layout.item_g_poster, { _, item -> openTitle(item) },
            onLongClick = { _, item -> askNotInterested(item) }, onFocus = ::showPickedWhy)
        trendingAdapter = row(R.id.row_trending, R.layout.item_g_top, { _, item ->
            if (Trending.isPlaceholder(item)) startActivity(MissingTitleActivity.fromTop10(this, item, trendingEntries[trendKey(item)])) else openTitle(item)
        }, onLongClick = ::toggleHomeFavorite, onFocus = ::showTrendLine, onBindExtra = { vh, item -> markTrending(vh, item) })
        window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { _, now -> clearSuggestionLines(now) }
        hero = HomeHero(
            this,
            onMain = ::heroMain,
            onDetails = { item -> if (Trending.isPlaceholder(item)) startActivity(MissingTitleActivity.fromTop10(this, item, trendingEntries[trendKey(item)])) else openTitle(item) },
            onFavourite = { item ->
                val added = prefs.toggleFavorite(item)
                window.decorView.post { askedByUser(); refreshStars(); loadFavoritesRow() }
                added
            },
            isFavourite = { item -> prefs.isFavorite(item) },
        )
        hero.broughtScores = { item ->
            if (!Trending.isPlaceholder(item) || !Ratings.showScores) null
            else trendingEntries[trendKey(item)]?.let { e -> RatingBadges.Scores(e.imdb, e.tomatoes).takeIf { !it.isEmpty } }
        }
        window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { old, now -> fitHero(now); highlightWas = old; tidySwitches(now) }
        idle = HomeIdle(
            this, findViewById(R.id.hero_trailer), findViewById(R.id.hero_art), findViewById(R.id.home_scroll), findViewById(R.id.hero_shade),
            heroItem = { hero.current },
            // The picture frame: best rated first, then what is new and what is in progress.
            ambientItems = { topRatedAdapter.items + topSeriesAdapter.items + recentAdapter.items + recentSeriesAdapter.items + continueAdapter.items },
            busy = { quickMenu.isOpen || onRowSwitch() },
            open = { item -> if (item.id.startsWith("movie_") || item.id.startsWith("ep_")) resume(item.id) else openTitle(item) },
        )
        // The first time for this playlist (nothing saved to draw from): "Getting Home ready", with
        // real steps, until Home is whole. Otherwise, opened from the start screen: the Glint word
        // stays over Home until its pictures are in.
        val firstTime = savedInstanceState == null && prefs.activeId?.let { HomeSnapshot.load(this, it) } == null
        if (firstTime) { intent.removeExtra(EXTRA_SPLASH); coverFirstTime() }
        // Android closed Home behind a page to free memory and builds it again on Back (the TV, 5 Dec):
        // that is a return, not a start. No Glint word over it (the start's mark comes back with the
        // saved start request), Home shows at once from its saved rows.
        else if (savedInstanceState != null) intent.removeExtra(EXTRA_SPLASH)
        else if (intent.getBooleanExtra(EXTRA_SPLASH, false)) { intent.removeExtra(EXTRA_SPLASH); coverWhileLoading() }
        // Instant start: every row as it was when Home was last left, at once (the lists load behind).
        applySnapshot()
        // Opened without a start screen (from the playlist chooser): nothing hands over to Home, so it counts
        // as shown once it has settled (update check, gliding highlight; fd31).
        if (cover == null) window.decorView.postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed
            if (glide == null) glide = FocusGlide(this)
            homeIsShown()
        }, SHOWN_WITHOUT_COVER_MS)
        // The saved scores arrive a moment later: the cards on screen take them in place.
        if (!Ratings.loaded) Ratings.onLoaded.add(scoresLoaded)
        if (BuildConfig.GLINT_TEST) drawCostForTests()
        if (BuildConfig.GLINT_TEST) MainSampler.register(this)
        if (BuildConfig.GLINT_TEST) Updates.testOffer?.let { (url, bytes, need) ->
            Updates.testOffer = null
            window.decorView.postDelayed({ Updates.offerForTests(this, lifecycleScope, url, bytes, need) }, 2500)
        }
        // Home's own quick menu (it reloads Home's rows after Refresh lists) answers INFO here.
        QuickMenu.register(this, quickMenu)
        // pp9: the menu's first drawing done unseen on a quiet moment (its first opening stuttered on the TV).
        window.decorView.postDelayed({ if (!isDestroyed) quickMenu.warm() }, 6_000L)
        // pp9: the web engine for trailer previews read in on a quiet thread (the first preview froze the page 1.5 s).
        window.decorView.postDelayed({ if (!isDestroyed && prefs.trailerPreviews && !Look.isLightDevice(this)) TrailerView.warm(this) }, 8_000L)
        // Which titles have a dubbed copy beside their original (it decides the logo's language):
        // the saved answer at once, then found again from the whole lists, well after the start.
        Versions.loadDubbed(this)
        lifecycleScope.launch {
            kotlinx.coroutines.delay(20_000)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { runCatching { Versions.learnDubbed(this@HomeActivity, api) } }
        }

        showAccount()
        loadCounts()
        loadRecentlyAdded()
        // Messages (an update, a crash report to share) wait until Home is on screen: never over
        // the start screen while the Glint word is being drawn (owner, 2026-11-17).
        whenHomeShown { Updates.checkQuietly(this, lifecycleScope); window.decorView.postDelayed({ if (!isFinishing) WhatsNew.maybeShow(this) }, 1200) }
        // Make sure the TV home screen's "Play next" row has everything in Continue watching.
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val playlist = prefs.activeId ?: "legacy"
            (prefs.continueWatching(ContentType.MOVIE) + prefs.continueWatching(ContentType.SERIES)).forEach { WatchNext.update(applicationContext, playlist, it) }
        }
        // Opened from the TV home screen's "Play next" row: continue that item right away.
        intent.getStringExtra(WatchNext.EXTRA_RESUME_KEY)?.let { key ->
            intent.removeExtra(WatchNext.EXTRA_RESUME_KEY)
            resume(key)
        }
    }

    /**
     * Long-press on a poster in Recently added, New episodes and Top rated: add or remove a favorite,
     * as in Movies and Series (16.1: these rows had no long-press, and Top rated showed no star).
     * Continue watching and the Favorites row keep their own long-press (remove, after asking).
     */
    /** A title's page, or for a See all card the full list: best rated first, or newest first. */
    /** A title's page: Home's rows go first, the picture and words stay (t16, TitleOpen). */
    private fun openTitle(item: StreamItem) {
        val shows = ::hero.isInitialized && hero.shows(item)
        if (::hero.isInitialized) hero.handOff(item)
        TitleOpen.from(this, findViewById(R.id.home_rows), DetailsActivity.intent(this, item, homeTrail()), wordsToo = shows)
    }

    private fun openTitleOrMore(item: StreamItem) {
        when (item.id) {
            // The Movies or Series page (its Top 10, and everything with Sort): not the old grid.
            "more:top" -> if (item.type == ContentType.LIVE) startActivity(Intent(this, BrowseActivity::class.java).putExtra(BrowseActivity.EXTRA_TYPE, item.type.name).putExtra(BrowseActivity.EXTRA_OPEN_TOP, true))
            // See all after the 40 best rated: the page's "All of ..." section, best rated first (owner, 29 Nov).
            else startActivity(CatalogActivity.allBestIntent(this, item.type))
            "more:fresh" -> startActivity(if (item.type == ContentType.LIVE) Intent(this, BrowseActivity::class.java).putExtra(BrowseActivity.EXTRA_TYPE, item.type.name).putExtra(BrowseActivity.EXTRA_NEWEST_FIRST, true) else CatalogActivity.intent(this, item.type))
            else -> openTitle(item)
        }
    }

    /** "Home  ›  Picked for you": the row the highlight is in, for the title page's trail. */
    private fun homeTrail(): String = trailFrom(currentFocus, findViewById(R.id.home_rows), "Home")

    private fun toggleHomeFavorite(@Suppress("UNUSED_PARAMETER") position: Int, item: StreamItem) {
        // Top 10 (owner, 28 Nov): a title not in the playlist can't be a favourite; a small message says so.
        if (Trending.isPlaceholder(item)) { showToast(this, "Not in your playlist", Toast.LENGTH_SHORT); return }
        if (!FavouriteHold.goOn(this, prefs, item)) return
        val before = prefs.favorites(item.type)
        val added = prefs.toggleFavorite(item)
        // Only the Favourites row and the marks change (every row was drawn again before: the posters flashed).
        // A card that leaves My list hands its highlight on first, so it never jumps up to the tabs.
        val place = MessagePill.place(currentFocus)
        if (!added && place.row?.id == R.id.row_favorites) MessagePill.leaveLast(place)
        // The poster stays where it is when the My list row comes or goes above it.
        fun follow() {
            askedByUser()
            val card = currentFocus
            val scroll = findViewById<android.widget.ScrollView>(R.id.home_scroll)
            fun top() = card?.takeIf { it.isAttachedToWindow }?.let { c -> IntArray(2).also { c.getLocationInWindow(it) }[1] }
            val was = top()
            refreshStars(); loadFavoritesRow()
            if (was != null) androidx.core.view.OneShotPreDrawListener.add(scroll) { top()?.let { if (it != was) scroll.scrollBy(0, it - was) } }
        }
        val gone = !added && place.row?.id == R.id.row_favorites
        FavouriteHold.tell(this, prefs, item.type, added, before, gone) { follow(); window.decorView.postDelayed({ MessagePill.returnTo(place) }, GlintMotion.PILL_OUT) }
        follow()
        if (gone) window.decorView.post { if (generateSequence(currentFocus) { it.parent as? View }.none { it.id == R.id.home_rows }) MessagePill.returnTo(place) }
    }

    /** The favorite star on every Home poster row, from the saved favorites. */
    private fun refreshStars() {
        if (!::topSeriesAdapter.isInitialized) return
        val movies = prefs.favoriteIds(ContentType.MOVIE)
        val series = prefs.favoriteIds(ContentType.SERIES)
        val both = movies + series
        for ((a, ids) in listOf(recentAdapter to movies, topRatedAdapter to movies, recentSeriesAdapter to series, newAdapter to series, topSeriesAdapter to series,
                trendingAdapter to both, freshAdapter to both, pickedAdapter to both)) {
            if (a.favorites == ids) continue
            a.favorites = ids
            a.notifyItemRangeChanged(0, a.itemCount, "fav")
        }
    }

    /** A tab's page was opened from the top bar: back on Home the highlight goes to the first row. */
    private var backFromTab = false

    override fun onResume() {
        super.onResume()
        // Back on Home from a page it opened: Home comes up out of the dark it left in (PageFade).
        TitleOpen.mark("Home resumes")
        backPressedHere = false
        PageFade.arrive(this, R.id.tile_home)
        TitleOpen.rowsBack(findViewById(R.id.home_rows))
        if (::hero.isInitialized) hero.resume()
        if (!firstFrameDrawn) window.decorView.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                window.decorView.viewTreeObserver.removeOnPreDrawListener(this)
                window.decorView.postOnAnimation { showLaterRows() }
                return true
            }
        })
        MiniPlayerBar.attach(this)
        // Diagnostics: the reminder dot on Settings, and once after a crash the message to share.
        // Worked out off the screen's thread: it reads the whole problem log (about 1 s at start on the TV).
        lifecycleScope.launch {
            val dot = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { Diag.dotColor() }.getOrNull() }
            if (isDestroyed) return@launch
            DiagUi.applyDot(findViewById(R.id.settings_button), dot, sideRow = prefs.homeStyle == Appearance.HOME_SIDE_MENU)
            DiagUi.applyDot(findViewById(R.id.tile_settings), dot)
        }
        whenHomeShown { if (!isFinishing) DiagUi.crashPrompt(this) }
        if (!::continueAdapter.isInitialized) return
        // Any look change made in Settings (owner, 27 Nov: back to Royal, Home kept the old colour) or a change of its own rows.
        if (lookKey() != builtLook || builtVersion != Appearance.lookVersion) {
            recreate()
            return
        }
        window.decorView.post { restoreHighlight() }
        // Back from a title page (t16, TV build 224): Home's returning work waits until its picture
        // of the page has faded off (it held the screen's worker about 0.3 s and the picture stood still).
        if (TitleOpen.takeReturning()) window.decorView.postDelayed({ if (!isFinishing && !isDestroyed && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) resumeWork() }, GlintMotion.TITLE_COVER_OUT + 120)
        else resumeWork()
    }

    /** Home's returning work: rows, suggestions, new lists and episodes, scores, the account. */
    private fun resumeWork() {
        clock.removeCallbacks(clockTicker)
        clockTicker.run()
        findViewById<View?>(R.id.featured)?.let { b ->
            b.removeCallbacks(rotateFeatured)
            if (featuredItems.size > 1) b.postDelayed(rotateFeatured, 7_000)
        }
        loadLocalRows()
        loadSuggestions()
        if (::idle.isInitialized) idle.start()
        watchInternet()
        // Back after a while (the TV slept, another app): saved lists older than three hours are
        // checked with the server behind the screen, and the rows take the newer ones when they differ.
        resumedNow = true
        Session.listWatchers.add(listsChanged)
        api.refreshOldLists()
        if (listsSeen != Session.listsVersion) takeNewLists() else loadNewEpisodes()
        refreshStars()
        prepareSections()
        // Scores found while away (a title's page, pre-fill) show on the cards already there.
        scoresRowByRow(listOf(newAdapter, recentAdapter, recentSeriesAdapter, topRatedAdapter, topSeriesAdapter).filter { it.itemCount > 0 })
        // Pre-fill: once 20 s after opening (if nothing is pressed), then each idle minute.
        lastKeyAt = android.os.SystemClock.uptimeMillis() - 40_000
        window.decorView.removeCallbacks(prefillCheck)
        window.decorView.postDelayed(prefillCheck, 20_000)
        lifecycleScope.launch {
            try {
                val info = api.userInfo()
                Session.userInfo = info
                prefs.activeId?.let { prefs.saveInfo(it, info) }
                // Opened at once on the saved check: say so if the account has changed since.
                accountProblem(info)?.let { showToast(this@HomeActivity, it, Toast.LENGTH_LONG) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Keep showing the last known info.
            }
            showAccount()
        }
    }

    private var builtVersion = 0

    private fun lookKey() = "${prefs.look}/${prefs.glintAccent}/${prefs.homeStyle}/${prefs.themeIndex}/${prefs.glassScene}/${prefs.glassStyle}/${prefs.focusStyle}/${prefs.movingBackground}/${prefs.paletteIndex}/${prefs.accentIndex}/${prefs.backgroundStyle}/${prefs.backdropFollows}/${prefs.featuredBanner}/${prefs.suggestRowsKind}/${prefs.trendingMixed}/${prefs.favoritesMixed}/${prefs.performance}/${prefs.solidBar}/${prefs.officialPosters}/${prefs.homeRowOrder.joinToString(",")}|${prefs.homeRowHidden.sorted().joinToString(",")}/${prefs.activeId?.let { prefs.avatar(it) + prefs.avatarColor(it) }}"

    /** Where the highlight was when Home was left: a row's title (row, "TYPE:id", place), or a button. */
    private var leftOn: Triple<Int, String?, Int>? = null

    private fun rememberHighlight() {
        val f = currentFocus ?: return
        var child: View = f
        var p = f.parent
        while (p is View && p !is RecyclerView) { child = p; p = p.parent }
        val row = p as? RecyclerView
        val adapter = row?.adapter as? ItemAdapter
        if (row != null && adapter != null && row.id != View.NO_ID) {
            val at = row.getChildAdapterPosition(child)
            val item = adapter.items.getOrNull(at)
            leftOn = Triple(row.id, item?.let { "${it.type.name}:${it.id}" }, at)
        } else if (f.id != View.NO_ID) {
            // A tab's page was opened from the top bar: back on Home the highlight goes to the first
            // poster of the first row, not onto "Movies" (owner, 2026-11-16).
            val first = if (backFromTab) shownRows().firstOrNull() else null
            backFromTab = false
            leftOn = if (first != null) Triple(first.id, null, 0) else Triple(f.id, null, -1)
        }
    }

    /**
     * Back on Home: the highlight returns to the title it was on (or the same place in that row).
     * The rows are refilled on return, and the highlight used to fall back to the first tile or the
     * row above (TV, 2026-11-07).
     */
    private fun restoreHighlight(tries: Int = 0) {
        val (viewId, key, place) = leftOn ?: return
        val view = findViewById<View?>(viewId) ?: return
        // The screen becomes visible just after it comes back: wait for it (up to about 2 s).
        if (!hasWindowFocus()) {
            if (tries < 20) window.decorView.postDelayed({ restoreHighlight(tries + 1) }, 100) else leftOn = null
            return
        }
        // Its row has gone (TV 4 Dec: a film from "New since your last visit", played, moved to Continue watching and
        // the highlight fell on the Movies tab): the same title in the row it is in now, else the top row's first card.
        if (!view.isShown) {
            if (tries < 8) { window.decorView.postDelayed({ restoreHighlight(tries + 1) }, 100); return }
            leftOn = null
            landElsewhere(key)
            return
        }
        val row = view as? RecyclerView
        if (row == null) { if (!view.hasFocus()) view.requestFocus(); leftOn = null; return }
        val adapter = row.adapter as? ItemAdapter ?: return
        if (adapter.itemCount == 0) { if (tries < 20) row.postDelayed({ restoreHighlight(tries + 1) }, 100) else { leftOn = null; landElsewhere(key) }; return }
        val own = adapter.items.indexOfFirst { "${it.type.name}:${it.id}" == key }
        if (own < 0 && key != null && landElsewhere(key, only = true)) { leftOn = null; return }
        val at = own.takeIf { it >= 0 } ?: place.coerceIn(0, adapter.itemCount - 1)
        val card = row.layoutManager?.findViewByPosition(at)
        if (card != null) {
            if (!card.hasFocus()) card.requestFocus()
            leftOn = null
        } else if (tries < 20) {
            row.scrollToPosition(at)
            row.postDelayed({ restoreHighlight(tries + 1) }, 100)
        } else {
            leftOn = null
        }
    }

    override fun onPause() {
        rememberHighlight()
        // Coming back, the highlight returns to where it was; rows refilling must not move it.
        remoteUsed = true
        resumedNow = false
        Session.listWatchers.remove(listsChanged)
        super.onPause()
        prefillJob?.cancel()
        window.decorView.removeCallbacks(prefillCheck)
        MiniPlayerBar.detach(this)
        findViewById<View?>(R.id.featured)?.removeCallbacks(rotateFeatured)
        if (::clock.isInitialized) clock.removeCallbacks(clockTicker)
        if (::hero.isInitialized) hero.stop()
        if (::idle.isInitialized) idle.stop()
        ProviderNote.onBack.remove(backAgain)
    }

    /**
     * Off screen: this screen lets go of the big lists (its rows keep the few titles they show), so
     * they can leave memory while the fill works under the screensaver. They are read again on return.
     */
    override fun onStart() {
        super.onStart()
        // Back from another app or the TV's home (the app stayed open behind): the Glint word, then
        // the same hand-off as a start.
        if (XtreamApp.backFromAway) {
            XtreamApp.backFromAway = false
            if (cover == null && !coverLeaving) coverOnReturn()
        }
    }

    /** Home is on screen: what waited for it runs. */
    private fun homeIsShown() {
        if (homeShown || isFinishing) return
        homeShown = true
        homeShownAt = android.os.SystemClock.uptimeMillis()
        val waiting = afterHomeShown.toList()
        afterHomeShown.clear()
        waiting.forEach { it() }
        checkEmpty()
    }

    private fun coverOnReturn() {
        val root = findViewById<android.view.ViewGroup>(android.R.id.content)
        val view = layoutInflater.inflate(R.layout.activity_splash, root, false)
        view.setBackgroundColor(0xFF07080B.toInt())
        view.isClickable = true
        root.addView(view)
        cover = view
        view.postDelayed({
            if (cover !== view) return@postDelayed
            cover = null
            coverLeaving = true
            handingOff = true
            view.isClickable = false
            GlintIdle.touch()
            whenCalm { handOff(view) }
        }, RETURN_WORD_MS)
    }

    override fun onStop() {
        super.onStop()
        releaseHeldRows()
        saveSnapshot()
        allLists.clear()
    }

    // ---- Instant start (Package 4, item 1, approved 2026-11-13) ----

    /** The rows that wait for the big lists, by Home row key. */
    private fun snapshotRows(): List<Triple<String, Int, Int>> = listOf(
        Triple("new", R.id.row_new, R.id.row_new_title),
        Triple("fresh", R.id.row_fresh, R.id.row_fresh_title),
        Triple("picked", R.id.row_picked, R.id.row_picked_title),
        Triple("trending", R.id.row_trending, R.id.row_trending_title),
        Triple("top_movies", R.id.row_top_rated, R.id.row_top_rated_title),
        Triple("top_series", R.id.row_top_series, R.id.row_top_series_title),
        Triple("recent_movies", R.id.row_recent, R.id.row_recent_title),
        Triple("recent_series", R.id.row_recent_series, R.id.row_recent_series_title),
    )

    private fun adapterFor(key: String): ItemAdapter? = when (key) {
        "new" -> newAdapter
        "picked" -> pickedAdapter
        "fresh" -> freshAdapter
        "trending" -> trendingAdapter
        "top_movies" -> topRatedAdapter
        "top_series" -> topSeriesAdapter
        "recent_movies" -> recentAdapter
        "recent_series" -> recentSeriesAdapter
        else -> null
    }

    private val saveSoon = Runnable { if (!isFinishing) saveSnapshot() }

    private fun saveSnapshot() {
        if (!::trendingAdapter.isInitialized) return
        val pl = prefs.activeId ?: return
        // Each card keeps the picture it shows now, so the next start draws it before the scores are read.
        val rows = snapshotRows().associate { (key, _, _) -> key to (adapterFor(key)?.items.orEmpty().map { it.copy(image = Ratings.shownPoster(it) ?: it.image) }) }.filterValues { it.isNotEmpty() }
        if (rows.isEmpty()) return
        val counts = listOf("tile_live_count" to R.id.tile_live_count, "tile_movies_count" to R.id.tile_movies_count, "tile_series_count" to R.id.tile_series_count)
            .mapNotNull { (name, id) -> findViewById<TextView?>(id)?.text?.toString()?.takeIf { it.isNotBlank() && it != "Loading…" }?.let { name to it } }.toMap()
        val because = HashMap<String, String>()
        for ((k, v) in pickedBecause) if (v != null) because[k] = v
        for ((id, e) in trendingEntries) because["trend:$id"] = "${e.trend.type.name}:${e.trend.id}"
        val snap = HomeSnapshot.Snapshot(rows, counts, because, pickedName?.text?.toString())
        val app = applicationContext
        Thread({ HomeSnapshot.save(app, pl, snap) }, "home-snapshot").start()
    }

    private fun applySnapshot() {
        val pl = prefs.activeId ?: return
        val snap = HomeSnapshot.load(this, pl) ?: return
        for ((name, text) in snap.counts) {
            val id = resources.getIdentifier(name, "id", packageName)
            if (id != 0) findViewById<TextView?>(id)?.text = text
        }
        pickedBecause = snap.because.filterKeys { !it.startsWith("trend:") }
        snap.pickedName?.let { pickedName?.text = it }
        // Trending: each card's entry from the saved week list (scores, trailer, place) without asking anyone.
        val saved = Trending.saved(this).associateBy { "${it.trend.type.name}:${it.trend.id}" }
        trendingEntries = snap.because.filterKeys { it.startsWith("trend:") }.mapNotNull { (k, v) -> saved[v]?.let { k.removePrefix("trend:") to it } }.toMap()
        val movieFavs = prefs.favoriteIds(ContentType.MOVIE)
        val seriesFavs = prefs.favoriteIds(ContentType.SERIES)
        for ((key, rowId, titleId) in snapshotRows()) {
            val items = snap.rows[key] ?: continue
            val adapter = adapterFor(key) ?: continue
            if (adapter.items.isNotEmpty()) continue
            if (key == "new") adapter.newIds = items.map { it.id }.toSet()
            adapter.favorites = movieFavs + seriesFavs
            showRow(rowId, titleId, adapter, items)
        }
        Diag.log("start", "Home drawn from the saved rows (${snap.rows.values.sumOf { it.size }} cards)")
        StartSpeed.mark("home drawn from its saved rows")
    }

    /** When Home was shown: the hand-off (word glide and lift) runs for about 1.5 s after it. */
    private var homeShownAt = 0L

    private val scoresLoaded: () -> Unit = {
        Ratings.onLoaded.remove(scoresLoaded)
        // Every row is drawn again with its scores: never during the start screen's hand-off
        // (20 Nov: the answers now come in just as Home is shown, and the glide fell to 11 frames a second).
        whenHomeShown {
            val wait = (homeShownAt + HANDOFF_QUIET_MS - android.os.SystemClock.uptimeMillis()).coerceAtLeast(0)
            window.decorView.postDelayed({ scoresLoadedNow() }, wait)
        }
    }

    private val scoresLoadedNow: () -> Unit = {
        continueRegroup()
        scoresRowByRow(listOf(newAdapter, pickedAdapter, freshAdapter, favoritesAdapter, topRatedAdapter, topSeriesAdapter, recentAdapter, recentSeriesAdapter).filter { it.itemCount > 0 })
        Ratings.onLoaded.remove(scoresLoaded)
    }

    private var playlistsAction: View.OnClickListener? = null

    /** Dock layout's two extra tiles. */
    private fun setupDock() {
        val favorites = findViewById<View?>(R.id.tile_favorites) ?: return
        val settings = findViewById<View>(R.id.tile_settings)
        favorites.onFocusChangeListener = scaleOnFocus
        settings.onFocusChangeListener = scaleOnFocus
        favorites.setOnClickListener {
            // The first section with favorites (Browse keeps them per section).
            val type = listOf(ContentType.LIVE, ContentType.MOVIE, ContentType.SERIES).firstOrNull { prefs.favoriteIds(it).isNotEmpty() } ?: ContentType.LIVE
            startActivity(
                Intent(this, BrowseActivity::class.java)
                    .putExtra(BrowseActivity.EXTRA_TYPE, type.name)
                    .putExtra(BrowseActivity.EXTRA_OPEN_FAVORITES, true),
            )
        }
        settings.setOnClickListener { PinLock.guardSettings(this) { startActivity(Intent(this, SettingsActivity::class.java)) } }
    }

    /** Tabs: when the bar can't hold everything, the counts give way so every name stays whole. */
    private fun setupTabBar() {
        val bar = findViewById<android.view.ViewGroup?>(R.id.tab_bar) ?: return
        val counts = listOf(R.id.tile_live_count, R.id.tile_movies_count, R.id.tile_series_count)
        fun needs(tab: android.view.ViewGroup) = tab.paddingLeft + tab.paddingRight + (0 until tab.childCount).sumOf { i ->
            val text = tab.getChildAt(i) as? TextView
            if (text == null || text.visibility == View.GONE) 0 else {
                val margins = text.layoutParams as android.view.ViewGroup.MarginLayoutParams
                text.paint.measureText(text.text.toString()).toInt() + 1 + margins.leftMargin + margins.rightMargin
            }
        }
        // Measured from the text itself: a count can change before the bar has been laid out again.
        bar.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val needed = bar.paddingLeft + bar.paddingRight +
                (0 until bar.childCount).sumOf { needs(bar.getChildAt(it) as android.view.ViewGroup) }
            val room = (bar.parent as View).width
            if (room > 0 && needed > room) bar.post { counts.forEach { findViewById<View>(it).visibility = View.GONE } }
        }
    }

    /**
     * The bottom of Home (account line, Refresh lists, Check for updates, Playlists, version) repeated
     * the quick drawer, which ☰ More and INFO open. Hidden in every layout; the views stay, because the
     * drawer copies the account line from them. (In the Side menu, Playlists is a menu entry: it stays.)
     */
    private fun hideBottomOfHome() {
        val refresh = findViewById<View?>(R.id.refresh_lists)
        val row = refresh?.parent as? android.view.ViewGroup
        for (id in intArrayOf(R.id.account, R.id.version, R.id.refresh_lists, R.id.check_updates)) {
            findViewById<View?>(id)?.visibility = View.GONE
        }
        findViewById<View?>(R.id.logout)?.let { if (it.parent === row) it.visibility = View.GONE }
        // The row that held them takes no room either (unless something else still shows in it).
        if (row != null && row.id != android.R.id.content && (0 until row.childCount).none { row.getChildAt(it).visibility == View.VISIBLE }) {
            row.visibility = View.GONE
        }
    }

    /** The quick menu (QuickMenu): what only Home can do for it. */
    private val quickMenu by lazy {
        QuickMenu(this, object : QuickMenu.Host {
            override fun resume(entry: WatchEntry) = resumeWatching(entry, api, withList = true)
            override fun refreshLists() = this@HomeActivity.refreshLists()
            override fun openGuide() = this@HomeActivity.openGuide()
            override fun switchPlaylist() { playlistsAction?.onClick(findViewById(R.id.home_root)) }
            override fun openSearch() = startActivity(Intent(this@HomeActivity, SearchActivity::class.java))
        })
    }

    /** The phone remote's Menu button: opens or closes the quick menu, whatever the TV's Menu key does. */
    fun toggleDrawer() = quickMenu.toggle()

    private fun openDrawer() = quickMenu.open()
    private fun closeDrawer() = quickMenu.close()

    /** Menu key on Home opens the quick drawer; Back or Menu closes it. */
    private fun handleDrawerKey(event: android.view.KeyEvent): Boolean {
        val open = quickMenu.isOpen
        val key = event.keyCode
        // Open: the menu takes the keys it uses (Back and Right close it, Up and Down stay inside).
        if (open && key != android.view.KeyEvent.KEYCODE_INFO && key != android.view.KeyEvent.KEYCODE_MENU && quickMenu.onKey(event)) return true
        // (INFO opens the quick menu on every page: see QuickMenu.handleKey.)
        if (key == android.view.KeyEvent.KEYCODE_MENU && (open || prefs.homeMenuButton == 0)) {
            if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                if (open) closeDrawer() else openDrawer()
            }
            return true
        }
        if (!open) return false
        if (key == android.view.KeyEvent.KEYCODE_BACK) {
            if (event.action == android.view.KeyEvent.ACTION_UP) closeDrawer()
            return true
        }
        return key == android.view.KeyEvent.KEYCODE_DPAD_UP || key == android.view.KeyEvent.KEYCODE_DPAD_DOWN
    }

    /** The guide lists Session.zapList, so give it every channel. */
    private fun openGuide() {
        lifecycleScope.launch {
            try {
                val channels = allStreams(ContentType.LIVE).await()
                if (channels.isEmpty()) {
                    showToast(this@HomeActivity, "No channels to show", android.widget.Toast.LENGTH_SHORT)
                    return@launch
                }
                Session.zapList = channels
                Session.zapTitle = "All channels"
                startActivity(GuideActivity.intent(this@HomeActivity, 0, fromPlayer = false))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showToast(this@HomeActivity, "Couldn't load the channels", android.widget.Toast.LENGTH_SHORT)
            }
        }
    }

    private val bottomRow = intArrayOf(R.id.refresh_lists, R.id.check_updates, R.id.logout)
    private val topBar = intArrayOf(R.id.playlist_chip, R.id.more_button, R.id.settings_button)

    /**
     * Scrolling Home layouts: the bottom buttons bring the whole page end into view (account and
     * version below them), the top bar the very top; one more Down / Up there does nothing.
     */
    private fun pinPageEdges() {
        val scroll = (findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as? android.widget.ScrollView) ?: return
        for (id in bottomRow) findViewById<View?>(id)?.setOnFocusChangeListener { _, has -> if (has) scroll.post { scroll.smoothScrollTo(0, scroll.getChildAt(0).height) } }
        for (id in topBar) findViewById<View?>(id)?.setOnFocusChangeListener { _, has -> if (has) scroll.post { scroll.smoothScrollTo(0, 0) } }
    }

    /** Pre-fill (1.1E): after a minute without a key press on Home, the rows' scores are asked for. */
    private var lastKeyAt = 0L
    private var prefillJob: kotlinx.coroutines.Job? = null
    private var topRatedAt = -1L
    private val prefillCheck = object : Runnable {
        override fun run() {
            val idle = android.os.SystemClock.uptimeMillis() - lastKeyAt >= 60_000
            if (idle && prefillJob?.isActive != true && Ratings.isOn) {
                val items = buildList {
                    for (a in listOf(continueAdapter, favoritesAdapter, newAdapter, recentAdapter, recentSeriesAdapter)) addAll(a.items)
                    addAll(prefs.favorites(ContentType.MOVIE))
                    addAll(prefs.favorites(ContentType.SERIES))
                }
                // The whole-playlist fill does the asking now; Home only names its rows (filled early)
                // and redraws Top rated when scores have changed.
                RatingsFill.homeRows(items)
                if (Ratings.version != topRatedAt) {
                    topRatedAt = Ratings.version
                    prefillJob = lifecycleScope.launch { loadTopRated() }
                }
            }
            window.decorView.postDelayed(this, 60_000)
        }
    }

    /** The remote has moved the highlight on this visit (rows arriving later no longer move it). */
    private var remoteUsed = false

    // ---- Back online (the note itself is [ProviderNote], beside the clock) ----

    private var backSeen = ProviderNote.backCount
    private val backAgain: () -> Unit = { catchUp() }

    private fun watchInternet() {
        ProviderNote.onBack.remove(backAgain)
        ProviderNote.onBack.add(backAgain)
        catchUp()
    }

    /** The provider or the internet is back (now, or while another page was in front): what couldn't load is fetched again. */
    private fun catchUp() {
        if (ProviderNote.backCount == backSeen) return
        backSeen = ProviderNote.backCount
        api.refreshOldLists()
        loadSuggestions()
        for (a in listOf(newAdapter, recentAdapter, recentSeriesAdapter, topRatedAdapter, topSeriesAdapter, pickedAdapter, freshAdapter, favoritesAdapter, trendingAdapter, continueAdapter)) a.notifyItemRangeChanged(0, a.itemCount, "scores")
        hero.current?.let { heroFollow(heroRow, it, now = true) }
    }

    // ---- Start screen cover (owner 2026-11-14: Home appears with its pictures already in) ----

    private var cover: View? = null
    private var firstPostersIn = false
    private var builtAt = -1L
    private var lastRowChangeAt = 0L
    /** The last change of a row on the screen (rows below it do not hold Home back, owner 29 Nov). */
    private var lastScreenRowChangeAt = 0L
    private var coverLeaving = false
    private var postersAt = -1L
    private var heroAt = -1L
    private var heroLogoAt = -1L
    private var heroPictureAt = -1L
    private var heroFirstAt = -1L
    private var firstFrameAt = -1L
    private val coverShownAt = android.os.SystemClock.uptimeMillis()

    /** The start screen's finished Glint word over Home, at the same size and place. */
    private fun coverWhileLoading() {
        val root = findViewById<android.view.ViewGroup>(android.R.id.content)
        val view = layoutInflater.inflate(R.layout.activity_splash, root, false)
        view.setBackgroundColor(0xFF07080B.toInt())
        // The finished word, its sparkle's glow softly pulsing while the pictures arrive.
        view.findViewById<View>(R.id.splash_word).apply {
            setBackgroundResource(R.drawable.glint_splash_breathe)
            (background as? android.graphics.drawable.Animatable)?.start()
        }
        view.isClickable = true
        root.addView(view)
        cover = view
        // No spare cards are built behind the start screen (0.4 s of a start went to them): they
        // wait until Home is shown (see handOff).
        ItemAdapter.quietUntil = Long.MAX_VALUE
        // Home stays drawn under the cover. Tried 5 Dec on the TV (not drawn until the hand-off): no faster
        // (3.25-3.75 s against 2.9-4.1 s), and the word's glide stalled up to 0.5 s while Home was drawn the first time.
        view.postDelayed(::checkLoaded, 300)
    }

    // ---- Getting Home ready (approved 2026-11-13): the first time for a playlist ----

    /** The first time: true until every list is in (the start screen then waits for Home as usual). */
    private var firstTimeLists = false
    private var listsDoneAt = -1L

    private fun coverFirstTime() {
        firstTimeLists = true
        val root = findViewById<android.view.ViewGroup>(android.R.id.content)
        val d = resources.displayMetrics.density
        val view = android.widget.FrameLayout(this).apply {
            setBackgroundColor(0xFF07080B.toInt())
            isClickable = true
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = android.view.Gravity.CENTER_HORIZONTAL }
        col.addView(View(this).apply {
            id = R.id.splash_word
            setBackgroundResource(R.drawable.glint_splash_breathe)
            (background as? android.graphics.drawable.Animatable)?.start()
        }, LinearLayout.LayoutParams((182 * d).toInt(), (86 * d).toInt()))
        col.addView(TextView(this).apply {
            androidx.core.widget.TextViewCompat.setTextAppearance(this, R.style.GText_Title)
            text = "Getting Home ready"
            setTextColor(0xFFF2F4F8.toInt())
            gravity = android.view.Gravity.CENTER
            setPadding(0, (22 * d).toInt(), 0, (22 * d).toInt())
        }, LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
        val steps = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun step(tag: String, label: String) = steps.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (8 * d).toInt(), 0, (8 * d).toInt())
            addView(LinearLayout(context).apply {
            this.tag = tag
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(android.widget.ImageView(context).apply { this.tag = "icon" }, LinearLayout.LayoutParams((20 * d).toInt(), (20 * d).toInt()).apply { rightMargin = (14 * d).toInt() })
            addView(TextView(context).apply {
                androidx.core.widget.TextViewCompat.setTextAppearance(this, R.style.GText_Body)
                text = label
                setTextColor(0xFFF2F4F8.toInt())
            }, LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(context).apply {
                this.tag = "count"
                androidx.core.widget.TextViewCompat.setTextAppearance(this, R.style.GText_Body)
                setTextColor(0xFF9AA3B5.toInt())
            })
            })
            // The progress line (DESIGN.md: Royal for progress), on a faint track under the name.
            addView(View(context).apply {
                this.tag = "line_$tag"
                background = ProgressLineDrawable(d, themeColor(R.attr.appAccent))
            }, LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, (3 * d).toInt()).apply { topMargin = (8 * d).toInt(); leftMargin = (34 * d).toInt() })
        }, LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
        step("LIVE", "Channels")
        step("MOVIE", "Movies")
        step("SERIES", "Series")
        step("HOME", "Pictures and scores for Home")
        col.addView(steps, LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
        col.addView(TextView(this).apply {
            androidx.core.widget.TextViewCompat.setTextAppearance(this, R.style.GText_Label)
            text = "Only this first time. After this, Home opens at once."
            setTextColor(0xFF5F6779.toInt())
            gravity = android.view.Gravity.CENTER
            setPadding(0, (26 * d).toInt(), 0, 0)
        }, LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
        view.addView(col, android.widget.FrameLayout.LayoutParams((520 * d).toInt(), android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.CENTER))
        root.addView(view, android.view.ViewGroup.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT))
        cover = view

        fun line(tag: String) = view.findViewWithTag<View>("line_$tag")?.background as? ProgressLineDrawable
        fun mark(tag: String, state: String, count: String? = null) {
            // The last step can't measure itself: its line is the sliding piece, an animated vector
            // (smooth while Home is being built); done, it is a full line like the others.
            if (tag == "HOME") view.findViewWithTag<View>("line_HOME")?.let { v ->
                if (state == "working" && v.background !is android.graphics.drawable.Animatable) {
                    v.setBackgroundResource(R.drawable.g_progress_slide)
                    v.backgroundTintList = android.content.res.ColorStateList.valueOf(themeColor(R.attr.appAccent))
                    (v.background as? android.graphics.drawable.Animatable)?.start()
                } else if (state == "done" && v.background !is ProgressLineDrawable) v.background = ProgressLineDrawable(d, themeColor(R.attr.appAccent)).apply { share = 1f }
            }
            line(tag)?.let { l -> when (state) { "waiting" -> l.share = 0f; "working" -> if (l.share == 0f) l.share = -1f; "done" -> l.share = 1f } }
            val line = view.findViewWithTag<View>(tag) ?: return
            val icon = line.findViewWithTag<android.widget.ImageView>("icon")
            val text = line.findViewWithTag<TextView>("count")
            when (state) {
                "waiting" -> { icon.setImageDrawable(SkeletonDot(d)); text.text = "" }
                "working" -> { icon.setImageDrawable(SkeletonDot(d, moving = true)); text.text = count ?: "Loading…" }
                "done" -> { icon.setImageResource(R.drawable.ic_g_check); icon.setColorFilter(0xFF7CC46A.toInt()); text.text = count ?: "Ready" }
            }
        }
        for (t in listOf("LIVE", "MOVIE", "SERIES", "HOME")) mark(t, "waiting")
        firstTimeMark = ::mark
        firstTime = true
        // Live progress for each list: how much has downloaded, then how many titles are read.
        val typeOf = mapOf("get_live_streams" to ContentType.LIVE, "get_vod_streams" to ContentType.MOVIE, "get_series" to ContentType.SERIES)
        val nowWorking = HashSet<ContentType>()
        val progress: (String, String, Long, Float) -> Unit = { action, phase, amount, share ->
            typeOf[action]?.let { type ->
                view.post {
                    if (cover !== view || type !in nowWorking) return@post
                    // Downloading fills the first half of the line, reading the second.
                    line(type.name)?.share = if (share < 0) -1f else if (phase == "download") share * 0.5f else 0.5f + share * 0.5f
                    val text = if (phase == "download") "${"%.1f".format(java.util.Locale.US, amount / 1_048_576.0)} MB"
                    else countLabel(type, amount.toInt())
                    mark(type.name, "working", text)
                }
            }
        }
        XtreamApi.listProgress = progress
        lifecycleScope.launch {
            // The progress line is let go however this ends (the cover gone early, the page closed).
            try {
                for (type in listOf(ContentType.LIVE, ContentType.MOVIE, ContentType.SERIES)) {
                    // Each step stays long enough to be read, even when its list was already on the TV.
                    val began = android.os.SystemClock.uptimeMillis()
                    nowWorking.add(type)
                    mark(type.name, "working")
                    val n = runCatching { allStreams(type).await().size }.getOrNull()
                    kotlinx.coroutines.delay((STEP_MIN_MS - (android.os.SystemClock.uptimeMillis() - began)).coerceAtLeast(0))
                    nowWorking.remove(type)
                    if (cover !== view) return@launch
                    if (n == null) mark(type.name, "done", "Not reachable now") else mark(type.name, "done", countLabel(type, n))
                }
            } finally {
                // Only this page's line: a newer Home may have set its own meanwhile.
                if (XtreamApi.listProgress === progress) XtreamApi.listProgress = null
            }
            listsDoneAt = android.os.SystemClock.uptimeMillis() - coverShownAt
            firstTimeLists = false
            mark("HOME", "working")
        }
        view.postDelayed(::checkLoaded, 300)
    }

    // ---- Nothing to show (2 Dec: a first start with the provider away left Home empty, with no word) ----

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private var emptyNote: View? = null
    private var emptyAgain: View? = null

    /** Home is shown: with no row at all, it says why and offers Try again; gone by itself when a row comes. */
    private fun checkEmpty() {
        if (isFinishing || isDestroyed) return
        val rows = shownRows().isNotEmpty()
        if (rows) { emptyNote?.let { (it.parent as? android.view.ViewGroup)?.removeView(it); emptyNote = null; firstHero() }; return }
        if (emptyNote == null && loadsInFlight == 0 && cover == null) showEmpty()
        window.decorView.postDelayed(::checkEmpty, 1_000)
    }

    private fun showEmpty() {
        hero.loading(false)
        val have = ContentType.values().all { Session.streamCache.containsKey("${it.name}:__all__") }
        val again = Glint.pill(this, "Try again", R.drawable.ic_g_refresh, main = true).apply {
            setOnClickListener {
                // A fresh start of Home, with its steps on screen again.
                prefs.activeId?.let { id -> HomeSnapshot.forget(this@HomeActivity, id) }
                startActivity(android.content.Intent(this@HomeActivity, HomeActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION))
                finish()
            }
        }
        val other = Glint.pill(this, "Choose another playlist", R.drawable.ic_g_user).apply { setOnClickListener { startActivity(PlaylistsActivity.manageIntent(this@HomeActivity)) } }
        val check = Glint.pill(this, "Connection check").apply { setOnClickListener { startActivity(SettingsActivity.openAt(this@HomeActivity, "help", "connection")) } }
        val why = Problem.state(this, java.io.IOException())
        val box = if (have) GlintState.box(this, R.drawable.ic_g_movies, "This playlist is empty", "Your provider sends no channels, movies or series.", listOf(again, other))
            else GlintState.box(this, R.drawable.ic_g_wifi_off, why.first, why.second, listOf(again, check, other))
        findViewById<android.widget.FrameLayout>(R.id.home_root).addView(box, android.widget.FrameLayout.LayoutParams(android.widget.FrameLayout.LayoutParams.WRAP_CONTENT, android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
            android.view.Gravity.CENTER))
        emptyNote = box
        emptyAgain = again
        Diag.log("start", "Home empty: ${if (have) "an empty playlist" else "lists not loaded"}")
        // The highlight lands on Try again unless it is on the top bar (nobody's place is taken).
        val f = currentFocus
        if (f == null || generateSequence(f) { it.parent as? View }.any { it.id == R.id.home_rows || it.id == R.id.home_scroll || it.id == R.id.hero }) again.post { again.requestFocus() }
    }

    private var firstTimeMark: ((String, String, String?) -> Unit)? = null

    /** Row loaders still working (New episodes, Recently added, Top rated, the suggestion rows). */
    private var loadsInFlight = 0
    /** The first time for this playlist: Home shows only once every row loader has finished. */
    private var firstTime = false

    private fun trackLaunch(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit): kotlinx.coroutines.Job {
        loadsInFlight++
        return lifecycleScope.launch(block = block).also { job ->
            job.invokeOnCompletion { window.decorView.post { loadsInFlight = (loadsInFlight - 1).coerceAtLeast(0) } }
        }
    }

    /** Home's picture and the posters on screen are in (or it has waited long enough). */
    private fun checkLoaded() {
        val view = cover ?: return
        val waited = android.os.SystemClock.uptimeMillis() - coverShownAt
        fun loaded(image: android.widget.ImageView?): Boolean {
            val d = image?.drawable ?: return false
            return d !is android.graphics.drawable.ColorDrawable
        }
        fun postersIn(rows: List<RecyclerView>): Boolean {
            // The cards laid out in these rows (all rows are laid out, also those further down):
            // nearly all in is enough, so one slow or broken picture doesn't hold Home back.
            val cards = rows.flatMap { row -> (0 until row.childCount).map { row.getChildAt(it) }.filter { it.right > 0 && it.left < row.width } }
            return cards.isNotEmpty() && cards.count { card -> loaded(card.findViewById(R.id.image)) } >= cards.size * 0.9
        }
        val rows = shownRows()
        if (!firstPostersIn && postersIn(rows.take(2))) { firstPostersIn = true; postersAt = waited }
        // Owner, 29 Nov (approved): Home is shown when what is on the screen is ready. The rows below the screen
        // keep their place (title and loading shapes) and finish right after the hand-off (on the TV they held
        // the start screen 2.5 s longer, built one after another while the library's scores were read).
        val allBuilt = firstPostersIn
        if (firstPostersIn && laterRows.isEmpty() && builtAt < 0) builtAt = waited
        val onScreen = rows.filter { it.getLocalVisibleRect(android.graphics.Rect()) }
        val allIn = allBuilt && postersIn(onScreen.ifEmpty { rows.take(2) })
        val still = android.os.SystemClock.uptimeMillis() - lastScreenRowChangeAt > STILL_MS
        val postersIn = allIn && still
        val heroIn = hero.current != null && (hero.settled || waited > 3_500)
        if (hero.current != null && hero.settled && heroAt < 0) heroAt = waited
        if (hero.logoIn && heroLogoAt < 0) heroLogoAt = waited
        if (hero.pictureIn && heroPictureAt < 0) heroPictureAt = waited
        if (hero.current != null && heroFirstAt < 0) heroFirstAt = waited
        // No internet: the pictures can't come, so Home shows at once with what is saved (and says so).
        val offline = !Net.online(this)
        // The first time: the lists, then every row loader finished (rows arriving one after another
        // made Home jump after this screen had gone), and Pictures and scores shown a moment too.
        val homeStepShort = listsDoneAt >= 0 && waited - listsDoneAt < STEP_MIN_MS
        val loadersWait = loadsInFlight > 0 && (listsDoneAt < 0 || waited - listsDoneAt < LOADERS_MAX_MS)
        if (firstTime && (firstTimeLists || loadersWait || homeStepShort) && !offline && waited < FIRST_TIME_MAX_MS) {
            view.postDelayed(::checkLoaded, 200)
            return
        }
        val limit = if (listsDoneAt >= 0) listsDoneAt + MAX_COVER_MS else MAX_COVER_MS
        // The first time, rows may still change behind (scores being found): once the loaders are done
        // (or 12 s after the lists), the posters on screen and the hero are enough.
        val firstReady = firstTime && !firstTimeLists && allIn && heroIn
        if ((postersIn && heroIn) || firstReady || waited > limit || offline) {
            firstTimeMark?.invoke("HOME", "done", null)
            cover = null
            val why = when { offline -> "no internet"; postersIn && heroIn -> "all in"; else -> "time limit (rows ${if (allBuilt) "built" else "not built"}, posters ${if (allIn) "in" else "not in"}, ${if (still) "still" else "changing"}, hero ${if (heroIn) "in" else "not in"})" }
            MainSampler.startDone = true
            Diag.log("start", "Home shown after ${waited} ms: $why (posters at $postersAt, hero at $heroAt, first frame at $firstFrameAt)")
            // Home is whole: the Movies and Series pages are made ready behind it (CatalogActivity.warm).
            if (!offline) CatalogActivity.warm(this, api)
            // After the start screen's hand-off to Home (1.2 s), what waited for Home is shown.
            window.decorView.postDelayed(::homeIsShown, 1500)
            if (glide == null) glide = FocusGlide(this)
            android.util.Log.i("GlintSpeed", "home ${waited} $why (first posters $postersAt, hero $heroAt [title $heroFirstAt logo $heroLogoAt picture $heroPictureAt], rows built $builtAt, last row change ${lastRowChangeAt - coverShownAt}, first frame $firstFrameAt; ${CardCost.line()})")
            StartSpeed.mark("home shown whole (lists in memory: ${ContentType.values().filter { Session.streamCache.containsKey("${it.name}:__all__") }.joinToString(",") { it.name.lowercase() }.ifEmpty { "none" }})")
            // The logo hand-off (approved 2026-11-15, 1.2 s): the Glint word shrinks and glides to
            // Home's mark at the top left while the dark lifts and Home settles from very slightly
            // larger; the mark takes over as the word lands. The first time's steps fade first.
            coverLeaving = true
            // Rows still waiting to be built are built now, still under the cover (they popped in
            // after it had gone when the time limit came first).
            holdingRows = true
            handingOff = true
            // Rows below the screen still waiting: built right after the hand-off (owner, 29 Nov), in their places.
            if (laterRows.isNotEmpty()) {
                firstFrameDrawn = true
                val waiting = laterRows.values.toList()
                laterRows.clear()
                waiting.forEach { it() }   // (handingOff: each goes to afterHandOff)
            }
            view.isClickable = false
            // It waits (at most 0.5 s) until the TV draws smoothly: started while Home was still
            // building, the word jumped ahead and the dark stalled, then snapped away.
            whenCalm { handOff(view) }
            // The ambient frame counts its quiet minutes from now, when Home is seen (it came early
            // when the start screen had stayed long).
            GlintIdle.touch()
        } else view.postDelayed(::checkLoaded, 100)
    }

    /**
     * Glint test builds: how long Home takes to draw whole, for the speed check (scripts/uitest).
     *   adb shell am broadcast -a com.osama.xtreamtv.glinttest.DRAW [--es hide hero_art,hero_shade,...]
     * Draws Home 60 times (with the named views hidden, to see what each costs) and logs
     * "GlintSpeed: draw <ms a frame> <frames a second> hidden=<names>".
     */
    private fun drawCostForTests() {
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context, i: android.content.Intent) {
                val names = i.getStringExtra("hide").orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
                val hidden = names.mapNotNull { n -> resources.getIdentifier(n, "id", packageName).takeIf { it != 0 }?.let { findViewById<View?>(it) } }
                    .filter { it.visibility == View.VISIBLE }
                hidden.forEach { it.visibility = View.INVISIBLE }
                val root = findViewById<View>(R.id.home_root)
                // What a moving screen costs: --ez scale true (Home shrinking from 1.04, as in the
                // hand-off), --ez veil true (a dark veil lifting over it), --ez layer true (Home as one picture).
                val scale = i.getBooleanExtra("scale", false)
                val layer = i.getBooleanExtra("layer", false)
                val veil = if (i.getBooleanExtra("veil", false)) View(this@HomeActivity).apply { setBackgroundColor(0xFF07080B.toInt()) }
                    .also { findViewById<android.view.ViewGroup>(android.R.id.content).addView(it) } else null
                if (layer) root.setLayerType(View.LAYER_TYPE_HARDWARE, null)
                val choreographer = android.view.Choreographer.getInstance()
                var frames = -10   // a few frames to settle first
                var from = 0L
                choreographer.postFrameCallback(object : android.view.Choreographer.FrameCallback {
                    override fun doFrame(now: Long) {
                        if (frames == 0) from = now
                        if (frames == 60) {
                            val each = (now - from) / 60 / 1_000_000.0
                            android.util.Log.i("GlintSpeed", "draw ${"%.1f".format(java.util.Locale.US, each)} ms ${"%.0f".format(java.util.Locale.US, 1000 / each)} fps hidden=${names.joinToString("+").ifEmpty { "none" }}${if (scale) " scale" else ""}${if (veil != null) " veil" else ""}${if (layer) " layer" else ""}")
                            hidden.forEach { it.visibility = View.VISIBLE }
                            root.scaleX = 1f; root.scaleY = 1f
                            if (layer) root.setLayerType(View.LAYER_TYPE_NONE, null)
                            veil?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }
                            return
                        }
                        frames++
                        // The whole screen again: a full-screen fade or movement costs this on every frame.
                        root.invalidate()
                        val part = frames.coerceIn(0, 60) / 60f
                        if (scale) { root.scaleX = 1.04f - 0.04f * part; root.scaleY = root.scaleX }
                        veil?.background?.alpha = (255 * (1f - part)).toInt()
                        choreographer.postFrameCallback(this)
                    }
                })
            }
        }
        // adb shell am broadcast -a com.osama.xtreamtv.glinttest.SHADE --ez one false|true  (or --ez eight true|false: plain 8-bit shade)
        // The hero shade as its three layers (false) or as one picture (true, the default).
        val shadeSwitch = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context, i: android.content.Intent) { if (!::hero.isInitialized) return; if (i.hasExtra("rest") || i.hasExtra("dip")) { HomeHero.restMs = i.getLongExtra("rest", HomeHero.restMs); HomeHero.dip = i.getBooleanExtra("dip", HomeHero.dip); android.util.Log.i("GlintSpeed", "hero rest ${HomeHero.restMs} ms, dip ${HomeHero.dip}"); return }; if (i.hasExtra("frozen")) { hero.frozenForTests = i.getBooleanExtra("frozen", false); return }; if (i.hasExtra("eight")) hero.shadeEightBit(i.getBooleanExtra("eight", false)) else hero.shadeAsOnePicture(i.getBooleanExtra("one", true)) }
        }
        val shadeFilter = android.content.IntentFilter("com.osama.xtreamtv.glinttest.SHADE")
        if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(shadeSwitch, shadeFilter, android.content.Context.RECEIVER_EXPORTED) else registerReceiver(shadeSwitch, shadeFilter)
        lifecycle.addObserver(androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_DESTROY) runCatching { unregisterReceiver(shadeSwitch) } })
        // adb shell am broadcast -a com.osama.xtreamtv.glinttest.PROBLEM --es kind marked|freeze|daily: a family problem report now.
        val problemTest = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context, i: android.content.Intent) { FamilyReports.sendForTests(i.getStringExtra("kind") ?: "marked") }
        }
        val problemFilter = android.content.IntentFilter("com.osama.xtreamtv.glinttest.PROBLEM")
        if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(problemTest, problemFilter, android.content.Context.RECEIVER_EXPORTED) else registerReceiver(problemTest, problemFilter)
        lifecycle.addObserver(androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_DESTROY) runCatching { unregisterReceiver(problemTest) } })
        val filter = android.content.IntentFilter("com.osama.xtreamtv.glinttest.DRAW")
        if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, android.content.Context.RECEIVER_EXPORTED) else registerReceiver(receiver, filter)
        lifecycle.addObserver(androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_DESTROY) runCatching { unregisterReceiver(receiver) } })
    }

    /** The first time's screen has steps: they fade before the word leaves. */
    private fun handOffWait(view: View) = if (view.findViewById<View>(R.id.splash_word)?.parent === view) 0L else 300L

    /**
     * The start screen leaves (see checkLoaded). Its timings are real time: the TV's own animation
     * speed (0.6 on the owner's TV) would otherwise make it a hurried 0.7 s.
     */
    private fun whenCalm(block: () -> Unit) {
        val from = android.os.SystemClock.uptimeMillis()
        val choreographer = android.view.Choreographer.getInstance()
        choreographer.postFrameCallback(object : android.view.Choreographer.FrameCallback {
            var last = 0L
            var smooth = 0
            override fun doFrame(now: Long) {
                if (last != 0L) { if (now - last < 25_000_000L) smooth++ else smooth = 0 }
                last = now
                if (smooth >= 6 || android.os.SystemClock.uptimeMillis() - from > 500) block() else choreographer.postFrameCallback(this)
            }
        })
    }

    private fun handOff(view: View) {
        ItemAdapter.quietUntil = android.os.SystemClock.uptimeMillis() + HANDOFF_MS + handOffWait(view) + 200
        view.postDelayed({
            (view.parent as? android.view.ViewGroup)?.removeView(view)
            coverLeaving = false
            handingOff = false
            afterHandOffNext()
        }, HANDOFF_MS + handOffWait(view) + 200)
        val root = view as? android.widget.FrameLayout ?: return
        val scale = android.provider.Settings.Global.getFloat(contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        fun t(ms: Long) = if (scale > 0f) (ms / scale).toLong() else ms
        val pre = handOffWait(view)
        val ease = androidx.core.view.animation.PathInterpolatorCompat.create(0.25f, 0.6f, 0.2f, 1f)
        // The word's glide starts gently and lands gently (a fast start read as a jump on the TV).
        val glideEase = androidx.core.view.animation.PathInterpolatorCompat.create(0.45f, 0f, 0.2f, 1f)
        val word = view.findViewById<View>(R.id.splash_word)
        val mark = findViewById<View?>(R.id.top_mark)
        // Everything on the cover except the word (the first time's title and steps) fades first.
        if (pre > 0) (word?.parent as? android.view.ViewGroup)?.let { col ->
            for (i in 0 until col.childCount) col.getChildAt(i).takeIf { it !== word }?.animate()?.alpha(0f)?.setDuration(t(pre))?.start()
        }
        if (word != null && mark != null && mark.width > 0 && word.width > 0) {
            // The word moves on the cover itself (inside the first time's column it would be cut).
            val at = IntArray(2).also { word.getLocationInWindow(it) }
            val base = IntArray(2).also { root.getLocationInWindow(it) }
            val to = IntArray(2).also { mark.getLocationInWindow(it) }
            val glide = View(this).apply {
                setBackgroundResource(R.drawable.glint_splash_word)
                pivotX = 0f
                pivotY = 0f
                // Drawn once, then moved as a picture: as a vector it was drawn again at every size
                // on the way (about 18 frames a second on the owner's TV).
                setLayerType(View.LAYER_TYPE_HARDWARE, null)
            }
            root.addView(glide, android.widget.FrameLayout.LayoutParams(word.width, word.height).apply { leftMargin = at[0] - base[0]; topMargin = at[1] - base[1] })
            word.visibility = View.INVISIBLE
            // It lands a little wider than the mark and fades into it.
            val size = mark.width * 1.4f / word.width
            val dx = (to[0] - at[0]).toFloat()
            val dy = to[1] + (mark.height - word.height * size) / 2f - at[1]
            android.animation.ObjectAnimator.ofPropertyValuesHolder(glide,
                android.animation.PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, size),
                android.animation.PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, size),
                android.animation.PropertyValuesHolder.ofFloat(View.TRANSLATION_X, 0f, dx),
                android.animation.PropertyValuesHolder.ofFloat(View.TRANSLATION_Y, 0f, dy)).apply {
                startDelay = t(pre)
                duration = t(GLIDE_MS)
                interpolator = glideEase
                // How smooth it was: frames drawn and the longest wait between two (for the speed log).
                val began = android.os.SystemClock.uptimeMillis()
                var frames = 0
                var worst = 0L
                var last = 0L
                var counting = true
                val counter = object : android.view.Choreographer.FrameCallback {
                    override fun doFrame(now: Long) {
                        if (last != 0L) worst = maxOf(worst, (now - last) / 1_000_000)
                        last = now
                        frames++
                        if (counting) android.view.Choreographer.getInstance().postFrameCallback(this)
                    }
                }
                android.view.Choreographer.getInstance().postFrameCallback(counter)
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(a: android.animation.Animator) {
                        counting = false
                        android.util.Log.i("GlintSpeed", "handoff glide ${android.os.SystemClock.uptimeMillis() - began} ms, $frames frames, worst gap $worst ms")
                    }
                })
                start()
            }
            glide.animate().alpha(0f).setStartDelay(t(pre + GLIDE_MS)).setDuration(t(250)).start()
            mark.alpha = 0f
            mark.animate().alpha(1f).setStartDelay(t(pre + GLIDE_MS)).setDuration(t(250)).start()
        } else word?.animate()?.alpha(0f)?.setDuration(t(400))?.start()
        // How smooth the lift was, for the speed log (60 a second is the most there can be).
        view.postDelayed({
            var frames = 0
            val until = android.os.SystemClock.uptimeMillis() + (HANDOFF_MS - LIFT_AT_MS)
            android.view.Choreographer.getInstance().postFrameCallback(object : android.view.Choreographer.FrameCallback {
                override fun doFrame(now: Long) {
                    frames++
                    if (android.os.SystemClock.uptimeMillis() < until) android.view.Choreographer.getInstance().postFrameCallback(this)
                    else android.util.Log.i("GlintSpeed", "handoff lift ${HANDOFF_MS - LIFT_AT_MS} ms, $frames frames")
                }
            })
        }, pre + LIFT_AT_MS)
        // The dark lifts as the word lands, not while it travels: with the dark lifting, all of Home
        // is drawn again on every frame (about 40 ms each on the owner's TV), and the moving word
        // looked like separate pictures. Over the still dark only the word is drawn: smooth.
        view.background?.mutate()?.let { bg ->
            android.animation.ObjectAnimator.ofInt(bg, "alpha", 255, 0).apply {
                startDelay = t(pre + LIFT_AT_MS)
                duration = t(HANDOFF_MS - LIFT_AT_MS)
                interpolator = android.view.animation.AccelerateDecelerateInterpolator()
                start()
            }
        }
        // Home settles to its place.
        findViewById<View?>(R.id.home_root)?.let { home ->
            home.pivotX = home.width / 2f
            home.pivotY = home.height * 0.35f
            // As one picture while it settles: its words would be drawn again at every size (28 ms a
            // frame on the owner's TV). Nothing on Home changes during the hand-off, so the picture holds.
            home.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            android.animation.ObjectAnimator.ofPropertyValuesHolder(home,
                android.animation.PropertyValuesHolder.ofFloat(View.SCALE_X, 1.04f, 1f),
                android.animation.PropertyValuesHolder.ofFloat(View.SCALE_Y, 1.04f, 1f)).apply {
                startDelay = t(pre + LIFT_AT_MS)
                duration = t(HANDOFF_MS - LIFT_AT_MS)
                interpolator = ease
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(a: android.animation.Animator) { home.setLayerType(View.LAYER_TYPE_NONE, null) }
                })
                start()
            }
        }
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        MediaKeys.asOk(event)?.let { return dispatchKeyEvent(it) }
        // A Back whose press Home never saw: the release of the Back that closed the page above
        // (a title page closes on the press). It sent Home to its first row, then "Press Back again
        // to exit" (owner, 4 Dec).
        if (event.keyCode == android.view.KeyEvent.KEYCODE_BACK) {
            if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                val now = android.os.SystemClock.uptimeMillis()
                backRushed = now - lastBackAt < BACK_PAUSE_MS
                lastBackAt = now
            }
            if (event.action == android.view.KeyEvent.ACTION_DOWN) { if (event.repeatCount == 0) backPressedHere = true else if (!backPressedHere) return true }
            else if (event.action == android.view.KeyEvent.ACTION_UP) { if (!backPressedHere) return true; backPressedHere = false }
        }
        // Still on the start screen: the remote waits (nothing moves unseen behind it).
        // (Getting Home ready can take minutes: Back leaves Glint meanwhile, the lists go on loading.)
        if (cover != null) {
            if (cover?.findViewWithTag<View>("line_HOME") != null && event.keyCode == android.view.KeyEvent.KEYCODE_BACK && event.action == android.view.KeyEvent.ACTION_UP && !event.isCanceled) moveTaskToBack(true)
            return true
        }
        if (event.action == android.view.KeyEvent.ACTION_DOWN) {
            remoteUsed = true
            findViewById<android.view.ViewGroup?>(R.id.top_bar)?.descendantFocusability = android.view.ViewGroup.FOCUS_AFTER_DESCENDANTS
        }
        // Any key: pre-fill waits (it never slows the remote down).
        lastKeyAt = android.os.SystemClock.uptimeMillis()
        prefillJob?.cancel()
        if (::idle.isInitialized && idle.onKey(event)) return true
        // Nothing on Home but the message: Down from the top bar goes to Try again.
        if (event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_DOWN && emptyNote != null && !quickMenu.isOpen) {
            val inNote = currentFocus?.let { f -> generateSequence(f) { it.parent as? View }.any { it === emptyNote } } == true
            if (!inNote) { if (event.action == android.view.KeyEvent.ACTION_DOWN) emptyAgain?.requestFocus(); return true }
        }
        if (handleDrawerKey(event)) return true
        // Back deep in the rows: to the top row first (the usual TV way); from there Back leaves.
        if (event.keyCode == android.view.KeyEvent.KEYCODE_BACK && backToTop(event)) return true
        // On the first row Back leaves only when pressed twice: the first press says so (owner,
        // 2026-11-17: an extra Back closed the app straight away).
        if (event.keyCode == android.view.KeyEvent.KEYCODE_BACK && android.os.SystemClock.uptimeMillis() - backArmedAt > EXIT_WINDOW_MS) {
            if (event.action == android.view.KeyEvent.ACTION_UP && !event.isCanceled) {
                backArmedAt = android.os.SystemClock.uptimeMillis()
                MessagePill.show(this, "Press Back again to exit", android.widget.Toast.LENGTH_SHORT)
                // (Test builds: the message is gone before a slow pretend TV can read its screen.)
                if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintSpeed", "exit message shown")
            }
            return true
        }
        // Back pressed many times in a row (from a title page) never closes Glint: the press that leaves comes
        // after a short pause, on its own (owner, 5 Dec: "press Back many times and the app closes").
        if (event.keyCode == android.view.KeyEvent.KEYCODE_BACK && (backRushed || event.repeatCount > 0)) {
            // The message stays up while Back is pressed in a hurry.
            if (event.action == android.view.KeyEvent.ACTION_UP) backArmedAt = android.os.SystemClock.uptimeMillis()
            return true
        }
        return focusMap.handle(event) || super.dispatchKeyEvent(event)
    }

    private val focusMap = FocusMap { currentFocus }
    private var backArmedAt = 0L
    /** The last Back pressed on Home (any), for [BACK_PAUSE_MS]. */
    private var lastBackAt = 0L
    /** This Back came less than [BACK_PAUSE_MS] after the one before. */
    private var backRushed = false
    private val BACK_PAUSE_MS = 450L
    /** Home saw the press of the Back now being released (see [dispatchKeyEvent]). */
    private var backPressedHere = false
    private val EXIT_WINDOW_MS = 2500L

    /** True when Back was used to go to the top row (deep in the rows); false lets Back leave as usual. */
    private fun backToTop(event: android.view.KeyEvent): Boolean {
        val rows = shownRows()
        val first = rows.firstOrNull() ?: return false
        val f = currentFocus ?: return false
        val inRow = rows.firstOrNull { row -> generateSequence(f) { it.parent as? View }.any { it === row } }
        // On a row's Movies / Series switch: Back goes to the first poster too (it left the app: owner, 2026-11-16).
        if (inRow == null && !onRowSwitch()) return false
        if (inRow === first) return false
        if (event.action == android.view.KeyEvent.ACTION_UP && !event.isCanceled) {
            first.scrollToPosition(0)
            first.post { (first.layoutManager?.findViewByPosition(0) ?: first.getChildAt(0))?.requestFocus() }
        }
        return true
    }

    /**
     * Sections of Home. Every layout: a stack from top to bottom, Left and Right stay inside a section.
     * Side menu: the menu column on the left, with Left and Right moving between it and the stack.
     */
    private fun setupFocusMap() {
        fun views(vararg ids: Int): () -> List<View> {
            val list = ids.toList().mapNotNull { findViewById<View?>(it) }
            return { list }
        }
        val rows = listOf(R.id.row_new, R.id.row_fresh, R.id.row_continue, R.id.row_picked, R.id.row_trending, R.id.row_channels, R.id.row_favorites, R.id.row_top_rated, R.id.row_top_series, R.id.row_recent, R.id.row_recent_series)
            .map { focusMap.section(roots = views(it)) }
            .plus(listOfNotNull(favSwitch?.let { s -> focusMap.section(roots = { listOf(s) }) }))
            .plus(listOfNotNull(pickedSwitch, trendingSwitch).map { s -> focusMap.section(roots = { listOf(s) }) })
        val featured = focusMap.section(ownsSideKeys = true, roots = views(R.id.featured))
        val stack = ArrayList(rows + featured)
        if (prefs.homeStyle == Appearance.HOME_SIDE_MENU) {
            val menu = focusMap.section(roots = views(R.id.tile_live, R.id.tile_movies, R.id.tile_series, R.id.tile_search, R.id.more_button, R.id.settings_button, R.id.logout, R.id.playlist_chip))
            stack += focusMap.section(roots = views(R.id.refresh_lists, R.id.check_updates))
            var lastInStack: FocusMap.Section? = null
            for (s in stack) s.exits[View.FOCUS_LEFT] = {
                lastInStack = s
                menu.entry()
            }
            menu.exits[View.FOCUS_RIGHT] = {
                val chosen = lastInStack?.takeIf { it.shown } ?: stack.filter { it.shown }.minByOrNull { s ->
                    val at = IntArray(2)
                    s.roots().first { it.isShown }.getLocationOnScreen(at)
                    at[1]
                }
                chosen?.entry()
            }
        } else {
            stack += focusMap.section(roots = views(R.id.top_bar))
            stack += focusMap.section(roots = views(R.id.hero_buttons))
        }
        focusMap.stack(stack)
        window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { _, new -> focusMap.note(new) }
    }

    private fun row(
        viewId: Int,
        layout: Int,
        onClick: (Int, StreamItem) -> Unit,
        onLongClick: ((Int, StreamItem) -> Unit)? = null,
        onBindExtra: ((ItemAdapter.VH, StreamItem) -> Unit)? = null,
        onFocus: ((StreamItem) -> Unit)? = null,
    ): ItemAdapter {
        val adapter = ItemAdapter(
            grid = layout != R.layout.item_g_channel, onClick = onClick, onLongClick = onLongClick, layout = layout,
            onFocusItem = { item ->
                onFocus?.invoke(item)
                heroFollow(viewId, item)
                // The next titles along this row get their logo ready before the remote reaches them.
                if (::hero.isInitialized) (findViewById<RecyclerView>(viewId).adapter as? ItemAdapter)?.items?.let { all ->
                    val at = all.indexOfFirst { it === item }
                    if (at >= 0) hero.prepare(all.subList(at + 1, minOf(all.size, at + 7)), behind = all.getOrNull(at - 1))
                }
            },
            onBindExtra = onBindExtra,
        )
        findViewById<RecyclerView>(viewId).apply {
            layoutManager = RowLayoutManager(this@HomeActivity)
            // Plain poster rows share one store of spare cards (the favourites' lines have a colour of their own).
            if (layout == R.layout.item_g_poster && viewId != R.id.row_favorites) setRecycledViewPool(posterPool)
            this.adapter = adapter
        }
        return adapter
    }

    private val posterPool = RecyclerView.RecycledViewPool().apply { setMaxRecycledViews(0, 24) }

    /** The first heavy row filled since Home opened has been reported (diagnostics). */
    private var rowsReadyLogged = false

    /**
     * Opening: only the rows on screen are built before the first picture; the ones further down
     * follow one per frame right after (building every row's posters at once kept the TV busy for
     * over 2 s with nothing on screen, 2026-11-14).
     */
    private var firstFrameDrawn = false
    private val laterRows = LinkedHashMap<Int, () -> Unit>()

    private fun belowTheFold(viewId: Int): Boolean {
        val column = findViewById<android.view.ViewGroup>(R.id.home_rows)
        val me = findViewById<View>(viewId) ?: return false
        var above = 0
        for (i in 0 until column.indexOfChild(me)) {
            val v = column.getChildAt(i)
            if (v is RecyclerView && (v.visibility == View.VISIBLE || v.id in laterRows)) above++
        }
        return above >= 2
    }

    /** A row waiting to be built: its title and loading shapes where its posters will be (poster rows). */
    private fun showSkeleton(viewId: Int, titleId: Int) {
        val row = findViewById<RecyclerView>(viewId) ?: return
        val key = homeRows.entries.firstOrNull { it.value.second == viewId }?.key
        if (key != null && key in prefs.homeRowHidden) return
        // No TMDB key: Top 10 never comes (it needs TMDB's weekly list), so no place is kept for it.
        // Its loading shapes went later and every row under it jumped up (code-only families, 26 Nov).
        if (viewId == R.id.row_trending && !Tmdb.hasKey) return
        val d = resources.displayMetrics.density
        // Poster cards: 120dp wide with 4dp inside and 2dp each side, 12dp above; Top 10 cards sit after their number.
        row.background = if (viewId == R.id.row_trending) SkeletonRowDrawable(d, 72f, 112f, 168f, 190f, 16f, 12f)
        else SkeletonRowDrawable(d, 6f, 112f, 168f, 124f, 16f, 12f)
        row.minimumHeight = (200 * d).toInt()
        row.visibility = View.VISIBLE
        if (::hero.isInitialized && hero.current == null) hero.loading(true)
        titleHolder(titleId).visibility = View.VISIBLE
    }

    private fun clearSkeleton(viewId: Int) {
        val row = findViewById<RecyclerView>(viewId) ?: return
        if (row.background !is SkeletonRowDrawable) return
        row.background = null
        row.minimumHeight = 0
    }

    private fun showLaterRows() {
        if (firstFrameAt < 0) firstFrameAt = android.os.SystemClock.uptimeMillis() - coverShownAt
        // Behind the start screen, the rows further down wait until the posters of the first rows
        // are in (they share one picture store), then are built still behind it: Home is shown
        // whole, nothing arriving or jumping afterwards (owner, 2026-11-14).
        if (cover != null && !firstPostersIn) { window.decorView.postDelayed({ showLaterRows() }, 120); return }
        firstFrameDrawn = true
        val next = laterRows.keys.firstOrNull() ?: return
        laterRows.remove(next)?.invoke()
        if (laterRows.isNotEmpty()) window.decorView.postOnAnimation { showLaterRows() }
    }

    /** True while the start screen's hand-off runs: row changes wait for its end (see showRow). */
    private var handingOff = false
    private val afterHandOff = LinkedHashMap<Int, () -> Unit>()

    /** The rows the hand-off held, one a moment: all at once they stopped the screen for over a second on the TV (3 Dec). */
    private fun afterHandOffNext() {
        if (isDestroyed) return
        val next = afterHandOff.keys.firstOrNull() ?: return
        afterHandOff.remove(next)?.invoke()
        if (afterHandOff.isNotEmpty()) window.decorView.postDelayed(::afterHandOffNext, ROW_STEP_MS)
    }

    /** Scores on every row's cards, a row a moment, after the rows the hand-off held. */
    private fun scoresRowByRow(rows: List<ItemAdapter>) {
        if (isDestroyed) return
        if (handingOff || afterHandOff.isNotEmpty()) { window.decorView.postDelayed({ scoresRowByRow(rows) }, 100); return }
        val a = rows.firstOrNull() ?: return
        a.notifyItemRangeChanged(0, a.itemCount, "scores")
        if (rows.size > 1) window.decorView.postDelayed({ scoresRowByRow(rows.drop(1)) }, ROW_STEP_MS)
    }

    /** When the user last asked for a row to change (uptime): such a change is never held. */
    private var userAskedAt = 0L
    private fun askedByUser() { userAskedAt = android.os.SystemClock.uptimeMillis() }

    /** From Home first shown until it is first left: changes on screen wait (see showRow). */
    private var holdingRows = false
    private val heldRows = LinkedHashMap<Int, () -> Unit>()

    private fun wouldMoveScreen(viewId: Int, adapter: ItemAdapter, items: List<StreamItem>): Boolean {
        val row = findViewById<RecyclerView>(viewId) ?: return false
        // Loading shapes filling in keep their place.
        if (row.background is SkeletonRowDrawable) return false
        val key = homeRows.entries.firstOrNull { it.value.second == viewId }?.key
        val willShow = items.isNotEmpty() && !(key != null && key in prefs.homeRowHidden)
        val shows = row.visibility == View.VISIBLE
        val screenBottom = resources.displayMetrics.heightPixels
        fun topOnScreen(v: View) = IntArray(2).also { v.getLocationOnScreen(it) }[1]
        return when {
            // Coming or going: it moves every row under it, so only when one of those is on screen.
            shows != willShow -> {
                val column = findViewById<android.view.ViewGroup>(R.id.home_rows)
                val from = column.indexOfChild(row)
                (from + 1 until column.childCount).map { column.getChildAt(it) }.firstOrNull { it.visibility == View.VISIBLE }
                    ?.let { topOnScreen(it) < screenBottom } ?: false
            }
            // New posters in a row on screen.
            // fd9: only a difference that can be seen (RowLook), not the fields a saved card leaves out.
            shows && !RowLook.same(adapter.items, items) -> topOnScreen(row) < screenBottom
            else -> false
        }
    }

    /** Home is left: the held row changes are made now, unseen. */
    private fun releaseHeldRows() {
        holdingRows = false
        val held = heldRows.values.toList()
        heldRows.clear()
        held.forEach { it() }
    }

    private fun showRow(viewId: Int, titleId: Int, adapter: ItemAdapter, items: List<StreamItem>) {
        if (!firstFrameDrawn && items.isNotEmpty() && belowTheFold(viewId)) {
            laterRows.remove(viewId)
            laterRows[viewId] = { showRow(viewId, titleId, adapter, items) }
            // Until it is built: its title and loading shapes in its place, so nothing moves later.
            showSkeleton(viewId, titleId)
            return
        }
        // Newer items for a row still waiting: the waiting ones are dropped.
        laterRows.remove(viewId)
        heldRows.remove(viewId)
        afterHandOff.remove(viewId)
        // During the hand-off nothing is built: filling a row (even one below the screen) stopped
        // the moving word for a tenth of a second or more at a time. It is done right after.
        if (handingOff) {
            afterHandOff[viewId] = { showRow(viewId, titleId, adapter, items) }
            return
        }
        // Home as first seen stays still (owner, 2026-11-15: rows jumped after the start): a change
        // that would move what is on screen waits until Home is left, and is made unseen then.
        // Never a change the user asked for (a row's Movies / Series switch, a favourite, a card removed):
        // held too, the Top 10 switch did nothing (owner, 2026-11-15).
        val asked = android.os.SystemClock.uptimeMillis() - userAskedAt < USER_ASKED_MS
        if (holdingRows && !asked && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) && wouldMoveScreen(viewId, adapter, items)) {
            heldRows[viewId] = { showRow(viewId, titleId, adapter, items) }
            return
        }
        // A row still being laid out can't take new items (Android closes the app): fill it right after.
        // Seen on the TV 2026-11-07: Back to Home moved the highlight onto the Favorites switch while the
        // Favorites row was being laid out, and the switch refilled that row.
        if (findViewById<RecyclerView>(viewId)?.isComputingLayout == true) {
            window.decorView.post { showRow(viewId, titleId, adapter, items) }
            return
        }
        clearSkeleton(viewId)
        // fd9: the same row made again from the lists (after the saved picture) is not a change: Home
        // no longer waits for all three lists before it is shown (START-SPEED.md).
        if (!RowLook.same(adapter.items, items) || findViewById<View>(viewId)?.visibility != (if (items.isEmpty()) View.GONE else View.VISIBLE)) {
            lastRowChangeAt = android.os.SystemClock.uptimeMillis()
            if (!belowTheFold(viewId)) lastScreenRowChangeAt = lastRowChangeAt
            if (BuildConfig.GLINT_TEST && cover != null) android.util.Log.i("GlintSpeed", "home row change ${resources.getResourceEntryName(viewId)} at ${lastRowChangeAt - coverShownAt} ms: ${adapter.items.size} -> ${items.size} cards, ${if (RowLook.same(adapter.items, items)) "shown/hidden" else "cards differ"}")
            // Home's saved picture follows the rows as they finish loading (not only when Home is
            // left), so the next start draws every row at once and nothing appears late.
            window.decorView.removeCallbacks(saveSoon)
            window.decorView.postDelayed(saveSoon, 4_000)
        }
        adapter.submit(items)
        // Switched off in Settings > Home layout > Arrange rows: never shown.
        val key = homeRows.entries.firstOrNull { it.value.second == viewId }?.key
        val hidden = key != null && key in prefs.homeRowHidden
        val visibility = if (items.isEmpty() || hidden) View.GONE else View.VISIBLE
        findViewById<View>(viewId).visibility = visibility
        titleHolder(titleId).visibility = visibility
        if (!::hero.isInitialized) return
        if (visibility == View.VISIBLE && hero.current == null) window.decorView.post { firstHero() }
        // A row came or went (rows arrive as the lists load; a finished film leaves Continue
        // watching). Before the remote has been used, Home keeps opening on the first poster of
        // the first row; afterwards the screen is fitted again around the row under the remote.
        window.decorView.post {
            if (!remoteUsed) shownRows().firstOrNull()?.let { first ->
                if (currentFocus?.let { f -> generateSequence(f) { it.parent as? View }.any { it === first } } != true) {
                    (first.layoutManager?.findViewByPosition(0) ?: first.getChildAt(0))?.requestFocus()
                }
            }
            fitHero(currentFocus)
            // Once more after the new row has its size.
            findViewById<View>(R.id.home_rows).post { fitHero(currentFocus) }
        }
    }

    /** A row's title, or the box holding it (Favorites: the title with its switch). */
    private fun titleHolder(titleId: Int): View {
        val t = findViewById<View>(titleId)
        return (t.parent as? View)?.takeIf { it === favSwitch } ?: t
    }

    /**
     * Rows in the order chosen in Settings > Home layout > Arrange rows. They all sit in one column:
     * each title and row pair is taken out and put back in that order where the first one was.
     */
    private fun applyRowOrder() {
        val parent = findViewById<View>(R.id.row_continue).parent as? android.view.ViewGroup ?: return
        // The tiles (and Hero's panel, the side menu, the tab bar) stay where the layout puts them.
        val groups = prefs.homeRowOrder.mapNotNull { key -> homeRows[key]?.let { (t, r) -> listOf(titleHolder(t), findViewById<View>(r)) } }
        if (groups.flatten().any { it.parent !== parent }) return
        val start = groups.flatten().minOf { parent.indexOfChild(it) }
        for (v in groups.flatten()) parent.removeView(v)
        var at = start
        for (v in groups.flatten()) parent.addView(v, at++)
    }

    /** Favorites (1.1A, concept F): one row, a Movies / Series switch in its title. */
    private fun setupFavoritesSwitch() {
        val title = findViewById<TextView?>(R.id.row_favorites_title) ?: return
        val parent = title.parent as? android.view.ViewGroup ?: return
        if (prefs.homeStyle == Appearance.HOME_DOCK) return
        val index = parent.indexOfChild(title)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            layoutParams = title.layoutParams
            visibility = title.visibility
        }
        parent.removeView(title)
        title.text = "My list"
        title.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        title.visibility = View.VISIBLE
        box.addView(title)
        val d = resources.displayMetrics.density
        // The same switch as Top 10 (owner, 2026-11-16): a frosted pair of pills, Royal on the tab
        // that is on, white under the highlight; and it behaves the same way (see landOnCurrentTab).
        val seg = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_g_seg)
            val pad = (3 * d).toInt()
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = (16 * d).toInt() }
        }
        for ((kind, label) in listOf("MOVIE" to "Movies", "SERIES" to "Series")) {
            seg.addView(TextView(this).apply {
                tag = kind
                text = label
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.g_text_label))
                typeface = androidx.core.content.res.ResourcesCompat.getFont(context, R.font.glint_sans_regular)
                includeFontPadding = false
                isFocusable = true
                isClickable = true
                setTag(R.id.focus_fx, true)
                setBackgroundResource(R.drawable.bg_g_seg_item)
                setTextColor(androidx.core.content.ContextCompat.getColorStateList(context, R.color.g_seg_text))
                setPadding((16 * d).toInt(), (7 * d).toInt(), (16 * d).toInt(), (7 * d).toInt())
                isActivated = prefs.homeFavoritesKind == kind
                // Highlighting a tab switches the row straight away.
                // (After the focus change finishes: it can happen in the middle of a row's layout.)
                setOnFocusChangeListener { v, has ->
                    if (!has || prefs.homeFavoritesKind == kind) return@setOnFocusChangeListener
                    if (landOnCurrentTab(seg, v)) return@setOnFocusChangeListener
                    prefs.homeFavoritesKind = kind
                    askedByUser()
                    for (i in 0 until seg.childCount) seg.getChildAt(i).isActivated = seg.getChildAt(i).tag == kind
                    v.post { loadLocalRows() }
                }
                // OK: down to the posters. (The Activity's findViewById: inside this TextView's apply,
                // a bare findViewById searched the button itself and crashed, 2026-11-07.)
                setOnClickListener {
                    val row = this@HomeActivity.findViewById<RecyclerView>(R.id.row_favorites)
                    (row.layoutManager?.findViewByPosition(0) ?: row.getChildAt(0))?.requestFocus()
                }
            })
        }
        box.addView(seg)
        favTabs = seg
        parent.addView(box, index)
        favSwitch = box
    }

    /** Rows stored on the device: Continue watching and favorites. */
    private fun loadLocalRows() {
        val entries = continueEntries()
        continueEntries = entries
        showHero(entries.firstOrNull())
        val watching = entries.map(::continueCard)
        showRow(R.id.row_continue, R.id.row_continue_title, continueAdapter, watching)
        findLengths(entries)
        // The hero was on a title that just left Continue watching (removed, or watched to the end):
        // it moves to what is in progress now, or to the first row's first title.
        if (::hero.isInitialized && heroRow == R.id.row_continue && hero.current?.let { h -> watching.none { it.id == h.id } } == true) {
            hero.forget()
            window.decorView.post { showHero(entries.firstOrNull()) }
        } else if (::hero.isInitialized && heroRow == R.id.row_continue) {
            // Still there, watched further: the hero's time left follows the card's.
            hero.current?.let { h -> watching.firstOrNull { it.id == h.id && it.type == h.type } }?.let(hero::refreshResume)
        }
        val channels = prefs.favorites(ContentType.LIVE)
        channelsAdapter.favorites = emptySet()
        showRow(R.id.row_channels, R.id.row_channels_title, channelsAdapter, channels)
        loadFavoritesRow()
        loadTopRated()
    }

    /** The Favourites row alone (a favourite added or removed changes only this row and the cards' marks). */
    private fun loadFavoritesRow() {
        val movies = prefs.favorites(ContentType.MOVIE)
        val series = prefs.favorites(ContentType.SERIES)
        // Mixed (Settings): both together, without the switch.
        if (prefs.favoritesMixed) favTabs?.visibility = View.GONE
        val favorites = if (favSwitch == null || prefs.favoritesMixed) movies + series else {
            // The chosen kind; the other one when the chosen has none.
            val kind = when {
                prefs.homeFavoritesKind == "SERIES" && series.isEmpty() && movies.isNotEmpty() -> "MOVIE"
                prefs.homeFavoritesKind == "MOVIE" && movies.isEmpty() && series.isNotEmpty() -> "SERIES"
                else -> prefs.homeFavoritesKind
            }
            favTabs?.let { tabs ->
                for (i in 0 until tabs.childCount) tabs.getChildAt(i).apply {
                    isActivated = tag == kind
                    // A kind with no favourites has no tab (and with one kind only there is nothing to switch).
                    visibility = if ((tag == "MOVIE" && movies.isEmpty()) || (tag == "SERIES" && series.isEmpty())) View.GONE else View.VISIBLE
                }
                tabs.visibility = if (movies.isEmpty() || series.isEmpty()) View.GONE else View.VISIBLE
            }
            if (kind == "SERIES") series else movies
        }
        showRow(R.id.row_favorites, R.id.row_favorites_title, favoritesAdapter, favorites)
        tidySwitches(currentFocus)
    }

    // ---- Continue watching: one card per title, its episode, its length (rules in ContinueRow) ----

    /** The card shown (its key) -> the older saved entries of the same film or series behind it (their keys). */
    private var continueBehind: Map<String, List<String>> = emptyMap()

    /** A saved title -> its cleaned, folded name and the year written in it (made once: this runs at every return to Home). */
    private val continueNames = HashMap<String, Pair<String, Int?>>()

    /** The entries Continue watching shows now, one per work. */
    private var continueEntries: List<WatchEntry> = emptyList()

    /**
     * Continue watching, one entry per film or series, the newest first: a series watched from two
     * copies (1080p, 720p French) left two saved entries and showed twice (owner on the TV, 21 Nov).
     * The copy watched last is the card, and OK resumes that one.
     */
    private fun continueEntries(): List<WatchEntry> {
        val all = (prefs.continueWatching(ContentType.MOVIE) + prefs.continueWatching(ContentType.SERIES))
            .sortedByDescending { it.updated }
        if (all.size < 2) { continueBehind = emptyMap(); return all }
        val works = HashMap<String, ContinueRow.Work>()
        all.forEachIndexed { i, e -> works[e.key] = continueWork(e, i) }
        val cards = ContinueRow.onePerWork(all) { works.getValue(it.key) }
        continueBehind = cards.filter { it.hidden.isNotEmpty() }.associate { c -> c.shown.key to c.hidden.map { it.key } }
        return cards.map { it.shown }
    }

    /**
     * What is known about an entry's work, from memory only (this runs on the screen's thread): the
     * library's reference of its film or series (the one every other screen groups copies by), an
     * episode's remembered work key, and the cleaned name.
     */
    // Before the library is in memory each question reads one row, and only so many are allowed
    // (the hero and the cards on screen need theirs): the first cards ask, the rest go by name.
    // 4 Dec: those reads waited 1.1 s on the TV while the big read held the library, so before it is in
    // memory only the first card asks (the hero is on it); the row is grouped again once it is in.
    private fun continueWork(e: WatchEntry, at: Int): ContinueRow.Work = ContinueRow.workOf(e, Ratings.loaded || at < 1, continueNames)

    /** The library came into memory: Continue watching is grouped again, and drawn again only if that changed it. */
    private fun continueRegroup() {
        val before = continueEntries.map { it.key }
        val entries = continueEntries()
        if (entries.map { it.key } == before) return
        continueEntries = entries
        showRow(R.id.row_continue, R.id.row_continue_title, continueAdapter, entries.map(::continueCard))
        findLengths(entries)
    }

    /**
     * One Continue watching card. A series says its episode before the time ("S1 · E1  ·  57 min
     * left"); a file that gave no length counts with one the app knows ([knownLength]), on the card
     * only: what is saved stays as it is.
     */
    // The card is the same on Home, Movies and Series (ContinueCard, owner's condition 28 Nov).
    private fun continueCard(e: WatchEntry): StreamItem = ContinueCard.item(e, knownLength(e))

    private fun lengthKey(e: WatchEntry) = "${prefs.activeId.orEmpty()}:${e.key}"

    /**
     * A length for an entry whose file gave none, from memory only: one found in the library
     * earlier ([findLengths]), else the provider's own for an episode of the series whose page was
     * open last (its episodes are still in memory). 0 when nothing is known.
     */
    private fun knownLength(e: WatchEntry): Long {
        if (e.duration > 0) return 0L
        foundLengths[lengthKey(e)]?.let { return it }
        if (e.type != ContentType.SERIES) return 0L
        val episode = Session.seriesQueue?.takeIf { it.seriesId == e.seriesId }?.episodes?.firstOrNull { it.id == e.id }
        return ContinueRow.lengthMs(episode?.duration)
    }

    private var lengthsJob: kotlinx.coroutines.Job? = null

    /**
     * Entries with no length (some copies' files give none: no line on the poster, owner on the TV,
     * 21 Nov) ask the library, off the screen's thread and never the internet. When one is found the
     * cards are drawn again with it.
     */
    private fun findLengths(entries: List<WatchEntry>) {
        val missing = entries.filter { it.duration <= 0 && it.position > 0 && knownLength(it) <= 0 }.map { lengthKey(it) to it }
        if (missing.isEmpty()) return
        lengthsJob?.cancel()
        lengthsJob = lifecycleScope.launch {
            val found = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                missing.mapNotNull { (key, e) -> runCatching { libraryLength(e) }.getOrDefault(0L).takeIf { it > 0 }?.let { key to it } }
            }
            if (found.isEmpty() || isDestroyed) return@launch
            foundLengths.putAll(found)
            showFoundLengths()
        }
    }

    /**
     * Off the screen's thread. The length the library keeps: a film's own minutes; an episode's
     * runtime in its season's kept list (kept once the series' page has shown that season).
     */
    private fun libraryLength(e: WatchEntry): Long = ContinueCard.libraryLength(e)

    /**
     * The cards take the lengths just found. In place when the row already shows these same titles:
     * a line arriving on a poster moves nothing, so it does not wait for Home to be left (showRow
     * would hold it). A row still waiting to be built or changed goes through showRow as always.
     */
    private fun showFoundLengths() {
        if (!::continueAdapter.isInitialized) return
        val cards = continueEntries().map(::continueCard)
        val row = R.id.row_continue
        val shown = continueAdapter.items
        val inPlace = row !in laterRows && row !in heldRows && row !in afterHandOff &&
            shown.size == cards.size && shown.indices.all { shown[it].id == cards[it].id && shown[it].type == cards[it].type }
        if (!inPlace) { showRow(row, R.id.row_continue_title, continueAdapter, cards); return }
        continueAdapter.submit(cards)
        // Home's saved picture follows (as showRow does for any change).
        window.decorView.removeCallbacks(saveSoon)
        window.decorView.postDelayed(saveSoon, 4_000)
    }

    /**
     * The card's line in the fullest form that fits whole ("S1 · E1  ·  57 min left" is wider than a
     * poster at some text sizes): never a word cut by "…".
     */
    private fun fitContinueLine(vh: ItemAdapter.VH, item: StreamItem) {
        val forms = ContinueRow.shorter(item.note ?: return)
        if (forms.size < 2) return
        val line = vh.subtitle
        val margins = line.layoutParams as? android.view.ViewGroup.MarginLayoutParams
        val room = (vh.itemView.layoutParams?.width ?: 0) - vh.itemView.paddingLeft - vh.itemView.paddingRight -
            (margins?.leftMargin ?: 0) - (margins?.rightMargin ?: 0) - line.paddingLeft - line.paddingRight
        if (room <= 0) return
        line.text = forms.firstOrNull { line.paint.measureText(it) <= room } ?: forms.last()
    }

    /**
     * The whole list of one type, downloaded once (the tile count and "Recently added" both
     * need the movie list; two parallel downloads of a big list could fail or time out).
     */
    private fun allStreams(type: ContentType): Deferred<List<StreamItem>> {
        allLists[type]?.let { if (!it.isCancelled) return it } // a failed download is tried again
        // Session.all: the quiet preparing of the sections waits for this same read instead of making its own.
        return lifecycleScope.async { Session.all(api, type) }.also { allLists[type] = it }
    }

    // ---- A newer list arrived from the server while the app was open ----

    /** The lists' version this screen last drew. */
    private var listsSeen = Session.listsVersion
    private val listsChanged: () -> Unit = { if (resumedNow) takeNewLists() }
    private var resumedNow = false

    /**
     * Draw the rows again from the newer lists: counts, banner, New episodes, Recently added, Top rated.
     * The highlight stays where it is (rows keep it on the same title when their content changes).
     */
    private fun takeNewLists() {
        if (listsSeen == Session.listsVersion || !::continueAdapter.isInitialized) return
        listsSeen = Session.listsVersion
        allLists.clear()
        loadCounts()
        loadFeatured()
        loadRecentlyAdded()
        loadNewEpisodes()
        loadTopRated()
        loadSuggestions()
        prepareSections()
    }

    /**
     * Smart first title: Home opens on what was being watched (the hero offers Resume); with
     * nothing in progress, on the first title of the first row.
     */
    private fun showHero(entry: WatchEntry?) {
        if (!::hero.isInitialized) return
        if (hero.current != null) return
        if (entry == null) { window.decorView.post { firstHero() }; return }
        val item = StreamItem(entry.type, entry.key, listOfNotNull(entry.title, entry.subtitle).joinToString("  ·  "), entry.image, null, entry.ext, null, null, note = entry.progressText(), progress = entry.progressFraction(), ratingId = entry.seriesId ?: entry.id)
        heroFollow(R.id.row_continue, item, now = true)
        landOnHero()
    }

    private lateinit var hero: HomeHero
    private lateinit var idle: HomeIdle
    /** The row the hero's title came from (its main button does what OK does in that row). */
    private var heroRow = 0

    /** The rows from top to bottom as they are on screen now. */
    private fun shownRows(): List<RecyclerView> {
        val column = findViewById<android.view.ViewGroup>(R.id.home_rows)
        return (0 until column.childCount).mapNotNull { column.getChildAt(it) as? RecyclerView }.filter { it.visibility == View.VISIBLE && (it.adapter?.itemCount ?: 0) > 0 }
    }

    /**
     * Back on Home with the title's row gone or the title moved: the same title in whichever row shows it now
     * (a Continue card's id is "movie_<id>"), else the first card of the top row. [only]: the title or nothing.
     */
    private fun landElsewhere(key: String?, only: Boolean = false): Boolean {
        val id = key?.substringAfter(':')
        val type = key?.substringBefore(':')
        fun same(it: StreamItem) = id != null && it.type.name == type && (it.id == id || it.id.substringAfter('_') == id || id.substringAfter('_') == it.id)
        for (row in shownRows()) {
            val at = (row.adapter as? ItemAdapter)?.items?.indexOfFirst(::same)?.takeIf { it >= 0 } ?: continue
            row.scrollToPosition(at)
            row.post { (row.layoutManager?.findViewByPosition(at))?.requestFocus() }
            return true
        }
        if (only) return false
        val first = shownRows().firstOrNull() ?: return false
        first.scrollToPosition(0)
        first.post { (first.layoutManager?.findViewByPosition(0) ?: first.getChildAt(0))?.requestFocus() }
        return true
    }

    /** Nothing in progress: the hero takes the first title of the first row. */
    private fun firstHero() {
        if (hero.current != null) return
        val row = shownRows().firstOrNull() ?: return
        val item = (row.adapter as? ItemAdapter)?.items?.firstOrNull() ?: return
        heroFollow(row.id, item, now = true)
        landOnHero()
    }

    /**
     * The highlight starts on the first poster of the first row (the Resume card when something is
     * in progress), unless the remote is already somewhere.
     */
    private fun landOnHero(tries: Int = 0) {
        val f = currentFocus
        if (f != null && f.isShown && f.id != R.id.tile_movies) return
        val row = shownRows().firstOrNull() ?: return
        val card = row.layoutManager?.findViewByPosition(0)
        if (card != null) { card.requestFocus(); findViewById<android.view.ViewGroup?>(R.id.top_bar)?.descendantFocusability = android.view.ViewGroup.FOCUS_AFTER_DESCENDANTS }
        else if (tries < 20) row.postDelayed({ landOnHero(tries + 1) }, 100)
    }

    private fun heroFollow(rowId: Int, item: StreamItem, now: Boolean = false) {
        if (!::hero.isInitialized) return
        heroRow = rowId
        val key = "${item.type.name}:${item.id}"
        val placeholder = Trending.isPlaceholder(item)
        val reason = when (rowId) {
            R.id.row_continue -> "Continue watching"
            R.id.row_new -> "New episodes"
            R.id.row_favorites -> "From My list"
            R.id.row_channels -> "Favourite channel"
            R.id.row_top_rated, R.id.row_top_series -> "Top rated"
            R.id.row_recent, R.id.row_recent_series -> "Recently added"
            R.id.row_fresh -> "New since your last visit"
            R.id.row_picked -> pickedBecause[key]?.takeIf { prefs.pickedWhy } ?: "Picked for you"
            R.id.row_trending -> trendingEntries[trendKey(item)]?.let { "#${it.rank} this week  ·  ${if (placeholder) "Not in your playlist yet" else "In your playlist"}" }
            else -> null
        }
        val content = when {
            // The See all card says where it goes, not "See all" as a title (owner, 29 Nov).
            item.id == "more:top" -> HomeHero.Content(item.copy(name = if (item.type == ContentType.SERIES) "All series" else "All movies"),
                "Top rated  ·  every one, best rated first", "See all", R.drawable.ic_g_arrow_right, details = false, favourite = false)
            item.id.startsWith("more:") -> HomeHero.Content(item, reason, "See all", R.drawable.ic_g_arrow_right, details = false, favourite = false)
            placeholder -> HomeHero.Content(item, reason, "Details", R.drawable.ic_g_info, details = false, favourite = false)
            item.type == ContentType.LIVE -> HomeHero.Content(item, reason, "Watch", details = false, favourite = false)
            rowId == R.id.row_continue -> HomeHero.Content(item, reason, item.note?.takeIf { it.isNotBlank() }?.let { "Resume  ·  $it" } ?: "Resume", favourite = false)
            item.type == ContentType.SERIES -> HomeHero.Content(item, reason, "Episodes", R.drawable.ic_g_episodes, details = false)
            else -> HomeHero.Content(item, reason, "Play")
        }
        hero.show(content, now)
    }

    /** The hero's main button: what OK does on that title in its row; a movie starts straight away. */
    private fun heroMain(item: StreamItem) {
        when {
            item.id.startsWith("more:") -> openTitleOrMore(item)
            Trending.isPlaceholder(item) -> startActivity(MissingTitleActivity.fromTop10(this, item, trendingEntries[trendKey(item)]))
            heroRow == R.id.row_continue -> resume(item.id)
            item.type == ContentType.LIVE -> {
                val list = channelsAdapter.items
                Session.zapList = list
                Session.zapTitle = "Favourites"
                startActivity(PlayerActivity.liveIntent(this, list.indexOfFirst { it.id == item.id }.coerceAtLeast(0)))
            }
            item.type == ContentType.MOVIE -> {
                // Its page opens underneath, so Back from the film lands on the film's page.
                val key = "movie_${item.id}"
                val entry = WatchEntry(key, ContentType.MOVIE, item.id, item.ext, Versions.shownName(item), null, item.image)
                startActivities(arrayOf(DetailsActivity.intent(this, item), PlayerActivity.vodIntent(this, api.movieUrl(item.id, item.ext), Versions.shownName(item), key, prefs.position(key), entry)))
            }
            else -> openTitle(item)
        }
    }

    /**
     * The hero is full while the highlight is in the top bar, on its buttons or in the first row;
     * deeper in the rows it goes compact (name and chips), so two rows fit below it.
     */
    private fun fitHero(now: View?) {
        now ?: return
        // The quick menu is open: the highlight is inside it, and Home stays exactly as it was
        // (it went back to its top and the rows moved behind the menu: owner, 2026-11-15).
        if (quickMenu.isOpen) return
        var v: View? = now
        var row: RecyclerView? = null
        while (v != null) { if (v is RecyclerView && (v.parent as? View)?.id == R.id.home_rows) { row = v; break }; v = v.parent as? View }
        val scroll = findViewById<android.widget.ScrollView>(R.id.home_scroll)
        if (row == null) {
            // A row's own title switch (Movies / Series) keeps the state; anything above the rows is full.
            var inRows = false
            var w: View? = now
            while (w != null) { if (w.id == R.id.home_rows) { inRows = true; break }; w = w.parent as? View }
            if (!inRows) { hero.setCompact(false); scroll.post { scroll.smoothScrollTo(0, 0) } }
            return
        }
        val rows = shownRows()
        val first = row === rows.firstOrNull()
        hero.setCompact(!first)
        // The first row sits right under the full hero, with its title showing.
        if (first) { scroll.post { scroll.smoothScrollTo(0, 0) }; return }
        // Deeper: the row under the remote shows from its own title down, with the top of the
        // next row peeking under it (one row and a peek, as on opening).
        scroll.post {
            scroll.post {
                val column = findViewById<android.view.ViewGroup>(R.id.home_rows)
                val title = column.getChildAt(column.indexOfChild(row) - 1)?.takeIf { it.visibility == View.VISIBLE }
                // The last row lands where every other row does (no slice of the row above left on screen).
                var grew = false
                rows.lastOrNull()?.let { last ->
                    val lastTitle = column.getChildAt(column.indexOfChild(last) - 1)?.takeIf { it.visibility == View.VISIBLE }
                    val need = (scroll.height - (last.bottom - (lastTitle?.top ?: last.top)) - (lastTitle?.let { (it.layoutParams as android.view.ViewGroup.MarginLayoutParams).topMargin } ?: 0))
                        .coerceAtLeast(resources.getDimensionPixelSize(R.dimen.g_s6))
                    if (column.paddingBottom != need) { column.setPadding(column.paddingLeft, column.paddingTop, column.paddingRight, need); grew = true }
                }
                // The row's title at the top, nothing of the row above left showing (no slice, no fade: owner 2026-11-14).
                val target = (title?.top ?: row.top) - (title?.let { (it.layoutParams as android.view.ViewGroup.MarginLayoutParams).topMargin } ?: 0)
                val go = Runnable { if (currentFocus?.let { f -> generateSequence(f) { it.parent as? View }.any { it === row } } == true) scroll.smoothScrollTo(0, target.coerceAtLeast(0)) }
                // After new room is laid out, or the scroll stops short at the old end.
                if (grew) column.post(go) else go.run()
            }
        }
    }

    private fun setupTopBar() {
        findViewById<View>(R.id.tile_home).isActivated = true
        // Pills turn white; they do not rise or grow.
        fun still(v: View) {
            v.setTag(R.id.focus_fx, true)
            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) still(v.getChildAt(i))
        }
        still(findViewById(R.id.top_bar))
        val tint = androidx.core.content.ContextCompat.getColorStateList(this, R.color.g_symbol_tint)
        for (id in intArrayOf(R.id.tile_search, R.id.more_button, R.id.settings_button)) {
            androidx.core.widget.ImageViewCompat.setImageTintList(findViewById(id), tint)
        }
    }

    /** "5,537 channels" under each tile's name (lists come from the device cache). */
    private fun loadCounts() {
        findViewById<TextView?>(R.id.tile_favorites_count)?.text =
            "${ContentType.values().sumOf { prefs.favorites(it).size }} saved"
        val tiles = listOf(
            R.id.tile_live_count to ContentType.LIVE,
            R.id.tile_movies_count to ContentType.MOVIE,
            R.id.tile_series_count to ContentType.SERIES,
        )
        for ((id, type) in tiles) {
            val countView = findViewById<TextView>(id)
            if (countView.text.isNullOrBlank() || countView.text.toString() == "Loading…") countView.text = "Loading…"
            lifecycleScope.launch {
                val drawn = listsSeen
                val label = try {
                    // Works, not copies (Foundations fd1): three copies of one film count once.
                    val list = allStreams(type).await()
                    countLabel(type, if (type == ContentType.LIVE) list.size else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                        Works.count(list, prefs.activeId?.let { Taste.refs(it) })
                    })
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ""
                }
                if (drawn == listsSeen) countView.text = label
            }
        }
    }

    // ---- V3: featured banner ----

    private fun setupFeatured() {
        val banner = findViewById<View?>(R.id.featured) ?: return
        if (!prefs.featuredBanner) return
        banner.clipToOutline = true
        banner.setOnClickListener { featuredItems.getOrNull(featuredIndex)?.let { startActivity(DetailsActivity.intent(this, it.second)) } }
        banner.setOnKeyListener { _, keyCode, event ->
            val step = when (keyCode) {
                android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> 1
                // Side-menu layout: Left goes back to the menu.
                android.view.KeyEvent.KEYCODE_DPAD_LEFT -> if (prefs.homeStyle == Appearance.HOME_SIDE_MENU) 0 else -1
                else -> 0
            }
            if (step == 0 || featuredItems.size < 2) return@setOnKeyListener false
            if (event.action == android.view.KeyEvent.ACTION_DOWN) {
                showFeatured(featuredIndex + step)
                banner.removeCallbacks(rotateFeatured)
                banner.postDelayed(rotateFeatured, 10_000)
            }
            true
        }
        loadFeatured()
    }

    private fun loadFeatured() {
        val banner = findViewById<View?>(R.id.featured) ?: return
        if (!prefs.featuredBanner) return
        lifecycleScope.launch {
            try {
                val drawn = listsSeen
                val movies = allStreams(ContentType.MOVIE).await().filter { it.added > 0 }.sortedByDescending { it.added }.take(5)
                val series = allStreams(ContentType.SERIES).await()
                if (drawn != listsSeen) return@launch
                val newIds = prefs.newEpisodeSeries(series)
                val fresh = series.filter { it.id in newIds }.take(3)
                featuredItems = fresh.map { "New episodes" to it } + movies.map { "Recently added" to it }
                if (featuredItems.isEmpty()) return@launch
                banner.visibility = View.VISIBLE
                // Big tiles layout: tiles → banner → top bar.
                if (prefs.homeStyle == Appearance.HOME_TILES) {
                    listOf(R.id.tile_live, R.id.tile_movies, R.id.tile_series, R.id.tile_search).forEach { findViewById<View>(it).nextFocusUpId = R.id.featured }
                }
                val dots = findViewById<android.widget.LinearLayout>(R.id.featured_dots)
                dots.removeAllViews()
                val d = resources.displayMetrics.density
                repeat(featuredItems.size) {
                    dots.addView(View(this@HomeActivity).apply {
                        layoutParams = android.widget.LinearLayout.LayoutParams((6 * d).toInt(), (4 * d).toInt()).apply { rightMargin = (4 * d).toInt() }
                        setBackgroundResource(R.drawable.bg_avatar)
                    })
                }
                showFeatured(0)
                banner.removeCallbacks(rotateFeatured)
                banner.postDelayed(rotateFeatured, 7_000)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // No banner.
            }
        }
    }

    private fun showFeatured(index: Int) {
        if (featuredItems.isEmpty()) return
        featuredIndex = Math.floorMod(index, featuredItems.size)
        val (kind, item) = featuredItems[featuredIndex]
        findViewById<TextView>(R.id.featured_kind).text = kind
        findViewById<TextView>(R.id.featured_title).text = item.name
        showFeaturedMeta(item)
        // 1.1E: the banner's title is on screen, so its real scores may be asked for now.
        if (Ratings.needsLookup(item.type, item.id)) lifecycleScope.launch {
            Ratings.lookupItem(api, item, onScreen = true) ?: return@launch
            if (featuredItems.getOrNull(featuredIndex)?.second?.id == item.id) showFeaturedMeta(item)
        }
        val image = findViewById<android.widget.ImageView>(R.id.featured_image)
        image.animate().cancel()
        image.alpha = 0f
        image.load(item.image) {
            crossfade(false)
            listener(onSuccess = { _, _ -> image.animate().alpha(0.75f).setDuration(GlintMotion.BANNER_IN).start() })
        }
        val dots = findViewById<android.widget.LinearLayout>(R.id.featured_dots)
        val d = resources.displayMetrics.density
        for (i in 0 until dots.childCount) {
            dots.getChildAt(i).apply {
                layoutParams = layoutParams.apply { width = ((if (i == featuredIndex) 16 else 6) * d).toInt() }
                alpha = if (i == featuredIndex) 1f else 0.45f
            }
        }
    }

    /** Year, genre, kind; real IMDb / Rotten Tomatoes scores first when known, else the provider's ★. */
    private fun showFeaturedMeta(item: StreamItem) {
        val scores = Ratings.known(item.type, item.id)
        val rest = listOfNotNull(
            item.year,
            item.genre,
            if (item.type == ContentType.SERIES) "Series" else "Movie",
        ).joinToString("   ·   ")
        val view = findViewById<TextView>(R.id.featured_meta)
        view.text = if (scores == null) rest else android.text.SpannableStringBuilder()
            .append(RatingBadges.line(this, scores, view.currentTextColor)).append("   ·   ").append(rest)
    }

    /** "New episodes": followed series the provider updated since they were last opened. */
    private var prepareJob: kotlinx.coroutines.Job? = null

    /**
     * While Home is showing, quietly get Movies, Series and Live TV ready (one after another, after
     * a short pause so Home itself appears first). Skipped on TVs short of memory.
     */
    private fun prepareSections() {
        if (prepareJob?.isActive == true || Look.isLightDevice(this)) return
        // fd9: queued behind Home (it sorted the lists into categories while Home was still getting
        // ready behind the start screen, on the same weak processor).
        if (cover != null && !homeShown) {
            if (!prepareQueued) { prepareQueued = true; whenHomeShown { prepareQueued = false; if (!isFinishing) prepareSections() } }
            return
        }
        prepareJob = lifecycleScope.launch {
            kotlinx.coroutines.delay(1500)
            for (type in listOf(ContentType.MOVIE, ContentType.SERIES, ContentType.LIVE)) {
                try {
                    Session.prepare(api, type)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Not reachable now: the section loads as usual when opened.
                }
            }
            // Search's genre tiles too, so its first opening draws them at once (owner, 27 Nov).
            try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { SearchActivity.prepareBrowse(this@HomeActivity, api) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Search makes them itself when opened.
            }
        }
    }

    private var prepareQueued = false

    private var newEpisodesLogged = ""

    /** The new episodes on Home's row, by series id: what OK plays and what the card says. */
    private var freshById: Map<String, NewEpisodes.Fresh> = emptyMap()

    /** The card's lines beside the poster: the logo in place of the name when TMDB has one, how fresh, how many. */
    private fun bindNewEpisode(holder: ItemAdapter.VH, item: StreamItem) {
        val v = holder.itemView
        v.setTag(R.id.focus_fx, true)
        val d = resources.displayMetrics.density
        holder.image.clipToOutline = true
        holder.image.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, o: android.graphics.Outline) = o.setRoundRect(0, 0, view.width, view.height, 11 * d)
        }
        val f = freshById[item.id]
        v.findViewById<TextView>(R.id.fresh)?.text = "\u25CF  " + (f?.let { NewEpisodes.whenText(it.since) } ?: "New")
        v.findViewById<TextView>(R.id.count)?.apply {
            text = if ((f?.count ?: 1) > 1) "${f!!.count} new episodes" else ""
            visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
        }
        val logo = v.findViewById<android.widget.ImageView>(R.id.logo) ?: return
        logo.visibility = View.GONE
        holder.title.visibility = View.VISIBLE
        // A card used again for another series takes only its own logo (review 24 Nov: a late answer for
        // the series before could land on it).
        logo.setTag(R.id.logo, item.id)
        coil.util.CoilUtils.dispose(logo)
        lifecycleScope.launch {
            val url = TitleArt.art(this@HomeActivity, item)?.logoUrl ?: return@launch
            if (logo.getTag(R.id.logo) != item.id) return@launch
            coil.Coil.imageLoader(this@HomeActivity).enqueue(coil.request.ImageRequest.Builder(this@HomeActivity).data(url).target(logo)
                .listener(onSuccess = { _, _ -> if (holder.itemView.isAttachedToWindow && logo.getTag(R.id.logo) == item.id) { logo.visibility = View.VISIBLE; holder.title.visibility = View.GONE } }).build())
        }
    }

    private fun loadNewEpisodes() {
        trackLaunch {
            try {
                val drawn = listsSeen
                val all = allStreams(ContentType.SERIES).await()
                if (drawn != listsSeen) return@trackLaunch
                // The same list as the Series page's row (NewEpisodes: an episode that was not there
                // before, from My list and what you are watching), newest first.
                val fresh = NewEpisodes.cached(this@HomeActivity)
                freshById = fresh.associateBy { it.seriesId }
                val ids = freshById.keys
                val items = fresh.mapNotNull { f -> (all.firstOrNull { it.id == f.seriesId } ?: StreamItem(ContentType.SERIES, f.seriesId, f.name, f.image, null, f.ext, null, null)).copy(note = f.label) }
                // For the report: counts only, never a title.
                val line = "new episodes: ${ids.size} of ${prefs.followedSeriesIds().size} followed series changed since last opened"
                if (line != newEpisodesLogged) { newEpisodesLogged = line; Diag.log("lists", line) }
                newAdapter.newIds = ids
                newAdapter.favorites = prefs.favoriteIds(ContentType.SERIES)
                favoritesAdapter.newIds = ids
                favoritesAdapter.notifyItemRangeChanged(0, favoritesAdapter.itemCount, "new")
                showRow(R.id.row_new, R.id.row_new_title, newAdapter, items)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The row just stays hidden.
            }
        }
    }

    /** "Recently added" movies and series rows, each only when switched on (Settings > Home layout). */
    private fun loadRecentlyAdded() {
        recentRow(ContentType.MOVIE, "recent_movies" !in prefs.homeRowHidden, R.id.row_recent, R.id.row_recent_title, recentAdapter)
        recentRow(ContentType.SERIES, "recent_series" !in prefs.homeRowHidden, R.id.row_recent_series, R.id.row_recent_series_title, recentSeriesAdapter)
    }

    // ---- Package 3 (approved 2026-11-13): Picked for you and Trending this week ----

    private lateinit var pickedAdapter: ItemAdapter
    private lateinit var freshAdapter: ItemAdapter
    private lateinit var trendingAdapter: ItemAdapter
    /** The rows' title boxes: name, the line for the highlighted card, and (when chosen) a Movies / Series switch. */
    private var pickedLine: TextView? = null
    private var trendingLine: TextView? = null
    private var pickedName: TextView? = null
    /**
     * Where the highlight was before its last move. (This is told before a view hears that it has the
     * highlight: noting the new place here made a pill see itself as where the highlight came from.)
     */
    private var highlightWas: View? = null

    /**
     * The highlight came into a row's Movies / Series switch from outside it: it lands on the tab that
     * is on, whichever pill was nearer (landing on the other one switched the row: owner, 2026-11-15).
     * True when it was sent on, so the pill it first touched changes nothing.
     */
    private fun landOnCurrentTab(switch: android.view.ViewGroup, touched: View): Boolean {
        if (highlightWas?.parent === switch) return false
        val current = (0 until switch.childCount).map { switch.getChildAt(it) }.firstOrNull { it.isActivated } ?: return false
        if (current === touched) return false
        touched.post { current.requestFocus() }
        return true
    }

    /**
     * From outside a row's switch only the tab that is on can take the highlight; inside it, both can.
     * So the highlight never touches the other tab on its way in (it flashed there before being sent
     * on: owner, 2026-11-16).
     */
    private fun tidySwitches(now: View?) {
        for (box in listOf(trendingSwitch, pickedSwitch, favTabs)) box?.let { b ->
            val tabs = (0 until b.childCount).map { b.getChildAt(it) }.filter { it.isClickable }
            val inside = now?.parent === b
            val one = tabs.any { it.isActivated }
            for (t in tabs) t.isFocusable = inside || !one || t.isActivated
        }
    }

    /** True while the highlight is on a row's switch (no trailer starts then: nothing is highlighted to preview). */
    private fun onRowSwitch(): Boolean {
        val box = currentFocus?.parent ?: return false
        return box === trendingSwitch || box === pickedSwitch || box === favTabs
    }

    private var pickedSwitch: LinearLayout? = null
    private var trendingSwitch: LinearLayout? = null
    /** The kind of list the Top 10 row shows ("movie" or "tv"), for its rank changes. */
    private var trendKind = "movie"
    /** "TYPE:id" -> why it was picked. */
    private var pickedBecause: Map<String, String?> = emptyMap()
    /** Card id -> its trending entry (titles in the playlist by their own id, the others "tmdb:…"). */
    private var trendingEntries: Map<String, Trending.Entry> = emptyMap()
    /** A Top 10 card's key: kind and id (review, 27 Nov: in Mixed a film and a series can share a provider number). */
    private fun trendKey(item: StreamItem) = "${item.type.name}:${item.id}"
    private var suggestJob: kotlinx.coroutines.Job? = null

    /** The two rows, made like Continue watching's and placed right after it (Arrange rows can move them). */
    private fun addSuggestionRows() {
        val continueTitle = findViewById<TextView>(R.id.row_continue_title)
        val continueRow = findViewById<RecyclerView>(R.id.row_continue)
        val parent = continueRow.parent as? android.view.ViewGroup ?: return
        val d = resources.displayMetrics.density
        var at = parent.indexOfChild(continueRow) + 1
        for ((titleId, rowId) in listOf(R.id.row_fresh_title to R.id.row_fresh, R.id.row_picked_title to R.id.row_picked, R.id.row_trending_title to R.id.row_trending)) {
            val box = LinearLayout(this).apply {
                id = titleId
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                visibility = View.GONE
                layoutParams = LinearLayout.LayoutParams(continueTitle.layoutParams as android.view.ViewGroup.MarginLayoutParams)
            }
            val name = TextView(this).apply {
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, continueTitle.textSize)
                setTextColor(continueTitle.textColors)
                typeface = continueTitle.typeface
                transformationMethod = continueTitle.transformationMethod   // isAllCaps can't be read before Android 9
                letterSpacing = continueTitle.letterSpacing
                text = when (rowId) { R.id.row_picked -> "Picked for you"; R.id.row_fresh -> "New since your last visit"; else -> "Top 10 this week" }
            }
            box.addView(name, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            if (rowId == R.id.row_trending) {
                // Top 10's own switch (approved 2026-11-13): a glass capsule, the chosen one Royal.
                val seg = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setBackgroundResource(R.drawable.bg_g_seg)
                    val p = (3 * d).toInt()
                    setPadding(p, p, p, p)
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = (16 * d).toInt() }
                }
                for ((kind, label) in listOf("MOVIE" to "Movies", "SERIES" to "Series")) seg.addView(TextView(this).apply {
                    tag = kind
                    text = label
                    setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.g_text_label))
                    typeface = androidx.core.content.res.ResourcesCompat.getFont(context, R.font.glint_sans_regular)
                    includeFontPadding = false
                    isFocusable = true
                    isClickable = true
                    setTag(R.id.focus_fx, true)
                    setBackgroundResource(R.drawable.bg_g_seg_item)
                    setTextColor(androidx.core.content.ContextCompat.getColorStateList(context, R.color.g_seg_text))
                    setPadding((16 * d).toInt(), (7 * d).toInt(), (16 * d).toInt(), (7 * d).toInt())
                    isActivated = prefs.trendingKind == kind
                    setOnFocusChangeListener { v, has ->
                        if (!has || prefs.trendingKind == kind) return@setOnFocusChangeListener
                        if (landOnCurrentTab(seg, v)) return@setOnFocusChangeListener
                        prefs.trendingKind = kind
                        askedByUser()
                        for (i in 0 until seg.childCount) seg.getChildAt(i).isActivated = seg.getChildAt(i).tag == kind
                        // Only this row: the rows above it kept being built again (their posters blinked).
                        v.post { loadSuggestions(only = "trending") }
                    }
                    setOnClickListener {
                        val row = this@HomeActivity.findViewById<RecyclerView>(rowId)
                        (row.layoutManager?.findViewByPosition(0) ?: row.getChildAt(0))?.requestFocus()
                    }
                })
                box.addView(seg)
                trendingSwitch = seg
                tidySwitches(currentFocus)
            } else if (prefs.suggestRowsKind == 1 && rowId != R.id.row_fresh) {
                val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
                for ((kind, label) in listOf("MOVIE" to "Movies", "SERIES" to "Series")) chips.addView(TextView(this).apply {
                    tag = kind
                    text = label
                    textSize = 14f
                    isFocusable = true
                    isClickable = true
                    setBackgroundResource(R.drawable.bg_glass_chip_cat)
                    setTextColor(androidx.core.content.ContextCompat.getColorStateList(context, R.color.on_focus_text))
                    setPadding((14 * d).toInt(), (5 * d).toInt(), (14 * d).toInt(), (5 * d).toInt())
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = (12 * d).toInt() }
                    setOnFocusChangeListener { v, has ->
                        if (!has) return@setOnFocusChangeListener
                        val picked = rowId == R.id.row_picked
                        if ((if (picked) prefs.pickedKind else prefs.trendingKind) == kind) return@setOnFocusChangeListener
                        if (landOnCurrentTab(chips, v)) return@setOnFocusChangeListener
                        if (picked) prefs.pickedKind = kind else prefs.trendingKind = kind
                        askedByUser()
                        v.post { loadSuggestions(only = if (picked) "picked" else "trending") }
                    }
                    setOnClickListener {
                        val row = this@HomeActivity.findViewById<RecyclerView>(rowId)
                        (row.layoutManager?.findViewByPosition(0) ?: row.getChildAt(0))?.requestFocus()
                    }
                })
                box.addView(chips)
                pickedSwitch = chips
                tidySwitches(currentFocus)
            }
            val line = TextView(this).apply {
                textSize = 14f
                setTextColor(themeColor(R.attr.appTextSecondary))
                setPadding((14 * d).toInt(), 0, 0, 0)
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            box.addView(line, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            if (rowId == R.id.row_picked) { pickedLine = line; pickedName = name } else trendingLine = line
            val row = RecyclerView(this).apply {
                id = rowId
                visibility = View.GONE
                layoutParams = LinearLayout.LayoutParams(continueRow.layoutParams as android.view.ViewGroup.MarginLayoutParams)
                setPadding(continueRow.paddingLeft, continueRow.paddingTop, continueRow.paddingRight, continueRow.paddingBottom)
                FocusBox.usePadding(this)
            }
            parent.addView(box, at++)
            parent.addView(row, at++)
        }
    }

    /** Fills both rows: Picked for you from what was watched, Trending from TMDB's week (saved for a day). */
    /** [only]: "trending" or "picked" when just that row's switch changed (the others are left alone). */
    private fun loadSuggestions(only: String? = null) {
        if (!::pickedAdapter.isInitialized) return
        // A switch pressed while the rows are still being filled: everything is asked again, or the other
        // rows of that round would stay empty (fd31).
        val only = only.takeIf { suggestJob?.isActive != true }
        suggestJob?.cancel()
        suggestJob = trackLaunch {
            try {
                val drawn = listsSeen
                val movies = allStreams(ContentType.MOVIE).await()
                val series = allStreams(ContentType.SERIES).await()
                if (drawn != listsSeen) return@trackLaunch
                val mixed = prefs.suggestRowsKind == 0
                for ((box, kind) in listOf(pickedSwitch to prefs.pickedKind, trendingSwitch to prefs.trendingKind)) box?.let { b ->
                    for (i in 0 until b.childCount) b.getChildAt(i).isActivated = b.getChildAt(i).tag == kind
                }
                tidySwitches(currentFocus)
                if (only == null) {
                    if ("fresh" !in prefs.homeRowHidden) {
                        val fresh = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { freshCards(movies, series) }
                        if (fresh != null) showRow(R.id.row_fresh, R.id.row_fresh_title, freshAdapter, fresh)
                    } else showRow(R.id.row_fresh, R.id.row_fresh_title, freshAdapter, emptyList())
                }
                // Top 10 before Picked for you: it only needs which copies are one title (quick); the
                // picks need the notebook's full facts (seconds on a cold start).
                if (only != null && only != "trending") Unit
                else if ("trending" !in prefs.homeRowHidden && Tmdb.hasKey) {
                    // Mixed (Settings): one list of both, without the switch.
                    val kind = if (prefs.trendingMixed) "all" else if (prefs.trendingKind == "SERIES") "tv" else "movie"
                    trendingSwitch?.visibility = if (prefs.trendingMixed) View.GONE else View.VISIBLE
                    trendKind = kind
                    val cards = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        val list = Trending.list(this@HomeActivity, kind)
                        val d = prefs.activeId?.let { Taste.refs(it) }
                        // The playlist's titles by work (the first copy of each).
                        val wanted = list.map { e -> "tmdb/${if (e.trend.type == ContentType.MOVIE) "movie" else "show"}/${e.trend.id}" }.toHashSet()
                        val firsts = (movies + series).filter { s -> Taste.refOf(d, s)?.let { it in wanted } == true }.distinctBy { Taste.refOf(d, it) }
                        val byRef = Taste.cards(this@HomeActivity, firsts, movies + series, d).associateBy { Taste.refOf(d, it)!! }
                        list.map { e -> (byRef["tmdb/${if (e.trend.type == ContentType.MOVIE) "movie" else "show"}/${e.trend.id}"] ?: Trending.placeholder(e)) to e }
                    }
                    trendingEntries = cards.associate { trendKey(it.first) to it.second }
                    // The row must match its switch: when it shows the other kind (drawn from the saved
                    // copy of Home, made while the other tab was on), it changes at once, never held.
                    val wanted = if (kind == "tv") ContentType.SERIES else ContentType.MOVIE
                    if (kind != "all" && trendingAdapter.items.firstOrNull()?.let { it.type != wanted } == true) askedByUser()
                    showRow(R.id.row_trending, R.id.row_trending_title, trendingAdapter, cards.take(10).map { it.first })
                } else showRow(R.id.row_trending, R.id.row_trending_title, trendingAdapter, emptyList())
                if (only != null && only != "picked") Unit
                else if ("picked" !in prefs.homeRowHidden) {
                    val kind = if (mixed) null else ContentType.valueOf(prefs.pickedKind)
                    val picks = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { Taste.picked(this@HomeActivity, movies, series, kind) }
                    pickedBecause = picks.list.associate { "${it.item.type.name}:${it.item.id}" to it.because }
                    pickedName?.text = if (picks.personal) "Picked for you" else "Top picks for you"
                    showRow(R.id.row_picked, R.id.row_picked_title, pickedAdapter, picks.list.map { it.item })
                } else showRow(R.id.row_picked, R.id.row_picked_title, pickedAdapter, emptyList())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The rows just stay as they were.
            }
        }
    }

    /**
     * New since your last visit (Package 4, item 2, approved 2026-11-13): movies and series that were not
     * in the playlist at the previous visit (at least a day back); copies of titles already there don't
     * count; best rated first, 40 at most, then "and N more" (opens Movies newest first). Null on the
     * first visit. Titles watched for ("Watch for it", [MissingTitle]) that have arrived stand first.
     * Off the main thread.
     */
    private fun freshCards(movies: List<StreamItem>, series: List<StreamItem>): List<StreamItem>? {
        val pl = prefs.activeId ?: return null
        val d = Taste.refs(pl)
        val waited = runCatching { MissingTitle.arrivedCards(this, movies + series, d) }.getOrDefault(emptyList())
        val added = HomeSnapshot.newSinceLastVisit(this, pl, movies, series) ?: return waited.takeIf { it.isNotEmpty() }?.let { Taste.cards(this, it, movies + series, d) }
        if (added.isEmpty() && waited.isEmpty()) return emptyList()
        val addedIds = added.mapTo(HashSet()) { "${it.type.name}:${it.id}" }
        // Works the playlist already had (another copy of the same film is not new).
        val oldRefs = (movies + series).filter { "${it.type.name}:${it.id}" !in addedIds }.mapNotNullTo(HashSet()) { Taste.refOf(d, it) }
        val fresh = added.filter { s -> Taste.refOf(d, s)?.let { it !in oldRefs } ?: true }
            .let { Taste.oneEach(it, d) }
            .sortedWith(compareByDescending<StreamItem> { Ratings.scoreOf(it) }.thenByDescending { it.added })
            .let { MissingTitle.waitedFirst(waited, it) { s -> Taste.refOf(d, s) ?: "${s.type.name}:${s.id}" } }
        val shown = Taste.cards(this, fresh.take(40), movies + series, d)
        if (fresh.size <= 40) return shown
        val more = fresh.size - 40
        val kind = if (fresh.drop(40).count { it.type == ContentType.SERIES } > more / 2) ContentType.SERIES else ContentType.MOVIE
        return shown + StreamItem(kind, "more:fresh", "and $more more", null, null, null, null, null)
    }

    /** On the highlighted card of Picked for you: why it is there (Settings can turn this off). */
    private fun showPickedWhy(item: StreamItem) {
        val why = pickedBecause["${item.type.name}:${item.id}"]
        // The hero says why (its reason line).
        pickedLine?.text = ""
        if (false) android.util.Log.v("Home", why.orEmpty())
    }

    /** On the highlighted card of Trending: its place this week, and whether the playlist has it. */
    private fun showTrendLine(item: StreamItem) {
        val e = trendingEntries[trendKey(item)] ?: return
        val missing = Trending.isPlaceholder(item)
        // The hero says it now (its reason line); the row's own title stays plain.
        trendingLine?.text = ""
        if (false) android.util.Log.v("Home", "${e.rank} $missing")
    }

    /** Leaving a row: its line empties. */
    private fun clearSuggestionLines(now: View?) {
        fun inside(id: Int): Boolean {
            var v: View? = now
            while (v != null) { if (v.id == id) return true; v = v.parent as? View }
            return false
        }
        if (!inside(R.id.row_picked)) pickedLine?.text = ""
        if (!inside(R.id.row_trending)) trendingLine?.text = ""
    }

    /**
     * Top 10 card: its place as a big outlined number; a small dark circle with a tick (in the
     * playlist) or a cross (not yet). Green tick or red cross (owner, 2026-11-14); a title not in the playlist is also dimmed.
     */
    private fun markTrending(vh: ItemAdapter.VH, item: StreamItem) {
        val frame = vh.image.parent as? android.widget.FrameLayout ?: return
        val d = resources.displayMetrics.density
        val missing = Trending.isPlaceholder(item)
        vh.itemView.findViewById<OutlineNumberView?>(R.id.rank)?.apply {
            number = trendingEntries[trendKey(item)]?.rank ?: (vh.bindingAdapterPosition + 1)
            dim = missing
        }
        vh.image.alpha = if (missing) 0.45f else 1f
        val mark = frame.findViewWithTag<android.widget.ImageView>("trend_mark") ?: android.widget.ImageView(this).also { m ->
            m.tag = "trend_mark"
            val pad = (4 * d).toInt()
            m.setPadding(pad, pad, pad, pad)
            m.background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setStroke(d.toInt().coerceAtLeast(1), 0x40FFFFFF)
            }
            frame.addView(m, android.widget.FrameLayout.LayoutParams((22 * d).toInt(), (22 * d).toInt(), android.view.Gravity.TOP or android.view.Gravity.END).apply {
                rightMargin = (6 * d).toInt(); topMargin = (6 * d).toInt()
            })
        }
        mark.setImageResource(if (missing) R.drawable.ic_g_close else R.drawable.ic_g_check)
        // Green: in your playlist; red: not yet (owner, 2026-11-14: easier to see than dark circles).
        (mark.background as? android.graphics.drawable.GradientDrawable)?.setColor(
            androidx.core.content.ContextCompat.getColor(this, if (missing) R.color.g_mark_missing else R.color.g_mark_have),
        )
        mark.setColorFilter(0xFFFFFFFF.toInt())
        // How it moved since last week: a small dark pill at the bottom-left; quiet grey, NEW a little brighter.
        val change = trendingEntries[trendKey(item)]?.let { Trending.change(this, trendKind, it) }
        val label = frame.findViewWithTag<TextView>("trend_change") ?: TextView(this).also { t ->
            t.tag = "trend_change"
            t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
            t.typeface = androidx.core.content.res.ResourcesCompat.getFont(this, R.font.glint_sans_regular)
            t.includeFontPadding = false
            t.setPadding((7 * d).toInt(), (3 * d).toInt(), (7 * d).toInt(), (3 * d).toInt())
            t.background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 99 * d
                setColor(0xBF0A0C10.toInt())
                setStroke(d.toInt().coerceAtLeast(1), 0x40FFFFFF)
            }
            frame.addView(t, android.widget.FrameLayout.LayoutParams(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.BOTTOM or android.view.Gravity.START).apply { leftMargin = (6 * d).toInt(); bottomMargin = (6 * d).toInt() })
        }
        // Premium pass pp6 (approved 28 Nov): an unchanged rank shows nothing (no "–" pill); NEW, up and down stay.
        label.visibility = if (change == null || change == "–") View.GONE else View.VISIBLE
        // b9: up and down are the arrow symbols, not the text "▲" / "▼".
        val arrow = when (change?.firstOrNull()) { '▲' -> R.drawable.ic_g_arrow_up; '▼' -> R.drawable.ic_g_arrow_down; else -> 0 }
        label.text = if (arrow != 0) change!!.substring(1) else change
        label.setTextColor(if (change == "NEW") 0xFFF2F4F8.toInt() else 0xFFAEB6C4.toInt())
        label.setCompoundDrawablesRelative(if (arrow == 0) null else androidx.core.content.ContextCompat.getDrawable(this, arrow)?.mutate()?.apply {
            setTint(0xFFAEB6C4.toInt()); val px = (12 * resources.displayMetrics.density).toInt(); setBounds(0, 0, px, px)
        }, null, null, null)
        label.compoundDrawablePadding = (2 * resources.displayMetrics.density).toInt()
    }

    /** Hold OK in Picked for you: "Not interested" takes it away, and alike titles get fewer points. */
    private fun askNotInterested(item: StreamItem) {
        GlintWindow.choices(this, Versions.shownName(item), null, listOf("Not interested" to {
            val key = "${item.type.name}:${item.id}"
            prefs.addNotInterested(key)
            Taste.forget()
            askedByUser() // the card leaves now, never held for later (showRow)
            loadSuggestions()
            // Hold = second action + a message with Undo (owner, 4 Dec b_round2).
            MessagePill.showWithUndo(this, "Picked for you will show fewer titles like this", R.drawable.ic_g_eye_off) {
                prefs.removeNotInterested(key)
                Taste.forget()
                askedByUser()
                loadSuggestions()
            }
        }))
    }

    /** Top rated movies and Top rated series (1.1E): IMDb 7.5 and up from saved scores; 6 titles at least, 100 at most. */
    private fun loadTopRated() {
        if (!::topSeriesAdapter.isInitialized) return
        topRow(ContentType.MOVIE, "top_movies", R.id.row_top_rated, R.id.row_top_rated_title, topRatedAdapter)
        topRow(ContentType.SERIES, "top_series", R.id.row_top_series, R.id.row_top_series_title, topSeriesAdapter)
    }

    private fun topRow(type: ContentType, key: String, rowId: Int, titleId: Int, adapter: ItemAdapter) {
        if (key in prefs.homeRowHidden || !Ratings.showScores) {
            showRow(rowId, titleId, adapter, emptyList())
            return
        }
        trackLaunch {
            try {
                val drawn = listsSeen
                val all = allStreams(type).await()
                if (drawn != listsSeen) return@trackLaunch
                // Up to 100 (owner, 2026-11-13); copies of one film (HD, 4K, dubbed) take one place.
                val top = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    val d = prefs.activeId?.let { Taste.refs(it) }
                    // 40 on Home (owner, 2026-11-14: few scroll further on a TV), then See all.
                    val ranked = Taste.oneEach(Ratings.topRated(all, 400), d)
                    Taste.cards(this@HomeActivity, ranked.take(40), all, d) +
                        (if (ranked.size > 40) listOf(StreamItem(type, "more:top", "See all", null, null, null, null, null)) else emptyList())
                }
                adapter.favorites = prefs.favoriteIds(type)
                showRow(rowId, titleId, adapter, if (top.size >= 7) top else emptyList())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The row just stays hidden.
            }
        }
    }

    private fun recentRow(type: ContentType, shown: Boolean, rowId: Int, titleId: Int, adapter: ItemAdapter) {
        if (!shown) {
            showRow(rowId, titleId, adapter, emptyList())
            return
        }
        trackLaunch {
            try {
                // Series: newest by when the provider last changed them (a new episode moves one up).
                val drawn = listsSeen
                val all = allStreams(type).await()
                if (drawn != listsSeen) return@trackLaunch
                // One card per title (owner's rule): copies of one film (HD, 4K, dubbed) take one place.
                val recent = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    val d = prefs.activeId?.let { Taste.refs(it) }
                    val newest = all.filter { it.added > 0 }.sortedByDescending { it.added }
                    Taste.cards(this@HomeActivity, Taste.oneEach(newest, d).take(25), all, d)
                }
                adapter.favorites = prefs.favoriteIds(type)
                showRow(rowId, titleId, adapter, recent)
                if (!rowsReadyLogged && recent.isNotEmpty()) {
                    rowsReadyLogged = true
                    Diag.ready("Home", "recently added rows", openedAt)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The row just stays hidden.
            }
        }
    }

    private fun resume(key: String) {
        val entry = (prefs.continueWatching(ContentType.MOVIE) + prefs.continueWatching(ContentType.SERIES))
            .firstOrNull { it.key == key } ?: return
        resumeWatching(entry, api, withList = true)
    }

    /** Throw away the lists saved on the device so everything reloads from the server. */
    private fun refreshLists() {
        api.clearListCache()
        Session.streamCache.clear()
        Session.categoryCache.clear()
        allLists.clear()
        showToast(this, "Lists will reload from the provider", Toast.LENGTH_SHORT)
        loadCounts()
        loadRecentlyAdded()
    }

    private fun showAccount() {
        val info = Session.userInfo
        val host = api.account.base.substringAfter("://")
        val playlistName = prefs.activePlaylist?.name ?: host
        // Top bar: playlist chip and expiry chip.
        findViewById<TextView>(R.id.playlist_name).text = playlistName
        Appearance.bindAvatar(findViewById(R.id.playlist_initial), prefs, prefs.activePlaylist?.id ?: host, playlistName, letterSizeSp = 14f, emojiSizeSp = 16f)
        findViewById<TextView>(R.id.expiry_chip).apply {
            val exp = info?.expDate
            text = if (exp != null) "Expires " + SimpleDateFormat("MMM yyyy", Locale.getDefault()).format(Date(exp * 1000)) else "No expiry date"
            visibility = if (info == null) View.GONE else View.VISIBLE
        }
        if (info == null) {
            accountView.text = "$playlistName  ·  ${api.account.username} @ $host"
            return
        }
        val expiry = info.expDate?.let { formatDate(it) } ?: "Unlimited"
        val connections = "${info.activeCons ?: "0"} / ${info.maxConnections ?: "?"}"
        accountView.text = "$playlistName  ·  ${api.account.username} @ $host\n" +
            "Status: ${info.status ?: "Unknown"}   ·   Expires: $expiry   ·   Connections: $connections"
        showExpiryWarning(info.expDate)
    }

    /** Warn when the subscription ends within a week (banner, plus a one-time dialog per launch). */
    private fun showExpiryWarning(expDate: Long?) {
        if (expDate == null) {
            expiryWarning.visibility = View.GONE
            return
        }
        val daysLeft = ((expDate * 1000 - System.currentTimeMillis()) / 86_400_000L).toInt()
        if (daysLeft > 7) {
            expiryWarning.visibility = View.GONE
            return
        }
        val text = when {
            daysLeft <= 0 -> "Your subscription ends today (${formatDate(expDate)}). Renew it to keep watching."
            daysLeft == 1 -> "Your subscription ends tomorrow (${formatDate(expDate)})."
            else -> "Your subscription ends in $daysLeft days (${formatDate(expDate)})."
        }
        // Our info symbol in amber, not the "⚠" glyph (design rule b9, 29 Nov).
        expiryWarning.text = Glint.symbolText(this, R.drawable.ic_g_info, "   $text", (expiryWarning.textSize * 1.05f).toInt(), 0xFFE0A340.toInt())
        expiryWarning.visibility = View.VISIBLE
        if (!expiryShown) {
            expiryShown = true
            GlintWindow.notice(this, "Subscription ending soon", text, symbol = R.drawable.ic_g_info)
        }
    }

    companion object {
        /** Opened from the start screen: keep the Glint word over Home until its pictures are in. */
        const val EXTRA_SPLASH = "splash"
        private const val SHOWN_WITHOUT_COVER_MS = 2_500L
        /**
         * Lengths found in the library for Continue watching entries whose file gave none
         * ("playlist:key" -> ms), in memory only: the next Home draws their line at once.
         */
        private val foundLengths = java.util.concurrent.ConcurrentHashMap<String, Long>()
        private const val MAX_COVER_MS = 8_000L
        /** The first time: at most this long for the lists to come (a big playlist on slow internet). */
        private const val FIRST_TIME_MAX_MS = 180_000L
        /** The start screen's hand-off to Home (real time). */
        private const val HANDOFF_MS = 1_200L
        /** Between two rows filled or refreshed after the hand-off: time for a frame or two and the remote. */
        private const val ROW_STEP_MS = 60L
        /** After Home is shown, no heavy redraw until the hand-off is over. */
        private const val HANDOFF_QUIET_MS = 1_700L
        /** A row change this soon after the user asked for one is theirs (the lists it needs may take a moment). */
        private const val USER_ASKED_MS = 8_000L
        /** The word's glide, and when the dark starts to lift (as the glide slows to its landing). */
        private const val GLIDE_MS = GlintMotion.LOGO_GLIDE
        private const val LIFT_AT_MS = 600L
        /** Back from another app: how long the Glint word shows before its hand-off. */
        private const val RETURN_WORD_MS = 700L
        /** Each step of "Getting Home ready" stays at least this long, so it can be read. */
        private const val STEP_MIN_MS = 900L
        /** The first time: how long after the lists Home waits for its row loaders, at most. */
        private const val LOADERS_MAX_MS = 12_000L
        /** Home counts as finished once no row has changed for this long. */
        private const val STILL_MS = 700L
    }
}
