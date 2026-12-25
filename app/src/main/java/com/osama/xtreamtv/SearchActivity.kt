package com.osama.xtreamtv

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.osama.xtreamtv.SearchUi.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Search (Glint 3.0, approved 27 Nov, pictures in .uitest/mockups/search): the frosted bar the width of the page
 * with Speak inside, the TV's own keyboard (the page slides up, Package 5), then:
 *  - before typing: recent searches (Clear; hold OK removes one), Recently viewed, Browse tiles (Top 10, genres
 *    with their three top posters, On TV now); opened from the guide, what is on now and soon;
 *  - while typing (results settle 0.25 s after the last key): filter pills with real counts (an empty group dimmed),
 *    the top result (a channel number goes to that channel; a live match beats an old title with the same word; a
 *    clear first and last name brings the person card), Movies, Series, Channels, On TV (Find a show) and People
 *    (always after Movies and Series), the typed letters in white, the year and kind under every name, started and
 *    watched marks; hold OK on a title = Favourite;
 *  - nothing found: what to try, Did you mean, what is on TV now, Recently viewed.
 * Back from the results goes up to the bar; the results stay as they are.
 */
class SearchActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(Look.wrap(newBase))

    companion object {
        private const val EXTRA_ON_TV = "on_tv"
        /** [onTv]: opened from the TV guide's Find a show, On TV chosen. */
        fun intent(context: Context, onTv: Boolean = false): Intent = Intent(context, SearchActivity::class.java).putExtra(EXTRA_ON_TV, onTv)

        private const val SETTLE_MS = 300L   // owner, 28 Nov: wait a little longer after the last letter
        private const val ROW = 30
        private const val GROUP_MAX = 120
        private const val PEOPLE_ROW = 10
        /** The most people one search asks the library for. */
        private const val PEOPLE_MOST = 200
        /** The genre tiles of the last opening, kept while the lists stay the same (the next opening draws at once). */
        private var kept: List<GenreTile>? = null
        private var keptKey: String? = null
        /** The TV is short of memory: the prepared tiles go (made again at the next opening). */
        fun release() { kept = null; keptKey = null; keptNames = null; keptNamesKey = null }

        /**
         * Made on Home, quietly, after Movies, Series and Live TV are ready (owner, 27 Nov: the genre tiles took
         * about 3 s the first time Search opened on the TV). The same key as Search's own, so Search draws them at once.
         */
        /** Every name each work is known by, folded (titles, original, translations, alternative titles), by work. */
        @Volatile private var keptNames: Map<String, List<String>>? = null
        @Volatile private var keptNamesKey: String? = null

        /** Read once per playlist and kept (Search's "any name" finds one work, owner 28 Nov). */
        private val namesLock = Any()

        /** When the indexes were last brought up to date: again after 15 minutes (works newly on the playlists, 4 Dec). */
        @Volatile private var indexesAt = 0L

        /** Search's two word indexes (names, people) brought up to date, once a run; off the screen's thread. */
        fun prepareIndexes() = synchronized(namesLock) {
            if (indexesAt != 0L && android.os.SystemClock.elapsedRealtime() - indexesAt < 15 * 60_000L) return
            runCatching { val ms = Ratings.db.syncNameSearch(); if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintSearch", "names index: ${if (ms == 0L) "ready" else "filled in $ms ms"}") }
            runCatching { val n = Ratings.db.syncPeopleSearch(); if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintSearch", "people index: $n added") }
            indexesAt = android.os.SystemClock.elapsedRealtime()
        }

        suspend fun prepareBrowse(context: android.content.Context, api: XtreamApi) {
            prepareIndexes()
            val prefs = Prefs(context)
            val lib = ContentType.values().flatMap { Session.all(api, it) }
            val facts = runCatching { TitleFilter.facts(context) }.getOrDefault(emptyMap())
            val key = "${prefs.activeId}:${lib.size}:${facts.size}"
            if (keptKey == key) return
            val made = browseData(lib, facts)
            kept = made; keptKey = key
            keep(context, prefs.activeId, made, lib)
        }

        /** Kept for the next opening too, after a restart (step 3 piece 4). Off the screen's thread. */
        private fun keep(context: android.content.Context, pl: String?, made: List<GenreTile>, lib: List<StreamItem>) {
            if (pl == null || made.isEmpty() || !Ratings.loaded) return
            PageSnapshot.saveBrowse(context, pl, PageSnapshot.Browse(made.map { PageSnapshot.Genre(it.name, it.films, it.series, it.posters) }, lib.count { it.type == ContentType.LIVE }))
        }

        private fun browseData(lib: List<StreamItem>, facts: Map<String, TitleFilter.Fact>): List<GenreTile> {
            val arabicOf = mapOf("دراما" to "Drama", "كوميديا" to "Comedy", "كوميدي" to "Comedy", "اكشن" to "Action", "أكشن" to "Action", "رعب" to "Horror",
                "رومانسي" to "Romance", "رومانسية" to "Romance", "جريمة" to "Crime", "مغامرة" to "Adventure", "مغامرات" to "Adventure", "خيال علمي" to "Science Fiction",
                "عائلي" to "Family", "رسوم متحركة" to "Animation", "تاريخ" to "History", "تاريخي" to "History", "حرب" to "War", "حربي" to "War", "موسيقى" to "Music",
                "وثائقي" to "Documentary", "غموض" to "Mystery", "إثارة" to "Thriller", "اثارة" to "Thriller", "فانتازيا" to "Fantasy", "خيال" to "Fantasy")
            val other = mapOf("acción" to "Action", "accion" to "Action", "azione" to "Action", "aventure" to "Adventure", "aventura" to "Adventure",
                "avventura" to "Adventure", "animación" to "Animation", "animazione" to "Animation", "comedia" to "Comedy", "commedia" to "Comedy",
                "comédie" to "Comedy", "drame" to "Drama", "dramma" to "Drama", "terror" to "Horror", "horreur" to "Horror", "orrore" to "Horror",
                "ciencia ficción" to "Science Fiction", "science-fiction" to "Science Fiction", "fantascienza" to "Science Fiction", "sci-fi" to "Science Fiction",
                "fantasía" to "Fantasy", "fantastique" to "Fantasy", "romántico" to "Romance", "crimen" to "Crime", "policier" to "Crime",
                "documental" to "Documentary", "documentaire" to "Documentary", "documentario" to "Documentary", "familia" to "Family", "famille" to "Family",
                "historia" to "History", "histoire" to "History", "guerra" to "War", "guerre" to "War", "bélica" to "War", "misterio" to "Mystery", "mystère" to "Mystery",
                "música" to "Music", "musique" to "Music", "suspense" to "Thriller", "enfants" to "Kids")
            val standard = listOf("Action", "Adventure", "Animation", "Comedy", "Crime", "Documentary", "Drama", "Family", "Fantasy", "History", "Horror",
                "Kids", "Music", "Mystery", "Romance", "Science Fiction", "Thriller", "War", "Western", "Reality", "Soap", "Talk", "News", "TV Movie")
            val byLower = standard.associateBy { it.lowercase() }
            val cache = HashMap<String, String?>()
            fun english(g: String): String? = cache.getOrPut(g) { val n = g.trim(); arabicOf[n] ?: other[n.lowercase()] ?: byLower[n.lowercase()] }
            val films = HashMap<String, LinkedHashSet<StreamItem>>()
            val series = HashMap<String, LinkedHashSet<StreamItem>>()
            // One place per work, as the Movies and Series pages count (TV 4 Dec: Search said "Action, 5,980 movies",
            // the Movies page 3,582: every copy of a film was counted here).
            val works = HashSet<String>()
            for (item in lib) {
                if (item.type == ContentType.LIVE) continue
                val fact = facts["${item.type.name}:${item.id}"] ?: continue
                if (!works.add("${item.type.name}:${fact.ref}")) continue
                val genres = fact.genres
                val into = if (item.type == ContentType.MOVIE) films else series
                for (g in genres) english(g)?.let { en -> into.getOrPut(en) { LinkedHashSet() }.add(item) }
            }
            fun score(s: StreamItem) = facts["${s.type.name}:${s.id}"]?.imdb ?: 0f
            // A title's poster on one tile only (owner, 27 Nov: the same famous titles led Action, Adventure and Fantasy):
            // smaller genres choose first, so a genre with few titles still finds three of its own.
            val names = (films.keys + series.keys).toList()
            val used = HashSet<String>()
            val posters = HashMap<String, List<String>>()
            for (g in names.sortedBy { films[it].orEmpty().size + series[it].orEmpty().size }) {
                val ranked = (films[g].orEmpty().asSequence() + series[g].orEmpty().asSequence()).sortedByDescending { score(it) }
                val picked = ArrayList<String>(3)
                for (s in ranked) {
                    val url = Ratings.posterFor(s) ?: s.image ?: continue
                    val key = facts["${s.type.name}:${s.id}"]?.ref ?: url
                    if (key in used) continue
                    used += key; picked += url
                    if (picked.size == 3) break
                }
                posters[g] = picked
            }
            return names.sortedBy { it.lowercase() }.map { g -> GenreTile(g, films[g].orEmpty().size, series[g].orEmpty().size, posters[g].orEmpty()) }
        }

        /** Words that start many names: they never make a live programme the top result. */
        private val COMMON_WORDS = setOf("the", "and", "of", "al", "el", "la", "le", "les", "de", "des", "du", "die", "der", "das", "los", "las", "il", "ال", "في", "من")
    }

    private enum class Filter(val label: String) { ALL("All"), MOVIES("Movies"), SERIES("Series"), CHANNELS("Channels"), ON_TV("On TV"), PEOPLE("People") }

    /** A programme found in the guide, with the channel it is on. */
    private class OnTv(val channel: StreamItem, val p: Guide.Programme, val kind: GuideGridView.Kind?)

    private sealed class Top {
        class Title(val item: StreamItem) : Top()
        class Channel(val item: StreamItem, val now: Guide.Programme?) : Top()
        class Live(val hit: OnTv) : Top()
        class Person(val p: RatingsDb.FoundPerson) : Top()
    }

    private lateinit var api: XtreamApi
    private lateinit var query: EditText
    private lateinit var body: LinearLayout
    private lateinit var filters: LinearLayout
    private lateinit var scroll: View
    private lateinit var topBar: GlintTopBar
    private val prefs by lazy { Prefs(this) }
    private val clock get() = Clock.fmt()

    private var library: List<StreamItem>? = null
    private var found: Map<ContentType, List<StreamItem>> = emptyMap()
    private var people: List<RatingsDb.FoundPerson> = emptyList()
    private var onTv: List<OnTv> = emptyList()
    /** The results take the highlight once drawn (a recent search, Did you mean, the keyboard's Search key, Speak). */
    private var focusResults = false
    /** What the "nothing found" page shows, worked out with the search, off the screen's thread (review, 27 Nov). */
    private var nearWords: List<String> = emptyList()
    private var liveNow: List<OnTv> = emptyList()
    /** The guide view's drawing, so an older one never lands on a newer page. */
    private var guideGen = 0
    private var top: Top? = null
    private var filter = Filter.ALL
    private var searchJob: Job? = null
    private var shownText = ""
    private var facts: Map<String, TitleFilter.Fact> = emptyMap()
    /** Every name of each work (folded) and each work's copies in the playlist. */
    private var namesOf: Map<String, List<String>> = emptyMap()
    private var copiesOf: Map<String, List<StreamItem>> = emptyMap()
    /** The last search's text (folded) and what answered it: a longer text only looks among those (each letter quicker). */
    @Volatile private var poolOf: Pair<String, IntArray>? = null
    private val dimSlow = Runnable { body.animate().alpha(0.45f).setDuration(GlintMotion.SEARCH_DIM).start(); filters.animate().alpha(0.45f).setDuration(GlintMotion.SEARCH_DIM).start() }
    /** Each item's names folded once (aligned with [library]): its own, TMDB's English one, every name of its work. */
    private var nameIndex: Array<Array<String>>? = null
    private var refIndex: Array<String?> = emptyArray()
    private var indicesOfRef: Map<String, List<Int>> = emptyMap()
    /** The last search's best score for each title found: the top result is the best match by any of its names. */
    private var scoreOf: Map<String, Int> = emptyMap()
    private fun scoreKey(s: StreamItem) = facts["${s.type.name}:${s.id}"]?.ref ?: "${s.type.name}:${s.id}" 
    private var channelByGuide: Map<String, StreamItem> = emptyMap()
    private var categoryNames: Map<String, String> = emptyMap()
    private var marksWatched: Set<String> = emptySet()
    private var marksStarted: Map<String, Float> = emptyMap()
    private var fromGuide = false

    // ---- Voice (kept from 2.x: listened to inside the app, words appear in the bar as you speak) ----
    private var recognizer: android.speech.SpeechRecognizer? = null
    private var listening = false
    private lateinit var bars: List<View>
    private var micPill: TextView? = null

    private val askMic = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startListening() else showToast(this, "Allow the microphone to search by voice", Toast.LENGTH_LONG)
    }
    private val speechWindow = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { result ->
        showListening(false)
        val words = result.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (result.resultCode == RESULT_OK && !words.isNullOrBlank()) useWords(words, final = true)
    }

    /** Back: stops listening; from the results, up to the bar (the results stay); else leaves. */
    private val back = object : androidx.activity.OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            when {
                listening -> stopListening()
                currentFocus != null && currentFocus !== query && (isInBody(currentFocus) || isIn(currentFocus, filters)) -> { closeKeyboard(); query.requestFocus(); scrollTo(0) }
                else -> { isEnabled = false; onBackPressedDispatcher.onBackPressed() }
            }
        }
    }

    private fun isIn(v: View?, parent: View): Boolean {
        var p: View? = v
        while (p != null) { if (p === parent) return true; p = p.parent as? View }
        return false
    }

    private fun isInBody(v: View?): Boolean {
        var p: View? = v
        while (p != null) { if (p === body) return true; p = p.parent as? View }
        return false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (BuildConfig.GLINT_TEST) MainSampler.register(this)
        api = Session.api(this) ?: return goToLogin()
        Appearance.apply(this)
        setContentView(R.layout.activity_g_search)
        // The keyboard waits for OK on the bar (owner, 27 Nov); the bar stays above it by KeyboardGuard.
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
        topBar = GlintTopBar(this, ContentType.MOVIE, search = true)
        query = findViewById(R.id.search_query)
        body = findViewById(R.id.search_body)
        filters = findViewById(R.id.search_filters)
        scroll = findViewById(R.id.search_scroll)
        fromGuide = intent.getBooleanExtra(EXTRA_ON_TV, false)
        if (fromGuide) { filter = Filter.ON_TV; query.hint = "Programmes on TV" }
        // Package 5, item 3: the bar stays above the TV's keyboard.
        query.post { KeyboardGuard.attach(window, findViewById<ViewGroup>(android.R.id.content).getChildAt(0), listOf(query)) }
        buildBarEnd()
        // The keyboard opens when OK is pressed on the bar, never when the highlight
        // only comes back to the bar (owner, 27 Nov: Back from a row opened it).
        query.showSoftInputOnFocus = false
        query.setOnClickListener { openKeyboard() }
        query.doAfterTextChanged { scheduleSearch() }
        query.setOnEditorActionListener { v, _, _ ->
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(v.windowToken, 0)
            prefs.noteSearch(query.text.toString())
            // The results are there already: into them; still coming: once they are drawn.
            if (searchJob?.isActive == true) focusResults = true else body.post { focusFirst() }
            true
        }
        // Down from the bar: into the page (the TV's keyboard closes first, as it does by itself).
        query.setOnKeyListener { _, code, e ->
            if (e.action == KeyEvent.ACTION_DOWN && code == KeyEvent.KEYCODE_DPAD_DOWN) { closeKeyboard(); focusFirst(); true } else false
        }
        if (BuildConfig.DEBUG) java.io.File(filesDir, "debug_search.txt").takeIf { it.exists() }?.let { f -> query.setText(f.readText().trim()); f.delete() }
        onBackPressedDispatcher.addCallback(this, back)
        query.requestFocus()
        // The keyboard waits for OK on the bar (owner, 27 Nov: not as soon as Search opens).
        showStart()
        loadLibrary()
    }

    override fun onResume() {
        super.onResume()
        topBar.start()
        MiniPlayerBar.attach(this)
        readMarks()
        // Back from a title or the player: the marks on the cards are drawn again in place (the highlight stays).
        refreshRows(body)
    }

    override fun onPause() {
        super.onPause()
        topBar.stop()
        MiniPlayerBar.detach(this)
        if (listening) stopListening()
    }

    override fun onDestroy() {
        recognizer?.destroy()
        recognizer = null
        super.onDestroy()
    }

    /** Speak inside the bar's end; Type on phone shown quiet until 3.1. */
    private fun buildBarEnd() {
        val end = findViewById<LinearLayout>(R.id.search_bar_end)
        bars = findViewById<ViewGroup>(R.id.voice_bars).let { b -> (0 until b.childCount).map { b.getChildAt(it) } }
        val canSpeak = android.speech.SpeechRecognizer.isRecognitionAvailable(this) || packageManager.queryIntentActivities(speechIntent(), 0).isNotEmpty()
        if (canSpeak) {
            micPill = Glint.pill(this, "Speak", R.drawable.ic_g_mic).apply {
                id = View.generateViewId()
                setOnClickListener { onMicPressed() }
                // Right stops here unless Type on phone is added after it; it jumped up to the top bar.
                nextFocusRightId = id
            }
            end.addView(micPill, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(8) })
        }
        // Type on phone (owner, 14 Dec: "why do I need it on Search, the phone is already connected"): a phone that
        // has joined just types, from its Keyboard tab, with nothing to press here. The button shows only on a TV
        // that no phone has joined yet, as the way to the code to scan.
        if (!Device.isTouch(this)) Thread({
            val none = runCatching { PhonePanel.phones().isEmpty() }.getOrDefault(false)
            if (none) runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                end.addView(Glint.pill(this, "Type on phone", R.drawable.ic_g_phone).apply {
                    id = View.generateViewId()
                    nextFocusRightId = id
                    micPill?.nextFocusRightId = id
                    setOnClickListener { startActivity(SettingsActivity.openAt(this@SearchActivity, "phone", "phone_add")) }
                })
            }
        }, "search-phone").apply { isDaemon = true }.start()
    }

    private fun openKeyboard() {
        query.requestFocus()
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(query, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun closeKeyboard() {
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(query.windowToken, 0)
    }

    private fun refreshRows(v: View) {
        if (v is RecyclerView) v.adapter?.let { it.notifyItemRangeChanged(0, it.itemCount, "fav") }
        else if (v is ViewGroup) for (i in 0 until v.childCount) refreshRows(v.getChildAt(i))
    }

    private fun scrollTo(y: Int) { (scroll as? android.widget.ScrollView)?.smoothScrollTo(0, y) }

    // ---- The data ----

    private fun loadLibrary() {
        lifecycleScope.launch {
            try {
                val openAt = android.os.SystemClock.elapsedRealtime()
                // The tiles as they were last time, at once; the lists are read behind them.
                val saved = withContext(Dispatchers.IO) { prefs.activeId?.let { PageSnapshot.browse(this@SearchActivity, it) } }
                if (saved != null && library == null && browse == null) {
                    browse = saved.genres.map { GenreTile(it.name, it.films, it.series, it.posters) }
                    savedChannels = saved.channels
                    if (query.text.isNullOrBlank() && !fromGuide) addTiles()
                }
                val parts = kotlinx.coroutines.coroutineScope { ContentType.values().map { type -> async { Session.all(api, type) } }.map { it.await() } }
                val listsMs = android.os.SystemClock.elapsedRealtime() - openAt
                library = parts.flatten()
                if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintSearch", "lists ready: ${library?.size} items")
                var factsMs = 0L; var channelsMs = 0L
                withContext(Dispatchers.IO) {
                    val f0 = android.os.SystemClock.elapsedRealtime()
                    facts = runCatching { TitleFilter.facts(this@SearchActivity) }.getOrDefault(emptyMap())
                    prepareIndexes()
                    copiesOf = parts.flatten().filter { it.type != ContentType.LIVE }.groupBy { facts["${it.type.name}:${it.id}"]?.ref ?: "" }.filterKeys { it.isNotEmpty() }
                    // Every name folded once here, so a search only compares (TV, 28 Nov: 1.8 s a first search before).
                    val n0 = android.os.SystemClock.elapsedRealtime()
                    val lib = library.orEmpty()
                    val eng = runCatching { Ratings.tmdbNamesNow(); Ratings.tmdbNameLookup() }.getOrNull()
                    val refs = Array(lib.size) { i -> lib[i].takeIf { it.type != ContentType.LIVE }?.let { facts["${it.type.name}:${it.id}"]?.ref } }
                    nameIndex = Array(lib.size) { i ->
                        val it = lib[i]
                        val set = LinkedHashSet<String>(4)
                        set.add(TextRules.foldNow(it.name))
                        if (it.type != ContentType.LIVE) {
                            eng?.invoke(it.type, it.ratingId ?: it.id)?.let { e -> set.add(TextRules.foldNow(e)) }
                            runCatching { Ratings.originalName(it.type, it.ratingId ?: it.id) }.getOrNull()?.let { o -> set.add(TextRules.foldNow(o)) }
                        }
                        set.toTypedArray()
                    }
                    refIndex = refs
                    indicesOfRef = HashMap<String, ArrayList<Int>>().also { m -> refs.forEachIndexed { i, r -> if (r != null) m.getOrPut(r) { ArrayList(2) }.add(i) } }
                    if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintSearch", "name index: ${lib.size} titles, ${nameIndex?.sumOf { it.size }} names, ${android.os.SystemClock.elapsedRealtime() - n0} ms")
                    factsMs = android.os.SystemClock.elapsedRealtime() - f0
                    val c0 = android.os.SystemClock.elapsedRealtime()
                    val playlist = prefs.activeId.orEmpty()
                    val lives = parts[ContentType.LIVE.ordinal].associateBy { it.id }
                    channelByGuide = LiveChannels.cachedOnly(playlist).orEmpty().mapNotNull { ch -> (lives[ch.best.id] ?: ch.copies.firstNotNullOfOrNull { lives[it.id] })?.let { ch.guideId to it } }.toMap()
                    categoryNames = Session.categoryCache[ContentType.LIVE].orEmpty().associate { it.id to it.name }
                    channelsMs = android.os.SystemClock.elapsedRealtime() - c0
                }
                val key = "${prefs.activeId}:${library?.size}:${facts.size}"
                val known = kept.takeIf { keptKey == key }
                browse = known ?: browse
                val d0 = android.os.SystemClock.elapsedRealtime()
                if (query.text.toString().trim().length >= 1) scheduleSearch() else if (fromGuide) showStart() else addTiles()
                if (known == null) launch {
                    val b0 = android.os.SystemClock.elapsedRealtime()
                    val made = try { withContext(Dispatchers.Default) { browseData(library.orEmpty(), facts) } } catch (e: CancellationException) { throw e } catch (e: Exception) { return@launch }
                    browse = made; kept = made; keptKey = key
                    if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintSearch", "browse ready: ${android.os.SystemClock.elapsedRealtime() - b0} ms, ${made.size} genres")
                    if (shownText.isEmpty() && !fromGuide) addTiles()
                    withContext(Dispatchers.IO) { keep(applicationContext, prefs.activeId, made, library.orEmpty()) }
                }
                if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintSearch", "open: lists $listsMs ms, facts $factsMs ms, channels $channelsMs ms, " +
                    "draw ${android.os.SystemClock.elapsedRealtime() - d0} ms, total ${android.os.SystemClock.elapsedRealtime() - openAt} ms")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                body.removeAllViews()
                body.addView(GlintState.problem(this@SearchActivity, e) { recreate() }, matchWrap().apply { topMargin = dp(60) })
            }
        }
    }

    private fun readMarks() {
        marksWatched = prefs.watchedKeys()
        marksStarted = (prefs.continueWatching(ContentType.MOVIE) + prefs.continueWatching(ContentType.SERIES))
            .associate { e -> (e.seriesId ?: e.id) to e.progressFraction().let { f -> if (f < 0f) 0.04f else f.coerceAtLeast(0.04f) } }
    }

    private fun kindOf(channel: StreamItem, title: String) = GuideKind.of(channel.categoryId?.let { categoryNames[it] }, channel.name, title)

    private fun scheduleSearch() {
        val all = library ?: return
        val text = query.text.toString().trim()
        searchJob?.cancel()
        if (text.isEmpty() || (text.length < 2 && !text.all { it.isDigit() })) { shownText = ""; showStart(); return }
        if (shownText.isEmpty()) showSkeleton()
        // A newer text is being looked for: the older answer stays only dimmed (owner, 28 Nov: "7 do" under "7 dogs").
        // A newer text: the older answer is dimmed only when the new one is slow to come (owner, 28 Nov: grey at every
        // letter was too much; before, "7 do" stood under "7 dogs" for seconds).
        else if (shownText != text) { body.removeCallbacks(dimSlow); body.postDelayed(dimSlow, 600) }
        searchJob = lifecycleScope.launch {
            delay(SETTLE_MS)
            val result = withContext(Dispatchers.Default) { search(all, text) }
            // People from the word index (FTS4, 28 Nov): quick, so before drawing; nothing drawn twice.
            val p0 = android.os.SystemClock.elapsedRealtime()
            val ppl = withContext(Dispatchers.IO) { prefs.activeId?.let { pl -> runCatching { Ratings.db.searchPeople(pl, text, PEOPLE_MOST) }.getOrDefault(emptyList()) }.orEmpty() }
            val peopleMs = android.os.SystemClock.elapsedRealtime() - p0
            // Off the screen's thread (Long Run, 3 Dec: cleaning every name there stopped the screen for 1 to 1.5 s),
            // and before anything of the new answer is shown.
            val scores = scoreOf
            val chosen = withContext(Dispatchers.Default) { chooseTop(text, result.first, ppl, result.third, scores) }
            found = result.first; people = ppl; onTv = result.third; top = chosen
            if (result.first.values.all { it.isEmpty() } && result.second.isEmpty() && result.third.isEmpty()) {
                val (near, live) = withContext(Dispatchers.Default) {
                    val job = coroutineContext[Job]
                    val n = didYouMean(text) { job?.isActive != false }
                    val now = Guide.now()
                    n to runCatching { GuideStore.get(this@SearchActivity).around(now, ahead = 0) }.getOrDefault(emptyList())
                        .mapNotNull { (gid, p) -> channelByGuide[gid]?.let { OnTv(it, p, kindOf(it, p.title)) } }.take(8)
                }
                nearWords = near; liveNow = live
            }
            shownText = text
            Diag.log("search", "${text.length} letters · ${found.values.sumOf { it.size }} results · ${people.size} people · ${onTv.size} on TV${Diag.title(text)}")
            if (filter != Filter.ALL && count(filter) == 0) filter = Filter.ALL
            val drawAt = android.os.SystemClock.elapsedRealtime()
            showResults()
            val drawMs = android.os.SystemClock.elapsedRealtime() - drawAt
            if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintSearch", "\"${text.length} letters\": " +
                lastParts.entries.joinToString(", ") { "${it.key} ${it.value} ms" } + ", people $peopleMs ms, draw $drawMs ms, " +
                "${found.values.sumOf { it.size }} titles, ${people.size} people, ${onTv.size} on TV")
        }
    }

    /** Test builds: how long each part of a search took (read from the TV's log, never shown). */
    @Volatile private var lastParts: Map<String, Long> = emptyMap()

    /**
     * One search. It stops between its parts once a newer search has started (review, 27 Nov: cancelling only threw
     * the answer away, and several full searches ran at once on a big playlist); its timings are its own.
     */
    private suspend fun search(all: List<StreamItem>, text: String): Triple<Map<ContentType, List<StreamItem>>, List<RatingsDb.FoundPerson>, List<OnTv>> {
        val parts = LinkedHashMap<String, Long>()
        var partAt = android.os.SystemClock.elapsedRealtime()
        suspend fun part(name: String) {
            val now = android.os.SystemClock.elapsedRealtime()
            parts[name] = now - partAt
            partAt = now
            lastParts = parts
            kotlinx.coroutines.yield()
        }
        part("english")
        val q = TextRules.query(text)
        val folded = q.text
        val names = nameIndex ?: Array(all.size) { arrayOf(TextRules.foldNow(all[it].name)) }
        // A longer text only looks among the last answers (each letter quicker).
        val from: IntArray = poolOf?.takeIf { it.first.isNotEmpty() && folded.startsWith(it.first) }?.second ?: IntArray(all.size) { it }
        // In four parts side by side (the TV has four cores), each name compared, never folded again.
        val scores = ByteArray(from.size)
        kotlinx.coroutines.coroutineScope {
            val k = 4
            (0 until k).map { c ->
                async(Dispatchers.Default) {
                    val start = c * from.size / k; val end = (c + 1) * from.size / k
                    for (j in start until end) {
                        if ((j - start) and 2047 == 0) kotlinx.coroutines.yield()
                        var s = 0
                        for (f in names[from[j]]) { val t = TextRules.scoreFolded(q, f); if (t > s) { s = t; if (s == TextRules.EXACT) break } }
                        scores[j] = s.toByte()
                    }
                }
            }.forEach { it.await() }
        }
        var count = 0
        for (j in from.indices) if (scores[j].toInt() != TextRules.NONE) count++
        val answered = IntArray(count)
        run { var w = 0; for (j in from.indices) if (scores[j].toInt() != TextRules.NONE) answered[w++] = from[j] }
        poolOf = folded to answered
        part("match")
        // Every other name of a work (translations, alternative titles) from the word index: a few milliseconds a letter.
        val levelOf = HashMap<Int, Int>(count * 2)
        for (j in from.indices) { val s = scores[j].toInt(); if (s != TextRules.NONE) levelOf[from[j]] = s }
        if (q.words.any { it.length >= 2 }) {
            val rows = runCatching { Ratings.db.findNames(q.words, 3000) }.getOrDefault(emptyList())
            for ((name, ref) in rows) {
                val s = TextRules.scoreFolded(q, name)
                if (s == TextRules.NONE) continue
                indicesOfRef[ref]?.forEach { i -> if (s > (levelOf[i] ?: 0)) levelOf[i] = s }
            }
        }
        part("other names")
        val levels = arrayOfNulls<ArrayList<Int>>(TextRules.EXACT + 1)
        for ((i, s) in levelOf.entries.sortedBy { it.key }) (levels[s] ?: ArrayList<Int>().also { levels[s] = it }).add(i)
        count = levelOf.size
        // Every copy of a work found by one of its names (a dubbed copy named in Arabic, the original in Turkish).
        val ordered = ArrayList<StreamItem>(count)
        val seen = HashSet<StreamItem>()
        val best = HashMap<String, Int>(count * 2)
        for (lv in TextRules.EXACT downTo TextRules.INSIDE) levels[lv]?.forEach { i ->
            val item = all[i]
            if (seen.add(item)) { ordered.add(item); best.putIfAbsent(scoreKey(item), lv) }
            refIndex.getOrNull(i)?.let { copiesOf[it] }?.forEach { c -> if (seen.add(c)) ordered.add(c) }
        }
        scoreOf = best
        val byType = ordered.groupBy { it.type }.toMutableMap()
        // A channel number: that channel (approved F).
        if (text.all { it.isDigit() }) {
            val byNum = all.filter { it.type == ContentType.LIVE && it.num == text }
            byType[ContentType.LIVE] = byNum + byType[ContentType.LIVE].orEmpty().filter { it !in byNum }
        }
        part("copies")
        // Copies of one title are one card (all its copies in one).
        val learned = Versions.learned(this)
        val grouped = byType.mapValues { (type, list) ->
            if (type == ContentType.LIVE || facts.isEmpty()) return@mapValues list
            fun ref(s: StreamItem) = facts["${s.type.name}:${s.id}"]?.ref
            fun name(s: StreamItem) = TextRules.fold(runCatching { Versions.shownName(s) }.getOrDefault(s.name))
            val byName = list.mapNotNull { s -> ref(s)?.let { name(s) to it } }.groupBy({ it.first }, { it.second }).mapValues { (_, refs) -> refs.distinct().singleOrNull() }
            Versions.group(list, { s -> ref(s) ?: byName[name(s)] }, learned)
        }
        part("group")
        val ppl = emptyList<RatingsDb.FoundPerson>()
        part("people")
        // Find a show: programmes on now and in the next days (approved 15).
        val now = Guide.now()
        val shows = if (text.all { it.isDigit() }) emptyList() else runCatching { GuideStore.get(this).find(text, now) }.getOrDefault(emptyList())
            .mapNotNull { (gid, p) -> channelByGuide[gid]?.let { ch -> OnTv(ch, p, kindOf(ch, p.title)) } }
            .filter { TextRules.score(q, it.p.title) > 0 }
            .distinctBy { it.p.title.lowercase() + "|" + it.p.start }
            .sortedWith(compareBy<OnTv> { if (it.p.start <= now) 0 else 1 }.thenBy { it.p.start })
            .take(GROUP_MAX)
        part("guide")
        return Triple(grouped, ppl, shows)
    }

    /** The top result: a channel number, a live match, a clear person, the best title, a channel (approved F, G, 18). */
    private fun chooseTop(
        text: String, found: Map<ContentType, List<StreamItem>>, people: List<RatingsDb.FoundPerson>, onTv: List<OnTv>, scoreOf: Map<String, Int>,
    ): Top? {
        val now = Guide.now()
        if (text.all { it.isDigit() }) found[ContentType.LIVE]?.firstOrNull { it.num == text }?.let { ch ->
            val gid = channelByGuide.entries.firstOrNull { it.value.id == ch.id }?.key
            return Top.Channel(ch, gid?.let { runCatching { GuideStore.get(this).nowNext(it).first }.getOrNull() })
        }
        val titles = (found[ContentType.MOVIE].orEmpty() + found[ContentType.SERIES].orEmpty())
        val folded = TextRules.fold(text)
        val live = onTv.firstOrNull { it.p.start <= now && it.p.end > now }
        // A live match first only for a word that means something (owner's "juv"), never for "the" or "al".
        val common = folded.length < 3 || folded in COMMON_WORDS
        if (live != null && !common && titles.none { TextRules.fold(Versions.shownName(it)) == folded }) return Top.Live(live)
        val person = people.firstOrNull()
        if (person != null && person.titles >= 3 && clearName(text, person.name)) return Top.Person(person)
        val tq = TextRules.query(text)
        // Equal by any name: the work's own names (shown, English, original) before an alternative title (owner, 28 Nov:
        // "yeralti" put the film Subway, whose Turkish title is Yeralti too, above the series Yeralti).
        fun main(it: StreamItem): Int {
            val id = it.ratingId ?: it.id
            return listOfNotNull(Versions.shownName(it), runCatching { Ratings.tmdbName(it.type, id) }.getOrNull(), runCatching { Ratings.originalName(it.type, id) }.getOrNull())
                .maxOf { n -> TextRules.score(tq, n) }
        }
        val best = bestOf(titles, { scoreOf[scoreKey(it)] ?: 0 }, ::main)
        if (best != null) return Top.Title(best)
        found[ContentType.LIVE]?.firstOrNull()?.let { return Top.Channel(it, null) }
        return live?.let { Top.Live(it) } ?: onTv.firstOrNull()?.let { Top.Live(it) }
    }

    /** "matt da" for Matt Damon: two or more words, each the start of the person's words in order. */
    private fun clearName(text: String, name: String): Boolean {
        val q = TextRules.fold(text).split(' ').filter { it.isNotBlank() }
        if (q.size < 2) return false
        val n = TextRules.fold(name).split(' ').filter { it.isNotBlank() }
        return (0..n.size - q.size).any { s -> q.indices.all { i -> n[s + i].startsWith(q[i]) } }
    }

    private fun count(f: Filter) = when (f) {
        Filter.ALL -> found.values.sumOf { it.size } + people.size + onTv.size
        Filter.MOVIES -> found[ContentType.MOVIE]?.size ?: 0
        Filter.SERIES -> found[ContentType.SERIES]?.size ?: 0
        Filter.CHANNELS -> found[ContentType.LIVE]?.size ?: 0
        Filter.ON_TV -> onTv.size
        Filter.PEOPLE -> people.size
    }

    // ---- Before typing ----

    /** The tag of what had the highlight, to put it back after the page is drawn again. */
    private var keep: String? = null

    private fun keepFocus(tag: String?) {
        val t = tag ?: return
        body.post {
            val v = body.findViewWithTag<View>(t) ?: filters.findViewWithTag<View>(t)
            if (v != null && v.isFocusable) v.requestFocus() else query.requestFocus()
        }
    }

    private fun showStart() {
        body.removeCallbacks(dimSlow)
        body.animate().cancel(); filters.animate().cancel(); body.alpha = 1f; filters.alpha = 1f
        body.removeAllViews()
        filters.visibility = View.GONE
        if (fromGuide) { showFromGuide(); return }
        val recent = prefs.recentSearches()
        if (recent.isNotEmpty()) {
            body.addView(SearchUi.rowTitle(this, "Recent searches"))
            val row = FlowRow(this)
            recent.forEachIndexed { i, q -> row.addView(Glint.pill(this, q).apply {
                tag = "recent:$i"
                setOnClickListener { focusResults = true; query.requestFocus(); query.setText(q); query.setSelection(q.length) }
                // Hold OK: just this one goes (approved L); the highlight stays on the line (owner, 27 Nov: it jumped to Home).
                setOnLongClickListener {
                    prefs.forgetSearch(q); showToast(this@SearchActivity, "Removed \"$q\"", Toast.LENGTH_SHORT, name = q)
                    showStart(); keepFocus(if (prefs.recentSearches().isEmpty()) null else "recent:${i.coerceAtMost(prefs.recentSearches().size - 1)}")
                    if (prefs.recentSearches().isEmpty()) query.requestFocus()
                    true
                }
            }, gap()) }
            row.addView(Glint.pill(this, "Clear").apply {
                alpha = 0.7f
                // After Clear the highlight goes to the bar, never up to the top bar (owner, 27 Nov).
                setOnClickListener { prefs.forgetSearch(null); showStart(); query.requestFocus() }
            }, gap())
            body.addView(row, matchWrap().apply { topMargin = dp(6) })
        }
        val viewed = recentlyViewed()
        if (viewed.isNotEmpty()) {
            body.addView(SearchUi.rowTitle(this, "Recently viewed"))
            body.addView(posterRow(viewed, ""))
        }
        tilesBox = null; tilesShown = null
        addTiles()
    }

    /** Channels counted at the last opening, until the lists are read. */
    private var savedChannels: Int? = null
    private var tilesBox: FlowRow? = null
    /** What the tiles on the screen say: the same again is not drawn again. */
    private var tilesShown: Pair<List<GenreTile>?, Int>? = null
    private val openedAt = android.os.SystemClock.uptimeMillis()

    /** The Browse tiles, the first page's last part: added, or changed where they stand; the rest of the page and the highlight stay. */
    private fun addTiles() {
        val channels = library?.let { l -> l.count { it.type == ContentType.LIVE } } ?: savedChannels ?: return
        val say = browse to channels
        if (tilesBox?.parent === body && tilesShown == say) return
        tilesShown = say
        val had = tilesBox?.takeIf { it.parent === body }
        val focused = had?.takeIf { it.hasFocus() }?.let { currentFocus?.tag as? String ?: "" }
        if (had == null) body.addView(SearchUi.rowTitle(this, "Browse"))
        // A grid that wraps, five to a line (owner, 27 Nov): Top 10, the standard genres A to Z (films and series
        // together), On TV now. Worked out once in the background and kept (it took 2 s on the screen's thread).
        val tiles = had ?: FlowRow(this).also { tilesBox = it }
        // (The highlight waits on the bar while its tile is made again.)
        if (focused != null) query.requestFocus()
        tiles.removeAllViews()
        val perLine = 5
        val edge = resources.getDimensionPixelSize(R.dimen.g_edge)
        val tileW = (resources.displayMetrics.widthPixels - edge * 2 - dp(14) * perLine) / perLine
        tiles.addView(SearchUi.tile(this, "Top 10", "this week", 0xFF2A2253.toInt(), emptyList(), big = "10", width = tileW) { startActivity(CatalogActivity.intent(this, ContentType.MOVIE)) }.apply { tag = "tile:top" })
        val tones = intArrayOf(0xFF3A1414.toInt(), 0xFF3B2A18.toInt(), 0xFF2A1830.toInt(), 0xFF14303A.toInt(), 0xFF1D2C44.toInt(), 0xFF33301A.toInt())
        val genres = browse
        if (genres == null) {
            // Not ready yet: quiet shapes where the tiles come (nothing jumps when they arrive).
            repeat(9) { tiles.addView(View(this).apply { background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(0x0FFFFFFF) } },
                ViewGroup.MarginLayoutParams(tileW, dp(150)).apply { rightMargin = dp(14); bottomMargin = dp(14) }) }
        } else genres.forEachIndexed { i, t ->
            val note = listOfNotNull(t.films.takeIf { it > 0 }?.let { TextRules.counted(it, "movie") }, t.series.takeIf { it > 0 }?.let { "%,d series".format(it) }).joinToString("\n")
            tiles.addView(SearchUi.tile(this, t.name, note, tones[i % tones.size], t.posters, width = tileW) {}.apply { tag = "genre:${t.name}"; setOnClickListener { v -> openGenre(v, t.name, t.films, t.series) } })
        }
        // On TV now (approved B): the page opened on programmes.
        tiles.addView(SearchUi.tile(this, "On TV now", TextRules.counted(channels, "channel"), 0xFF123631.toInt(), emptyList(), width = tileW) {
            startActivity(intent(this, onTv = true))
        }.apply { tag = "tile:tv" })
        if (had == null) body.addView(tiles, matchWrap().apply { topMargin = dp(8) })
        if (focused != null) keepFocus(focused)
        if (BuildConfig.GLINT_TEST && genres != null) android.util.Log.i("GlintSearch", "start page drawn whole ${android.os.SystemClock.uptimeMillis() - openedAt} ms" + if (library == null) " (saved)" else "")
    }

    /** One genre tile: its name, how many films and series, and the posters of its three best rated titles. */
    private data class GenreTile(val name: String, val films: Int, val series: Int, val posters: List<String>)

    private var browse: List<GenreTile>? = null

    /**
     * The genre tiles, worked out off the screen's thread: only the standard genres (owner, 27 Nov: A to Z brought
     * out "[]", "Array" and the same genre in other languages, which are folded into their English genre), A to Z.
     * Sets, not lists, so a big genre costs one pass (the first version checked every title against every other).
     */

    /**
     * A genre: Movies or Series, each with its count, in the list style every button uses (GlintList); with only
     * one kind, that one at once (owner, 27 Nov: the tiles opened films only).
     */
    private fun openGenre(anchor: View, genre: String, films: Int, series: Int) {
        fun go(type: ContentType) = startActivity(CatalogActivity.intent(this, type).putExtra("s_genre", genre))
        if (films == 0 || series == 0) { go(if (series == 0) ContentType.MOVIE else ContentType.SERIES); return }
        val column = GlintList.column(this)
        lateinit var popup: android.widget.PopupWindow
        GlintList.add(column, GlintList.line(this, "Movies", "%,d".format(films), symbol = R.drawable.ic_g_movies) { popup.dismiss(); go(ContentType.MOVIE) })
        GlintList.add(column, GlintList.line(this, "Series", "%,d".format(series), symbol = R.drawable.ic_g_series) { popup.dismiss(); go(ContentType.SERIES) })
        val (panel, _) = GlintList.panel(this, column, dp(200))
        popup = android.widget.PopupWindow(panel, dp(280), ViewGroup.LayoutParams.WRAP_CONTENT, true).apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0))
            elevation = dp(16).toFloat()
            setOnDismissListener { anchor.requestFocus() }
        }
        // Over the tile, centred, never past the screen's edges (it ran off the right for the last column).
        val at = IntArray(2).also { anchor.getLocationInWindow(it) }
        val w = dp(280); val edge = resources.getDimensionPixelSize(R.dimen.g_edge)
        val x = (at[0] + (anchor.width - w) / 2).coerceIn(edge, resources.displayMetrics.widthPixels - edge - w)
        // Under the genre's name, never past the bottom of the screen.
        val y = (at[1] + dp(66)).coerceAtMost(resources.displayMetrics.heightPixels - dp(140))
        popup.showAtLocation(window.decorView, android.view.Gravity.TOP or android.view.Gravity.START, x, y)
        GlintList.appear(panel)
        column.post { column.getChildAt(0)?.requestFocus() }
    }

    /** Opened from the guide (approved E): the live programmes, sport first, then the channels watched most; then soon. */
    private fun showFromGuide() {
        val gen = ++guideGen
        val holder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(holder)
        lifecycleScope.launch {
            val now = Guide.now()
            val recentIds = prefs.recentChannels().map { it.id }.toSet()
            // Off the screen's thread: the guide's store waits while a guide is being saved (review, 27 Nov).
            val (onNow, soon) = withContext(Dispatchers.IO) {
                val around = runCatching { GuideStore.get(this@SearchActivity).around(now) }.getOrDefault(emptyList())
                    .mapNotNull { (gid, p) -> channelByGuide[gid]?.let { OnTv(it, p, kindOf(it, p.title)) } }
                around.filter { it.p.start <= now }.sortedWith(compareBy<OnTv> { if (it.kind == GuideGridView.Kind.SPORT) 0 else 1 }.thenBy { if (it.channel.id in recentIds) 0 else 1 }).take(12) to
                    around.filter { it.p.start > now }.take(12)
            }
            if (gen != guideGen || !holder.isAttachedToWindow || shownText.isNotEmpty()) return@launch
            guideRows(holder, onNow, soon)
        }
    }

    private fun guideRows(body: LinearLayout, onNow: List<OnTv>, soon: List<OnTv>) {
        if (onNow.isEmpty() && soon.isEmpty()) {
            body.addView(SearchUi.text(this, "Type the name of a programme, a team or a channel.", R.style.GText_Body, SearchUi.DIM).apply { setPadding(0, dp(24), 0, 0) })
            return
        }
        if (onNow.isNotEmpty()) { body.addView(SearchUi.rowTitle(this, "On now", note = "sport first, then the channels you watch most")); body.addView(programmeRow(onNow)) }
        if (soon.isNotEmpty()) { body.addView(SearchUi.rowTitle(this, "Starting soon")); body.addView(programmeRow(soon)) }
    }

    private var byKeyMemo: Pair<List<StreamItem>, Map<String, StreamItem>>? = null

    /** Titles opened from Search, then what is being watched (movies and series), each once. */
    private fun recentlyViewed(): List<StreamItem> {
        val lib = library ?: return prefs.searchViewed().filter { it.type != ContentType.LIVE }
        val byKey = byKeyMemo?.takeIf { it.first === lib }?.second ?: lib.associateBy { "${it.type}:${it.id}" }.also { byKeyMemo = lib to it }
        val watching = (prefs.continueWatching(ContentType.MOVIE) + prefs.continueWatching(ContentType.SERIES)).sortedByDescending { it.updated }
            .mapNotNull { e -> byKey["${e.type}:${e.seriesId ?: e.id}"] }
        return (prefs.searchViewed().filter { it.type != ContentType.LIVE }.mapNotNull { byKey["${it.type}:${it.id}"] ?: it } + watching)
            // One card per film or series (owner, 29 Nov: Game of Thrones twice, two copies of the one series).
            .distinctBy { runCatching { Ratings.refOf(it.type, it.ratingId ?: it.id) }.getOrNull() ?: "${it.type}:${it.id}" }.take(16)
    }

    private fun showSkeleton() {
        val d = resources.displayMetrics.density
        body.removeAllViews()
        // The filter pills, dim, where they will be (approved 2 Dec).
        val pills = FlowRow(this)
        for (f in Filter.values()) pills.addView(Glint.pill(this, if (f == Filter.ALL) "All" else f.label).apply { alpha = 0.45f; isFocusable = false }, gap())
        filters.removeAllViews()
        filters.addView(pills, matchWrap().apply { topMargin = dp(14) })
        filters.visibility = View.VISIBLE
        // The top result's card from three letters on: fewer rarely have one, and it would vanish again.
        if (query.text.toString().trim().length >= 3) body.addView(FrameLayout(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(20).toFloat(); setColor(0xFF11141C.toInt()); setStroke(dp(1), 0x1AFFFFFF) }
            val right = resources.displayMetrics.widthPixels / d - 48 * 2 - 28 - 110
            addView(View(this@SearchActivity).apply {
                background = SkeletonShapes(d, listOf(floatArrayOf(28f, 26f, 130f, 13f, 6f), floatArrayOf(28f, 50f, 380f, 34f, 10f),
                    floatArrayOf(28f, 98f, 72f, 25f, 12f), floatArrayOf(108f, 98f, 52f, 25f, 12f), floatArrayOf(168f, 98f, 64f, 25f, 12f),
                    floatArrayOf(28f, 144f, 100f, 40f, 20f), floatArrayOf(140f, 144f, 92f, 40f, 20f), floatArrayOf(right, 22f, 110f, 165f, 10f)))
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }, matchWrap().apply { height = dp(209); topMargin = dp(14) })
        // A film row and a series row: each poster with its name and its year.
        for (name in listOf("Movies", "Series")) {
            body.addView(SearchUi.rowTitle(this, name))
            body.addView(View(this).apply {
                background = SkeletonShapes(d, (0..8).flatMap { i ->
                    val x = 6f + i * 136f
                    listOf(floatArrayOf(x, 14f, 120f, 180f, 10f), floatArrayOf(x, 206f, 100f, 12f, 6f), floatArrayOf(x, 226f, 60f, 11f, 5f))
                })
            }, matchWrap().apply { height = dp(246) })
        }
    }

    // ---- The results ----

    private fun showResults() {
        body.removeCallbacks(dimSlow)
        body.animate().cancel(); filters.animate().cancel(); body.alpha = 1f; filters.alpha = 1f
        body.removeAllViews()
        filters.visibility = View.GONE
        val text = shownText
        if (count(Filter.ALL) == 0) { showNothing(text); afterDraw(); return }
        // The filter pills, with real counts; an empty group dimmed.
        val pills = FlowRow(this)
        for (f in Filter.values()) {
            val n = count(f)
            // People are asked for up to PEOPLE_MOST: at that many the count is "200+", not a real 200.
            val shown = if (f == Filter.PEOPLE && n >= PEOPLE_MOST) "$n+" else "$n"
            pills.addView(Glint.pill(this, if (f == Filter.ALL) "All  ${n}" else "${f.label}  $shown").apply {
                // The group shown: a soft light fill with a fine line, white with dark words only under the
                // highlight (10 Dec: full white at rest was louder than the highlight on a result).
                if (f == filter) {
                    fun fill(colour: Int, line: Int) = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(999).toFloat(); setColor(colour); if (line != 0) setStroke(dp(1), line) }
                    background = android.graphics.drawable.StateListDrawable().apply {
                        addState(intArrayOf(android.R.attr.state_focused), fill(0xF2FFFFFF.toInt(), 0))
                        addState(intArrayOf(), fill(0x3DFFFFFF, 0x99FFFFFF.toInt()))
                    }
                    setTextColor(android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(0xFF0B0D12.toInt(), 0xFFFFFFFF.toInt())))
                }
                if (n == 0 && f != Filter.ALL) { alpha = 0.35f; isFocusable = false }
                tag = "pill:${f.name}"
                nextFocusUpId = R.id.search_query
                // The highlight stays on the pill pressed, so the next group is one press away.
                setOnClickListener { filter = f; showResults(); keepFocus("pill:${f.name}") }
            }, gap())
        }
        filters.removeAllViews()
        filters.addView(pills, matchWrap().apply { topMargin = dp(14) })
        filters.visibility = View.VISIBLE
        when (filter) {
            Filter.ALL -> {
                top?.let { body.addView(topCard(it, text)) }
                found[ContentType.MOVIE]?.takeIf { it.isNotEmpty() }?.let { body.addView(SearchUi.rowTitle(this, "Movies", it.size)); body.addView(posterRow(it.take(ROW), text)) }
                found[ContentType.SERIES]?.takeIf { it.isNotEmpty() }?.let { body.addView(SearchUi.rowTitle(this, "Series", it.size)); body.addView(posterRow(it.take(ROW), text)) }
                found[ContentType.LIVE]?.takeIf { it.isNotEmpty() }?.let { body.addView(SearchUi.rowTitle(this, "Channels", it.size)); body.addView(channelGrid(it.take(8))) }
                if (onTv.isNotEmpty()) { body.addView(SearchUi.rowTitle(this, "On TV", onTv.size, "now and later")); body.addView(programmeRow(onTv.take(ROW))) }
                if (people.isNotEmpty()) { body.addView(SearchUi.rowTitle(this, "People", people.size)); body.addView(peopleRow(people.take(PEOPLE_ROW))) }
            }
            Filter.MOVIES -> body.addView(posterGrid(found[ContentType.MOVIE].orEmpty().take(GROUP_MAX), text))
            Filter.SERIES -> body.addView(posterGrid(found[ContentType.SERIES].orEmpty().take(GROUP_MAX), text))
            Filter.CHANNELS -> body.addView(channelGrid(found[ContentType.LIVE].orEmpty().take(GROUP_MAX)))
            Filter.ON_TV -> body.addView(programmeGrid(onTv))
            // Eight to a line, the lines as wide as the bar above them (they stopped 50 px short of it, 10 Dec).
            Filter.PEOPLE -> body.addView(FlowRow(this).also { row ->
                val w = (resources.displayMetrics.widthPixels - 2 * resources.getDimensionPixelSize(R.dimen.g_edge)) / 8
                people.forEachIndexed { i, p ->
                    val card = personView(p, w)
                    // Right stops on the last person of a line (it jumped up to the profile button, TV 10 Dec).
                    if (i % 8 == 7 || i == people.lastIndex) { card.id = View.generateViewId(); card.nextFocusRightId = card.id }
                    row.addView(card, ViewGroup.MarginLayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT))
                }
            })
        }
        afterDraw()
    }

    private fun afterDraw() {
        if (!focusResults) return
        focusResults = false
        body.post { focusFirst() }
    }

    /** Nothing found (approved K): what to try, Did you mean, what is on TV now, Recently viewed. */
    private fun showNothing(text: String) {
        body.addView(GlintState.box(this, R.drawable.ic_g_search, "Nothing in your playlist for \"$text\"", "Check the spelling, try fewer letters, or use Speak."), matchWrap().apply { topMargin = dp(28) })
        val near = nearWords
        if (near.isNotEmpty()) {
            val row = FlowRow(this)
            row.addView(SearchUi.text(this, "Did you mean", R.style.GText_Body, SearchUi.DIM).apply { setPadding(0, dp(10), dp(12), 0) })
            for (w in near) row.addView(Glint.pill(this, w).apply { setOnClickListener { focusResults = true; query.requestFocus(); query.setText(w); query.setSelection(w.length) } }, gap())
            body.addView(row, matchWrap().apply { topMargin = dp(14) })
        }
        val live = liveNow
        if (live.isNotEmpty()) { body.addView(SearchUi.rowTitle(this, "On TV now")); body.addView(programmeRow(live)) }
        val viewed = recentlyViewed()
        if (viewed.isNotEmpty()) { body.addView(SearchUi.rowTitle(this, "Recently viewed")); body.addView(posterRow(viewed, "")) }
    }

    /** Names one letter away (dropped, swapped or changed) among the titles' first words. */
    private fun didYouMean(text: String, alive: () -> Boolean = { true }): List<String> {
        val lib = library ?: return emptyList()
        val q = TextRules.fold(text)
        if (q.length < 3) return emptyList()
        fun near(a: String, b: String): Boolean {
            if (kotlin.math.abs(a.length - b.length) > 1) return false
            var i = 0; var j = 0; var diff = 0
            while (i < a.length && j < b.length) {
                if (a[i] == b[j]) { i++; j++; continue }
                diff++; if (diff > 1) return false
                when { a.length > b.length -> i++; a.length < b.length -> j++; else -> { i++; j++ } }
            }
            return diff + (a.length - i) + (b.length - j) <= 1
        }
        return lib.asSequence().filter { it.type != ContentType.LIVE }.takeWhile { alive() }.map { Versions.shownName(it) }
            .filter { n -> val f = TextRules.fold(n); near(q, f.take(q.length + 1).trimEnd()) || near(q, f.substringBefore(' ')) }
            .map { it.lowercase() }.distinct().take(3).toList()
    }

    // ---- Pieces ----

    private fun gap() = ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(10); bottomMargin = dp(10) }
    private fun matchWrap() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun adapter(text: String) = ItemAdapter(grid = true, onClick = { _, item -> open(item) }, onLongClick = { _, item -> toggleFavourite(item) },
        layout = R.layout.item_g_search_poster, onBindExtra = { vh, item -> caption(vh, item, text) })

    private fun posterRow(items: List<StreamItem>, text: String): View = RecyclerView(this).apply {
        layoutManager = RowLayoutManager(this@SearchActivity)
        adapter = adapter(text).also { it.submit(items) }
        layoutParams = matchWrap()
    }

    private fun posterGrid(items: List<StreamItem>, text: String): View = RecyclerView(this).apply {
        layoutManager = CenterGridLayoutManager(this@SearchActivity, 8)
        isNestedScrollingEnabled = false
        adapter = adapter(text).also { it.submit(items) }
        layoutParams = matchWrap().apply { topMargin = dp(8) }
    }

    /** Name (typed letters white), year and kind, and the watched / started marks (approved C, 13, I). */
    private fun caption(vh: ItemAdapter.VH, item: StreamItem, text: String) {
        val name = runCatching { Versions.shownName(item) }.getOrDefault(item.name)
        vh.title.text = SearchUi.marked(name, text, SearchUi.TEXT)
        // (The provider's own year when the library knows none: two results can share a name, sl1.)
        val year = facts["${item.type.name}:${item.id}"]?.year?.takeIf { it > 0 } ?: item.year?.take(4)?.toIntOrNull()?.takeIf { it > 1900 }
        vh.subtitle.text = listOfNotNull(year?.toString(), if (item.type == ContentType.SERIES) "Series" else "Movie").joinToString("  ·  ")
        val v = vh.itemView
        val watched = item.type == ContentType.MOVIE && WorkKeys.watched(marksWatched, "movie_${item.id}")
        val started = if (!watched) marksStarted[item.id] else null
        v.findViewById<View?>(R.id.mark_dim)?.visibility = if (watched) View.VISIBLE else View.GONE
        v.findViewById<View?>(R.id.mark_watched)?.visibility = if (watched) View.VISIBLE else View.GONE
        v.findViewById<View?>(R.id.mark_new)?.visibility = View.GONE
        if (started != null && item.progress < 0f) vh.watchProgress?.apply { visibility = View.VISIBLE; progress = (started * 1000).toInt() }
    }

    private fun channelGrid(items: List<StreamItem>): View = RecyclerView(this).apply {
        layoutManager = GridLayoutManager(this@SearchActivity, 2)
        isNestedScrollingEnabled = false
        adapter = PlayerChannels(this@SearchActivity, lifecycleScope, api) { i -> items.getOrNull(i)?.let { openChannel(it, items) } }.also { it.submit(items, -1) }
        layoutParams = matchWrap().apply { topMargin = dp(6) }
    }

    private fun programmeView(h: OnTv): View {
        val now = Guide.now()
        val live = h.p.start <= now && h.p.end > now
        val whenLine = android.text.SpannableStringBuilder().apply {
            if (live) { append("LIVE"); setSpan(android.text.style.ForegroundColorSpan(SearchUi.LIVE), 0, 4, 0) }
            else append(dayWord(h.p.start) + clock.format(Date(h.p.start * 1000)))
            append("  ·  ").append(TextRules.own(LiveOverlay.displayName(h.channel.name)))
        }
        val set = GuideReminders.isSet(this, reminder(h))
        val ok = if (live) "OK to watch" else if (set) "Reminder set · OK to remove" else "OK to be reminded"
        val progress = if (live) (now - h.p.start).toFloat() / (h.p.end - h.p.start).coerceAtLeast(1) else null
        return SearchUi.programme(this, whenLine, SearchUi.marked(ProgrammeTitle.name(h.p.title), shownText, SearchUi.TEXT), ok, h.kind?.color, progress) { pickProgramme(h) }
            .apply { tag = "prog:${h.channel.id}:${h.p.start}" }
    }

    private fun programmeRow(list: List<OnTv>): View {
        val (sc, row) = SearchUi.sideRow(this)
        list.forEach { row.addView(programmeView(it), gap()) }
        return sc
    }

    private fun programmeGrid(list: List<OnTv>): View = FlowRow(this).also { row -> list.forEach { row.addView(programmeView(it), gap()) } }

    private fun dayWord(t: Long): String {
        val a = java.util.Calendar.getInstance(); val b = java.util.Calendar.getInstance().apply { timeInMillis = t * 1000 }
        // Local days since 1970, so 31 December to 1 January is one day (review, 27 Nov).
        fun day(c: java.util.Calendar) = (c.timeInMillis + c.get(java.util.Calendar.ZONE_OFFSET) + c.get(java.util.Calendar.DST_OFFSET)) / 86_400_000L
        val diff = (day(b) - day(a)).toInt()
        return when (diff) { 0 -> ""; 1 -> "Tomorrow "; else -> SimpleDateFormat("EEE d ", Locale.getDefault()).format(Date(t * 1000)) }
    }

    /**
     * A person's card. Under the name: how many titles of the playlist, said in words ("38" alone meant nothing),
     * with "Director" before it for someone who only directs; the long "Actor and director · 38" was cut (10 Dec).
     */
    private fun personView(p: RatingsDb.FoundPerson, width: Int = dp(136)): View {
        val count = "${p.titles} ${if (p.titles == 1) "title" else "titles"}"
        val role = if (p.directs && !p.acts) "Director · $count" else count
        return SearchUi.person(this, p.name, role, p.photo, width) { startActivity(GlintPersonActivity.intent(this, p.name, p.photo)) }
    }

    private fun peopleRow(list: List<RatingsDb.FoundPerson>): View {
        val (sc, row) = SearchUi.sideRow(this)
        list.forEach { row.addView(personView(it)) }
        return sc
    }

    /** The top result card (approved 11, D): its picture softly behind it, the name, facts and one or two buttons. */
    private fun topCard(t: Top, text: String): View {
        val box = FrameLayout(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(20).toFloat(); setColor(0xFF11141C.toInt()); setStroke(dp(1), 0x1AFFFFFF) }
            clipToOutline = true
        }
        val bg = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0.55f }
        box.addView(bg, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        box.addView(View(this).apply {
            background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0xFF0D1017.toInt(), 0xE60D1017.toInt(), 0x330D1017))
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(dp(28), dp(22), dp(28), dp(22)) }
        box.addView(row, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val words = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(14), 0, 0) }
        fun button(label: String, symbol: Int, main: Boolean, click: () -> Unit) = buttons.addView(Glint.pill(this, label, symbol, main = main).apply { setOnClickListener { click() } },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(12) })
        // The picture behind: loaded very small, so it lies there soft (a blur any TV can draw).
        fun softly(url: String?) { if (!url.isNullOrBlank()) bg.load(url) { crossfade(false); size(24, 36) } }
        when (t) {
            is Top.Title -> {
                val item = t.item
                val poster = Ratings.posterFor(item) ?: item.image
                softly(poster)
                words.addView(SearchUi.text(this, "TOP RESULT  ·  " + (if (item.type == ContentType.SERIES) "SERIES" else "MOVIE"), R.style.GText_Label, SearchUi.DIM))
                words.addView(SearchUi.text(this, SearchUi.marked(Versions.shownName(item), text, SearchUi.TEXT), R.style.GText_Display, SearchUi.TEXT, 30f).apply { maxLines = 2; setPadding(0, dp(4), 0, 0); ArabicLines.follow(this) })
                val f = facts["${item.type.name}:${item.id}"]
                val chips = FlowRow(this)
                f?.imdb?.takeIf { it > 0f }?.let { chips.addView(Glint.imdbChip(this, "%.1f".format(Locale.US, it)), gap()) }
                f?.year?.takeIf { it > 0 }?.let { chips.addView(Glint.chip(this, it.toString()), gap()) }
                f?.minutes?.takeIf { it > 0 }?.let { m -> chips.addView(Glint.chip(this, lengthText(m)!!), gap()) }
                f?.genres?.firstOrNull()?.let { chips.addView(Glint.chip(this, it), gap()) }
                words.addView(chips, matchWrap().apply { topMargin = dp(10) })
                button("Play", R.drawable.ic_g_play_fill, true) { open(item, play = true) }
                button("Details", 0, false) { open(item) }
                row.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                val img = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true; background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(0xFF1E2536.toInt()) } }
                row.addView(img, LinearLayout.LayoutParams(dp(110), dp(165)))
                if (!poster.isNullOrBlank()) img.load(poster) { crossfade(false) }
            }
            is Top.Channel -> {
                softly(t.item.image)
                words.addView(SearchUi.text(this, "CHANNEL " + (t.item.num ?: ""), R.style.GText_Label, SearchUi.DIM))
                words.addView(SearchUi.text(this, LiveOverlay.displayName(t.item.name), R.style.GText_Display, SearchUi.TEXT, 30f).apply { setPadding(0, dp(4), 0, 0) })
                t.now?.let { p -> words.addView(SearchUi.text(this, android.text.SpannableStringBuilder("LIVE  ").apply { setSpan(android.text.style.ForegroundColorSpan(SearchUi.LIVE), 0, 4, 0); append(ProgrammeTitle.name(p.title)) }, R.style.GText_Body, SearchUi.TEXT).apply { setPadding(0, dp(8), 0, 0) }) }
                button("Watch", R.drawable.ic_g_play_fill, true) { openChannel(t.item, found[ContentType.LIVE].orEmpty()) }
                button("TV guide", R.drawable.ic_g_guide, false) { openGuide(t.item) }
                val logo = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER; setPadding(dp(10), dp(10), dp(10), dp(10)); background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(0xFF1A1D26.toInt()) } }
                row.addView(logo, LinearLayout.LayoutParams(dp(150), dp(86)).apply { rightMargin = dp(24) })
                t.item.image?.takeIf { it.isNotBlank() }?.let { logo.load(it) { crossfade(false) } }
                row.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            is Top.Live -> {
                val h = t.hit
                softly(h.channel.image)
                val (name, rest) = ProgrammeTitle.split(h.p.title)
                words.addView(SearchUi.text(this, android.text.SpannableStringBuilder("LIVE").apply { setSpan(android.text.style.ForegroundColorSpan(SearchUi.LIVE), 0, 4, 0); append("  ·  TOP RESULT  ·  ").append(TextRules.own(LiveOverlay.displayName(h.channel.name))) }, R.style.GText_Label, SearchUi.DIM))
                words.addView(SearchUi.text(this, SearchUi.marked(name, text, SearchUi.TEXT), R.style.GText_Display, SearchUi.TEXT, 30f).apply { maxLines = 2; setPadding(0, dp(4), 0, 0); ArabicLines.follow(this) })
                val left = ((h.p.end - Guide.now()) / 60).coerceAtLeast(0)
                words.addView(SearchUi.text(this, TextRules.line(listOfNotNull(rest.takeIf { it.isNotEmpty() }, "${clock.format(Date(h.p.start * 1000))} – ${clock.format(Date(h.p.end * 1000))}", "$left min left")), R.style.GText_Body, SearchUi.DIM).apply { setPadding(0, dp(8), 0, 0) })
                button("Watch", R.drawable.ic_g_play_fill, true) { openChannel(h.channel, onTv.map { it.channel }.distinctBy { it.id }) }
                button("TV guide", R.drawable.ic_g_guide, false) { openGuide(h.channel) }
                row.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            is Top.Person -> {
                val p = t.p
                val face = FrameLayout(this)
                val size = dp(130)
                face.addView(TextView(this).apply {
                    this.text = p.name.split(' ').filter { it.isNotBlank() }.take(2).joinToString("") { it.take(1) }.uppercase()
                    gravity = android.view.Gravity.CENTER; textSize = 34f; setTextColor(SearchUi.TEXT)
                    background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(0x26FFFFFF) }
                }, FrameLayout.LayoutParams(size, size))
                Tmdb.photoUrl(p.photo)?.let { url ->
                    val img = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
                    face.addView(img, FrameLayout.LayoutParams(size, size))
                    img.load(url) { transformations(FaceCircle()); crossfade(false) }
                    softly(url)
                }
                row.addView(face, LinearLayout.LayoutParams(size, size).apply { rightMargin = dp(28) })
                val role = when { p.acts && p.directs -> "Actor and director"; p.directs -> "Director"; else -> "Actor" }
                words.addView(SearchUi.text(this, "PERSON", R.style.GText_Label, SearchUi.DIM))
                words.addView(SearchUi.text(this, p.name, R.style.GText_Display, SearchUi.TEXT, 30f).apply { setPadding(0, dp(4), 0, 0) })
                words.addView(SearchUi.text(this, "$role  ·  ${p.titles} ${if (p.titles == 1) "title" else "titles"} in your playlist", R.style.GText_Body, SearchUi.DIM).apply { setPadding(0, dp(6), 0, 0) })
                button("See all ${p.titles}", 0, true) { startActivity(GlintPersonActivity.intent(this, p.name, p.photo)) }
                row.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
        }
        words.addView(buttons)
        box.layoutParams = matchWrap().apply { topMargin = dp(12) }
        return box
    }

    // ---- Doing ----

    private fun toggleFavourite(item: StreamItem) {
        val before = prefs.favorites(item.type)
        val added = prefs.toggleFavorite(item)
        FavouriteHold.tell(this, prefs, item.type, added, before) {}
    }

    private fun open(item: StreamItem, play: Boolean = false) {
        prefs.noteSearch(query.text.toString())
        prefs.noteSearchViewed(item)
        if (item.type == ContentType.LIVE) openChannel(item, found[ContentType.LIVE].orEmpty())
        else startActivity(TitlePages.intent(this, item.copy(note = null), "Search").putExtra(TitleActivity.EXTRA_PLAY, play))
    }

    /** A channel full screen; Up and Down in the player go through [list] (the channels found). */
    private fun openChannel(item: StreamItem, list: List<StreamItem>) {
        prefs.noteSearch(query.text.toString())
        val channels = (if (list.any { it.id == item.id }) list else listOf(item) + list).map { it.copy(note = null) }
        Session.zapList = channels
        Session.zapTitle = "Search: ${query.text.toString().trim().ifEmpty { "On TV" }}"
        startActivity(PlayerActivity.liveIntent(this, channels.indexOfFirst { it.id == item.id }.coerceAtLeast(0)))
    }

    private fun openGuide(item: StreamItem) {
        val list = (found[ContentType.LIVE].orEmpty() + item).distinctBy { it.id }
        Session.zapList = list
        Session.zapTitle = "Search"
        startActivity(GuideActivity.intent(this, list.indexOfFirst { it.id == item.id }.coerceAtLeast(0), fromPlayer = false))
    }

    private fun reminder(h: OnTv) = GuideReminders.Reminder(h.channel.id, LiveOverlay.displayName(h.channel.name), h.p.title, h.p.start)

    /** A programme: on now, watch it; later, a reminder (approved 15). */
    private fun pickProgramme(h: OnTv) {
        val now = Guide.now()
        if (h.p.start <= now && h.p.end > now) { openChannel(h.channel, onTv.map { it.channel }.distinctBy { it.id }); return }
        val on = GuideReminders.toggle(this, reminder(h))
        showToast(this, if (on) "Reminder set: ${ProgrammeTitle.name(h.p.title)}, a minute before it starts" else "Reminder removed", Toast.LENGTH_SHORT, name = ProgrammeTitle.name(h.p.title))
        if (shownText.isEmpty()) showStart() else showResults()
        keepFocus("prog:${h.channel.id}:${h.p.start}")
    }

    /** The first thing below the bar: the first pill or the first result; [afterPills] skips the pills. */
    private fun focusFirst(afterPills: Boolean = false) {
        fun first(v: View): View? {
            if (v.visibility != View.VISIBLE) return null
            if (v.isFocusable && v !is ViewGroup) return v
            if (v.isFocusable && v is ViewGroup && v.descendantFocusability != ViewGroup.FOCUS_BLOCK_DESCENDANTS && v.isClickable) return v
            if (v is RecyclerView) return v.layoutManager?.findViewByPosition(0) ?: v
            if (v is ViewGroup) for (i in 0 until v.childCount) first(v.getChildAt(i))?.let { return it }
            return null
        }
        if (!afterPills && filters.visibility == View.VISIBLE) first(filters)?.let { it.requestFocus(); return }
        for (i in 0 until body.childCount) first(body.getChildAt(i))?.let { it.requestFocus(); return }
    }

    // ---- Voice ----

    private fun speechIntent(): Intent {
        val arabicFirst = Locale.getDefault().language == "ar"
        val primary = if (arabicFirst) "ar" else "en-US"
        val other = if (arabicFirst) "en-US" else "ar"
        return Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, primary)
            .putExtra("android.speech.extra.EXTRA_ADDITIONAL_LANGUAGES", arrayOf(other))
            .putExtra(android.speech.RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "Say a channel, movie or series name · قل اسم القناة أو الفيلم")
            .apply {
                if (android.os.Build.VERSION.SDK_INT >= 34) {
                    putExtra(android.speech.RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION, true)
                    putStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_DETECTION_ALLOWED_LANGUAGES, arrayListOf("en-US", "ar"))
                }
            }
    }

    private fun onMicPressed() {
        when {
            listening -> stopListening()
            !android.speech.SpeechRecognizer.isRecognitionAvailable(this) -> openSpeechWindow()
            androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED -> startListening()
            else -> askMic.launch(android.Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun startListening() {
        val r = recognizer ?: android.speech.SpeechRecognizer.createSpeechRecognizer(this).also { recognizer = it }
        r.setRecognitionListener(object : android.speech.RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = showListening(true)
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) = showLevel(rmsdB)
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {
                partialResults?.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let { useWords(it, final = false) }
            }
            override fun onResults(results: Bundle?) {
                showListening(false)
                results?.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let { useWords(it, final = true) }
            }
            override fun onError(error: Int) {
                showListening(false)
                val message = when (error) {
                    android.speech.SpeechRecognizer.ERROR_NO_MATCH, android.speech.SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Didn't catch that. Press Speak and try again."
                    android.speech.SpeechRecognizer.ERROR_NETWORK, android.speech.SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Voice search needs the internet."
                    android.speech.SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Allow the microphone to search by voice."
                    android.speech.SpeechRecognizer.ERROR_CLIENT -> null
                    else -> "Voice search isn't working right now."
                }
                message?.let { showToast(this@SearchActivity, it, Toast.LENGTH_SHORT) }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        showListening(true)
        r.startListening(speechIntent())
    }

    private fun stopListening() {
        recognizer?.cancel()
        showListening(false)
    }

    private fun openSpeechWindow() {
        try {
            showListening(true)
            val intent = speechIntent()
            val services = packageManager.queryIntentActivities(intent, 0).map { it.activityInfo.packageName }
            val preferred = listOf("com.google.android.katniss", "com.google.android.googlequicksearchbox", "com.google.android.tts")
            (preferred.firstOrNull { it in services } ?: services.singleOrNull())?.let { intent.setPackage(it) }
            speechWindow.launch(intent)
        } catch (e: android.content.ActivityNotFoundException) {
            showListening(false)
            showToast(this, "Voice search isn't available on this TV", Toast.LENGTH_SHORT)
        }
    }

    private fun useWords(words: String, final: Boolean) {
        query.setText(words)
        query.setSelection(words.length)
        if (final) { prefs.noteSearch(words); focusResults = true }
    }

    private fun showListening(on: Boolean) {
        listening = on
        micPill?.isActivated = on
        micPill?.text = if (on) "Listening" else "Speak"
        micPill?.post { if (currentFocus == null || currentFocus === window.decorView) micPill?.requestFocus() }
        findViewById<View>(R.id.voice_bars).visibility = if (on) View.VISIBLE else View.GONE
        query.hint = if (on) "Listening… speak in Arabic or English" else if (fromGuide) "Programmes on TV" else "Movies, series, channels, programmes, people"
        if (on) showLevel(0f)
    }

    private fun showLevel(rmsdB: Float) {
        val level = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
        val shape = floatArrayOf(0.5f, 0.85f, 1f, 0.7f, 0.45f)
        val max = 18 * resources.displayMetrics.density
        val min = 4 * resources.displayMetrics.density
        bars.forEachIndexed { i, bar ->
            val h = (min + (max - min) * level * shape[i]).toInt()
            if (bar.layoutParams.height != h) bar.layoutParams = bar.layoutParams.apply { height = h }
        }
    }
}
