package com.osama.xtreamtv

import coil.load
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Movies and Series (Glint 3.0, plan step 3): the rows page. Like a streaming service, not a list:
 * Home's top bar and hero (the title under the highlight), the page's buttons, then rows:
 * Recently added, Top rated, one row per real genre (the provider's "Action HD", "Action 4K" and
 * "أكشن" are one Action row, from the facts saved with the scores), then the provider's own
 * categories. A row's last card opens the whole of it as a grid.
 *
 * Rows are built a few at a time as the highlight goes down: a playlist can have a hundred
 * categories, and a row built is a row of pictures loading.
 */
class CatalogActivity : AppCompatActivity(), QuickMenu.Page {

    /** Sort and Filter lead the quick menu here too: they open the whole list as a grid, with the tool open. */
    /**
     * Sort and Filter lead the quick menu on these pages, and act at once wherever the highlight is
     * (owner, 2026-11-16: deep in a list they were thirty rows above). Sort takes the next order;
     * Filter opens its panel. Both work on the page's last section, "All of ...".
     */
    // Only while the highlight is in the "All of ..." section: anywhere else on the page they had
    // nothing to act on that the user could see (owner, 2026-11-17).
    override fun quickOptions(): List<QuickMenu.PageOption> = if (!inSection(currentFocus)) emptyList() else listOf(
        // OK steps through the orders; the menu stays and the list behind changes in place (no jump).
        QuickMenu.PageOption("Sort", R.drawable.ic_g_sort, SORTS[allSort], stays = true, statusNow = { SORTS[allSort] }) {
            if (allReady()) { allSort = (allSort + 1) % SORTS.size; remakeAll(focus = false) }
        },
        QuickMenu.PageOption("Filter", R.drawable.ic_g_filter, if (allFilter.count == 0) "None" else "${allFilter.count} on") {
            if (allReady()) {
                rememberPlace()
                val back = currentFocus
                val before = allFilter
                filterFromPanel = true
                allFilterUi?.openPanel {
                    filterFromPanel = false
                    // A new filter: the section starts again with its first poster (putAllRows). Only
                    // when nothing changed does the highlight go back where it was. (It went back to the
                    // old place's row number in the new list, deep down: the jump after Show, 17 Nov.)
                    if (allFilter == before && back?.takeIf { it.isAttachedToWindow && it.isShown }?.requestFocus() != true) quickFocusLost()
                }
            }
        },
    )

    /** The section exists on the page (its rows before it are built when needed); says so when its list is still being put in order. */
    private fun allReady(): Boolean {
        var guard = 0
        while (allHeader?.parent == null && waiting.isNotEmpty() && guard++ < 40) buildMore(1)
        if (allHeader?.parent != null) return true
        showToast(this, "One moment: the list is still being put in order", Toast.LENGTH_SHORT)
        return false
    }

    // Closing the quick menu lost the highlight deep in "All of ..." (the walk, 17 Nov): the place is
    // noted when it opens and taken back if the poster it was on is gone.
    override fun quickOpening() {
        rememberPlace()
        if (BuildConfig.APPLICATION_ID.endsWith(".glinttest")) {
            android.util.Log.i("GlintMenu", "open: scrollY=${scroll.scrollY} place=$place focus at ${currentFocus?.let { v -> IntArray(2).also { v.getLocationOnScreen(it) }.joinToString(",") }}")
            scroll.viewTreeObserver.addOnScrollChangedListener(object : android.view.ViewTreeObserver.OnScrollChangedListener {
                var n = 0
                override fun onScrollChanged() {
                    if (n++ < 6) android.util.Log.i("GlintMenu", "scroll moved to ${scroll.scrollY} (menu open=${QuickMenu.of(this@CatalogActivity)?.isOpen}) " +
                        Throwable().stackTrace.drop(1).filter { it.className.startsWith("com.osama") }.take(4).joinToString(" < ") { it.methodName + ":" + it.lineNumber })
                    else scroll.viewTreeObserver.removeOnScrollChangedListener(this)
                }
            })
        }
    }
    /** Sorted from the quick menu: closing it lands on the new order's first poster. */
    private var startSection = false
    override fun quickReturn(): Boolean {
        if (!startSection) return false
        startSection = false
        restorePlace()
        return true
    }

    override fun quickFocusLost() { if (place != null) restorePlace() else landOnFirst() }

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(Look.wrap(newBase))

    companion object {
        /** The choice "all categories". */
        const val CAT_ALL = "__all__"
        const val EXTRA_TYPE = "type"
        fun intent(context: Context, type: ContentType) = Intent(context, CatalogActivity::class.java).putExtra(EXTRA_TYPE, type.name)

        /** "See all" at the end of Home's Top rated rows (owner, 29 Nov): the page opens at its "All of ..." section, best rated first. */
        const val EXTRA_ALL_BEST = "all_best"
        fun allBestIntent(context: Context, type: ContentType) = intent(context, type).putExtra(EXTRA_ALL_BEST, true)

        /** The posters across the page in the "All of ..." section (the same card as the rows). */
        private const val ACROSS = 9
        private const val SECTION_SCALE = 0.955f

        /** Cards in a row before its "See all" card. */
        private const val ROW_CARDS = 25

        // The shapes a row can have: the page changes shape every few rows (owner, 2026-11-16:
        // a hundred rows of the same posters looked cheap).
        private const val POSTERS = 0
        private const val TOP = 1
        private const val CONTINUE = 2
        private const val TILES = 3
        private const val BANNERS = 4
        private const val SMALL_TILES = 5
        /** New episodes of your series: wide cards, poster and words. */
        private const val NEW_EPISODES = 6
        /** Browse by genre (premium pass pp5, approved 28 Nov): tinted cards with three posters. */
        private const val GENRES = 7

        /** Each genre's tint (the rest take one of these by their name). */
        private val GENRE_TINT = mapOf(
            "Action" to 0xD9D64838.toInt(), "Comedy" to 0xCCE8AA28.toInt(), "Horror" to 0xD9783CAA.toInt(), "Drama" to 0xD92878C8.toInt(),
            "Science Fiction" to 0xCC1EA096.toInt(), "Romance" to 0xCCD8508C.toInt(), "Crime" to 0xD9A0283C.toInt(), "Animation" to 0xCCE8782A.toInt(),
            "Documentary" to 0xCC3C9A5A.toInt(), "Thriller" to 0xCC4A5A78.toInt(), "Family" to 0xCC8CB43C.toInt(), "Fantasy" to 0xCC8C50D2.toInt(),
            "Mystery" to 0xCC3C46A0.toInt(), "Adventure" to 0xCCD2823C.toInt(), "War" to 0xCC6E7841.toInt(), "History" to 0xCC966E46.toInt(),
            "Music" to 0xCCB43CA0.toInt(), "Western" to 0xCCB4965A.toInt(), "Kids" to 0xCC50B4DC.toInt(), "Reality" to 0xCC64788C.toInt(),
        )

        /** A row is shown only with this many titles or tiles: a thin row looks unfinished. */
        private const val ROW_MIN = 5

        private val LANGUAGES = mapOf("ar" to "Arabic", "en" to "English", "tr" to "Turkish", "ko" to "Korean", "hi" to "Indian", "es" to "Spanish",
            "fr" to "French", "ja" to "Japanese", "zh" to "Chinese", "de" to "German", "it" to "Italian", "fa" to "Persian", "ru" to "Russian", "ur" to "Urdu")
        /** Genre rows shown: the biggest ones. */
        private const val GENRE_ROWS = 12
        /** A genre with fewer titles than this is not worth a row. */
        private const val GENRE_MIN = 8
        /** Rows built at first, and each time the highlight nears the last one built. */
        private const val FIRST_ROWS = 4
        private const val MORE_ROWS = 3

        /** The rows worked out for each kind, with what they were made from (playlist, lists, scores). */
        private val memo = HashMap<String, Made>()
        @Volatile private var extraMemo: Pair<Long, Map<String, Pair<String?, Int>>>? = null
        private val letterMemo = java.util.concurrent.ConcurrentHashMap<String, String>()
        private val nameMemo = java.util.concurrent.ConcurrentHashMap<String, String>()

        /** One low thread for the long jobs (the whole list in order): the pages' own work never waits behind them. */
        private val slow: kotlinx.coroutines.CoroutineDispatcher by lazy {
            java.util.concurrent.Executors.newSingleThreadExecutor { job -> Thread(job, "catalog-all").apply { priority = Thread.MIN_PRIORITY } }.asCoroutineDispatcher()
        }

        // By what the provider wrote, not by its number: two playlists use the same numbers for different titles.
        private fun nameKey(item: StreamItem) = item.name + "\t" + item.year.orEmpty()

        /** Another playlist was opened: its names are made again. */
        fun forgetNames() { nameMemo.clear(); letterMemo.clear(); lastPlaces.clear() }

        /** a15: Movies and Series each keep their own place when you go to another tab and back (row, card). */
        private val lastPlaces = HashMap<ContentType, Pair<Int, Int>>()

        /** Glint is in the background and the TV is short of memory: the pages' kept rows go too. */
        fun releaseRows() { forgetNames(); PageSnapshot.release(); android.os.Handler(android.os.Looper.getMainLooper()).post { memo.clear() } }

        // The clean name as shown (the text rules fold it for comparing and filing: fd12).
        private fun nameOf(item: StreamItem): String = nameMemo.getOrPut(nameKey(item)) { Versions.clean(item.name, item.year) }

        /** Each work's language and film series: read once, kept while the scores stay the same. */
        private fun extras(): Map<String, Pair<String?, Int>> {
            extraMemo?.takeIf { it.first == Ratings.version }?.let { return it.second }
            return runCatching { Ratings.db.langAndSeries() }.getOrDefault(emptyMap()).also { extraMemo = Ratings.version to it }
        }

        private val ARABIC = TextRules.ARABIC_LETTERS

        /** What a page's rows were made from: the lists, the scores, and the user's own (favourites, what is in progress, pins). */
        // (The day too: the smart rows change daily, m14.)
        private fun keyOf(prefs: Prefs, type: ContentType) = "${Ratings.version}:${prefs.favoriteIds(type).hashCode()}:" + backKeyOf(prefs, type)

        /**
         * What makes the page draw its rows again when you come back to it: the day, the playlist, its lists, what is in
         * progress, pins and row order. Not the scores (the background fill changes them every few seconds) nor the
         * favourites (they change in place: the marks and My list): coming back from Settings or a title rebuilt every
         * row (owner, 28 Nov).
         */
        /** One card per film or series, the latest copy (as on Home; owner, 28 Nov: Game of Thrones twice on Series). */
        // [byName]: a title's copies told by their names alone. Asked off the screen's thread, the scores answer only once all of
        // them are in memory: 1 to 1.5 s right after a start (25 Dec), which a saved page does not wait for.
        private fun continueEntriesOf(prefs: Prefs, type: ContentType, byName: Boolean = false): List<WatchEntry> =
            prefs.continueWatching(type).sortedByDescending { it.updated }.let { all ->
                if (all.size < 2) all else { val names = HashMap<String, Pair<String, Int?>>(); ContinueRow.onePerWork(all) { ContinueRow.workOf(it, true, names, byName) }.map { it.shown } }
            }.take(15)

        /** Off the screen's thread. A file that gave no length takes the library's, as on Home (emulator check 28 Nov). */
        private fun continueCardOf(e: WatchEntry): StreamItem =
            ContinueCard.item(e, if (e.duration <= 0 && e.position > 0) runCatching { ContinueCard.libraryLength(e) }.getOrDefault(0L) else 0L)

        private fun backKeyOf(prefs: Prefs, type: ContentType) = "${System.currentTimeMillis() / 86_400_000L}:${prefs.activeId}:${Session.listsVersion}:" +
            "${prefs.continueWatching(type).maxOfOrNull { it.updated } ?: 0}:${prefs.pinnedCategories(type).hashCode()}:" +
            "${prefs.catalogRowOrder(type).hashCode()}:${prefs.catalogRowHidden(type).hashCode()}"

        /** One place per work, of everything in a list: worked out once for all the pages (it was done again on each). */
        @Volatile private var worksMemo: Triple<String, List<StreamItem>, List<StreamItem>>? = null

        private fun worksOf(context: Context, all: List<StreamItem>): List<StreamItem> {
            val key = "${Session.listsVersion}:${Ratings.version}:${all.firstOrNull()?.type}:${all.size}"
            worksMemo?.takeIf { it.first == key && it.second === all }?.let { return it.third }
            val facts = TitleFilter.facts(context)
            val works = LinkedHashMap<String, StreamItem>()
            for (item in all) { val f = facts["${item.type.name}:${item.id}"] ?: continue; works.putIfAbsent(f.ref, item) }
            return works.values.toList().also { worksMemo = Triple(key, all, it) }
        }

        /** What a saved page's pictures depend on: another setting now, and it is not used. */
        private fun guardOf(context: Context) = "posters:${Prefs.officialPostersNow(context)}"

        /** Keeps the main page's rows for the next opening ([PageSnapshot]); each card with the picture it shows. Off the screen's thread. */
        private fun keep(context: Context, prefs: Prefs, type: ContentType, made: Made, count: Int) {
            // Before the saved answers are in memory a card would be kept with a lesser picture (as on Home).
            if (!Ratings.loaded) return
            val pl = prefs.activeId ?: return
            fun pic(i: StreamItem) = i.copy(image = Ratings.shownPoster(i) ?: i.image)
            val rows = made.rows.filter { !it.all && it.key != null }.map { r ->
                PageSnapshot.Row(r.key!!, r.name, r.count, r.more, r.note, r.kind, r.items.take(PageSnapshot.ROW_MAX).map(::pic),
                    r.tiles.take(PageSnapshot.ROW_MAX).map { t -> PageSnapshot.Tile(t.name, t.sub, pic(t.item), t.open, t.faces.map(::pic)) })
            }
            PageSnapshot.save(context, pl, type, PageSnapshot.Page(guardOf(context), prefs.favoriteIds(type).hashCode(), count, rows,
                made.choices.map { PageSnapshot.Choice(it.id, it.name, it.count) }))
        }

        private fun rowOf(r: PageSnapshot.Row) = Row(r.name, r.count, r.more, r.items, r.kind, r.tiles.map { Tile(it.name, it.sub, it.item, it.open, it.faces) }, r.note, key = r.key)

        @Volatile private var preparing = false

        /**
         * From Home, while the remote rests: the Movies page and the Series page are worked out
         * whole, on the one quiet thread, and kept. Opening one then shows it at once.
         */
        fun warm(context: Context, api: XtreamApi) {
            val app = context.applicationContext
            if (preparing) return
            preparing = true
            Jobs.launch("catalog warm", Jobs.Priority.REST, slow, Jobs.Service.PROVIDER) {
                try {
                    // The saved pages are read first: opened in the next seconds, a page draws them at once.
                    Prefs(app).activeId?.let { pl -> for (type in listOf(ContentType.MOVIE, ContentType.SERIES)) PageSnapshot.load(app, pl, type, guardOf(app)) }
                    // After Home's hand-off and its first moves (20 Nov: started at 2.5 s, its reads of the
                    // library made the glide and the hero stutter on the TV).
                    kotlinx.coroutines.delay(8_000)
                    // The pages made ahead take their turn with the other big jobs (HeavyGate, 30 Nov freeze on the TV).
                    HeavyGate.runSuspending("catalog warm") {
                    val prefs = Prefs(app)
                    // No reading of every saved picture and story into memory any more: about 14 s of
                    // reading on the TV with two playlists; each title's is read when it is shown.
                    runCatching { NewEpisodes.refresh(app, api) }
                    runCatching { prefs.backfillWorkKeys() }.getOrNull()?.let { if (it > 0) android.util.Log.i("GlintSpeed", "work keys added: $it") }
                    for (type in listOf(ContentType.MOVIE, ContentType.SERIES)) {
                        val started = android.os.SystemClock.uptimeMillis()
                        val key = keyOf(prefs, type)
                        val slot = "${type.name}:${Scope().key}"
                        if (memo[slot]?.key == key) continue
                        val all = Session.all(api, type)
                        if (all.isEmpty()) continue
                        val maker = Maker(app, type, Scope(), prefs, HashMap())
                        val d = prefs.activeId?.let { Taste.refs(it) }
                        val first = maker.firstRows(all, d)
                        val genres = maker.genreRows(all, d)
                        val categories = runCatching { Session.categoryCache[type] ?: api.categories(type).also { Session.categoryCache[type] = it } }.getOrDefault(emptyList())
                        val (rest, list) = maker.categoryRows(all, d, categories)
                        val every = maker.everyRows(all)
                        // Only if nothing it was made from changed meanwhile, and no page made it first.
                        if (keyOf(prefs, type) == key && memo[slot]?.key != key && (first.isNotEmpty() || genres.isNotEmpty() || rest.isNotEmpty()))
                            Made(key, maker.arrange(first + genres + rest) + every, list, maker.entries).let { memo[slot] = it; keep(app, prefs, type, it, all.size) }
                        PageSnapshot.release(type)
                        android.util.Log.i("GlintSpeed", "catalog ${type.name} prepared ${android.os.SystemClock.uptimeMillis() - started} ms")
                    }
                    }
                } catch (e: Exception) {
                    android.util.Log.i("GlintSpeed", "catalog prepare failed: ${e.javaClass.simpleName}")
                } finally {
                    preparing = false
                }
            }
        }

        /** Rows on each side of the highlight that keep their pictures; the ones further away let them go. */
        private const val KEEP = 5

        /** Rows ready below the highlight before the remote gets there. */
        private const val AHEAD = 8
        // (650 until 5 Dec: at a steady press every 0.8 s the building then met the next move, TV: about 170 ms of the first pass down.)
        private const val REST_MS = 1000L

        /** The categories panel: narrower than the quick menu (names and a count, nothing else; owner, 2026-11-16). */
        private const val PANEL_DP = 310
    }

    /**
     * Works out a page's rows. Apart from the screen, so that a page can be worked out before it
     * is opened ([warm]).
     */
    private class Maker(val context: Context, val type: ContentType, val scope: Scope, val prefs: Prefs, val entries: MutableMap<String, WatchEntry>) {
        val word get() = if (type == ContentType.SERIES) "series" else "movies"
        var pageCount = 0

        /** [list] in an order of today's (the same all day, another tomorrow); [salt] keeps two lists apart. */
        fun <T> daily(list: List<T>, salt: Int): List<T> = list.shuffled(java.util.Random(System.currentTimeMillis() / 86_400_000L * 31 + salt))

        /** Everything, one card per film, from A to Z: the page's last section. */
        fun everyRows(all: List<StreamItem>, how: Int = 0): List<Row> {
            // One card per work, standing for its best copy (Foundations fd1, Works).
            val d = prefs.activeId?.let { Taste.refs(it) }
            val works = Works.distinct(all, d)
            // [how]: the order asked for (See all: best rated, without the A to Z first, the slow part on a TV).
            return allRows(sortAll(Taste.cards(context, works, all, d), how))
        }

        /** One card per title in every row: among a title's copies (HD, 4K, dubbed) the best one, found for all the rows in one pass. */
        fun asCards(rows: List<Row>, all: List<StreamItem>, d: RatingsDb.TasteData?): List<Row> {
            val flat = rows.flatMap { r -> r.items.filter { !it.id.startsWith("more:") } }
            val cards = Taste.cards(context, flat, all, d)
            val swap = java.util.IdentityHashMap<StreamItem, StreamItem>()
            for (i in flat.indices) swap[flat[i]] = cards[i]
            return rows.map { r -> Row(r.name, r.count, r.more, r.items.map { swap[it] ?: it }, r.kind, r.tiles, r.note, r.all, r.key) }
        }

        /** The rows that are the viewer's own: new episodes of their series, Continue watching. They need no list: read fresh in a moment. */
        fun ownRows(byName: Boolean = false): List<Row> {
            val rows = ArrayList<Row>()
            val watching = continueEntriesOf(prefs, type, byName)
            // (Not emptied first: the cards of a saved page on the screen read them meanwhile.)
            entries.keys.retainAll(watching.mapTo(HashSet()) { it.key })
            // New episodes of your series (approved 2026-11-17): first, when there are any.
            if (type == ContentType.SERIES) {
                val fresh = NewEpisodes.cached(context)
                if (fresh.isNotEmpty()) rows += Row("New episodes of your series", 0, null, emptyList(), kind = NEW_EPISODES, key = "new_episodes",
                    tiles = fresh.map { f -> Tile(f.name, f.label, StreamItem(ContentType.SERIES, f.seriesId, f.name, f.image, null, f.ext, null, null), "ep:${f.episodeId}") },
                    note = "from My list and what you are watching")
            }
            if (watching.isNotEmpty()) rows += Row("Continue watching", 0, null, watching.map { e ->
                entries[e.key] = e
                continueCardOf(e)
            }, kind = CONTINUE, key = "continue")
            return rows
        }

        /**
         * A saved page as it opens now: the viewer's own rows fresh, the others as they were. My list is the saved one
         * while the favourites are the same (its cards are the best copies, found with the whole list).
         */
        fun fromSaved(page: PageSnapshot.Page): List<Row> {
            val kept = page.rows.filter { it.key != "new_episodes" && it.key != "continue" }.map(::rowOf)
            val mine = prefs.favorites(type)
            val rows = if (page.mine == prefs.favoriteIds(type).hashCode()) kept else {
                val at = kept.indexOfFirst { it.key == "my_list" }
                val rest = kept.filter { it.key != "my_list" }
                if (mine.isEmpty()) rest else {
                    val to = if (at >= 0) at else if (mine.size >= ROW_MIN) 0 else rest.indexOfFirst { it.key == "new" } + 1
                    rest.take(to) + Row("My list", 0, null, mine.take(ROW_CARDS), key = "my_list") + rest.drop(to)
                }
            }
            return arrange(ownRows(byName = !Ratings.loaded) + rows)
        }

        /** What opens the page: Continue watching, the newest good titles, the ten best. Quick to work out. */
        fun firstRows(all: List<StreamItem>, d: RatingsDb.TasteData?): List<Row> {
            val rows = ArrayList(ownRows())
            // My list right under it, from the first favourite on (owner, 2026-11-16: resume and favourites are rows).
            val mine = prefs.favorites(type)
            if (mine.size >= ROW_MIN) rows += Row("My list", 0, null, mine.take(ROW_CARDS), key = "my_list")
            // New, and worth opening the page with: a known score of 6 or more when enough titles have one.
            val facts = TitleFilter.facts(context)
            val newest = Taste.oneEach(all.filter { it.added > 0 }.sortedByDescending { it.added }.take(ROW_CARDS * 12), d)
            val good = newest.filter { (facts["${it.type.name}:${it.id}"]?.imdb ?: Float.NaN).let { s -> !s.isNaN() && s >= 6f } }
            // A series' date is the day its last episode came in: on the Series page the row says so.
            val series = type == ContentType.SERIES
            if (good.size >= ROW_MIN) rows += Row(if (series) "New episodes" else "New and well rated", 0, null, good.take(ROW_CARDS), note = if (series) "well rated series with something new" else null, key = "new")
            else if (newest.isNotEmpty()) rows += Row(if (series) "New episodes" else "Recently added", 0, null, newest.take(ROW_CARDS), key = "new")
            // (Approved 2026-11-17: a row of one or two posters is not what a page opens on.)
            if (mine.isNotEmpty() && mine.size < ROW_MIN) rows += Row("My list", 0, null, mine, key = "my_list")
            return asCards(rows, all, d)
        }

        /** Genres and languages as tiles, film series as banners, the smart rows. */
        fun genreRows(all: List<StreamItem>, d: RatingsDb.TasteData?): List<Row> {
            val rows = ArrayList<Row>()
            val facts = TitleFilter.facts(context)
            fun fact(item: StreamItem) = facts["${item.type.name}:${item.id}"]
            fun score(item: StreamItem) = fact(item)?.imdb?.takeIf { !it.isNaN() } ?: 0f
            val best = compareByDescending<StreamItem> { score(it) }.thenByDescending { it.added }
            // One place per work.
            val works = LinkedHashMap<String, StreamItem>()
            for (item in all) { val f = fact(item) ?: continue; works.putIfAbsent(f.ref, item) }
            val titles = works.values.toList()

            // Top 10: what the world watches this week, of what this playlist has (it changes by
            // itself; "the best of my playlist" never would: owner, 2026-11-16). With too few of them
            // here: ten of the playlist's best, a different ten every day.
            val week = runCatching { Trending.list(context, if (type == ContentType.SERIES) "tv" else "movie") }.getOrDefault(emptyList())
            val prefix = if (type == ContentType.MOVIE) "tmdb/movie/" else "tmdb/show/"
            val here = week.mapNotNull { works[prefix + it.trend.id] }.take(10)
            if (here.size >= ROW_MIN) rows += Row("Top ${here.size} this week", 0, null, here, kind = TOP, note = "of what the world is watching, in your playlist", key = "top")
            else {
                val day = System.currentTimeMillis() / 86_400_000L
                val ten = titles.filter { score(it) >= 7f }.sortedWith(best).take(60).shuffled(java.util.Random(day)).take(10).sortedWith(best)
                if (ten.size >= ROW_MIN) rows += Row("Best rated", 0, null, ten, kind = TOP, note = "a new ten every day", key = "top")
            }

            val byGenre = HashMap<String, ArrayList<StreamItem>>()
            for (item in titles) for (g in fact(item)!!.genres) byGenre.getOrPut(g) { ArrayList() }.add(item)
            // Each tile shows a different title (the best of its genre not already on a tile).
            val onTile = HashSet<String>()
            val onFaces = HashSet<String>()
            // Each tile's picture: one of its genre's five best, a different one each day (m14, approved 17 Nov).
            fun face(list: List<StreamItem>): StreamItem = list.sortedWith(best).let { s -> daily(s.take(5), list.size).firstOrNull { onTile.add(fact(it)!!.ref) } ?: s.first() }
            val genreTiles = byGenre.entries.filter { it.value.size >= GENRE_MIN }.sortedByDescending { it.value.size }.take(GENRE_ROWS)
                .map { (g, list) -> Tile(g, "%,d %s".format(list.size, word), face(list), "more:genre:$g",
                    // Three of the genre's best, none already on another genre's card (emulator check 28 Nov: The Godfather twice).
                    faces = list.sortedWith(best).distinctBy { fact(it)!!.ref }.let { s -> s.asSequence().filter { onFaces.add(fact(it)!!.ref) }.take(3).toList().ifEmpty { s.take(3) } }) }
            if (genreTiles.size >= 3) rows += Row("Browse by genre", 0, null, emptyList(), kind = GENRES, tiles = genreTiles, key = "genres")

            val extra = langAndSeries()
            val byLang = HashMap<String, ArrayList<StreamItem>>()
            val bySeries = HashMap<Int, ArrayList<StreamItem>>()
            for (item in titles) {
                val (lang, series) = extra[fact(item)!!.ref] ?: continue
                if (lang != null && lang in LANGUAGES) byLang.getOrPut(lang) { ArrayList() }.add(item)
                if (series > 0) bySeries.getOrPut(series) { ArrayList() }.add(item)
            }
            val langTiles = byLang.entries.filter { it.value.size >= GENRE_MIN }.sortedByDescending { it.value.size }.take(8)
                .map { (l, list) -> Tile(LANGUAGES.getValue(l), "%,d %s".format(list.size, word), face(list), "more:lang:$l") }
            if (langTiles.size >= 2) rows += Row("Browse by language", 0, null, emptyList(), kind = TILES, tiles = langTiles, note = "the language it was made in", key = "languages")

            // Film series with two films or more here, the fullest first; named after the first film.
            if (type == ContentType.MOVIE) {
                // Every film series the playlist has two films or more of (it showed only twelve: owner, 2026-11-16).
                val known = extra.values.count { it.second > 0 }
                android.util.Log.i("GlintSpeed", "catalog film series: ${bySeries.size} known here, ${bySeries.values.count { it.size >= 2 }} with two films or more; works that know their series: $known of ${titles.size}")
                // The fullest first, then a different order each day for the rest (m14).
                val series = bySeries.values.filter { it.size >= 2 }.sortedByDescending { it.size }
                val banners = (series.take(3) + daily(series.drop(3), 0)).map { list ->
                    val inOrder = list.sortedBy { fact(it)?.year?.takeIf { y -> y > 0 } ?: 9999 }
                    val first = inOrder.first()
                    Tile(seriesName(inOrder.map { Versions.shownName(it) }), TextRules.counted(list.size, "movie"), first, "more:series:${extra[fact(first)!!.ref]?.second ?: 0}")
                }
                if (banners.size >= 2) rows += Row("Collections", 0, null, emptyList(), kind = BANNERS, tiles = banners, note = "movie series, in story order", key = "collections")
            }

            val awards = titles.filter { fact(it)?.award != null }.sortedWith(best)
            if (awards.size >= ROW_MIN) rows += Row("Award winners", 0, null, awards.take(ROW_CARDS), key = "awards")
            val fresh = titles.filter { (fact(it)?.rt ?: -1) >= 90 }.sortedWith(compareByDescending<StreamItem> { fact(it)?.rt ?: 0 }.thenByDescending { score(it) })
            if (fresh.size >= ROW_MIN) rows += Row("Certified fresh", 0, null, fresh.take(ROW_CARDS), key = "fresh")
            // Hidden gems: a very good score, no award, not among the best known (the Top 10 and the award row).
            val known = (awards.take(ROW_CARDS) + titles.sortedWith(best).take(40)).mapTo(HashSet()) { fact(it)!!.ref }
            // A new set of hidden gems each day, from the best eighty (m14).
            val gems = daily(titles.filter { score(it) >= 7.5f && fact(it)!!.ref !in known }.sortedWith(best).take(80), 1).take(ROW_CARDS).sortedWith(best)
            if (gems.size >= ROW_MIN) rows += Row("Hidden gems", 0, null, gems, key = "gems")
            return asCards(rows, all, d)
        }

        /**
         * A genre's, category's, language's or film series' page: the newest good ones, its ten best,
         * its award winners, tiles that narrow it (by language, by decade, its genres), then all of it
         * from A to Z in rows that continue down. A small one opens straight on all of it.
         */
        fun scopedRows(all: List<StreamItem>, d: RatingsDb.TasteData?, early: (List<Row>) -> Unit = {}): List<Row> {
            val rows = ArrayList<Row>()
            val facts = TitleFilter.facts(context)
            fun fact(item: StreamItem) = facts["${item.type.name}:${item.id}"]
            fun score(item: StreamItem) = fact(item)?.imdb?.takeIf { !it.isNaN() } ?: 0f
            val best = compareByDescending<StreamItem> { score(it) }.thenByDescending { it.added }
            val extra = langAndSeries()
            var base: List<StreamItem> = if (scope.mine) prefs.favorites(type) else if (scope.cat != null) scope.cat.split(',').toSet().let { ids -> Taste.oneEach(all.filter { item -> item.categoryIds.any { it in ids } }, d) } else worksOf(context, all)
            base = base.filter { item ->
                val f = fact(item)
                (scope.genre == null || f?.genres?.contains(scope.genre) == true) &&
                    (scope.lang == null || f != null && extra[f.ref]?.first == scope.lang) &&
                    (scope.series == 0 || f != null && extra[f.ref]?.second == scope.series) &&
                    (scope.decade == 0 || f != null && Scope.decadeOf(f.year) == scope.decade)
            }
            if (base.isEmpty()) return rows
            pageCount = base.size
            val name = scope.name
            if (scope.series > 0) {
                rows += Row("In story order", 0, null, base.sortedBy { fact(it)?.year?.takeIf { y -> y > 0 } ?: 9999 })
                return asCards(rows, all, d)
            }
            // (From twelve titles on. A category whose titles have no dates or few scores still gets its
            // rows: the provider's own order stands in for "new", and any score counts for the ten best.
            // Owner, 2026-11-16: a category showed only "All of ...".)
            if (base.size >= 12) {
                val newest = base.filter { it.added > 0 }.sortedByDescending { it.added }
                val good = newest.filter { score(it) >= 6f }
                if (good.size >= ROW_MIN) rows += Row("New in $name", 0, null, good.take(ROW_CARDS))
                else if (newest.size >= ROW_MIN) rows += Row("New in $name", 0, null, newest.take(ROW_CARDS))
                else rows += Row("Latest in $name", 0, null, base.take(ROW_CARDS))
                val top = base.filter { score(it) > 0f }.sortedWith(best).take(10)
                if (top.size >= ROW_MIN) rows += Row("Best rated in $name", 0, null, top, kind = TOP)
                val awards = base.filter { fact(it)?.award != null }.sortedWith(best)
                if (awards.size >= ROW_MIN) rows += Row("Award winners", 0, null, awards.take(ROW_CARDS))
                val onTile = HashSet<String>()
                fun face(list: List<StreamItem>): StreamItem = list.sortedWith(best).let { s -> daily(s.take(5), list.size).firstOrNull { onTile.add("${it.type.name}:${it.id}") } ?: s.first() }
                if (scope.genre == null) {
                    val by = HashMap<String, ArrayList<StreamItem>>()
                    for (item in base) for (g in fact(item)?.genres.orEmpty()) by.getOrPut(g) { ArrayList() }.add(item)
                    val tiles = by.entries.filter { it.value.size >= ROW_MIN }.sortedByDescending { it.value.size }.take(GENRE_ROWS)
                        .map { (g, list) -> Tile(g, "%,d %s".format(list.size, word), face(list), "more:genre:$g") }
                    if (tiles.size >= 2) rows += Row("Its genres", 0, null, emptyList(), kind = TILES, tiles = tiles)
                }
                if (scope.lang == null) {
                    val by = HashMap<String, ArrayList<StreamItem>>()
                    for (item in base) { val l = fact(item)?.let { extra[it.ref]?.first } ?: continue; if (l in LANGUAGES) by.getOrPut(l) { ArrayList() }.add(item) }
                    val tiles = by.entries.filter { it.value.size >= ROW_MIN }.sortedByDescending { it.value.size }.take(8)
                        .map { (l, list) -> Tile(LANGUAGES.getValue(l), "%,d %s".format(list.size, word), face(list), "more:lang:$l") }
                    if (tiles.size >= 2) rows += Row("By language", 0, null, emptyList(), kind = TILES, tiles = tiles)
                }
                if (scope.decade == 0) {
                    val by = HashMap<Int, ArrayList<StreamItem>>()
                    for (item in base) { val dec = Scope.decadeOf(fact(item)?.year ?: 0); if (dec != 0) by.getOrPut(dec) { ArrayList() }.add(item) }
                    val tiles = by.entries.filter { it.value.size >= ROW_MIN }.sortedByDescending { it.key }
                        .map { (dec, list) -> Tile(Scope.decadeName(dec)!!, "%,d %s".format(list.size, word), face(list), "more:decade:$dec") }
                    if (tiles.size >= 2) rows += Row("By decade", 0, null, emptyList(), kind = TILES, tiles = tiles)
                }
            }
            // The rows above are shown while the whole list is put in order (a big genre took 4 s in one go).
            val t0 = android.os.SystemClock.uptimeMillis()
            val head = asCards(rows, all, d)
            android.util.Log.i("GlintSpeed", "catalog page ${scope.key} head cards ${android.os.SystemClock.uptimeMillis() - t0} ms")
            if (head.isNotEmpty()) early(head)
            rows.clear()
            // All of it: rows of the same posters that simply continue down, from A to Z until another order is chosen.
            val cards = asCards(listOf(Row("", 0, null, base, all = true)), all, d).first().items
            return head + allRows(sortAll(cards, 0))
        }

        /** Each work's language and film series: read once, kept while the scores stay the same. */
        fun langAndSeries(): Map<String, Pair<String?, Int>> = extras()

        fun <T> pinnedFirst(list: List<T>, id: (T) -> String): List<T> {
            val pins = prefs.pinnedCategories(type)
            if (pins.isEmpty()) return list
            val at = pins.withIndex().associate { it.value to it.index }
            // (A card of several joined categories is pinned by its first one.)
            fun first(t: T) = id(t).substringBefore(',')
            return list.filter { first(it) in at }.sortedBy { at[first(it)] } + list.filter { first(it) !in at }
        }

        /**
         * A film series' name, from its films' names: the words they all begin with ("Iron Man" for
         * Iron Man 1, 2 and 3; it read "Iron Man 1": owner, 2026-11-16); else the first film's name
         * without its number or part.
         */
        fun seriesName(names: List<String>): String {
            val words = names.map { it.substringBefore(":").trim().split(' ').filter { w -> w.isNotBlank() } }
            var n = 0
            while (words.all { it.size > n } && words.map { it[n].lowercase() }.distinct().size == 1) n++
            val number = Regex("(?i)^([0-9]+|i{1,3}|iv|v|part|chapter|vol[.]?|volume)$")
            val common = words.first().take(n).dropLastWhile { number.matches(it) }
            val name = if (common.joinToString("").length >= 3) common else words.first().dropLastWhile { number.matches(it) }.ifEmpty { words.first() }
            return name.joinToString(" ").trimEnd('-', ',', ' ')
        }

        /** The provider's own categories as one row of tiles (in the user's order, hidden ones left out); and the panel's list. */
        fun categoryRows(all: List<StreamItem>, d: RatingsDb.TasteData?, categories: List<Category>): Pair<List<Row>, List<Choice>> {
            val lines = ArrayList<Choice>()
            // Counted as the page counts them (one per work; 4 Dec: 21,790 here, 21,787 on the page).
            val titles = Works.distinct(all, prefs.activeId?.let { Taste.refs(it) }).size
            lines += Choice(CAT_ALL, if (type == ContentType.SERIES) "All series" else "All movies", titles)
            val hidden = prefs.hiddenCategories(type)
            val order = prefs.categoryOrder(type).withIndex().associate { it.value to it.index }
            val inCategory = HashMap<String, ArrayList<StreamItem>>()
            for (item in all) for (c in item.categoryIds) inCategory.getOrPut(c) { ArrayList() }.add(item)
            val tiles = ArrayList<Tile>()
            val visible = pinnedFirst(categories.filter { it.id !in hidden }.sortedBy { order[it.id] ?: Int.MAX_VALUE }) { it.id }
            for ((ids, shown) in CategoryMap.joined(visible, type)) {
                // The titles of every category of the card, each once.
                val seen = HashSet<String>()
                val list = ArrayList<StreamItem>()
                for (c in ids.split(',')) for (i in inCategory[c].orEmpty()) if (seen.add(i.id)) list.add(i)
                if (list.isEmpty()) continue
                lines += Choice(ids, shown, list.size)
                tiles += Tile(shown, "%,d".format(list.size), list.firstOrNull { it.image != null } ?: list.first(), "more:cat:$ids")
            }
            val rows = if (tiles.isEmpty()) emptyList() else listOf(Row("Your categories", 0, null, emptyList(), kind = SMALL_TILES, tiles = tiles, note = "from your provider", key = "categories"))
            return rows to lines
        }

        fun cleanName(item: StreamItem): String = nameOf(item)

        /**
         * The main page's rows in the viewer's order, the hidden ones left out (Settings > Arrange the Movies / Series
         * page). Rows without a key (the "All of ..." rows) keep their place at the end.
         */
        fun arrange(rows: List<Row>): List<Row> {
            if (!scope.none || !arranged()) return rows
            val hidden = prefs.catalogRowHidden(type)
            val rank = prefs.catalogRowOrder(type).withIndex().associate { it.value to it.index }
            val keyed = rows.filter { it.key != null && it.key !in hidden }.sortedBy { rank[it.key] ?: Int.MAX_VALUE }
            return keyed + rows.filter { it.key == null }
        }

        /** True when the viewer moved or hid a row: the page then waits for all its rows before showing them in order. */
        fun arranged(): Boolean = scope.none && (prefs.catalogRowHidden(type).isNotEmpty() ||
            prefs.catalogRowOrder(type) != (if (type == ContentType.SERIES) Prefs.CATALOG_ROWS_SERIES else Prefs.CATALOG_ROWS_MOVIE))

        /** [list] in one of the section's orders. Off the screen's thread for a long list. */
        fun sortAll(list: List<StreamItem>, how: Int): List<StreamItem> = when (how) {
            1 -> list.sortedByDescending { it.added }
            // By the year the title came out (the library's, else the provider's); within a year the
            // latest added first; a title with no year known goes last.
            2 -> {
                val facts = TitleFilter.facts(context)
                list.map { ((facts["${it.type.name}:${it.id}"]?.year?.takeIf { y -> y > 0 } ?: it.year?.take(4)?.toIntOrNull() ?: 0)) to it }
                    .sortedWith(compareByDescending<Pair<Int, StreamItem>> { it.first }.thenByDescending { it.second.added }).map { it.second }
            }
            3 -> {
                val facts = TitleFilter.facts(context)
                list.map { (facts["${it.type.name}:${it.id}"]?.imdb?.takeIf { s -> !s.isNaN() } ?: 0f) to it }.sortedWith(compareByDescending<Pair<Float, StreamItem>> { it.first }.thenByDescending { it.second.added }).map { it.second }
            }
            // A to Z by the text rules (fd12, owner 2026-11-18): numbers first and by value, then A to Z,
            // then the Arabic names; "The", "A", "An" and "ال" in front are not counted ("The Godfather" under G).
            else -> TextRules.sorted(list) { cleanName(it) }.also { sorted -> for (item in sorted) letterOf(item) }
        }

        fun allRows(list: List<StreamItem>, from: Int = 0): List<Row> = list.drop(from).chunked(ACROSS).map { Row("", 0, null, it, all = true) }

        /** The letter a title is filed under: always the first letter of its A to Z key (text rules, fd12). */
        fun letterOf(item: StreamItem): String = letterMemo.getOrPut(nameKey(item)) { TextRules.letterOf(cleanName(item)) }

    }

    /** One row before it is built: its name, what its "See all" opens, its cards. */
    private class Row(
        val name: String, val count: Int, val more: String?, val items: List<StreamItem>,
        val kind: Int = POSTERS, val tiles: List<Tile> = emptyList(), val note: String? = null,
        /** A row of the "All of ..." section (the letters jump inside it). */
        val all: Boolean = false,
        /** The main page's rows that Settings > Arrange the Movies / Series page can move or hide; null: the others. */
        val key: String? = null,
    )

    /**
     * A wide picture tile: a genre, a language, a film series or a category. [item]: the title whose
     * picture it shows (and the hero while it is highlighted); [open]: what OK opens (see [open]).
     */
    private class Tile(val name: String, val sub: String, val item: StreamItem, val open: String, val faces: List<StreamItem> = emptyList())

    /** A line of the categories panel: what OK opens ([id]: a category, or one of Browse's own), its name and how many it holds (-1: not counted). */
    private class Choice(val id: String, val name: String, val count: Int)

    private class Made(val key: String, val rows: List<Row>, val choices: List<Choice>, val entries: Map<String, WatchEntry> = emptyMap())

    /**
     * What a page is about: nothing (the Movies or Series page itself), or a genre, one of the
     * provider's categories, a language, a film series, narrowed further by a decade or a language.
     * Every such page has the same shape as the main one (owner, 2026-11-16: one kind of page).
     */
    private class Scope(
        val genre: String? = null, val cat: String? = null, val catName: String? = null, val lang: String? = null,
        val series: Int = 0, val seriesName: String? = null, val decade: Int = 0,
        /** The user's own list (favourites). */
        val mine: Boolean = false,
    ) {
        val none get() = genre == null && cat == null && lang == null && series == 0 && decade == 0 && !mine
        val name get() = listOfNotNull("My list".takeIf { mine }, seriesName, catName, genre, lang?.let { LANGUAGES[it] }, decadeName(decade)).joinToString("  ·  ")
        val key get() = "$genre|$cat|$lang|$series|$decade|$mine"
        fun with(genre: String? = this.genre, cat: String? = this.cat, catName: String? = this.catName, lang: String? = this.lang,
                 series: Int = this.series, seriesName: String? = this.seriesName, decade: Int = this.decade) = Scope(genre, cat, catName, lang, series, seriesName, decade, mine)
        fun into(i: Intent): Intent = i.putExtra("s_genre", genre).putExtra("s_cat", cat).putExtra("s_cat_name", catName).putExtra("s_lang", lang)
            .putExtra("s_series", series).putExtra("s_series_name", seriesName).putExtra("s_decade", decade).putExtra("s_mine", mine)

        companion object {
            fun from(i: Intent) = Scope(i.getStringExtra("s_genre"), i.getStringExtra("s_cat"), i.getStringExtra("s_cat_name"), i.getStringExtra("s_lang"),
                i.getIntExtra("s_series", 0), i.getStringExtra("s_series_name"), i.getIntExtra("s_decade", 0), i.getBooleanExtra("s_mine", false))
            /** 1990 for the 1990s; 1 for everything before ("Classics"); 0 when the year is not known. */
            fun decadeOf(year: Int) = if (year <= 0) 0 else if (year < 1990) 1 else year / 10 * 10
            fun decadeName(d: Int): String? = when (d) { 0 -> null; 1 -> "Classics"; else -> "${d}s" }
        }
    }

    private lateinit var scope: Scope
    private fun page(to: Scope) = PageFade.leave(this, topBar.ownTab) {
        startActivity(to.into(intent(this, type)))
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }
    private val crumb get() = "\u200E" + (if (type == ContentType.SERIES) "Series" else "Movies") + "  ›  " + scope.name + "\u200E"

    private lateinit var api: XtreamApi
    private lateinit var prefs: Prefs
    private lateinit var type: ContentType
    private lateinit var hero: HomeHero
    private lateinit var column: LinearLayout
    private lateinit var scroll: FocusScrollView
    private lateinit var topBar: GlintTopBar
    private val waiting = ArrayDeque<Row>()
    private val built = ArrayList<RecyclerView>()
    /** The My list row, when the page has one: a favourite added or removed shows in it at once (owner, 28 Nov). */
    private var myList: RecyclerView? = null
    /** The Continue watching row: drawn again from what is saved each time the page shows (rows kept in memory were
     *  made before the library could say a film's length: Interstellar had no line, owner 28 Nov). */
    private var continueList: RecyclerView? = null

    private fun refreshContinue() {
        val a = continueList?.adapter as? ItemAdapter ?: return
        lifecycleScope.launch {
            val (list, fresh) = withContext(Dispatchers.Default) { continueEntriesOf(prefs, type).let { l -> l to l.map { continueCardOf(it) } } }
            if (isDestroyed || fresh.isEmpty() || fresh == a.items) return@launch
            list.forEach { entries[it.key] = it }
            a.submit(fresh)
            // The hero on one of these titles: its time left follows the card's (as on Home).
            if (::hero.isInitialized) hero.current?.let { h -> fresh.firstOrNull { it.id == h.id && it.type == h.type } }?.let(hero::refreshResume)
        }
    }
    private val reasons = HashMap<RecyclerView, String>()
    private var loadedLists = -1
    private var choices: List<Choice> = emptyList()
    /** Cards are shared between the rows: a new row takes its cards from the ones that left the screen. */
    private val cardPool = RecyclerView.RecycledViewPool().apply { setMaxRecycledViews(0, 40) }

    private val word get() = if (type == ContentType.SERIES) "series" else "movies"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        api = Session.api(this) ?: run { finish(); return }
        prefs = Prefs(this)
        type = runCatching { ContentType.valueOf(intent.getStringExtra(EXTRA_TYPE) ?: "MOVIE") }.getOrDefault(ContentType.MOVIE)
        pendingAllBest = intent.getBooleanExtra(EXTRA_ALL_BEST, false)
        cameFromSeeAll = pendingAllBest
        // a15: opened from the tabs, the page goes back to where you were on it (See all opens at its own section).
        if (!pendingAllBest && savedInstanceState == null) place = lastPlaces[type]
        // The last card the highlight was on, kept as it moves: going up to the tabs leaves the rows first.
        window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { _, now -> placeOf(now)?.let { lastPlaces[type] = it } }
        scope = Scope.from(intent)
        Appearance.apply(this)
        setContentView(R.layout.activity_catalog)
        // The page opens with a short fade (owner approved, 2026-11-17: it was a hard cut): it
        // starts dark and comes up when its first rows are there (PageFade).
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
        // (The ring is cut where the rows are: at the edge under a section's pinned line.)
        FocusGlide(this) {
            val edge = scroll.clipBounds?.top ?: return@FocusGlide 0
            val at = IntArray(2).also { scroll.getLocationInWindow(it) }[1]
            val content = IntArray(2).also { findViewById<View>(android.R.id.content).getLocationInWindow(it) }[1]
            at - content + edge
        }
        column = findViewById(R.id.home_rows)
        scroll = findViewById(R.id.home_scroll)
        TouchUi.settleOnRows(scroll, column) { row -> if (::hero.isInitialized) TouchUi.firstShown(row)?.let { onCard(row, it) } }
        // Opened by See all: the rows stay unseen until the page is at "All of ..." (owner, 29 Nov: it showed the first
        // row, then went down). They show after 8 s whatever happens.
        if (pendingAllBest) {
            column.alpha = 0f
            // On a slow TV the whole list takes a while (16,000 films: 27 s on the owner's TV, 29 Nov): a line says so.
            val content = findViewById<android.widget.FrameLayout>(android.R.id.content)
            allBestNote = TextView(this, null, 0, R.style.GText_Body).apply {
                text = "Putting all your ${if (type == ContentType.SERIES) "series" else "movies"} in order, best rated first…"
                setTextColor(themeColor(R.attr.appTileCount))
            }
            content.addView(allBestNote, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.BOTTOM or android.view.Gravity.START).apply {
                leftMargin = resources.getDimensionPixelSize(R.dimen.g_edge); bottomMargin = dp(120)
            })
            // Whatever happens, the page shows after 45 s (the jump still comes when the list is ready).
            column.postDelayed({ if (column.alpha < 1f) { dropAllBestNote(); column.animate().alpha(1f).setDuration(GlintMotion.ROWS_IN).setInterpolator(GlintMotion.ARRIVE).start() } }, 45_000)
        }
        // The page moves by follow() alone, in one glide. (The view's own scroll to the highlight
        // and ours, started a moment apart, made the second one a jump: owner, 2026-11-16,
        // "it is like jumping not scrolling".)
        scroll.selfScroll = true
        topBar = GlintTopBar(this, type)
        PageFade.arrive(this, topBar.ownTab)
        hero = HomeHero(
            this,
            onMain = ::heroMain,
            onDetails = { item -> open(item) },
            onFavourite = { item -> prefs.toggleFavorite(item).also { refreshStars() } },
            isFavourite = { item -> prefs.isFavorite(item) },
        )
        hero.kindSaid = true
        window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { _, now -> follow(now) }
        // The page moved: a moment later the rows now far away let their cards go, the near ones take them back.
        scroll.viewTreeObserver.addOnScrollChangedListener { column.removeCallbacks(tidy); column.postDelayed(tidy, 250); updatePinned() }
        if (BuildConfig.GLINT_TEST) window.decorView.viewTreeObserver.addOnDrawListener { SlowMark.frame("catalog ${type.name} ${android.os.SystemClock.uptimeMillis() - lastKeyAt} ms after a key:") }
        // Trailers and the picture frame, exactly as on Home (the same piece).
        idle = HomeIdle(
            this, findViewById(R.id.hero_trailer), findViewById(R.id.hero_art), scroll, findViewById(R.id.hero_shade),
            heroItem = { hero.current?.takeIf { !it.id.startsWith("more:") } },
            ambientItems = { built.take(3).flatMap { (it.adapter as? ItemAdapter)?.items.orEmpty() }.filter { !it.id.startsWith("more:") && it.id !in entries } },
            // No trailer inside the "All of ..." section: it is for finding, and the rows stepping
            // down for a trailer left a gap under the section's line (seen 2026-11-16).
            busy = { QuickMenu.of(this)?.isOpen == true || panel != null || heroCompact },
            open = { item -> open(item) },
        )
        addButtons()
        // While the first rows are on their way the highlight is held out of sight, and goes
        // straight to the first row. (It stood on "All categories" for a moment first, then moved:
        // owner, 2026-11-17.)
        lander = View(this).apply { isFocusable = true; alpha = 0f; setTag(R.id.focus_fx, true); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        findViewById<android.widget.FrameLayout>(R.id.home_root).addView(lander, android.widget.FrameLayout.LayoutParams(1, 1))
        lander?.requestFocus()
        load()
        if (BuildConfig.APPLICATION_ID.endsWith(".glinttest")) drawCostForTests()
    }

    /**
     * Glint test builds: what this page costs to draw whole, and what each layer of it costs.
     *   adb shell am broadcast -a com.osama.xtreamtv.glinttest.DRAWCAT [--es hide hero_art,hero_shade,...]
     * Draws the page 60 times with the named views hidden and logs "GlintSpeed: catalog draw <ms a frame>".
     */
    private fun drawCostForTests() {
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val names = i.getStringExtra("hide").orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
                val hidden = names.mapNotNull { n -> resources.getIdentifier(n, "id", packageName).takeIf { it != 0 }?.let { findViewById<View?>(it) } }.filter { it.visibility == View.VISIBLE }
                hidden.forEach { it.visibility = View.INVISIBLE }
                val root = findViewById<View>(R.id.home_root)
                val choreographer = android.view.Choreographer.getInstance()
                var frames = -10
                var from = 0L
                choreographer.postFrameCallback(object : android.view.Choreographer.FrameCallback {
                    override fun doFrame(now: Long) {
                        if (frames == 0) from = now
                        if (frames == 60) {
                            val each = (now - from) / 60 / 1_000_000.0
                            android.util.Log.i("GlintSpeed", "catalog draw ${"%.1f".format(java.util.Locale.US, each)} ms hidden=${names.joinToString("+").ifEmpty { "nothing" }}")
                            hidden.forEach { it.visibility = View.VISIBLE }
                            return
                        }
                        frames++
                        root.invalidate()
                        scroll.invalidate()
                        choreographer.postFrameCallback(this)
                    }
                })
            }
        }
        MainSampler.register(this)
        val filter = android.content.IntentFilter("com.osama.xtreamtv.glinttest.DRAWCAT")
        if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED) else registerReceiver(receiver, filter)
        lifecycle.addObserver(androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_DESTROY) runCatching { unregisterReceiver(receiver) } })
    }

    private lateinit var idle: HomeIdle

    /**
     * Where the highlight was when the page was left (row and card): coming back from a title or
     * another page returns there (owner, 2026-11-16: Back from a category landed on the Home tab,
     * and the row had to be found again nine rows down).
     */
    private var place: Pair<Int, Int>? = null

    private fun rememberPlace() {
        placeOf(currentFocus)?.let { place = it; lastPlaces[type] = it }
    }

    /** The row and card [f] is on, or null when it is not a card in the rows (the tabs, a button). */
    private fun placeOf(f: View?): Pair<Int, Int>? {
        f ?: return null
        val row = generateSequence(f) { it.parent as? View }.firstOrNull { it is RecyclerView && it.parent === column } as? RecyclerView ?: return null
        val card = generateSequence(f) { it.parent as? View }.firstOrNull { it.parent === row } ?: return null
        val at = built.indexOf(row)
        val pos = row.getChildAdapterPosition(card)
        return if (at >= 0 && pos >= 0) at to pos else null
    }

    private fun restorePlace(tries: Int = 0) {
        val (at, pos) = place ?: return
        while (built.size <= at && waiting.isNotEmpty()) buildMore(1)
        val row = built.getOrNull(at) ?: run { place = null; landOnFirst(); return }
        this.at = at
        wake(row)
        if (!hasWindowFocus() || !row.isShown) { if (tries < 25) column.postDelayed({ restorePlace(tries + 1) }, 80) else place = null; return }
        val card = row.layoutManager?.findViewByPosition(pos)
        if (card == null) {
            // Only a row that has drawn its cards: before that, a card on its first screen was slid to the left edge (25 Dec).
            if (row.childCount > 0) row.scrollToPosition(pos)
            if (tries < 25) column.postDelayed({ restorePlace(tries + 1) }, 80) else place = null
            return
        }
        place = null
        if (!card.isFocused) card.requestFocus()
    }

    override fun onResume() {
        super.onResume()
        topBar.start()
        // Coming back to this page (from one opened from it): it comes up out of the dark it left in.
        if (risen) PageFade.arrive(this, topBar.ownTab)
        if (::idle.isInitialized) idle.start()
        val back = backKeyOf(prefs, type)
        if (loadedKey.isEmpty() || loadedBackKey == back) restorePlace()
        // A newer list arrived, or a film in progress changed on a title's page: the rows are made again, and the
        // highlight returns to its place in them. Favourites and marks change in place.
        // pp9 (TV, 10 Dec): a row filled again here (a film in progress, a favourite) made the page's first frame back
        // 0.15 s later and the picture of the title page waited on it; coming back, the rows change once it has faded.
        val refresh = { refreshStars(); refreshContinue(); (myList?.adapter as? ItemAdapter)?.let { a -> val mine = prefs.favorites(type).take(ROW_CARDS); if (mine.isNotEmpty() && mine != a.items) a.submit(mine) } }
        if (loadedKey.isNotEmpty() && loadedBackKey != back) load()
        else if (risen) column.postDelayed({ if (!isDestroyed) refresh() }, GlintMotion.TITLE_COVER_OUT + 450L) else refresh()
    }

    override fun onPause() {
        topBar.stop()
        if (::idle.isInitialized) idle.stop()
        rememberPlace()
        super.onPause()
    }

    override fun onDestroy() {
        if (::hero.isInitialized) hero.stop()
        super.onDestroy()
    }

    // ---- The page's buttons ----

    private lateinit var buttons: LinearLayout
    private var nameButton: TextView? = null

    private fun addButtons() {
        val d = resources.displayMetrics.density
        buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = (2 * d).toInt(); bottomMargin = (4 * d).toInt() }
        }
        buttons.addView(Glint.pill(this, if (scope.none) "All categories" else scope.name, R.drawable.ic_g_episodes).apply {
            nameButton = this
            setTag(R.id.focus_fx, true)
            // Up goes to this page's own tab, not the first one in the bar.
            nextFocusUpId = topBar.ownTab
            setOnClickListener { openCategories() }
        })
        // Surprise me (approved extra; plan m9): one good title you have not seen, from this page.
        buttons.addView(Glint.pill(this, "Surprise me", R.drawable.ic_g_shuffle).apply {
            setTag(R.id.focus_fx, true)
            nextFocusUpId = topBar.ownTab
            setOnClickListener { surprise() }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = (8 * d).toInt() })
        column.addView(buttons)
    }

    // ---- Rows ----

    /**
     * Opening: loading shapes at once, then the first two rows (quick to work out), then the genre
     * and category rows behind them. The rows worked out are kept while the lists and scores stay
     * the same, so coming back to the page is instant.
     */
    private var loadStartedAt = 0L
    private var loadedKey = ""

    /** What a page's rows were made from: the lists, the scores, and the user's own (favourites, what is in progress, pins). */
    private fun pageKey() = keyOf(prefs, type)
    private var loadedBackKey = ""

    /** The load that is filling the page: a newer one stops it (review 10 Dec: two at once wrote into the same page). */
    private var loadJob: kotlinx.coroutines.Job? = null

    private fun load() {
        loadJob?.cancel()
        loadStartedAt = android.os.SystemClock.uptimeMillis()
        readMarks()
        loadedLists = Session.listsVersion
        val key = pageKey()
        loadedKey = key
        loadedBackKey = backKeyOf(prefs, type)
        val slot = "${type.name}:${scope.key}"
        memo[slot]?.takeIf { it.key == key }?.let {
            if (it.entries.isNotEmpty()) { entries.clear(); entries.putAll(it.entries) }
            choices = it.choices
            show(it.rows)
            // The whole list too (in memory by now): the categories panel's preview and the new episodes cards read it.
            lifecycleScope.launch { runCatching { everything = Session.all(api, type) } }
            return
        }
        if (!scope.none) {
            showSkeleton()
            loadJob = lifecycleScope.launch {
                try {
                    val started = android.os.SystemClock.uptimeMillis()
                    val all = Session.all(api, type)
                    everything = all
                    var shownEarly = 0
                    val rows = withContext(Dispatchers.Default) {
                        scopedRows(all, prefs.activeId?.let { Taste.refs(it) }) { head ->
                            runOnUiThread { if (!isFinishing && shownEarly == 0) { shownEarly = head.size; show(head); setOrdering(pageCount) } }
                        }
                    }
                    android.util.Log.i("GlintSpeed", "catalog page ${scope.key} rows ${android.os.SystemClock.uptimeMillis() - started} ms (${rows.size} rows)")
                    choices = memo["${type.name}:${Scope().key}"]?.choices.orEmpty()
                    memo[slot] = Made(key, rows, choices)
                    when {
                        rows.isEmpty() -> { clearRows(); showNothing() }
                        shownEarly == 0 -> show(rows)
                        // The first rows are on screen already: the "All of ..." rows join behind them.
                        else -> {
                            val tail = rows.drop(shownEarly)
                            setOrdering(0)
                            allTitles = tail.filter { it.all }.flatMap { it.items }
                            allBase = allTitles
                            column.post { tryAllBest() }
                            waiting.addAll(tail)
                            buildAhead()
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    clearRows()
                    showProblem(e)
                }
            }
            return
        }
        loadJob = lifecycleScope.launch {
            try {
                val started = android.os.SystemClock.uptimeMillis()
                fun took() = android.os.SystemClock.uptimeMillis() - started
                // The page as it was last time, at once (step 3 piece 4); the whole list is read and sorted behind it.
                val saved = if (pendingAllBest) null else withContext(Dispatchers.IO) {
                    prefs.activeId?.let { pl -> PageSnapshot.load(this@CatalogActivity, pl, type, guardOf(this@CatalogActivity)) }
                        ?.let { p -> runCatching { maker.fromSaved(p) }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { p to it } }
                }
                if (saved != null) {
                    val (page, rows) = saved
                    if (choices.isEmpty()) choices = page.choices.map { Choice(it.id, it.name, it.count) }
                    show(rows)
                    setOrdering(page.count)
                    android.util.Log.i("GlintSpeed", "catalog ${type.name} saved rows ${took()} ms (${rows.size} rows)")
                    Diag.ready(if (type == ContentType.SERIES) "Series" else "Movies", "saved rows", loadStartedAt)
                } else showSkeleton()
                val all = Session.all(api, type)
                    everything = all
                val d = withContext(Dispatchers.Default) { prefs.activeId?.let { Taste.refs(it) } }
                // Opened by See all (owner, 29 Nov: it waited 16 s on the TV behind the genre and category rows): only the
                // "All of ..." section, best rated first, made at once; the page's other rows are not needed here.
                if (pendingAllBest) {
                    // The 400 best at once (Home's own list, ready in a moment), the rest added behind them without
                    // moving anything (owner, 29 Nov: the whole list took 4.5 s, 21 s while Home was loading).
                    val quick = withContext(Dispatchers.Default) {
                        // In the same order as Best rated (the IMDb score), so nothing moves when the rest comes.
                        sortAll(Taste.cards(this@CatalogActivity, Taste.oneEach(Ratings.topRated(all, 1500), d), all, d), bestSort()).let { it.take(it.size / ACROSS * ACROSS) }
                    }
                    if (quick.size >= ACROSS * 2) {
                        show(allRows(quick))
                        allSort = bestSort()
                        // The count says the rest is coming (it said "180" for good: owner, 29 Nov).
                        column.post { refreshAllHeader("the best first, the rest on its way…") }
                        android.util.Log.i("GlintSpeed", "catalog ${type.name} see all first ${quick.size} in ${took()} ms")
                        val full = withContext(slow) { maker.everyRows(all, bestSort()).flatMap { it.items } }
                        if (isDestroyed) return@launch
                        fun key(x: StreamItem) = Taste.refOf(d, x) ?: "${x.type.name}:${x.id}"
                        val have = quick.mapTo(HashSet()) { key(it) }
                        val whole = quick + full.filter { key(it) !in have }
                        allTitles = whole; allBase = whole
                        // The quick rows not built yet stay where they are; the rest follows them.
                        waiting.addAll(allRows(whole, quick.size))
                        refreshAllHeader(null)
                        column.post { refreshAllHeader(null) }
                        buildAhead()
                        android.util.Log.i("GlintSpeed", "catalog ${type.name} see all whole ${whole.size} in ${took()} ms")
                        return@launch
                    }
                    val everyRow = withContext(Dispatchers.Default) { maker.everyRows(all, bestSort()) }
                    android.util.Log.i("GlintSpeed", "catalog ${type.name} see all ${took()} ms (${everyRow.size} rows)")
                    if (everyRow.isEmpty()) { pendingAllBest = false; dropAllBestNote(); column.alpha = 1f; clearRows(); showNothing(); return@launch }
                    show(everyRow)
                    allSort = bestSort()   // made in that order: the jump only puts the rows in (no second sort)
                    return@launch
                }
                val first = withContext(Dispatchers.Default) { firstRows(all, d) }
                // Rows moved by the viewer: all of them first, so they come in the chosen order (no jump as they arrive).
                val ordered = maker.arranged()
                if (!ordered && saved == null) show(maker.arrange(first))
                // Arranged: what is ready shows at once, unless the provider's categories were moved above it.
                val order = prefs.catalogRowOrder(type)
                fun before(a: String, b: String) = order.indexOf(a).let { i -> i >= 0 && i < order.indexOf(b) }
                android.util.Log.i("GlintSpeed", "catalog ${type.name} first rows ${took()} ms")
                Diag.ready(if (type == ContentType.SERIES) "Series" else "Movies", "first rows", loadStartedAt)
                // Genres next (the rows right under the first two), the provider's categories last.
                val genres = withContext(Dispatchers.Default) { genreRows(all, d) }
                val catsFirst = ordered && (first + genres).any { r -> r.key != null && before("categories", r.key) } && "categories" !in prefs.catalogRowHidden(type)
                if (saved != null) Unit   // (all its rows are there: they change together, below)
                else if (!ordered) { waiting.addAll(maker.arrange(genres)); buildAhead() }
                else if (!catsFirst) show(maker.arrange(first + genres))
                android.util.Log.i("GlintSpeed", "catalog ${type.name} genre rows ${took()} ms")
                val categories = runCatching { Session.categoryCache[type] ?: api.categories(type).also { Session.categoryCache[type] = it } }.getOrDefault(emptyList())
                val (rest, list) = withContext(Dispatchers.Default) { categoryRows(all, d, categories) }
                android.util.Log.i("GlintSpeed", "catalog ${type.name} all rows ${took()} ms (${first.size + genres.size + rest.size} rows)")
                if (saved != null) joinFresh(maker.arrange(first + genres + rest))
                else if (catsFirst) show(maker.arrange(first + genres + rest)) else waiting.addAll(maker.arrange(rest))
                setOrdering(all.size)
                // Kept for the next opening now, not after the long sorting below: whoever leaves before its end has it too.
                withContext(Dispatchers.IO) { keep(applicationContext, prefs, type, Made(key, maker.arrange(first + genres + rest), list), all.size); PageSnapshot.release(type) }
                // The main page ends like every other page: all of it, with Sort, Filter and the letters.
                // Late, on one quiet thread of its own: 22,000 names put in order took the TV's whole
                // strength for a minute and every page waited behind it (owner, 2026-11-16: the app closed).
                if (!pendingAllBest) kotlinx.coroutines.delay(3_000)   // (asked for by See all: no wait)
                val everyRow = withContext(slow) { maker.everyRows(all, if (pendingAllBest) bestSort() else 0) }
                android.util.Log.i("GlintSpeed", "catalog ${type.name} all titles ${took()} ms (${everyRow.size} rows)")
                setOrdering(0)
                waiting.addAll(everyRow)
                allTitles = everyRow.flatMap { it.items }
                allBase = allTitles
                column.post { tryAllBest() }
                choices = list
                if (first.isEmpty() && genres.isEmpty() && rest.isEmpty()) {
                    Diag.log("lists", "${type.name.lowercase()} page: no rows could be made from ${all.size} titles")
                    clearRows(); showNothing(); return@launch
                }
                memo[slot] = Made(key, maker.arrange(first + genres + rest) + everyRow, list, HashMap(entries))
                buildAhead()
                // (A saved page has been in use for a while: whoever went up to the tabs meanwhile stays there.)
                if (place != null) restorePlace() else if (saved == null || !usedSinceOpening()) landOnFirst()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                clearRows()
                showProblem(e)
            }
        }
    }

    /**
     * While the page's last section ("All of ...") is still being put in order, the end of the
     * rows says so, instead of the page simply stopping there for a moment.
     */
    private var orderNote: TextView? = null

    private fun setOrdering(count: Int) {
        orderNote?.let { (it.parent as? ViewGroup)?.removeView(it) }
        orderNote = null
        if (count <= 0) return
        orderNote = (LayoutInflater.from(this).inflate(R.layout.view_g_row_title, column, false) as TextView).apply {
            text = "Putting %,d %s in order\u2026".format(count, word)
            setTextColor(themeColor(R.attr.appTileCount))
            visibility = if (waiting.isEmpty()) View.VISIBLE else View.GONE
        }
        column.addView(orderNote)
    }

    /** Holds the highlight, unseen, until the page's first row is there. */
    private var lander: View? = null

    override fun finish() {
        super.finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    /** Back out of the page: it dims first, then closes (the page under it comes up: its onResume). */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        PageFade.leave(this, topBar.ownTab) { @Suppress("DEPRECATION") super.onBackPressed() }
    }

    private var risen = false

    private fun clearRows() {
        orderNote = null
        if (::buttons.isInitialized && currentFocus?.let { f -> generateSequence(f) { it.parent as? View }.none { it === buttons } && generateSequence(f) { it.parent as? View }.any { it === column } } == true) (lander ?: nameButton)?.requestFocus()
        for (i in column.childCount - 1 downTo 0) if (column.getChildAt(i) !== buttons) column.removeViewAt(i)
        built.clear(); rowOf.clear(); titleOf.clear(); later.clear(); reasons.clear(); waiting.clear(); allLists.clear(); parked.clear()
        allHeader = null; allTitleLine = null; sortPill = null; filterPill = null; allFilterUi = null
        pinned?.visibility = View.GONE
        hideLetters()
    }

    // ---- The letters: Right at the edge of the "All of ..." section ----

    private val allLists = HashSet<RecyclerView>()
    private var allTitles: List<StreamItem> = emptyList()
    private var letters: View? = null
    private var letterStops: List<TextView> = emptyList()
    private var letterBack: View? = null



    /**
     * The strip at the right edge, with the letters this list really has, one set at a time (owner,
     * 2026-11-16): English first, then Arabic, then the rest (numbers and signs). On the strip, Right
     * shows the next set and Left the one before. Shown while the highlight is in the section.
     */
    private var letterSets: List<List<String>> = emptyList()
    private var letterHave: Set<String> = emptySet()
    private var letterFoot: TextView? = null
    private var letterSet = 0
    private var letterStrip: LinearLayout? = null

    private fun showLetters() {
        // In every order (owner, 2026-11-16): choosing a letter puts the list back in A to Z, at that letter.
        if (letters != null || allTitles.size <= ACROSS * 3) return
        val have = allTitles.map(::letterOf).distinct()
        // How many titles stand under each letter of this list (a dimmed letter has none).
        android.util.Log.i("GlintSpeed", "letters ${scope.key}: " + allTitles.groupingBy(::letterOf).eachCount().filterKeys { it.length == 1 && it[0] < '؀' }.toSortedMap().entries.joinToString(" ") { "${it.key}${it.value}" })
        if (have.size < 3) return
        // The whole alphabet every time (owner, 2026-11-16: letters left out looked like letters
        // missing), "#" (numbers and signs) leading the English set, not a set of its own. The
        // Arabic set only when the list has Arabic names. A letter no title begins with is dimmed
        // and the highlight passes over it.
        letterHave = have.toSet()
        letterSets = listOfNotNull(listOf(TextRules.OTHER_LETTER) + TextRules.LATIN_LETTERS, ARABIC.takeIf { have.any { l -> l in ARABIC } })
        val root = findViewById<android.widget.FrameLayout>(R.id.home_root)
        val strip = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER_HORIZONTAL
            setPadding(dp(3), dp(6), dp(3), dp(6))
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(0xE614161C.toInt()); setStroke(dp(1), 0x29FFFFFF) }
        }
        letterStrip = strip
        // Under the top bar, centred in the height that is left; a long set slides inside it.
        val bar = findViewById<View>(R.id.top_bar)
        val top = IntArray(2).also { bar.getLocationInWindow(it) }[1] - IntArray(2).also { root.getLocationInWindow(it) }[1] + bar.height + dp(6)
        val slider = ScrollView(this).apply { isVerticalScrollBarEnabled = false; isFocusable = false; addView(strip) }
        root.addView(slider, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.RIGHT or android.view.Gravity.CENTER_VERTICAL)
            .apply { rightMargin = resources.getDimensionPixelSize(R.dimen.g_edge) - dp(6); topMargin = top; bottomMargin = dp(10) })
        letters = slider
        fillLetters(0)
        placeFilterEnd()
    }

    /** Right edge of the strip of letters, from the screen's edge (its margin and its width, 3 + 26 + 3). */
    private fun lettersOuter(): Int = resources.getDimensionPixelSize(R.dimen.g_edge) - dp(6) + dp(32)

    /**
     * Where Sort and Filter end, from the screen's right edge: the page's edge like every other page,
     * or left of the strip of letters when the section has one (owner, 25 Nov: the letters covered
     * Filter, and Filter ran past the page's edge).
     */
    private fun filterEnd(): Int = if (letters != null || willShowLetters()) lettersOuter() + dp(24) else resources.getDimensionPixelSize(R.dimen.g_edge)

    /**
     * The section will have the strip of letters (the same test as [showLetters]): Sort and Filter take
     * their place left of it from the start, so they never move when the letters appear (owner, 25 Nov:
     * "keep them in the same place").
     */
    private fun willShowLetters(): Boolean = allTitles.size > ACROSS * 3 && allTitles.asSequence().map(::letterOf).distinct().take(3).count() >= 3

    /**
     * A section's Sort and Filter as quiet buttons (owner, 25 Nov): the symbol and the word, no
     * outline until the highlight comes (white, like every pill); Royal light while it is on.
     */
    private fun quiet(v: TextView, symbol: Int) {
        val colors = androidx.core.content.ContextCompat.getColorStateList(this, R.color.g_quiet_text)
        v.setBackgroundResource(R.drawable.bg_g_quiet)
        v.setTextColor(colors)
        Glint.setSymbol(v, symbol, colors)
        // The same soft shadow as the section's name beside them: without an outline the words stood
        // weak on a bright picture (Series, 25 Nov).
        v.setShadowLayer(dp(6).toFloat(), 0f, dp(1).toFloat(), 0xE6000000.toInt())
    }

    /**
     * Before the highlight goes into the section the strip already stands beside its line, faint,
     * and goes up with it (owner, 25 Nov: the room kept for the letters read as a gap). It cannot
     * be stood on then. In the section it stands in full under the top bar, as before.
     */
    private var lettersFaint = false
    private var lettersFaintSet = false

    private fun setLettersFaint(faint: Boolean) {
        val slider = letters as? ViewGroup ?: return
        if (lettersFaintSet && faint == lettersFaint) { if (faint) placeLetters(); return }
        lettersFaintSet = true
        lettersFaint = faint
        slider.descendantFocusability = if (faint) ViewGroup.FOCUS_BLOCK_DESCENDANTS else ViewGroup.FOCUS_AFTER_DESCENDANTS
        slider.animate().cancel()
        if (faint) { slider.alpha = 0.4f; placeLetters() }
        else { slider.visibility = View.VISIBLE; slider.animate().alpha(1f).translationY(0f).setDuration(GlintMotion.GLIDE).start() }
    }

    /** The faint strip's top at the section's line (a move, not a new layout: it runs on every step of the glide). */
    private fun placeLetters() {
        val slider = letters ?: return
        if (!lettersFaint) return
        val header = allHeader ?: return
        val root = findViewById<View>(R.id.home_root)
        if (slider.height == 0) { slider.post { placeLetters() }; return }
        val y = IntArray(2).also { header.getLocationInWindow(it) }[1] - IntArray(2).also { root.getLocationInWindow(it) }[1]
        val at = (y - slider.top).toFloat().coerceAtLeast(0f)
        if (slider.translationY != at) slider.translationY = at
        val see = if (header.isShown && y < root.height - dp(40)) View.VISIBLE else View.INVISIBLE
        if (slider.visibility != see) slider.visibility = see
    }

    /** The letter of the row under the highlight, shown bright white in the strip (owner, 25 Nov; no fill since 26 Nov, see bg_g_letter). */
    private fun markLetter(now: View?) {
        val strip = letterStrip ?: return
        val row = now?.let { v -> generateSequence(v) { it.parent as? View }.firstOrNull { it is RecyclerView && it.parent === column } as? RecyclerView }
        val here = row?.takeIf { it in allLists }?.let { (it.adapter as? ItemAdapter)?.items?.firstOrNull()?.let(::letterOf) }
        for (i in 0 until strip.childCount) (strip.getChildAt(i) as? TextView)?.let { v ->
            val on = here != null && v.tag == here
            if (v.isActivated != on) v.isActivated = on
        }
    }

    private fun placeFilterEnd() {
        val edge = resources.getDimensionPixelSize(R.dimen.g_edge)
        (filterPill?.layoutParams as? ViewGroup.MarginLayoutParams)?.let { it.rightMargin = filterEnd(); filterPill?.requestLayout() }
        (pinnedFilter?.layoutParams as? ViewGroup.MarginLayoutParams)?.let { it.rightMargin = filterEnd() - edge; pinnedFilter?.requestLayout() }
    }

    /**
     * One set's letters in the strip; a small line under them says there are more sets ("1/2").
     * The strip's own views are used again for the new set: taking the view under the highlight
     * away sent the highlight to some other place on the page, and the page followed it.
     */
    private fun fillLetters(set: Int) {
        val strip = letterStrip ?: return
        letterSet = set.coerceIn(0, (letterSets.size - 1).coerceAtLeast(0))
        val wanted = letterSets.getOrNull(letterSet).orEmpty()
        val views = (0 until strip.childCount).map { strip.getChildAt(it) as TextView }.filter { it !== letterFoot }.toMutableList()
        while (views.size < wanted.size) {
            val v = TextView(this).apply {
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14.5f)
                typeface = androidx.core.content.res.ResourcesCompat.getFont(context, R.font.glint_sans_medium)
                includeFontPadding = false
                gravity = android.view.Gravity.CENTER
                setTag(R.id.focus_fx, true)
                setBackgroundResource(R.drawable.bg_g_letter)
                setTextColor(androidx.core.content.ContextCompat.getColorStateList(context, R.color.g_letter_text))
            }
            strip.addView(v, views.size, LinearLayout.LayoutParams(dp(26), dp(20)))
            views += v
        }
        // Every letter of the set fits the height under the top bar: the Arabic set (29 letters) ran
        // past the screen and its last letters were gone (owner, 2026-11-17). The cells, and their
        // letters, grow smaller as the set grows, up to the English set's size.
        val room = (letters?.let { (it.parent as? View)?.height?.minus(((it.layoutParams as? ViewGroup.MarginLayoutParams)?.topMargin ?: 0) + dp(24)) } ?: 0)
            .takeIf { it > 0 } ?: (resources.displayMetrics.heightPixels - dp(150))
        val cell = (room / (wanted.size + 1.5f)).toInt().coerceIn(dp(13), dp(20))
        for (v in views) {
            val lp = v.layoutParams
            if (lp.height != cell) { lp.height = cell; v.layoutParams = lp }
            v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, (cell * 0.72f).coerceAtMost(14.5f * resources.displayMetrics.scaledDensity))
        }
        val stops = ArrayList<TextView>()
        for ((i, v) in views.withIndex()) {
            val l = wanted.getOrNull(i)
            val has = l != null && l in letterHave
            v.text = l.orEmpty()
            v.tag = l
            v.visibility = if (l == null) View.GONE else View.VISIBLE
            // The view under the highlight keeps it while the set changes (it is moved right after).
            v.isFocusable = has || v.isFocused
            v.alpha = if (has) 1f else 0.28f
            if (has) stops += v
        }
        val line = letterFoot ?: TextView(this).apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(0x99FFFFFF.toInt())
            gravity = android.view.Gravity.CENTER
            setPadding(0, dp(3), 0, 0)
        }.also { strip.addView(it, LinearLayout.LayoutParams(dp(26), ViewGroup.LayoutParams.WRAP_CONTENT)); letterFoot = it }
        line.text = "${letterSet + 1}/${letterSets.size}"
        line.visibility = if (letterSets.size > 1) View.VISIBLE else View.GONE
        letterStops = stops
        markLetter(currentFocus)
    }

    private fun hideLetters() {
        letters?.let { (it.parent as? ViewGroup)?.removeView(it) }
        letters = null
        letterFoot = null
        letterStrip = null
        letterStops = emptyList()
        lettersFaint = false
        lettersFaintSet = false
        placeFilterEnd()
    }

    /** The section starts again at [letter]: its rows are made from there on (the earlier letters are a jump away). */
    private fun jumpTo(letter: String) {
        if (allSort != 0) {
            // The list is in another order: back to A to Z first, then to the letter, in one step.
            allSort = 0
            val state = allFilter
            lifecycleScope.launch {
                val list = withContext(Dispatchers.Default) { sortAll(if (state.count == 0) allBase else runAllFilter(state).shown, 0) }
                if (allSort != 0 || state != allFilter) return@launch
                allTitles = list
                val at = list.indexOfFirst { letterOf(it) == letter }.coerceAtLeast(0)
                putAllRows(at, if (at == 0) null else "from $letter", focus = true)
            }
            return
        }
        val from = allTitles.indexOfFirst { letterOf(it) == letter }.takeIf { it >= 0 } ?: return
        putAllRows(from, if (from == 0) null else "from $letter", focus = true)
    }

    // ---- The last section of every page: all of it, with its own Sort and Filter ----
    // (Owner, 2026-11-16: the rows above suggest, each with its own meaning; sorting and filtering
    // belong to the section where everything is.)

    /** Everything the page is about, as cards, before any filter. */
    private var allBase: List<StreamItem> = emptyList()
    private var allSort = 0
    private var allFilter = TitleFilter.State()
    private var allHeader: LinearLayout? = null
    private var allTitleLine: TextView? = null
    private var sortPill: TextView? = null
    private var filterPill: TextView? = null
    private var allFilterUi: FilterUi? = null
    // "Recently added": when the provider added it. "Release date": when the title itself came out
    // (owner, 21 Nov: an old film added yesterday stood first under "Newest").
    private val SORTS = arrayOf("A to Z", "Recently added", "Release date", "Best rated")




    private fun allName() = if (scope.none) (if (type == ContentType.SERIES) "All series" else "All movies") else "All of ${scope.name}"

    /** The section's own line: its name and how many, the filters that are on, Sort and Filter. */
    private fun allHeaderView(): View {
        allHeader?.let { return it }
        val d = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            // (Room under the line: the highlight of the poster right under Sort and Filter touched them. Owner, 2026-11-17.)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = (10 * d).toInt(); bottomMargin = (12 * d).toInt() }
        }
        val title = LayoutInflater.from(this).inflate(R.layout.view_g_row_title, box, false) as TextView
        title.visibility = View.VISIBLE
        box.addView(title, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val ui = FilterUi(this, type, { allFilter }, { st, done ->
            lifecycleScope.launch { done(withContext(Dispatchers.Default) { runAllFilter(st) }) }
        }, removable = true, face = { sec, value -> genreFace(sec, value) }) { st ->
            allFilter = st
            // From the panel: the new rows and the highlight on their first poster; from a chip's ✕: the highlight stays on the line.
            remakeAll(focus = filterFromPanel)
        }
        ui.lineScroll.setPadding(dp(12), 0, 0, 0)
        box.addView(ui.lineScroll, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        fun small(text: String, symbol: Int) = Glint.pill(this, text, symbol).apply {
            setTag(R.id.focus_fx, true)
            minHeight = dp(34)
            minimumHeight = dp(34)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.g_text_label))
            setPadding(dp(14), dp(4), dp(16), dp(4))
            quiet(this, symbol)
        }
        val sort = small("Sort", R.drawable.ic_g_sort).apply {
            // Each OK takes the next order (as the sleep timer does): no window to open and close.
            setOnClickListener { allSort = (allSort + 1) % SORTS.size; remakeAll(focus = false) }
        }
        val filter = small("Filter", R.drawable.ic_g_filter).apply { setOnClickListener { filterFromPanel = true; ui.openPanel { filterFromPanel = false; requestFocus() } } }
        box.addView(sort, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(8) })
        box.addView(filter, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { rightMargin = filterEnd() })
        allHeader = box; allTitleLine = title; sortPill = sort; filterPill = filter; allFilterUi = ui
        refreshAllHeader(null)
        return box
    }

    private fun refreshAllHeader(note: String?) {
        val line = allTitleLine ?: return
        val shown = allTitles.size
        val says = note ?: if (allFilter.count > 0) "%,d of %,d".format(shown, allBase.size) else "%,d".format(shown)
        line.text = android.text.SpannableStringBuilder(allName()).apply {
            val at = length
            append("   $says")
            setSpan(android.text.style.ForegroundColorSpan(themeColor(R.attr.appTileCount)), at, length, 0)
            setSpan(android.text.style.RelativeSizeSpan(0.72f), at, length, 0)
        }
        // The order alone: the arrows already say it is the order (owner, 25 Nov: a calmer line).
        sortPill?.text = SORTS[allSort]
        filterPill?.text = if (allFilter.count == 0) "Filter" else "Filter  ·  ${allFilter.count}"
        // While a filter is on, Filter stays Royal light, highlighted or not: the list is only a part.
        filterPill?.isActivated = allFilter.count > 0
        pinnedFilter?.isActivated = allFilter.count > 0
        allFilterUi?.refreshLine()
    }

    /** A genre tile's picture in the Filter panel: the best known title of that genre in this list (worked out once). */
    private val genreFaces = HashMap<String, StreamItem?>()

    private fun genreFace(sec: TitleFilter.Section, value: String): StreamItem? {
        if (sec != TitleFilter.Section.GENRE || value.isEmpty()) return null
        return genreFaces.getOrPut(value) {
            // A different title on each tile (Action and Adventure both showed the same one).
            val used = genreFaces.values.filterNotNull().mapTo(HashSet()) { it.id }
            val facts = TitleFilter.facts(this)
            allBase.asSequence().mapNotNull { item -> facts["${item.type.name}:${item.id}"]?.let { f -> if (value in f.genres && !f.imdb.isNaN() && item.id !in used) item to f.imdb else null } }
                .take(400).maxByOrNull { it.second }?.first
        }
    }

    /**
     * The last filter worked out, kept: the panel works it out as you choose (for its count), and
     * Show then uses it at once instead of going through all the titles again (a second and a half
     * of old rows on the TV before the new ones came, 17 Nov).
     */
    /** The Filter panel is open (its Show applies: the highlight goes to the first poster). */
    private var filterFromPanel = false

    @Volatile private var lastFilter: Triple<TitleFilter.State, List<StreamItem>, TitleFilter.Result>? = null

    private fun runAllFilter(state: TitleFilter.State): TitleFilter.Result {
        lastFilter?.takeIf { it.first == state && it.second === allBase }?.let { return it.third }
        return runAllFilterNow(state).also { lastFilter = Triple(state, allBase, it) }
    }

    private fun runAllFilterNow(state: TitleFilter.State): TitleFilter.Result {
        val facts = TitleFilter.facts(this)
        val watched = prefs.watchedKeys()
        val started: Set<String> = if (type == ContentType.SERIES) prefs.continueWatching(ContentType.SERIES).mapNotNullTo(HashSet()) { it.seriesId } else emptySet()
        return TitleFilter.run(type, allBase, state, { item -> facts["${item.type.name}:${item.id}"] }, { item ->
            if (item.type == ContentType.MOVIE) WorkKeys.watched(watched, "movie_${item.id}") || prefs.position("movie_${item.id}") > 0 else item.id in started
        })
    }

    /** The section made again after its order or its filter changed. */
    /** Opened by See all (Home's Top rated rows): once the "All of ..." list is known, the page goes to it, best rated first. */
    private var pendingAllBest = false
    private var cameFromSeeAll = false

    private var allBestNote: View? = null
    private fun dropAllBestNote() { allBestNote?.let { (it.parent as? ViewGroup)?.removeView(it) }; allBestNote = null }
    private fun bestSort() = SORTS.indexOf("Best rated").coerceAtLeast(0)

    private fun tryAllBest() {
        if (!pendingAllBest || allBase.isEmpty() || isDestroyed) return
        // The rows above the section are made first, then the section's own line with its first row (it is otherwise
        // made only as the page is scrolled down to it).
        if (allHeader?.parent == null) {
            val before = waiting.indexOfFirst { it.all }
            if (before < 0) return
            buildMore(before + 1)
            if (allHeader?.parent == null) return
        }
        pendingAllBest = false
        dropAllBestNote()
        val how = bestSort()
        // Already in that order (made for See all): only the rows are put in; else sorted once more.
        if (allSort != how) { allSort = how; remakeAll(focus = true) }
        else putAllRows(0, null, true)
    }

    private fun remakeAll(focus: Boolean) {
        lifecycleScope.launch {
            val (how, state) = allSort to allFilter
            val list = withContext(Dispatchers.Default) { sortAll(if (state.count == 0) allBase else runAllFilter(state).shown, how) }
            if (how != allSort || state != allFilter) return@launch
            allTitles = list
            putAllRows(0, null, focus)
        }
    }

    /** The section's rows replaced by the rows of [allTitles] from [from] on. Its own line stays where it is. */
    private fun putAllRows(from: Int, note: String?, focus: Boolean) {
        val inRows = currentFocus?.let { f -> generateSequence(f) { it.parent as? View }.any { it in allLists } } == true
        if (inRows) sortPill?.requestFocus()
        // The page stays exactly where it is while the rows are taken out and put back: with them
        // gone the page became shorter and slid up to the rows above (owner, 2026-11-16).
        val y = scroll.scrollY
        column.minimumHeight = column.height
        column.post { column.post { column.minimumHeight = 0; if (scroll.scrollY != y) scroll.scrollTo(0, y) } }
        for (list in built.filter { it in allLists }) {
            val i = column.indexOfChild(list)
            if (i > 0 && column.getChildAt(i - 1) !== allHeader) column.removeViewAt(i - 1)
            column.removeView(list)
            built -= list; reasons -= list; allLists -= list; parked -= list
        }
        waiting.removeAll { it.all }
        waiting.addAll(allRows(allTitles, from))
        refreshAllHeader(note)
        if (allHeader?.parent == null) return
        buildMore(2)
        if (allHeader?.hasFocus() == true || focus) built.indexOfFirst { it in allLists }.takeIf { it >= 0 }?.let { at = it }
        val first = built.firstOrNull { it in allLists }
        // Changed behind the quick menu (Sort there): the section's rows only cross-fade, the page stays.
        if (!focus && !inRows && first != null) {
            for (row in built.filter { it in allLists }) { row.alpha = 0f; row.animate().alpha(1f).setDuration(GlintMotion.ROWS_IN).setInterpolator(GlintMotion.ARRIVE).start() }
            // Sorted from the quick menu: a new order starts at its beginning. The page behind goes to
            // the section's start, and closing the menu lands on its first poster. (It went back to
            // the old row number, the third row of the new order: owner, 2026-11-17.)
            if (QuickMenu.of(this)?.isOpen == true) {
                startSection = true
                place = built.indexOf(first) to 0
                allHeader?.let { h -> column.post { scroll.scrollTo(0, (h.top - (h.layoutParams as ViewGroup.MarginLayoutParams).topMargin).coerceAtLeast(0)) } }
            }
        }
        // New rows (another order, a filter): the page is at the section's start at once and the rows
        // come in with a short fade, instead of the page sliding from where it was to there and
        // rows changing on the way (owner, 2026-11-17: "jumping on rows").
        if ((focus || inRows) && first != null) {
            val header = allHeader
            column.animate().cancel()
            column.alpha = 0f
            column.post {
                if (header != null) scroll.scrollTo(0, (header.top - (header.layoutParams as ViewGroup.MarginLayoutParams).topMargin).coerceAtLeast(0))
                column.animate().alpha(1f).setDuration(GlintMotion.ROWS_IN).setInterpolator(GlintMotion.ARRIVE).start()
            }
        }
        // Back onto the first poster when the highlight came from the posters or the letters; it
        // stays on Sort, Filter or a chip when the change was made from there.
        if ((focus || inRows) && first != null) focusFirstCard(first, 0)
        buildAhead()
    }

    /** The highlight onto a row's first card, once the row has laid its cards out. */
    private fun focusFirstCard(row: RecyclerView, tries: Int) {
        wake(row)
        val card = row.layoutManager?.findViewByPosition(0) ?: row.getChildAt(0)
        if (card != null) card.requestFocus() else if (tries < 20 && row.isAttachedToWindow) row.postDelayed({ focusFirstCard(row, tries + 1) }, 50)
    }

    // ---- Inside the section: its line stays in view, and the hero gives room for two rows ----

    private var pinned: LinearLayout? = null
    private var heroCompact = false

    /** The highlight is in the section (its rows, its own line, the letters). */
    private fun inSection(v: View?): Boolean {
        v ?: return false
        if (letterStrip != null && v.parent === letterStrip) return true
        return generateSequence(v) { it.parent as? View }.any { it in allLists || it === allHeader }
    }

    /**
     * Deep in the section its own line has slid away above: a copy of what it says (the name, how
     * many, the order, the filters) stays under the hero, the posters passing under it.
     */
    private fun updatePinned() {
        placeLetters()
        val header = allHeader
        val show = header != null && header.parent != null && inSection(currentFocus) && header.bottom <= scroll.scrollY + dp(2)
        if (!show) {
            if (pinned?.visibility == View.VISIBLE) pinned?.visibility = View.GONE
            if (scroll.clipBounds != null) scroll.clipBounds = null
            return
        }
        val root = findViewById<android.widget.FrameLayout>(R.id.home_root)
        val top = IntArray(2).also { scroll.getLocationInWindow(it) }[1] - IntArray(2).also { root.getLocationInWindow(it) }[1]
        // The section's own line again, where it stands at the section's start: its name and how
        // many, then Sort and Filter, the same buttons (owner, 2026-11-16: "the sort is not shown").
        // No band behind it: nothing shows behind it now, and any band read as a shadow on the screen.
        val line = pinned ?: LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            val edge = resources.getDimensionPixelSize(R.dimen.g_edge)
            setPadding(edge, 0, edge, 0)
            val title = LayoutInflater.from(context).inflate(R.layout.view_g_row_title, this, false) as TextView
            title.visibility = View.VISIBLE
            title.setShadowLayer(dp(6).toFloat(), 0f, dp(1).toFloat(), 0xE6000000.toInt())
            addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            fun small(symbol: Int) = Glint.pill(context, "", symbol).apply {
                // To be seen, not stood on: Up and Down keep going through the rows. They are used at
                // the section's start (Back goes there) or from the menu (INFO), wherever you are.
                isFocusable = false
                minHeight = dp(34)
                minimumHeight = dp(34)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.g_text_label))
                setPadding(dp(14), dp(4), dp(16), dp(4))
                quiet(this, symbol)
            }
            val sort = small(R.drawable.ic_g_sort)
            val filter = small(R.drawable.ic_g_filter)
            addView(sort, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(8) })
            addView(filter, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { rightMargin = filterEnd() - edge })
            pinnedTitle = title; pinnedSort = sort; pinnedFilter = filter
            filter.isActivated = allFilter.count > 0
            root.addView(this, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.TOP))
            pinned = this
        }
        // (This runs on every step of the page's glide: words are set only when they changed.
        // Setting them each time laid the line out again sixty times a second.)
        val says = (allTitleLine?.text ?: allName()).toString() + "|" + sortPill?.text + "|" + filterPill?.text
        if (says != pinnedSays) {
            pinnedSays = says
            pinnedTitle?.text = allTitleLine?.text ?: allName()
            pinnedSort?.text = sortPill?.text
            pinnedFilter?.text = filterPill?.text
        }
        if (line.visibility != View.VISIBLE) line.visibility = View.VISIBLE
        // The rows end under the line, at a clean edge: a row going up no longer passes behind
        // the line's words and through Sort and Filter (owner, 2026-11-17: "it is annoying").
        // (Just under the foot of the posters of the row above the one under the highlight, which
        // lands 46 below the top: no sliver of that row is left showing.)
        val firstOfAll = built.firstOrNull { it in allLists }
        val edge = (if (firstOfAll != null) sectionUnder(firstOfAll) else dp(46)) + dp(4)
        (line.layoutParams as android.widget.FrameLayout.LayoutParams).let { lp ->
            val at = top + ((header!!.layoutParams as ViewGroup.MarginLayoutParams).topMargin)
            if (lp.topMargin != at) { lp.topMargin = at; line.layoutParams = lp }
        }
        if (header.height > 0 && line.minimumHeight != header.height) line.minimumHeight = header.height
        if (scroll.clipBounds?.top != edge || scroll.clipBounds?.right != scroll.width || scroll.clipBounds?.bottom != scroll.height)
            scroll.clipBounds = android.graphics.Rect(0, edge, scroll.width, scroll.height)
    }

    /** How far under the top of the rows the section's first row stands when the section's own line is at the top. */
    private fun sectionUnder(first: View): Int {
        val header = allHeader ?: return dp(46)
        val u = first.top - (header.top - (header.layoutParams as ViewGroup.MarginLayoutParams).topMargin)
        return if (u > 0) u else dp(46)
    }

    private var pinnedSays = ""
    private var pinnedTitle: TextView? = null
    private var pinnedSort: TextView? = null
    private var pinnedFilter: TextView? = null

    /** Inside the section the hero keeps its words and gives up the empty room under them: two rows of posters fit. */
    private fun setHeroCompact(on: Boolean) {
        if (on == heroCompact) return
        heroCompact = on
        val hero = findViewById<View>(R.id.hero)
        hero.layoutParams = hero.layoutParams.apply { height = if (on) dp(204) else resources.getDimensionPixelSize(R.dimen.g_home_hero) }
    }

    /** Keys for the letters. True when the key was used. */
    private fun letterKey(event: KeyEvent): Boolean {
        val f = currentFocus ?: return false
        // Any view of the strip (a dimmed letter can hold the highlight for a moment while the set changes).
        val onStrip = letterStrip != null && f.parent === letterStrip
        if (!onStrip) {
            // Right on the last poster of a row of the section: onto the letters, at this row's letter.
            if (event.keyCode != KeyEvent.KEYCODE_DPAD_RIGHT) return false
            val row = generateSequence(f) { it.parent as? View }.firstOrNull { it is RecyclerView && it.parent === column } as? RecyclerView ?: return false
            if (row !in allLists) return false
            val card = generateSequence(f) { it.parent as? View }.firstOrNull { it.parent === row } ?: return false
            if (row.getChildAdapterPosition(card) != (row.adapter?.itemCount ?: 0) - 1) return false
            if (event.action == KeyEvent.ACTION_DOWN && letters != null) {
                val here = (row.adapter as? ItemAdapter)?.items?.firstOrNull()?.let(::letterOf)
                letterBack = f
                // The set that holds this row's letter, and that letter in it.
                fillLetters(letterSets.indexOfFirst { here in it }.coerceAtLeast(0))
                (letterStops.firstOrNull { it.tag == here } ?: letterStops.firstOrNull())?.requestFocus()
            }
            return true
        }
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    // The next letter that has titles, in that direction (the dimmed ones are passed over).
                    val strip = letterStrip!!
                    val here = strip.indexOfChild(f)
                    val up = event.keyCode == KeyEvent.KEYCODE_DPAD_UP
                    (if (up) letterStops.lastOrNull { strip.indexOfChild(it) < here } else letterStops.firstOrNull { strip.indexOfChild(it) > here })?.requestFocus()
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_BACK -> {
                if (event.action == KeyEvent.ACTION_UP) {
                    // Left: the set before; from the first set (and Back from any) back to the posters.
                    if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT && letterSet > 0) { fillLetters(letterSet - 1); letterStops.firstOrNull()?.requestFocus() }
                    else (letterBack?.takeIf { it.isAttachedToWindow } ?: built.firstOrNull { it in allLists }?.getChildAt(0))?.requestFocus()
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                if (event.action == KeyEvent.ACTION_UP) (f.tag as? String)?.let { jumpTo(it) }
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                // Right again: the next set of letters (English, Arabic, the rest).
                // (Round in a circle: from the last set back to the first, so Right always shows another set.)
                // (On the press itself, and only a new one: the release of the Right that came here
                // from the posters counted as a second Right and English was skipped. Owner, 2026-11-16.)
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && letterSets.size > 1) { fillLetters((letterSet + 1) % letterSets.size); letterStops.firstOrNull()?.requestFocus() }
                return true
            }
        }
        return false
    }

    /** What each row built shows, and its title's view. */
    private val rowOf = HashMap<RecyclerView, Row>()
    private val titleOf = HashMap<RecyclerView, TextView>()
    /** Today's cards for the row the remote is in: they come once the highlight has left it. */
    private val later = HashMap<RecyclerView, Row>()

    private fun usedSinceOpening() = lastDownAt > loadStartedAt

    /**
     * Today's rows ([fresh]) take the place of a saved page's. The same rows in the same order (nearly always): each
     * changes in place, the ones not built yet are simply today's. Otherwise the page is drawn again, the highlight on the
     * row and card where it was.
     */
    private fun joinFresh(fresh: List<Row>) {
        if (fresh.isEmpty()) return
        val same = built.size <= fresh.size && built.indices.all { i -> rowOf[built[i]]?.let { it.key == fresh[i].key && it.kind == fresh[i].kind } == true }
        android.util.Log.i("GlintSpeed", "catalog ${type.name} today's rows join: ${if (same) "in place" else "drawn again"}, ${built.size} built of ${fresh.size}")
        if (!same) {
            val here = placeOf(currentFocus)
            val key = here?.let { rowOf[built[it.first]]?.key }
            val to = if (usedSinceOpening() && key != null) fresh.indexOfFirst { it.key == key } else -1
            if (here != null && to >= 0) place = to to here.second
            show(fresh, land = here != null || !usedSinceOpening())
            return
        }
        waiting.clear()
        waiting.addAll(fresh.drop(built.size))
        // One row at a time: ten cards drawn again in one go is a late frame on a TV.
        built.toList().forEachIndexed { i, list -> column.postDelayed({ if (rowOf.containsKey(list)) refreshRow(list, fresh[i]) }, i * 120L) }
        buildAhead()
    }

    private fun refreshRow(list: RecyclerView, row: Row) {
        val old = rowOf[list] ?: return
        fun ids(l: List<StreamItem>) = l.map { it.type to it.id }
        val sameCards = ids(old.items) == ids(row.items)
        val sameTiles = old.tiles.size <= row.tiles.size && old.tiles.indices.all { i -> old.tiles[i].let { a -> row.tiles[i].let { b ->
            a.open == b.open && a.name == b.name && a.sub == b.sub && a.item.id == b.item.id && ids(a.faces) == ids(b.faces) } } }
        // The remote is in this row: its cards do not change under the highlight.
        if ((!sameCards || !sameTiles) && list.hasFocus() && usedSinceOpening()) { later[list] = row; return }
        later.remove(list)
        rowOf[list] = row
        titleOf[list]?.let { nameRow(it, row) }
        reasons[list] = row.name
        if (row.key == "continue") { refreshContinue(); return }
        when (val a = list.adapter ?: parked[list]) {
            is ItemAdapter -> a.submit(row.items)
            is TileAdapter -> {
                val had = a.tiles.size
                a.tiles = row.tiles
                if (!sameTiles) a.notifyDataSetChanged() else if (row.tiles.size > had) a.notifyItemRangeInserted(had, row.tiles.size - had)
            }
            is EpisodeAdapter -> if (!sameTiles || old.tiles.size != row.tiles.size) EpisodeAdapter(row.tiles, list).let { if (list.adapter != null) list.adapter = it else parked[list] = it }
        }
    }

    private fun show(rows: List<Row>, land: Boolean = true) {
        allTitles = rows.filter { it.all }.flatMap { it.items }
        allBase = allTitles
        allSort = 0
        allFilter = TitleFilter.State()
        if (allBase.isNotEmpty()) column.post { tryAllBest() }
        if (!scope.none && pageCount > 0) nameButton?.text = "${scope.name}   %,d".format(pageCount)
        clearRows()
        at = 0
        waiting.addAll(rows)
        buildMore(minOf(2, FIRST_ROWS))
        // The first time the rows are there they rise the last little way into place.
        if (!risen) {
            risen = true
            if (Look.isLightDevice(this)) {
                column.translationY = dp(14).toFloat()
                column.animate().translationY(0f).setDuration(GlintMotion.PAGE_SETTLE).setInterpolator(android.view.animation.DecelerateInterpolator(1.6f)).start()
            } else {
                // Approved animation 3 (2026-11-18): the first row's posters settle into place one after
                // another, left to right, under the page's dissolve; the rows below follow last.
                column.post { settleFirstRow() }
            }
        }
        if (place != null) restorePlace() else if (land) landOnFirst()
        buildAhead()
    }

    /** Animation 3: each poster of the first row rises 28 dp in 360 ms, 35 ms after the one before it. */
    private fun settleFirstRow() {
        val rows = (0 until column.childCount).map { column.getChildAt(it) }
        val first = rows.firstOrNull { it is RecyclerView && it.childCount > 0 } as? RecyclerView ?: return
        val rise = dp(28).toFloat()
        val ease = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)
        fun settle(v: View, delay: Long) {
            v.alpha = 0f
            v.translationY = rise
            v.animate().alpha(1f).translationY(0f).setStartDelay(delay).setDuration(GlintMotion.POSTERS_SETTLE).setInterpolator(ease).withLayer().start()
        }
        val cards = (0 until first.childCount).map { first.getChildAt(it) }
        cards.forEachIndexed { i, v -> settle(v, i * 35L) }
        val after = cards.size * 35L
        for (j in rows.indexOf(first) + 1 until rows.size) settle(rows[j], after)
    }

    /** Two rows of loading shapes where the first rows will be (DESIGN.md: shapes, never a spinner). */
    private fun showSkeleton() {
        clearRows()
        if (::hero.isInitialized && hero.current == null) hero.loading(true)
        val d = resources.displayMetrics.density
        val inflater = LayoutInflater.from(this)
        repeat(2) {
            val title = inflater.inflate(R.layout.view_g_row_title, column, false) as TextView
            title.text = " "
            title.visibility = View.VISIBLE
            val list = inflater.inflate(R.layout.view_g_row, column, false)
            list.background = SkeletonRowDrawable(d, 6f, 112f, 168f, 124f, 16f, 12f)
            list.minimumHeight = (200 * d).toInt()
            list.visibility = View.VISIBLE
            list.isFocusable = false
            column.addView(title)
            column.addView(list)
        }
        // The note stays the last thing on the page, and shows once every row before it is built.
        orderNote?.let { note -> column.removeView(note); column.addView(note); note.visibility = if (waiting.isEmpty()) View.VISIBLE else View.GONE }
    }




    // (Read by the cards while the rows are worked out again behind a saved page.)
    private val entries: MutableMap<String, WatchEntry> = java.util.concurrent.ConcurrentHashMap<String, WatchEntry>()
    private val maker by lazy { Maker(this, type, scope, prefs, entries) }
    private fun firstRows(all: List<StreamItem>, d: RatingsDb.TasteData?) = maker.firstRows(all, d)
    private fun genreRows(all: List<StreamItem>, d: RatingsDb.TasteData?) = maker.genreRows(all, d)
    private fun scopedRows(all: List<StreamItem>, d: RatingsDb.TasteData?, early: (List<Row>) -> Unit = {}) = maker.scopedRows(all, d, early)
    private fun categoryRows(all: List<StreamItem>, d: RatingsDb.TasteData?, categories: List<Category>) = maker.categoryRows(all, d, categories)
    private fun <T> pinnedFirst(list: List<T>, id: (T) -> String) = maker.pinnedFirst(list, id)
    private fun cleanName(item: StreamItem) = maker.cleanName(item)
    private fun sortAll(list: List<StreamItem>, how: Int) = maker.sortAll(list, how)
    private fun allRows(list: List<StreamItem>, from: Int = 0) = maker.allRows(list, from)
    private fun letterOf(item: StreamItem) = maker.letterOf(item)
    private fun langAndSeries() = maker.langAndSeries()




    // ---- Pinned categories (owner, 2026-11-16): hold OK on a category; the pinned ones come first ----


    /** Pins or unpins a category. The lists already worked out take the new order at once. */
    private fun togglePin(catId: String, name: String) {
        val pins = prefs.pinnedCategories(type)
        val now = if (catId in pins) pins - catId else pins + catId
        prefs.setPinnedCategories(type, now)
        showToast(this, "\u200E" + (if (catId in now) "Pinned: $name" else "Unpinned: $name"), Toast.LENGTH_SHORT, name = name)
        choices = choices.take(1) + pinnedFirst(choices.drop(1)) { it.id }
        loadedKey = pageKey()
        loadedBackKey = backKeyOf(prefs, type)
        val slot = "${type.name}:${Scope().key}"
        memo[slot]?.let { m ->
            memo[slot] = Made(pageKey(), m.rows.map { row ->
                if (row.kind == SMALL_TILES) Row(row.name, row.count, row.more, row.items, row.kind, pinnedFirst(row.tiles) { it.open.removePrefix("more:cat:") }, row.note, row.all, row.key) else row
            }, m.choices.take(1) + pinnedFirst(m.choices.drop(1)) { it.id }, m.entries)
        }
        // The row of category tiles on this page, when it is built.
        for (list in built) (list.adapter as? TileAdapter)?.takeIf { it.kind == SMALL_TILES }?.let { a ->
            a.tiles = pinnedFirst(a.tiles) { it.open.removePrefix("more:cat:") }
            a.notifyDataSetChanged()
            val to = a.tiles.indexOfFirst { it.open.removePrefix("more:cat:").substringBefore(',') == catId }
            if (to >= 0 && list.hasFocus()) { list.scrollToPosition(to); list.post { list.layoutManager?.findViewByPosition(to)?.requestFocus() } }
        }
    }


    /** How many titles the page is about (said on its name button). */
    private var pageCount: Int
        get() = maker.pageCount
        set(v) { maker.pageCount = v }


    /**
     * A row keeps the height of its first full layout (TV 8 Dec, first pass down Series: the slow frames were the
     * page measuring every row again, each row laying its cards out to find its height, whenever a row was added,
     * emptied or filled again). With its height known the page's measuring skips the cards. Only the number is set,
     * no new layout is asked for: the next one the page makes anyway uses it.
     */
    private fun lockHeight(list: RecyclerView) {
        list.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
                if (list.adapter == null || list.childCount == 0 || b - t <= 0) return
                list.removeOnLayoutChangeListener(this)
                list.layoutParams?.let { if (it.height == ViewGroup.LayoutParams.WRAP_CONTENT) it.height = b - t }
            }
        })
    }

    /** A row's title: its name, then its note or count, quieter. */
    private fun nameRow(title: TextView, row: Row) {
        val note = row.note ?: if (row.count > 0) "%,d %s".format(row.count, word) else null
        title.text = if (note != null) android.text.SpannableStringBuilder(row.name).apply {
            val at = length
            append("   $note")
            setSpan(android.text.style.ForegroundColorSpan(themeColor(R.attr.appTileCount)), at, length, 0)
            setSpan(android.text.style.RelativeSizeSpan(0.72f), at, length, 0)
        } else row.name
        title.visibility = if (row.name.isEmpty()) View.GONE else View.VISIBLE
        // The white trophy before "Award winners" (design rule b21, 29 Nov).
        if (row.key == "awards") title.text = Glint.symbolText(this, R.drawable.ic_g_trophy, "  ", (title.textSize * 0.95f).toInt(), 0xFFFFFFFF.toInt()).let { android.text.SpannableStringBuilder(it).append(title.text) }
    }

    private fun buildMore(count: Int) {
        val inflater = LayoutInflater.from(this)
        repeat(count) {
            val row = waiting.removeFirstOrNull() ?: return
            val title = inflater.inflate(R.layout.view_g_row_title, column, false) as TextView
            nameRow(title, row)
            val list = inflater.inflate(R.layout.view_g_row, column, false) as RecyclerView
            rowOf[list] = row
            titleOf[list] = title
            list.visibility = View.VISIBLE
            lockHeight(list)
            // A row of the "All of ..." section fits the screen and never slides (the last poster
            // moved a little on the way to the letters: owner, 2026-11-16).
            list.layoutManager = if (row.all) object : RowLayoutManager(this@CatalogActivity) { override fun canScrollHorizontally() = false } else RowLayoutManager(this)
            when (row.kind) {
                TILES, BANNERS, SMALL_TILES, GENRES -> list.adapter = TileAdapter(row.tiles, row.kind, list)
                NEW_EPISODES -> list.adapter = EpisodeAdapter(row.tiles, list)
                else -> {
                    val adapter = ItemAdapter(
                        grid = true,
                        onClick = { _, item -> entries[item.id]?.takeIf { row.kind == CONTINUE }?.let { resumeWatching(it, api) } ?: open(item) },
                        onLongClick = { _, item -> if (row.kind != CONTINUE) toggleFavourite(item) },
                        layout = when (row.kind) { TOP -> R.layout.item_g_top; CONTINUE -> ContinueCard.LAYOUT; else -> R.layout.item_g_poster },
                        onFocusItem = { item -> onCard(list, item) },
                        onBindExtra = { vh, item ->
                            if (row.kind == TOP) vh.itemView.findViewById<OutlineNumberView?>(R.id.rank)?.number = vh.bindingAdapterPosition + 1
                            if (row.kind == CONTINUE) ContinueCard.bind(vh, item)
                            // (No "new" dot in a row that is all new titles: it would be on every poster.)
                            mark(vh, item, row.kind, dot = !row.name.startsWith("New") && !row.name.startsWith("Recently") && !row.name.startsWith("Latest"))
                        },
                    )
                    adapter.favorites = prefs.favoriteIds(type)
                    if (row.kind == POSTERS) list.setRecycledViewPool(cardPool)
                    list.adapter = adapter
                    adapter.submit(row.items)
                    // Under a finger nothing is highlighted: the hero opens on the first title of the first row.
                    if (Device.isTouch(this) && ::hero.isInitialized && hero.current == null) row.items.firstOrNull()?.let { first -> list.post { if (hero.current == null) onCard(list, first) } }
                }
            }
            // (A row of the main page's last section has no name of its own: the hero says where you are.)
            reasons[list] = if (!scope.none) crumb else if (row.all) "\u200E" + (if (type == ContentType.SERIES) "Series" else "Movies") + "  \u203a  " + allName() + "\u200E" else row.name
            if (row.all) allLists += list
            if (row.key == "my_list") myList = list
            // Drawn fresh the moment the row exists (rows kept from the early background build had no length or
            // episode yet: Game of Thrones on Series on the TV, owner 28 Nov).
            if (row.key == "continue") { continueList = list; refreshContinue() }
            built += list
            if (row.all && allHeader?.parent == null) column.addView(allHeaderView())
            // (Between two posters side by side: 12; one above the other it was 36. Now 20.)
            // The section's posters are 4.5% smaller, drawn from the left: the room that gives on
            // the right is where the letters stand, inside the screen's safe margin (approved 2026-11-17).
            if (row.all) {
                (list.layoutParams as ViewGroup.MarginLayoutParams).let { it.topMargin = -dp(8); it.bottomMargin = -dp(8) - dp(9) }
                list.pivotX = 0f
                list.pivotY = 0f
                list.scaleX = SECTION_SCALE
                list.scaleY = SECTION_SCALE
            }
            column.addView(title)
            column.addView(list)
        }
    }

    /** New episodes of your series: one wide card per series (its poster, its name, the episode, how fresh). OK plays it. */
    private inner class EpisodeAdapter(val tiles: List<Tile>, val list: RecyclerView) : RecyclerView.Adapter<EpisodeAdapter.VH>() {
        inner class VH(view: View) : RecyclerView.ViewHolder(view)

        private val fresh = NewEpisodes.cached(this@CatalogActivity).associateBy { "ep:${it.episodeId}" }

        override fun getItemCount() = tiles.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val card = android.widget.FrameLayout(parent.context).apply {
                // Its own white ring; no glow under it (the blue glow came from the general one: a mistake).
                setTag(R.id.focus_fx, true)
                isFocusable = true
                isClickable = true
                clipToOutline = true
                background = android.graphics.drawable.StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_focused), android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(0xFF181A21.toInt()); setStroke(dp(2), 0xFFFFFFFF.toInt()) })
                    addState(intArrayOf(), android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(0xFF181A21.toInt()) })
                }
                layoutParams = RecyclerView.LayoutParams(dp(300), dp(140)).apply { setMargins(dp(2), dp(10), dp(14), dp(10)) }
            }
            val poster = android.widget.ImageView(parent.context).apply { tag = "poster"; scaleType = android.widget.ImageView.ScaleType.CENTER_CROP; clipToOutline = true
                outlineProvider = object : android.view.ViewOutlineProvider() { override fun getOutline(v: View, o: android.graphics.Outline) = o.setRoundRect(0, 0, v.width, v.height, dp(11).toFloat()) } }
            card.addView(poster, android.widget.FrameLayout.LayoutParams(dp(86), dp(130)).apply { leftMargin = dp(5); topMargin = dp(5) })
            val words = LinearLayout(parent.context).apply { orientation = LinearLayout.VERTICAL; tag = "words" }
            fun line(size: Float, color: Int, medium: Boolean = false) = TextView(parent.context).apply {
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, size); setTextColor(color); maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                typeface = androidx.core.content.res.ResourcesCompat.getFont(context, if (medium) R.font.glint_sans_medium else R.font.glint_sans_regular)
                words.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(4) })
            }
            // The series' logo when TMDB has one, in place of its name.
            words.addView(android.widget.ImageView(parent.context).apply { tag = "logo"; adjustViewBounds = true; maxHeight = dp(30); maxWidth = dp(170)
                scaleType = android.widget.ImageView.ScaleType.FIT_START; visibility = View.GONE },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6) })
            line(17f, 0xFFF2F4F8.toInt(), true); line(15f, 0xFFD6DAE4.toInt()); line(13f, 0xFFA0A6B2.toInt()); line(13f, 0xFFA0A6B2.toInt())
            card.addView(words, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(104); topMargin = dp(14); rightMargin = dp(12) })
            return VH(card)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val tile = tiles[position]
            val f = fresh[tile.open]
            val v = holder.itemView
            // The series as the rest of the page shows it: the list's own title (its poster as on the
            // cards, its name by the language rule), not the bare names the episode list gives
            // (owner, 2026-11-17: no posters, not the shown names).
            val series = everything.firstOrNull { it.id == tile.item.id && it.type == ContentType.SERIES } ?: tile.item
            val shown = Versions.shownName(series)
            val poster = v.findViewWithTag<android.widget.ImageView>("poster")
            val first = TitleArt.posterNow(series)
            fun put(url: String?, then: (() -> Unit)? = null) = coil.Coil.imageLoader(v.context).enqueue(coil.request.ImageRequest.Builder(v.context).data(url).crossfade(120)
                .error(NamePoster(v.context, shown)).fallback(NamePoster(v.context, shown))
                .listener(onError = { _, _ -> then?.invoke() }).target(poster).build())
            put(first) {
                lifecycleScope.launch {
                    TitleArt.art(this@CatalogActivity, series)?.posterUrl?.let { put(it) }
                }
            }
            val words = v.findViewWithTag<LinearLayout>("words")
            val name = words.getChildAt(1) as TextView
            name.text = shown
            name.visibility = View.VISIBLE
            val logo = words.findViewWithTag<android.widget.ImageView>("logo")
            logo.visibility = View.GONE
            lifecycleScope.launch {
                val url = TitleArt.art(this@CatalogActivity, series)?.logoUrl ?: return@launch
                coil.Coil.imageLoader(this@CatalogActivity).enqueue(coil.request.ImageRequest.Builder(this@CatalogActivity).data(url).target(logo)
                    .listener(onSuccess = { _, _ -> logo.visibility = View.VISIBLE; name.visibility = View.GONE }).build())
            }
            (words.getChildAt(2) as TextView).text = tile.sub
            (words.getChildAt(3) as TextView).text = "\u25CF  " + (f?.let { NewEpisodes.whenText(it.since) } ?: "New")
            (words.getChildAt(4) as TextView).apply { text = if ((f?.count ?: 1) > 1) "${f!!.count} new episodes" else ""; visibility = if (text.isEmpty()) View.GONE else View.VISIBLE }
            v.setOnClickListener {
                val e = f ?: return@setOnClickListener
                resumeWatching(WatchEntry("ep_${e.episodeId}", ContentType.SERIES, e.episodeId, e.ext, e.name, e.label, e.image, seriesId = e.seriesId), api)
            }
            v.setOnFocusChangeListener { _, has ->
                if (has) {
                    hero.show(HomeHero.Content(everything.firstOrNull { it.id == tile.item.id && it.type == ContentType.SERIES } ?: tile.item,
                        "New episode  \u00b7  ${tile.sub}", "Play"), now = hero.current == null)
                    at = built.indexOf(list)
                    buildAhead()
                }
            }
        }
    }

    /** A row of picture tiles. Each takes the wide picture of its title (its poster until that is known). */
    private inner class TileAdapter(var tiles: List<Tile>, val kind: Int, val list: RecyclerView) : RecyclerView.Adapter<TileAdapter.VH>() {
        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val image: android.widget.ImageView = view.findViewById(R.id.image)
            val title: TextView = view.findViewById(R.id.title)
            val sub: TextView = view.findViewById(R.id.subtitle)
            var job: kotlinx.coroutines.Job? = null
        }

        override fun getItemCount() = tiles.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val view = LayoutInflater.from(parent.context).inflate(if (kind == GENRES) R.layout.item_g_genre_card else R.layout.item_g_tile, parent, false)
            val (w, h) = when (kind) { BANNERS -> 300 to 140; SMALL_TILES -> 150 to 92; else -> 176 to 107 }
            view.layoutParams = view.layoutParams.apply { width = dp(w); height = dp(h) }
            view.setTag(R.id.focus_fx, true)
            view.findViewById<View>(R.id.tile_box).clipToOutline = true
            if (kind == BANNERS) view.findViewById<TextView>(R.id.title).textSize = 20f
            if (kind == SMALL_TILES) view.findViewById<TextView>(R.id.title).apply { isSingleLine = false; maxLines = Int.MAX_VALUE; ellipsize = null; ArabicLines.follow(this) }
            return VH(view)
        }

        // A category's name is whole on its card: smaller when it needs more lines than fit; when even that is too
        // long, every card of the row grows, so the row stays one height.
        private var fitted: List<Tile>? = null
        private var tall = 0
        private val nameRoom = dp(92 - 8 - 9 - 20 - 4)
        private val nameWidth = dp(150 - 8 - 22)

        private fun fitNames(holder: VH, tile: Tile) {
            if (fitted !== tiles) {
                fitted = tiles
                val over = tiles.maxOfOrNull { NameFit.height(holder.title, it.name, NameFit.SIZES.last(), nameWidth) } ?: 0
                tall = dp(92) + (over - nameRoom).coerceAtLeast(0)
            }
            if (holder.itemView.layoutParams.height != tall) holder.itemView.layoutParams = holder.itemView.layoutParams.apply { height = tall }
            holder.title.textSize = NameFit.size(NameFit.SIZES, nameRoom) { NameFit.height(holder.title, tile.name, it, nameWidth) }
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val tile = tiles[position]
            if (kind == SMALL_TILES) fitNames(holder, tile)
            holder.title.text = tile.name
            holder.sub.text = tile.sub
            holder.job?.cancel()
            holder.image.setImageDrawable(null)
            if (kind == GENRES) {
                // The genre's tint, deep to the bottom right; three of its best posters, small (one quick read each).
                val tint = GENRE_TINT[tile.name] ?: GENRE_TINT.values.toList()[Math.floorMod(tile.name.hashCode(), GENRE_TINT.size)]
                holder.itemView.findViewById<View>(R.id.tile_box).background = android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.TL_BR, intArrayOf(tint, 0xF210131C.toInt())).apply { cornerRadius = dp(10).toFloat() }
                holder.itemView.findViewById<View>(R.id.tile_box).apply { outlineProvider = android.view.ViewOutlineProvider.BACKGROUND; clipToOutline = true }
                val views = listOf(holder.image, holder.itemView.findViewById<android.widget.ImageView>(R.id.p2), holder.itemView.findViewById<android.widget.ImageView>(R.id.p3))
                val faces = tile.faces.ifEmpty { listOf(tile.item) }
                views.forEachIndexed { i, v ->
                    val f = faces.getOrNull(i)
                    v.visibility = if (f == null) View.GONE else View.VISIBLE
                    if (f != null) v.load(TitleArt.posterNow(f)) { crossfade(false); size(dp(68), dp(102)) }
                }
            } else holder.job = lifecycleScope.launch {
                val art = TitleArt.art(this@CatalogActivity, tile.item)
                val url = art?.backdropUrl ?: TitleArt.posterNow(tile.item)
                coil.Coil.imageLoader(this@CatalogActivity).enqueue(coil.request.ImageRequest.Builder(this@CatalogActivity).data(url)
                    .size(dp(320), dp(180)).precision(coil.size.Precision.INEXACT).crossfade(200).target(holder.image).build())
            }
            holder.itemView.setOnClickListener { openTile(tile) }
            val cat = tile.open.takeIf { kind == SMALL_TILES && it.startsWith("more:cat:") }?.removePrefix("more:cat:")
            holder.itemView.findViewById<View>(R.id.pin).visibility = if (cat != null && cat.substringBefore(',') in prefs.pinnedCategories(type)) View.VISIBLE else View.GONE
            holder.itemView.setOnLongClickListener { if (cat != null) togglePin(cat.substringBefore(','), tile.name); cat != null }
            holder.itemView.setOnFocusChangeListener { _, has ->
                if (has) {
                    hero.show(HomeHero.Content(tile.item, "\u200E" + (if (scope.none) "" else "$crumb  ›  ") + "${tile.name}\u200E  ·  ${tile.sub}", "Open", R.drawable.ic_g_arrow_right, details = false, favourite = false), now = hero.current == null)
                    at = built.indexOf(list)
                    if (at >= built.size - 1 && waiting.isNotEmpty()) buildMore(1)
                    buildAhead()
                }
            }
        }
    }

    /** A tile opens a page of the same shape, about what the tile says (inside this page's own subject). */
    private fun openTile(tile: Tile) {
        val o = tile.open
        when {
            o.startsWith("more:genre:") -> page(scope.with(genre = o.removePrefix("more:genre:")))
            o.startsWith("more:lang:") -> page(scope.with(lang = o.removePrefix("more:lang:")))
            o.startsWith("more:decade:") -> page(scope.with(decade = o.removePrefix("more:decade:").toIntOrNull() ?: 0))
            o.startsWith("more:cat:") -> page(Scope(cat = o.removePrefix("more:cat:"), catName = tile.name))
            o.startsWith("more:series:") -> page(Scope(series = o.removePrefix("more:series:").toIntOrNull() ?: 0, seriesName = tile.name))
            else -> startActivity(TitlePages.intent(this, tile.item, trailFrom(currentFocus, column, if (type == ContentType.SERIES) "Series" else "Movies")))
        }
    }

    private fun onCard(list: RecyclerView, item: StreamItem) {
        val reason = reasons[list]
        val content = when {
            item.id.startsWith("more:") -> HomeHero.Content(item, reason, "See all", R.drawable.ic_g_arrow_right, details = false, favourite = false)
            item.id in entries -> HomeHero.Content(item, reason, item.note?.takeIf { it.isNotBlank() }?.let { "Resume  ·  $it" } ?: "Resume", favourite = false)
            item.type == ContentType.SERIES -> HomeHero.Content(item, reason, "Episodes", R.drawable.ic_g_episodes, details = false)
            else -> HomeHero.Content(item, reason, "Play")
        }
        hero.show(content, now = hero.current == null)
        (list.adapter as? ItemAdapter)?.items?.let { all ->
            val at = all.indexOfFirst { it === item }
            // The card Down and Up would land on (the same choice as rowKey makes): its big picture is prepared too.
            val card = list.focusedChild
            val rowAt = built.indexOf(list)
            val near = if (card == null || rowAt < 0) emptyList() else listOf(rowAt + 1, rowAt - 1).mapNotNull { built.getOrNull(it) }.mapNotNull { next ->
                val items = (next.adapter as? ItemAdapter)?.items ?: return@mapNotNull null
                val best = (0 until next.childCount).map { next.getChildAt(it) }.filter { it.isFocusable }.minByOrNull { kotlin.math.abs(it.left - card.left) } ?: return@mapNotNull null
                items.getOrNull(next.getChildAdapterPosition(best))?.takeIf { !it.id.startsWith("more:") }
            }
            if (at >= 0) hero.prepare(all.subList(at + 1, minOf(all.size, at + 7)).filter { !it.id.startsWith("more:") }, behind = all.getOrNull(at - 1), near = near)
        }
        at = built.indexOf(list)
        // The last row built is under the remote: the next one is needed now.
        if (at >= built.size - 1 && waiting.isNotEmpty()) buildMore(1)
        buildAhead()
    }

    /** The row the highlight is in. */
    private var at = 0
    private var lastKeyAt = 0L
    private var lastDownAt = 0L
    private val ahead = Runnable { buildNext() }

    /**
     * Keeps [AHEAD] rows ready below the highlight. A row is built only while the remote rests
     * ([REST_MS] since the last key), one at a time: building while the page moved made it
     * stutter (owner, 2026-11-16: "still lagging"; a quarter of the frames were late).
     */
    private val parked = HashMap<RecyclerView, RecyclerView.Adapter<*>>()

    /**
     * Memory: a page kept the pictures of every row ever built, and the pages under it kept theirs;
     * the TV closed the app (owner, 2026-11-16). A row more than [KEEP] rows from the highlight
     * gives its cards back (its place stays, at its height) and takes them again when the
     * highlight comes near. A page that is not on screen parks all its rows.
     */
    private fun tidyRows(all: Boolean = false, park: Boolean = all, rested: Boolean = park) {
        // By position on the page: everything within two screens of what is shown keeps its cards.
        // (It went by "the row the highlight was last in"; when the highlight stood on Sort, the
        // letters or the list, that row was stale and rows ON SCREEN went empty: owner, 2026-11-16.)
        val h = scroll.height
        if (!all && h <= 0) return
        val from = scroll.scrollY - h * 2
        val to = scroll.scrollY + h * 3
        // A row more than a screen away takes its cards back only once the remote rests too (8 Dec: going down
        // Series, each move filled a row three screens below in the middle of the move, its ten cards at once).
        val nearFrom = scroll.scrollY - h
        val nearTo = scroll.scrollY + h * 2
        if (later.isNotEmpty()) for ((list, row) in later.toList()) if (!list.hasFocus()) refreshRow(list, row)
        for (row in built) {
            val far = all || row.bottom < from || row.top > to
            if (!far) { if (rested || (row.bottom >= nearFrom && row.top <= nearTo)) wake(row) }
            else if (park && row.adapter != null && !row.hasFocus()) {
                parked[row] = row.adapter!!
                row.minimumHeight = row.height
                row.adapter = null
            }
        }
    }

    /**
     * Rows far away let their cards go only once the remote rests: done while the page was moving,
     * it took the time of a frame or two right in the middle of a move (measured 2026-11-17: the
     * late frames started late, they were not slow to draw). Near rows take theirs back at once.
     */
    private val tidy: Runnable = object : Runnable {
        override fun run() {
            val rested = android.os.SystemClock.uptimeMillis() - lastKeyAt
            if (rested < 700) { column.postDelayed(this, 700 - rested); return }
            tidyRows(park = true)
        }
    }

    private fun wake(row: RecyclerView) {
        val adapter = parked.remove(row) ?: return
        if (BuildConfig.GLINT_TEST) SlowMark.add("row woken", 0.0)
        row.adapter = adapter
        row.minimumHeight = 0
    }

    override fun onStop() {
        super.onStop()
        // pp9 (TV, 9 Dec): every row let its cards go here, even the ones on screen, so Back from a title rebuilt
        // about 23 cards (0.5 s of stalled frames) while the page faded back in. Only rows far away go now;
        // the ones on screen and near it are kept, as they are while browsing.
        tidyRows(park = true)
        HomeHero.trim()
    }


    override fun onStart() {
        super.onStart()
        tidyRows()
        column.removeCallbacks(tidy); column.postDelayed(tidy, 700)
    }

    private fun buildAhead() {
        currentFocus?.let { f -> generateSequence(f) { it.parent as? View }.firstOrNull { it is RecyclerView && it.parent === column } }?.let { row -> built.indexOf(row).takeIf { it >= 0 }?.let { at = it } }
        tidyRows()
        column.removeCallbacks(tidy); column.postDelayed(tidy, 700)
        column.removeCallbacks(ahead)
        if (waiting.isEmpty() || built.size > at + AHEAD) return
        column.postDelayed(ahead, REST_MS)
    }

    private fun buildNext() {
        if (waiting.isEmpty() || built.size > at + AHEAD) return
        val rested = android.os.SystemClock.uptimeMillis() - lastKeyAt
        if (rested < REST_MS) { column.postDelayed(ahead, REST_MS - rested); return }
        buildMore(1)
        column.postDelayed(ahead, 90)
    }

    private fun landOnFirst(tries: Int = 0) {
        val f = currentFocus
        // From the page's button too, while the remote has not been used since the page started loading.
        val waitingOnButton = f === nameButton && lastDownAt < loadStartedAt
        if (f != null && f.isShown && !waitingOnButton && generateSequence(f) { it.parent as? View }.any { it === column }) return
        if (place != null || panel != null) return
        val row = built.firstOrNull() ?: return
        val card = row.layoutManager?.findViewByPosition(0)
        if (card != null) {
            card.requestFocus()
            android.util.Log.i("GlintSpeed", "catalog ${type.name} highlight on the first row ${android.os.SystemClock.uptimeMillis() - loadStartedAt} ms after opening")
        } else if (tries < 50) {
            // As soon as the row has laid out its cards (9 Dec: waiting in 100 ms steps was about 200 ms of
            // the page's opening on the emulator); the timed try stays in case no layout comes.
            var landed = false
            val retry = { if (!landed) { landed = true; landOnFirst(tries + 1) } }
            row.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
                    v.removeOnLayoutChangeListener(this)
                    v.post(retry)
                }
            })
            row.postDelayed(retry, 100)
        }
    }

    /** The row under the highlight shows from its own title down; the first row sits under the hero. */
    private val settleTop = Runnable {
        val f = currentFocus ?: return@Runnable
        val row = generateSequence(f) { it.parent as? View }.firstOrNull { it is RecyclerView && it.parent === column }
        val onLine = allHeader?.let { h -> generateSequence(f) { it.parent as? View }.any { it === h } } == true
        if (panel == null && !onLine && (row == null || row === built.firstOrNull()) && scroll.scrollY != 0) scroll.glideTo(0)
    }

    private fun follow(now: View?) {
        now ?: return
        if (panel == null && QuickMenu.of(this)?.isOpen != true) { setHeroCompact(inSection(now)); updatePinned() }
        if (letterStrip != null && now.parent === letterStrip) return
        val inAll = generateSequence(now) { it.parent as? View }.any { it in allLists }
        if (inAll || now === sortPill || now === filterPill) { showLetters(); setLettersFaint(false); markLetter(now) }
        else if (allHeader?.isShown == true && willShowLetters()) { showLetters(); setLettersFaint(true); markLetter(null) }
        else hideLetters()
        if (QuickMenu.of(this)?.isOpen == true || panel != null) return
        val row = generateSequence(now) { it.parent as? View }.firstOrNull { it is RecyclerView && it.parent === column } as? RecyclerView
        // Inside the section nothing shows above the row under the highlight: the bottom of the row
        // before it, cut off by the edge of the rows, lay behind the section's line and read as a
        // line across the screen (owner, 2026-11-16). As on Home: nothing peeks.
        if (now.parent !== letterStrip) {
            val here = if (row != null && row in allLists) built.indexOf(row) else -1
            for ((i, r) in built.withIndex()) if (r in allLists) {
                val to = 1f
                // The row left behind slides out under the section's line with the page's glide, and
                // only then is hidden (so nothing peeks once the page rests). (It was faded out
                // instead: fading nine posters as one costs a whole extra picture every frame, and
                // moving down here was where frames were late. Measured on the TV, 2026-11-17.)
                if (r.getTag(R.id.title) != to) {
                    r.setTag(R.id.title, to)
                    if (to == 0f && r.isShown) r.postDelayed({ if (r.getTag(R.id.title) == 0f) r.alpha = 0f }, 300) else r.alpha = to
                }
            }
        }
        val header = allHeader
        if (row == null && header != null && generateSequence(now) { it.parent as? View }.any { it === header }) {
            // On the section's own line: the rows beside it are the ones to keep ready.
            built.indexOfFirst { it in allLists }.takeIf { it >= 0 }?.let { at = it; tidyRows() }
            scroll.post { scroll.glideTo((header.top - (header.layoutParams as ViewGroup.MarginLayoutParams).topMargin).coerceAtLeast(0)) }
            return
        }
        if (row == null || row === built.firstOrNull()) {
            scroll.post { scroll.glideTo(0) }
            // Once more when everything has settled: coming back from the section the hero grows
            // back to its full height while the page is still sliding, and the slide stopped short.
            column.removeCallbacks(settleTop)
            column.postDelayed(settleTop, 450)
            return
        }
        column.removeCallbacks(settleTop)
        scroll.post {
            // The section's first row shows from the section's own line (its name, Sort, Filter) down.
            val title = if (row in allLists && row === built.firstOrNull { it in allLists }) allHeader
            else column.getChildAt(column.indexOfChild(row) - 1)?.takeIf { it.visibility == View.VISIBLE }
            // A row of the section lands exactly where its first row stands under the section's own
            // line, so the line and the posters do not shift by a hair when the line becomes the pinned one.
            val firstOfAll = built.firstOrNull { it in allLists }
            val under = if (row in allLists && row !== firstOfAll && firstOfAll != null) sectionUnder(firstOfAll) else 0
            val target = (title?.top ?: row.top) - ((title?.layoutParams as? ViewGroup.MarginLayoutParams)?.topMargin ?: 0) - under
            // Room under the last row, so it lands where every other row does.
            val need = (scroll.height - (row.bottom - target)).coerceAtLeast(resources.getDimensionPixelSize(R.dimen.g_s6))
            if (row === built.lastOrNull() && waiting.isEmpty() && column.paddingBottom != need) column.setPadding(column.paddingLeft, column.paddingTop, column.paddingRight, need)
            column.post { if (currentFocus?.let { f -> generateSequence(f) { it.parent as? View }.any { it === row } } == true) scroll.glideTo(target.coerceAtLeast(0)) }
        }
    }

    // ---- Categories panel: Left on a row's first card ----

    private var panel: android.widget.FrameLayout? = null
    private var panelStops: List<View> = emptyList()
    private var listDim: View? = null
    private var panelPrev: (() -> Unit)? = null
    private var panelNext: (() -> Boolean)? = null
    private var panelTop: (() -> Unit)? = null
    private var leftDown = false
    private var leftHeld = false
    private var focusBefore: View? = null

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /**
     * The list (Left on a row's first card, or the page's name button). Owner, 2026-11-16: a boxed
     * list of names and numbers looked busy and cheap. So: only names, in one quiet column, the one
     * under the highlight large and white and the others fading with their distance; and the whole
     * screen becomes that subject: its picture, its name, how many titles, five of its best.
     * The user's own first (All, My list, pinned, the provider's categories), then genres and languages.
     * OK opens it as a page; hold OK on a category pins it; Right or Back closes the list.
     */
    private fun openCategories(focusOn: String? = null) {
        if (panel != null) return
        val content = findViewById<ViewGroup>(android.R.id.content)
        focusBefore = currentFocus
        val top = findViewById<View>(R.id.top_bar).let { bar -> IntArray(2).also { bar.getLocationInWindow(it) }[1] + bar.height + dp(4) }
        val sheet = android.widget.FrameLayout(this).apply { isClickable = true; alpha = 0f }
        // The page's picture goes dark behind the top bar too: the list began under the bar, and the
        // picture still showing behind the bar made a lighter band across the top (owner, 2026-11-16).
        findViewById<android.widget.FrameLayout>(R.id.home_root).let { root ->
            val under = View(this).apply { setBackgroundColor(0xFF07080D.toInt()); alpha = 0f }
            // Above the picture, the trailer and the shade; below the top bar and the rows.
            root.addView(under, 3.coerceAtMost(root.childCount), android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            under.animate().alpha(1f).setDuration(GlintMotion.SCRIM_IN).start()
            listDim = under
        }
        // Under the top bar, which stays as it is.
        content.addView(sheet, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply { topMargin = top })
        // The page's own colour under everything, the subject's picture, then the shade that keeps the names readable.
        sheet.addView(View(this).apply { setBackgroundColor(0xFF07080D.toInt()) })
        val picture = android.widget.ImageView(this).apply { scaleType = android.widget.ImageView.ScaleType.CENTER_CROP; alpha = 0f }
        sheet.addView(picture, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        sheet.addView(View(this).apply {
            background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0xFA07080D.toInt(), 0xD907080D.toInt(), 0x5907080D))
        })
        // The picture comes in softly under the top bar (no hard edge).
        sheet.addView(View(this).apply {
            background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xFF07080D.toInt(), 0x0007080D))
        }, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(70)))

        // Where the highlight stands, unseen, while one group's names give way to another's.
        val anchor = View(this).apply { isFocusable = true; setTag(R.id.focus_fx, true) }
        sheet.addView(anchor, android.widget.FrameLayout.LayoutParams(1, 1))
        val lines = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(18), 0, dp(220)) }
        val scroller = ScrollView(this).apply { isVerticalScrollBarEnabled = false; isFocusable = false; addView(lines) }
        sheet.addView(scroller, android.widget.FrameLayout.LayoutParams(dp(300), ViewGroup.LayoutParams.MATCH_PARENT).apply { leftMargin = dp(30); topMargin = dp(52) })
        // Three short groups instead of one long list (owner, 2026-11-16): Left and Right change group.
        val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        sheet.addView(tabs, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(44); topMargin = dp(14) })

        // The subject under the highlight, on the right.
        val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val kindLine = TextView(this).apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.g_text_label))
            typeface = androidx.core.content.res.ResourcesCompat.getFont(context, R.font.glint_sans_medium)
            letterSpacing = 0.14f
            setTextColor(0xFF7FA2FF.toInt())
        }
        val nameLine = TextView(this).apply {
            typeface = androidx.core.content.res.ResourcesCompat.getFont(context, R.font.glint_sans_extralight)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 54f)
            setTextColor(0xFFFFFFFF.toInt())
            includeFontPadding = false
            textDirection = View.TEXT_DIRECTION_LTR
            gravity = android.view.Gravity.LEFT
            ArabicLines.follow(this)
        }
        val countLine = TextView(this).apply {
            androidx.core.widget.TextViewCompat.setTextAppearance(this, R.style.GText_Body)
            setTextColor(themeColor(R.attr.appTileCount))
        }
        info.addView(kindLine)
        info.addView(nameLine, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        info.addView(countLine, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        sheet.addView(info, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(350); rightMargin = dp(48); topMargin = dp(54) })
        val bestBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; alpha = 0f }
        bestBox.addView(TextView(this).apply {
            androidx.core.widget.TextViewCompat.setTextAppearance(this, R.style.GText_Label)
            text = "The best of it"
        })
        val bestRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val posters = (0 until 5).map {
            android.widget.ImageView(this).apply {
                scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                setBackgroundResource(R.drawable.bg_g_tile)
                clipToOutline = true
            }.also { bestRow.addView(it, LinearLayout.LayoutParams(dp(100), dp(150)).apply { rightMargin = dp(10) }) }
        }
        bestBox.addView(bestRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        sheet.addView(bestBox, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.BOTTOM or android.view.Gravity.LEFT).apply { leftMargin = dp(350); bottomMargin = dp(30) })

        // What the list holds.
        val all = if (type == ContentType.SERIES) "All series" else "All movies"
        val main = memo["${type.name}:${Scope().key}"]
        fun fromTiles(prefix: String) = main?.rows.orEmpty().flatMap { it.tiles }.filter { it.open.startsWith("more:$prefix:") }
            .map { Choice("$prefix:" + it.open.removePrefix("more:$prefix:"), it.name, it.sub.filter(Char::isDigit).toIntOrNull() ?: -1) }
        val known = choices.ifEmpty {
            // Before the counts are worked out (the first seconds after opening): the names alone.
            listOf(Choice(CAT_ALL, all, -1)) + CategoryMap.joined(Session.categoryCache[type].orEmpty().filter { it.id !in prefs.hiddenCategories(type) }, type).map { (ids, shown) -> Choice(ids, shown, -1) }
        }
        val favourites = prefs.favorites(type).size
        val pins = prefs.pinnedCategories(type).toSet()
        val sections = listOf(
            "" to listOfNotNull(known.first(), Choice("fav", "My list", favourites).takeIf { favourites > 0 }),
            "PINNED" to known.drop(1).filter { it.id.substringBefore(',') in pins },
            "YOUR CATEGORIES" to known.drop(1).filter { it.id.substringBefore(',') !in pins },
            "GENRES" to fromTiles("genre"),
            "LANGUAGES" to fromTiles("lang"),
        ).filter { it.second.isNotEmpty() }
        // It opens on the page this is (inside Comedy: on Comedy); from the main page on the first of "Mine".
        val here = when {
            scope.cat != null -> scope.cat
            scope.genre != null -> "genre:${scope.genre}"
            scope.lang != null -> "lang:${scope.lang}"
            else -> CAT_ALL
        }
        val groups = listOf(
            "Mine" to sections.filter { it.first in setOf("", "PINNED", "YOUR CATEGORIES") },
            "Genres" to sections.filter { it.first == "GENRES" },
            "Languages" to sections.filter { it.first == "LANGUAGES" },
        ).filter { it.second.isNotEmpty() }
        val tabViews = groups.map { g ->
            TextView(this).apply {
                text = g.first
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
                includeFontPadding = false
                setPadding(0, 0, 0, dp(6))
            }.also { tabs.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(22) }) }
        }
        val underline = android.graphics.drawable.LayerDrawable(arrayOf(android.graphics.drawable.GradientDrawable().apply { setColor(themeColor(R.attr.appAccent)); cornerRadius = dp(1).toFloat() }))
            .apply { setLayerGravity(0, android.view.Gravity.BOTTOM); setLayerHeight(0, dp(2)) }
        var group = 0
        val bar = object : android.graphics.drawable.Drawable() {
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = themeColor(R.attr.appAccent) }
            override fun draw(canvas: android.graphics.Canvas) {
                val h = bounds.height() * 0.62f
                canvas.drawRoundRect(0f, (bounds.height() - h) / 2, dp(3).toFloat(), (bounds.height() + h) / 2, dp(2).toFloat(), dp(2).toFloat(), paint)
            }
            override fun setAlpha(alpha: Int) {}
            override fun setColorFilter(filter: android.graphics.ColorFilter?) {}
            @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
        }
        val light = androidx.core.content.res.ResourcesCompat.getFont(this, R.font.glint_sans_light)
        val medium = androidx.core.content.res.ResourcesCompat.getFont(this, R.font.glint_sans_medium)
        val stops = ArrayList<TextView>()
        val of = HashMap<View, Pair<String, Choice>>()
        var current: View? = null
        var previewJob: kotlinx.coroutines.Job? = null
        // Under a finger nothing is highlighted: the line a tap chose stands in for it (large, its best on the right).
        val touch = Device.isTouch(this)
        var chosen: View? = null

        // The names: the one under the highlight large and white, the others fading with their distance.
        fun style(focused: View?) {
            val at = stops.indexOf(focused)
            for ((i, v) in stops.withIndex()) {
                val d = if (at < 0) 3 else kotlin.math.abs(i - at)
                v.alpha = when (d) { 0 -> 1f; 1 -> 0.66f; 2 -> 0.5f; 3 -> 0.38f; 4 -> 0.28f; else -> 0.2f }
                v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (d == 0) 27f else 17f)
                v.typeface = if (d == 0) medium else light
                v.background = if (d == 0) bar else null
            }
        }

        fun preview(section: String, c: Choice) {
            kindLine.text = when (section) { "GENRES" -> "GENRE"; "LANGUAGES" -> "LANGUAGE"; "PINNED", "YOUR CATEGORIES" -> "CATEGORY"; else -> if (type == ContentType.SERIES) "SERIES" else "MOVIES" }
            nameLine.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, NameFit.bigSize(c.name))
            nameLine.text = c.name
            countLine.text = if (c.count >= 0) "%,d %s".format(c.count, word) else ""
            previewJob?.cancel()
            // The pictures follow once the highlight rests (walking down the list changes nothing until then).
            previewJob = lifecycleScope.launch {
                kotlinx.coroutines.delay(320)
                val best = withContext(Dispatchers.Default) { bestOf(c.id) }
                val loader = coil.Coil.imageLoader(this@CatalogActivity)
                for ((i, view) in posters.withIndex()) {
                    val item = best.getOrNull(i)
                    view.visibility = if (item == null) View.INVISIBLE else View.VISIBLE
                    // A title without a poster shows its name card, as everywhere else (4 Dec: an empty grey box).
                    if (item != null) { val named = NamePoster(this@CatalogActivity, item.name)
                        loader.enqueue(coil.request.ImageRequest.Builder(this@CatalogActivity).data(TitleArt.posterNow(item))
                        .size(dp(200), dp(300)).precision(coil.size.Precision.INEXACT).crossfade(250).placeholder(named).error(named).fallback(named).target(view).build()) }
                }
                bestBox.animate().alpha(if (best.isEmpty()) 0f else 1f).setDuration(GlintMotion.BEST_IN).start()
                val wide = best.firstNotNullOfOrNull { item -> TitleArt.art(this@CatalogActivity, item)?.backdropUrl }
                if (wide == null) { picture.animate().alpha(0f).setDuration(GlintMotion.PICTURE_OUT).start(); return@launch }
                loader.enqueue(coil.request.ImageRequest.Builder(this@CatalogActivity).data(wide).size(resources.displayMetrics.widthPixels / 2, resources.displayMetrics.heightPixels / 2)
                    .precision(coil.size.Precision.INEXACT).crossfade(350)
                    .target(onSuccess = { d -> picture.setImageDrawable(d); picture.animate().alpha(0.85f).setDuration(GlintMotion.PICTURE_IN).start() }).build())
            }
        }

        fun showGroup(gi: Int, focusId: String?) {
          group = gi
          for ((i, t) in tabViews.withIndex()) {
              t.setTextColor(if (i == gi) 0xFFFFFFFF.toInt() else 0xFF969EAC.toInt())
              t.typeface = if (i == gi) medium else light
              t.background = if (i == gi) underline else null
          }
          if (lines.hasFocus()) anchor.requestFocus()
          lines.removeAllViews(); stops.clear(); of.clear(); current = null
          val shown = groups[gi].second
          for ((n, section) in shown.withIndex()) {
            if (section.first.isNotEmpty()) lines.addView(TextView(this).apply {
                text = section.first
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.g_text_label))
                typeface = medium
                letterSpacing = 0.16f
                setTextColor(0x997FA2FF.toInt())
                setPadding(dp(14), dp(if (n == 0) 0 else 22), 0, dp(6))
            })
            for (c in section.second) {
                val isCategory = section.first == "YOUR CATEGORIES" || section.first == "PINNED"
                val line = TextView(this).apply {
                    text = c.name
                    setTextColor(0xFFFFFFFF.toInt())
                    includeFontPadding = false
                    // Whole, on as many lines as it needs (approved 3 Dec).
                    ArabicLines.follow(this)
                    // Arabic names start at the left like the others (one straight column of names).
                    textDirection = View.TEXT_DIRECTION_LTR
                    gravity = android.view.Gravity.LEFT or android.view.Gravity.CENTER_VERTICAL
                    isFocusable = true
                    isClickable = true
                    setTag(R.id.focus_fx, true)
                    setPadding(dp(14), dp(7), dp(8), dp(7))
                    // The only mark in the list: a pin beside what was pinned.
                    if (section.first == "PINNED") {
                        val pin = androidx.core.content.ContextCompat.getDrawable(context, R.drawable.ic_g_pin)?.mutate()?.apply { setBounds(0, 0, dp(13), dp(13)); setTint(0xB3FFFFFF.toInt()) }
                        setCompoundDrawables(null, null, pin, null)
                        compoundDrawablePadding = dp(8)
                    }
                    setOnFocusChangeListener { v, has -> if (has) { chosen = v; style(v); preview(section.first, c); scroller.post { scroller.smoothScrollTo(0, (v.top - dp(150)).coerceAtLeast(0)) } } }
                    if (isCategory) setOnLongClickListener {
                        val back = focusBefore
                        togglePin(c.id.substringBefore(','), c.name)
                        closeCategories(restore = false)
                        openCategories(focusOn = c.id)
                        focusBefore = back
                        true
                    }
                    setOnClickListener {
                        // A finger's first tap chooses the line (what a TV's highlight does), a tap on the chosen one opens it.
                        if (touch && chosen !== this) { chosen = this; style(this); preview(section.first, c); return@setOnClickListener }
                        // The highlight goes back to where the list was opened from first, so that is the
                        // place this page returns to (it fell on the Home tab: owner, 2026-11-16).
                        val sameAsHere = c.id == when { scope.none -> CAT_ALL; scope.cat != null -> scope.cat; scope.genre != null -> "genre:${scope.genre}"; scope.lang != null -> "lang:${scope.lang}"; else -> null }
                        closeCategories()
                        if (sameAsHere) return@setOnClickListener
                        // Another subject replaces this page (Back does not walk through every one visited).
                        fun go(to: Scope) { page(to); if (!scope.none) finish() }
                        when {
                            c.id == "fav" -> go(Scope(mine = true))
                            // "All movies" is the Movies page itself.
                            c.id == CAT_ALL -> startActivity(intent(this@CatalogActivity, type).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                            c.id.startsWith("genre:") -> go(Scope(genre = c.id.removePrefix("genre:")))
                            c.id.startsWith("lang:") -> go(Scope(lang = c.id.removePrefix("lang:")))
                            else -> go(Scope(cat = c.id, catName = c.name))
                        }
                    }
                }
                lines.addView(line, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                stops += line
                of[line] = section.first to c
                if (c.id == focusId && (focusOn == null || isCategory || focusId != focusOn)) current = line
            }
          }
          style(null)
          scroller.scrollTo(0, 0)
          (current ?: stops.firstOrNull())?.requestFocus()
          if (touch) (current ?: stops.firstOrNull())?.let { v -> chosen = v; style(v); of[v]?.let { preview(it.first, it.second) } }
        }
        if (touch) for ((i, t) in tabViews.withIndex()) { t.isClickable = true; t.setOnClickListener { showGroup(i, null) } }
        panel = sheet
        panelStops = stops
        panelPrev = { if (group > 0) showGroup(group - 1, null) }
        panelNext = { if (group < groups.size - 1) { showGroup(group + 1, null); true } else false }
        panelTop = { stops.firstOrNull()?.requestFocus() }
        sheet.animate().alpha(1f).setDuration(GlintMotion.SCRIM_IN).start()
        // The group that holds the line it opens on.
        val wanted = focusOn ?: here
        showGroup(groups.indexOfFirst { g -> g.second.any { sec -> sec.second.any { it.id == wanted } } }.coerceAtLeast(0), wanted)
    }

    /** Everything of this kind in the playlist (kept for the list's preview). */
    private var everything: List<StreamItem> = emptyList()

    /** Five of the best of what a line of the list stands for. Off the screen's thread. */
    private fun bestOf(id: String): List<StreamItem> {
        if (id == "fav") return prefs.favorites(type).take(5)
        val all = everything
        val facts = TitleFilter.facts(this)
        fun fact(item: StreamItem) = facts["${item.type.name}:${item.id}"]
        val extra = if (id.startsWith("lang:")) langAndSeries() else emptyMap()
        val of = when {
            id == CAT_ALL -> all
            id.startsWith("genre:") -> id.removePrefix("genre:").let { g -> all.filter { fact(it)?.genres?.contains(g) == true } }
            id.startsWith("lang:") -> id.removePrefix("lang:").let { l -> all.filter { i -> fact(i)?.let { extra[it.ref]?.first } == l } }
            else -> id.split(',').toSet().let { ids -> all.filter { item -> item.categoryIds.any { it in ids } } }
        }
        val seen = HashSet<String>()
        return of.sortedWith(compareByDescending<StreamItem> { fact(it)?.imdb?.takeIf { s -> !s.isNaN() } ?: 0f }.thenByDescending { it.added })
            .filter { seen.add(fact(it)?.ref ?: "${it.type.name}:${it.id}") }.take(5)
    }

    private fun closeCategories(restore: Boolean = true) {
        val view = panel ?: return
        panel = null
        panelPrev = null; panelNext = null; panelTop = null; leftDown = false
        panelStops = emptyList()
        // The highlight goes back to where it was BEFORE the list is taken away: taken away first,
        // the highlight fell on some other place for a moment and the page jumped to it.
        val back = focusBefore?.takeIf { it.isAttachedToWindow && it.isShown } ?: nameButton
        if (restore || view.hasFocus()) back?.requestFocus()
        (view.parent as? ViewGroup)?.removeView(view)
        listDim?.let { (it.parent as? ViewGroup)?.removeView(it) }
        listDim = null
    }

    /** The panel takes the remote while it is open: Up and Down stay inside, Right and Back close it. */
    private fun panelKey(event: KeyEvent): Boolean {
        when (event.keyCode) {
            KeyEvent.KEYCODE_BACK -> { if (event.action == KeyEvent.ACTION_UP) closeCategories(); return true }
            // Right: the next group; from the last one it closes the list (as Right always did).
            KeyEvent.KEYCODE_DPAD_RIGHT -> { if (event.action == KeyEvent.ACTION_UP && panelNext?.invoke() != true) closeCategories(); return true }
            // Left: the group before. Held: back to the top of the list (owner, 2026-11-16).
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    if (event.repeatCount == 0) { leftDown = true; leftHeld = false }
                    else if (leftDown && !leftHeld && event.repeatCount >= 3) { leftHeld = true; panelTop?.invoke() }
                } else if (leftDown) {
                    // (The press that opened the list ends here too: it began before the list, so it is not counted.)
                    if (!leftHeld) panelPrev?.invoke()
                    leftDown = false
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    val now = panelStops.indexOf(currentFocus)
                    panelStops.getOrNull(now + if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP) -1 else 1)?.requestFocus()
                }
                return true
            }
        }
        return false
    }

    /** Left pressed (not held) on the first card of a row. */
    /**
     * Up and Down between the rows: always the very next row, at the card nearest under (or over)
     * the one left. (Left to the system, a short row was passed over when no card of it stood
     * straight below: from the fifth poster, Down skipped "My list" with its two posters.
     * Owner, 2026-11-16.)
     */
    private fun rowKey(event: KeyEvent): Boolean {
        val down = event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN
        if (!down && event.keyCode != KeyEvent.KEYCODE_DPAD_UP) return false
        val f = currentFocus ?: return false
        val row = generateSequence(f) { it.parent as? View }.firstOrNull { it is RecyclerView && it.parent === column } as? RecyclerView ?: return false
        val i = built.indexOf(row)
        if (i < 0 || (!down && i == 0)) return false
        // Up from the section's first row is its own line (Sort): handled after this.
        if (!down && sortPill != null && row === built.firstOrNull { it in allLists }) return false
        if (event.action != KeyEvent.ACTION_DOWN) return true
        if (down && i + 1 >= built.size && waiting.isNotEmpty()) buildMore(1)
        val next = built.getOrNull(if (down) i + 1 else i - 1) ?: return true
        wake(next)
        val card = generateSequence(f) { it.parent as? View }.firstOrNull { it.parent === row } ?: return true
        val best = (0 until next.childCount).map { next.getChildAt(it) }.filter { it.isFocusable }.minByOrNull { kotlin.math.abs(it.left - card.left) }
        if (best != null && next.isShown && !next.isLayoutRequested) best.requestFocus()
        else {
            // The row has only just taken its cards back: the highlight goes there when they are laid out.
            val pos = if (next in allLists && row in allLists) row.getChildAdapterPosition(card).coerceIn(0, ((next.adapter?.itemCount ?: 1) - 1).coerceAtLeast(0)) else 0
            place = built.indexOf(next) to pos
            restorePlace()
        }
        return true
    }

    private fun leftOnFirstCard(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_DPAD_LEFT || event.action != KeyEvent.ACTION_DOWN || event.repeatCount > 0) return false
        val f = currentFocus ?: return false
        val row = generateSequence(f) { it.parent as? View }.firstOrNull { it is RecyclerView && it.parent === column } as? RecyclerView ?: return false
        val card = generateSequence(f) { it.parent as? View }.firstOrNull { it.parent === row } ?: return false
        return row.getChildAdapterPosition(card) == 0
    }

    // ---- What OK does ----

    private fun open(item: StreamItem) {
        // A "See all" card opens a page of the same shape (never the old grid).
        when {
            item.id.startsWith("more:genre:") -> page(scope.with(genre = item.id.removePrefix("more:genre:")))
            item.id.startsWith("more:cat:") -> item.id.removePrefix("more:cat:").let { id -> page(Scope(cat = id, catName = Session.categoryCache[type]?.firstOrNull { it.id == id.substringBefore(',') }?.let { CategoryMap.read(it.name, type).name.ifBlank { it.name } })) }
            item.id.startsWith("more:") -> startActivity(intent(this, type).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
            else -> startActivity(TitlePages.intent(this, item, trailFrom(currentFocus, column, if (type == ContentType.SERIES) "Series" else "Movies")))
        }
    }

    /** The hero's main button: a movie starts straight away (its page underneath), a series opens its page. */
    private fun heroMain(item: StreamItem) {
        if (item.id.startsWith("more:") || item.type != ContentType.MOVIE) { open(item); return }
        val key = "movie_${item.id}"
        val entry = WatchEntry(key, ContentType.MOVIE, item.id, item.ext, Versions.shownName(item), null, item.image)
        startActivities(arrayOf(TitlePages.intent(this, item), PlayerActivity.vodIntent(this, api.movieUrl(item.id, item.ext), Versions.shownName(item), key, prefs.position(key), entry)))
    }

    private fun toggleFavourite(item: StreamItem) {
        if (item.id.startsWith("more:")) return
        if (!FavouriteHold.goOn(this, prefs, item)) return
        val before = prefs.favorites(item.type)
        val added = prefs.toggleFavorite(item)
        // My list follows at once, in place (no page rebuild).
        fun follow() {
            refreshStars()
            (myList?.adapter as? ItemAdapter)?.let { a -> val mine = prefs.favorites(type).take(ROW_CARDS); if (mine.isNotEmpty()) a.submit(mine) }
        }
        val place = MessagePill.place(currentFocus)
        val gone = !added && place.row != null && place.row === myList && prefs.favorites(type).isNotEmpty()
        FavouriteHold.tell(this, prefs, item.type, added, before, gone) { follow(); window.decorView.postDelayed({ MessagePill.returnTo(place) }, GlintMotion.PILL_OUT) }
        follow()
    }

    // ---- Surprise me ----

    private var surpriseJob: kotlinx.coroutines.Job? = null

    /**
     * One title of this page (its genre, category or language; its filter when one is set) with an
     * IMDb score of 7 or more that is neither watched nor started. The hero runs through a few of
     * them for a second, stops on one, and its page opens. Back returns to the button: OK again
     * is another one.
     */
    private fun surprise() {
        if (surpriseJob?.isActive == true) return
        surpriseJob = lifecycleScope.launch {
            val picks = withContext(Dispatchers.Default) {
                val facts = TitleFilter.facts(this@CatalogActivity)
                val from = allTitles.ifEmpty { if (scope.none || scope.mine) everything else emptyList() }
                val seen = HashSet<String>()
                from.filter { item ->
                    val f = facts["${item.type.name}:${item.id}"]
                    !item.id.startsWith("more:") && f != null && !f.imdb.isNaN() && f.imdb >= 7f &&
                        !WorkKeys.watched(marksWatched, "movie_${item.id}") && item.id !in marksStarted && seen.add(f.ref)
                }.shuffled().take(40)
            }.let { all ->
                // The first six run through the hero; the rest wait for "Another one" on the title's page.
                TitleActivity.surprisePool = ArrayDeque(all.drop(6))
                all.take(6)
            }
            if (picks.isEmpty()) {
                showToast(this@CatalogActivity, if (allTitles.isEmpty() && !scope.none) "One moment: the list is still being put in order" else "Nothing here with IMDb 7 or more that you have not seen", Toast.LENGTH_SHORT)
                return@launch
            }
            for (item in picks.dropLast(1)) {
                hero.show(HomeHero.Content(item, "Surprise me", if (item.type == ContentType.SERIES) "Episodes" else "Play", details = false, favourite = false), now = true)
                kotlinx.coroutines.delay(180)
            }
            val pick = picks.last()
            hero.show(HomeHero.Content(pick, "Surprise me", if (pick.type == ContentType.SERIES) "Episodes" else "Play", details = false, favourite = false), now = true)
            kotlinx.coroutines.delay(650)
            if (!isFinishing && hasWindowFocus()) {
                // The page says why this title was picked, and offers another (tp-surprise).
                val section = if (type == ContentType.SERIES) "Series" else "Movies"
                TitleActivity.surpriseTrail = "$section  \u203a  Surprise me  \u00b7  IMDb 7 or more, not watched yet"
                startActivity(TitleActivity.intent(this@CatalogActivity, pick, TitleActivity.surpriseTrail, surprise = true))
            }
        }
    }

    // ---- Quiet poster marks (approved extra; plan m7) ----

    private var marksWatched: Set<String> = emptySet()
    private var marksStarted: Map<String, Float> = emptyMap()
    /**
     * The titles the playlist had at the last visit (the same list as Home's "New since your last
     * visit"): a title not in it is new. (It went by the provider's date, "added in the last two
     * weeks"; the provider dates a whole batch at once, and most posters carried the dot: owner,
     * 2026-11-17.) Null until read, or when there is no earlier visit: then no dots.
     */
    private var marksKnown: Set<String>? = null

    /** What the marks are read from: what is watched, what is in progress, and what counts as new (added in the last two weeks). */
    private fun readMarks() {
        marksWatched = prefs.watchedKeys()
        marksStarted = prefs.continueWatching(type).associate { e -> (e.seriesId ?: e.id) to e.progressFraction().let { f -> if (f < 0f) 0.04f else f.coerceAtLeast(0.04f) } }
        if (marksKnown == null) prefs.activeId?.let { pl ->
            lifecycleScope.launch {
                val known = withContext(Dispatchers.IO) { runCatching { HomeSnapshot.lastIds(this@CatalogActivity, pl, "base")?.second?.get(type.name) }.getOrNull() }
                if (known != null && known.isNotEmpty()) {
                    marksKnown = known
                    for (list in built) (list.adapter as? ItemAdapter)?.let { a -> a.notifyItemRangeChanged(0, a.itemCount, "fav") }
                }
            }
        }
    }

    /**
     * A poster's mark, one at most: watched (a film): the poster steps back, with a small tick;
     * started: a thin line of how far; new: a small dot. Nothing on the Continue watching row
     * (its cards say it already) or on a "See all" card.
     */
    private fun mark(vh: ItemAdapter.VH, item: StreamItem, kind: Int, dot: Boolean = true) {
        val v = vh.itemView
        val plain = kind != CONTINUE && !item.id.startsWith("more:")
        val watched = plain && item.type == ContentType.MOVIE && WorkKeys.watched(marksWatched, "movie_${item.id}")
        val started = if (plain && !watched) marksStarted[item.id] else null
        val fresh = dot && plain && !watched && started == null && marksKnown?.let { item.id !in it } == true
        v.findViewById<View?>(R.id.mark_dim)?.visibility = if (watched) View.VISIBLE else View.GONE
        v.findViewById<View?>(R.id.mark_watched)?.visibility = if (watched) View.VISIBLE else View.GONE
        v.findViewById<View?>(R.id.mark_new)?.visibility = if (fresh) View.VISIBLE else View.GONE
        if (started != null && item.progress < 0f) vh.watchProgress?.apply { visibility = View.VISIBLE; progress = (started * 1000).toInt() }
    }

    private fun refreshStars() {
        // Back from a title or the player: what is watched or in progress may have changed.
        val before = marksWatched to marksStarted
        readMarks()
        if (before != (marksWatched to marksStarted)) for (list in built) (list.adapter as? ItemAdapter)?.let { a -> a.notifyItemRangeChanged(0, a.itemCount) }
        val favs = prefs.favoriteIds(type)
        for (list in built) ((list.adapter ?: parked[list]) as? ItemAdapter)?.let { a ->
            if (a.favorites != favs) { a.favorites = favs; a.notifyItemRangeChanged(0, a.itemCount, "fav") }
        }
    }

    /** The list could not be had: plain words and Try again (never the raw error, it held the provider's address). */
    private fun showProblem(e: Throwable) {
        Diag.log("error", "${type.name.lowercase()} list: ${e.javaClass.simpleName} ${e.message ?: ""}")
        // The highlight goes to Try again only when the page was still waiting with it (never taken from the top bar).
        val waits = currentFocus == null || currentFocus === lander || currentFocus === nameButton
        val box = GlintState.problem(this, e) { load() }
        showState(box)
        if (waits) GlintState.firstPill(box)?.let { again -> again.post { again.requestFocus() } }
    }

    /** Nothing on this page: My list says how to fill it, the others that nothing is here yet. */
    private fun showNothing() = showState(
        if (scope.mine) GlintState.box(this, R.drawable.ic_g_heart, "Your list is empty", "Hold OK on any film or series to keep it here.",
            listOf(Glint.pill(this, "Surprise me", R.drawable.ic_g_shuffle).apply { setOnClickListener { surprise() } }))
        else GlintState.box(this, if (type == ContentType.SERIES) R.drawable.ic_g_series else R.drawable.ic_g_movies, "Nothing here yet", "Your provider has no titles on this page."))

    private fun showState(box: LinearLayout) {
        if (::hero.isInitialized) hero.loading(false)
        // Nothing to land on: the highlight shows on the page's button.
        if (currentFocus === lander) nameButton?.requestFocus()
        // In the middle of the screen's width: the column starts at the page's left margin.
        column.addView(box, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(24) })
    }

    /** Back deep in the rows: to the first row (the usual TV way); from there Back leaves. */
    private var heldMoveAt = 0L

    /**
     * True when a held Up or Down repeat is let go by (the steady pace, [GlintMotion.HELD_ROW_STEP_MS]): only in the
     * rows, no panel or menu open. A first press always moves.
     */
    private fun heldRowStep(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN || (event.keyCode != KeyEvent.KEYCODE_DPAD_UP && event.keyCode != KeyEvent.KEYCODE_DPAD_DOWN)) return false
        val now = android.os.SystemClock.uptimeMillis()
        if (event.repeatCount == 0) { heldMoveAt = now; return false }
        if (panel != null || QuickMenu.of(this)?.isOpen == true) return false
        if (currentFocus?.let { v -> generateSequence(v) { it.parent as? View }.any { it === column } } != true) return false
        if (now - heldMoveAt < GlintMotion.HELD_ROW_STEP_MS) return true
        heldMoveAt = now
        return false
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        MediaKeys.asOk(event)?.let { return dispatchKeyEvent(it) }
        lastKeyAt = android.os.SystemClock.uptimeMillis()
        // (The OK that opened this page is let go here: its release is not a use of this page. It
        // kept the highlight on the page's button instead of the first row. Owner, 2026-11-16.)
        if (event.action == KeyEvent.ACTION_DOWN) {
            lastDownAt = lastKeyAt
            // Spare cards are made only once the remote rests: made in the gaps between frames
            // while the page moved and the hero faded, each one cost a frame (measured 2026-11-17).
            ItemAdapter.quietUntil = lastKeyAt + REST_MS
        }
        if (::idle.isInitialized && idle.onKey(event)) return true
        if (heldRowStep(event)) return true
        // A key while the highlight is still held out of sight (the rows are late): it comes into
        // view, on the first row when there is one, else on the page's button.
        if (currentFocus === lander && lander != null && QuickMenu.of(this)?.isOpen != true && event.keyCode != KeyEvent.KEYCODE_BACK && event.keyCode != KeyEvent.KEYCODE_INFO && event.keyCode != KeyEvent.KEYCODE_MENU) {
            if (event.action == KeyEvent.ACTION_DOWN) (built.firstOrNull()?.takeIf { it.childCount > 0 }?.getChildAt(0) ?: nameButton)?.requestFocus()
            return true
        }
        if (panel == null && QuickMenu.of(this)?.isOpen != true && letterKey(event)) return true
        if (panel == null && QuickMenu.of(this)?.isOpen != true && rowKey(event)) return true
        // Up from the first row of the "All of ..." section: onto its own line (Sort), not past it to the row above.
        if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP && panel == null && QuickMenu.of(this)?.isOpen != true) {
            val row = currentFocus?.let { v -> generateSequence(v) { it.parent as? View }.firstOrNull { it is RecyclerView && it.parent === column } }
            val pill = sortPill
            if (row != null && pill != null && row === built.firstOrNull { it in allLists }) {
                if (event.action == KeyEvent.ACTION_DOWN) pill.requestFocus()
                return true
            }
        }
        if (panel != null && QuickMenu.of(this)?.isOpen != true && panelKey(event)) return true
        if (panel == null && QuickMenu.of(this)?.isOpen != true && leftOnFirstCard(event)) { openCategories(); return true }
        if (event.keyCode == KeyEvent.KEYCODE_BACK && QuickMenu.of(this)?.isOpen != true) {
            val f = currentFocus
            val row = f?.let { v -> generateSequence(v) { it.parent as? View }.firstOrNull { it is RecyclerView && it.parent === column } }
            val first = built.firstOrNull()
            // Deep in "All of ...": first to the start of that section (the place in the page is
            // kept); from there, or from any other row, to the page's first row; from there Back leaves.
            val firstAll = built.firstOrNull { it in allLists }
            if (row != null && firstAll != null && row in allLists && row !== firstAll) {
                if (event.action == KeyEvent.ACTION_UP) { place = built.indexOf(firstAll) to 0; restorePlace() }
                return true
            }
            // Came from Home's See all (owner, 29 Nov): from the section's start, or its own line, Back goes straight back
            // to Home (to the See all card), not up through the page.
            val onAllLine = row == null && f != null && allHeader?.let { h -> generateSequence(f) { it.parent as? View }.any { it === h } } == true
            if (cameFromSeeAll && (row === firstAll || onAllLine)) return super.dispatchKeyEvent(event)
            // On the section's own line (Sort, Filter, a chip): to the page's first row, not out of the page.
            if (row == null && first != null && f != null && allHeader?.let { h -> generateSequence(f) { it.parent as? View }.any { it === h } } == true) {
                if (event.action == KeyEvent.ACTION_UP) { place = 0 to 0; restorePlace() }
                return true
            }
            if (row != null && first != null && row !== first) {
                // (The first row may have let its cards go: it takes them back, then the highlight goes there.)
                if (event.action == KeyEvent.ACTION_UP) { place = 0 to 0; restorePlace() }
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }
}
