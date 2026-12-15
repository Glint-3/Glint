package com.osama.xtreamtv

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Live TV (Glint 3.0, design approved by the owner on 26 Nov 2026; pictures `lt-*.png`).
 *
 * Three columns under the top bar: the categories ("On now" first, then Favourites, Recently
 * watched, All channels and the provider's own), the channels of the chosen one (one line per
 * channel whatever number of copies the provider lists: [Channels.group]) with what is on now and
 * next, and the preview of the highlighted channel: muted video after a short rest (the logo on a
 * weak TV), what is on with its time, Watch / Favourite / TV guide and the next three programmes.
 *
 * The guide comes from [GuideStore] (one guide for every playlist), asked from the server only when
 * the store says it is stale. Full screen (step 3) and the TV guide page (step 4) come next; until
 * then OK opens today's player and TV guide today's guide.
 */
class LiveActivity : AppCompatActivity() {

    // The interface and text sizes from Settings, as on every page (owner, 26 Nov: without it the page was bigger than the other tabs).
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(Look.wrap(newBase))

    companion object {
        /** The provider's categories, kept for the next visit. */
        private var keptCats: Pair<String, List<Category>>? = null
        fun intent(context: Context): Intent = Intent(context, LiveActivity::class.java)

        /** The list changes after the highlight rests on a category this long (the same rule as Home). */
        private const val CATEGORY_REST_MS = 250L
        /** The preview starts after the highlight rests on a channel this long (owner, 26 Nov). */
        private const val PREVIEW_REST_MS = 500L
        /** Calm tile colours for channels with no logo, picked from the name so a channel keeps its own. */
        /** One calm tone for every channel with no logo (owner, 26 Nov: the many colours looked patchy). */
        private val TILE_TONES = intArrayOf(0xFF1E2332.toInt())
        private val LANGUAGES = mapOf("AR" to "Arabic", "EN" to "English", "UK" to "English", "US" to "English", "FR" to "French", "TR" to "Turkish",
            "DE" to "German", "ES" to "Spanish", "IT" to "Italian", "PT" to "Portuguese", "RU" to "Russian", "IN" to "India", "PL" to "Polish", "NL" to "Dutch", "KU" to "Kurdish", "FA" to "Persian")
        /** Short words in a name in capitals that are words, not letters ("AL FATH" -> "Al Fath"). */
        private val ARTICLES = setOf("AL", "EL", "THE", "OF", "AND", "DE", "LA", "LE")
        private const val ON_NOW = "on_now"
        private const val FAVOURITES = "favourites"
        private const val RECENT = "recent"
        private const val ALL = "all"
    }

    /** One line of the categories column. [header]: the quiet "Your categories" line (not a stop). */
    private class Cat(val key: String, val name: String, val channels: List<Channels.Channel>, val header: Boolean = false)

    private lateinit var api: XtreamApi
    private lateinit var prefs: Prefs
    private lateinit var topBar: GlintTopBar
    private lateinit var guide: GuideStore
    private lateinit var catList: RecyclerView
    private lateinit var chList: RecyclerView
    private lateinit var listTitle: TextView
    private val light by lazy { Look.isLightDevice(this) }

    /** Every copy by its stream id (a channel's copies are [Channels.Source]s; the player wants [StreamItem]s). */
    private var items: Map<String, StreamItem> = emptyMap()
    private var cats: List<Cat> = emptyList()
    private var shown: Cat? = null
    private var channels: List<Channels.Channel> = emptyList()
    private var previewed: Channels.Channel? = null
    private var favourites: Set<String> = emptySet()
    private var catNames: Map<String, String> = emptyMap()
    private var recentList: List<Channels.Channel> = emptyList()

    /** What is on now and next per guide id, read once from the store (the store itself is on disk). */
    private val nowNext = HashMap<String, Pair<Guide.Programme?, Guide.Programme?>>()
    private val asking = HashSet<String>()
    /** The guide ids of the channel lines on screen: a line scrolled past is not asked for (review 27 Nov). */
    private val onScreen = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())
    private val askers = Semaphore(4)

    private var player: ExoPlayer? = null
    private var playerView: PlayerView? = null
    private var playingId: String? = null
    private var tsIsHls = false

    private val time get() = Clock.fmt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (BuildConfig.GLINT_TEST) MainSampler.register(this)
        api = Session.api(this) ?: run { finish(); return }
        prefs = Prefs(this)
        guide = GuideStore.get(this)
        Appearance.apply(this)
        setContentView(R.layout.activity_live)
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
        topBar = GlintTopBar(this, ContentType.LIVE)
        PageFade.arrive(this, topBar.ownTab)
        catList = findViewById(R.id.live_categories)
        chList = findViewById(R.id.live_channels)
        listTitle = findViewById(R.id.live_list_title)
        catList.layoutManager = LinearLayoutManager(this)
        chList.layoutManager = LinearLayoutManager(this)
        catList.adapter = CatAdapter()
        chList.adapter = ChannelAdapter()
        catList.itemAnimator = null
        chList.itemAnimator = null
        // pp9 (TV, 9 Dec): a new group replaces every channel on screen (about 12); the list kept only 5 spare rows,
        // so the others were made again at each group (140-180 ms, a stutter). It keeps enough for a full column.
        chList.recycledViewPool.setMaxRecycledViews(0, 30)
        // The preview's picture keeps the shape of a TV picture, whatever the column's width.
        val video = findViewById<FrameLayout>(R.id.live_video)
        video.addOnLayoutChangeListener { v, l, _, r, _, ol, _, or_, _ ->
            if (r - l != or_ - ol) { val h = (r - l) * 9 / 16; if (v.layoutParams.height != h) { v.layoutParams.height = h; v.requestLayout() } }
        }
        if (!light) {
            playerView = PlayerView(this).apply {
                useController = false
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                // Dark between channels: the last picture of the channel left never stays on (owner, 26 Nov: "the preview stuck for a sec").
                setShutterBackgroundColor(0xFF0E1016.toInt())
                setKeepContentOnPlayerReset(false)
            }
            video.addView(playerView, 0, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        load()
    }

    /** New programmes from the guide addresses (GuideSources): the rows show them; the highlight stays where it is. */
    private val guideArrived: () -> Unit = {
        nowNext.clear()
        chList.post { if (!chList.isComputingLayout) chList.adapter?.let { it.notifyItemRangeChanged(0, it.itemCount) } }
    }

    /** "Choose guide": the panel open over the preview, if any (Back closes it first). */
    private var chooser: GuideChooser? = null

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        MediaKeys.asOk(event)?.let { return dispatchKeyEvent(it) }
        if (chooser?.onKey(event) == true) return true
        return super.dispatchKeyEvent(event)
    }

    override fun onResume() {
        super.onResume()
        topBar.start()
        GuideSources.watchers.add(guideArrived)
        GuideSources.maybe(this, "live")
        favourites = prefs.favoriteIds(ContentType.LIVE)
        chList.adapter?.notifyDataSetChanged()
        // Back from the player: the highlight on the channel watched last (zapping may have moved it).
        val back = Session.lastLiveId?.let { id -> channels.indexOfFirst { ch -> ch.copies.any { it.id == id } } }?.takeIf { it >= 0 }
        Session.lastLiveId = null
        if (back != null) { chFocusAt = back; previewed = null; showPreview(channels[back], video = false); focusChannel(back) }
        else previewed?.let { showPreview(it, video = false) }
        // The video a moment later: inside onResume the page does not count as "in front" yet, and playVideo
        // refuses then (review 10 Dec: back from the guide or Settings the preview stayed a still picture).
        chList.post { previewed?.let { if (prefs.channelPreview) playVideo(it) } }
    }

    override fun onPause() {
        GuideSources.watchers.remove(guideArrived)
        topBar.stop()
        stopVideo(release = true)
        super.onPause()
    }

    // ---- Data ----

    private fun load() {
        // The page is drawn at once (owner, 26 Nov): its fixed categories and loading shapes show while the channels come.
        listTitle.text = "Live TV"
        showLoading(true)
        cats = listOf(Cat(ON_NOW, "On now", emptyList()), Cat(FAVOURITES, "Favourites", emptyList()), Cat(RECENT, "Recently watched", emptyList()), Cat(ALL, "All channels", emptyList()))
        catList.adapter?.notifyDataSetChanged()
        val playlist = prefs.activeId.orEmpty()
        lifecycleScope.launch {
            val catsJob = async(Dispatchers.IO) {
                keptCats?.takeIf { it.first == playlist }?.second ?: runCatching { api.categories(ContentType.LIVE) }.getOrDefault(emptyList()).also { keptCats = playlist to it }
            }
            val asked = android.os.SystemClock.uptimeMillis()
            val read = withContext(Dispatchers.IO) { runCatching { Session.all(api, ContentType.LIVE) } }
            val all = read.getOrDefault(emptyList())
            val providerCats = catsJob.await()
            if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintSpeed", "live: channel list read in ${android.os.SystemClock.uptimeMillis() - asked} ms")
            if (all.isEmpty()) {
                showLoading(false)
                val failed = read.exceptionOrNull()
                if (failed != null) {
                    // A list that could not be had is not an empty playlist: said as such, and in the report.
                    Diag.log("error", "live: the channel list could not be loaded: ${failed.javaClass.simpleName} ${failed.message.orEmpty().take(160)}")
                    FamilyReports.count("lists_failed")
                    listTitle.text = Problem.state(this@LiveActivity, failed).first
                } else listTitle.text = "No channels in this playlist"
                return@launch
            }
            favourites = prefs.favoriteIds(ContentType.LIVE)
            val recent = prefs.recentChannels()
            val built = build(providerCats, all, recent)
            items = all.associateBy { it.id }
            showLoading(false)
            Diag.log("lists", "live page: ${all.size} channels in ${built.count { !it.header }} categories")
            cats = built
            catList.adapter?.notifyDataSetChanged()
            choose(cats.first { !it.header }, focusList = true)
        }
    }

    /** The categories and their channels (off the screen's thread). */
    private suspend fun build(providerCats: List<Category>, all: List<StreamItem>, recent: List<StreamItem>): List<Cat> = withContext(Dispatchers.Default) {
        val began = android.os.SystemClock.uptimeMillis()
        val byId = all.associateBy { it.id }
        // Grouped behind the screen at start and kept (LiveChannels): ready at once on most visits.
        val grouped = LiveChannels.grouped(prefs.activeId.orEmpty(), all)
        val groupedAt = android.os.SystemClock.uptimeMillis()
        // Test builds: every channel's provider names beside the name and key made from them, and whether it has a
        // programme now (owner, 4 Dec: "Ps|", "L:" and more left in names; read to improve the name rules). A file on
        // the TV only, for adb; never sent anywhere.
        if (BuildConfig.GLINT_TEST) runCatching {
            val now = runCatching { guide.onNow() }.getOrDefault(emptySet())
            java.io.File(getExternalFilesDir(null), "live_names.tsv").bufferedWriter().use { w ->
                w.write("shown\tkey\tregion\tguide\tprovider names\n")
                for (ch in grouped) {
                    val raw = ch.copies.joinToString(" || ") { c -> byId[c.id]?.name ?: "?" }
                    w.write("${ch.name}\t${ch.key}\t${ch.region ?: ""}\t${if (ch.guideId in now) "yes" else ""}\t$raw\n")
                }
            }
            android.util.Log.i("GlintData", "live names written: ${grouped.size}")
        }
        // By the channel's own key ("c:" + key, as WorkKeys.channelOf writes it): no name is read again
        // here (reading 9,000 names one after another took 9 s on the TV after a restart).
        val fav = grouped.filter(::isFavourite)
        val byKey = grouped.groupBy { "c:" + it.key }
        val rec = recent.mapNotNull { r -> (WorkKeys.channelOf(r.name) ?: r.id).let { byKey[it]?.firstOrNull() } }.distinct()
        // On now: your favourites and the channels watched lately first, then the ones whose guide
        // says what is on now, then the rest (owner, 26 Nov, question 1).
        val first = (fav + rec).distinct()
        val firstSet = first.toHashSet()
        val onNow = runCatching { guide.onNow() }.getOrDefault(emptySet())
        val (live, rest) = grouped.filter { it !in firstSet }.partition { it.guideId in onNow }
        val out = ArrayList<Cat>()
        out += Cat(ON_NOW, "On now", first + live + rest)
        out += Cat(FAVOURITES, "Favourites", fav)
        out += Cat(RECENT, "Recently watched", rec)
        out += Cat(ALL, "All channels", grouped)
        val inCat = HashMap<String, MutableList<Channels.Channel>>()
        for (ch in grouped) {
            val ids = ch.copies.flatMap { byId[it.id]?.categoryIds.orEmpty() }.toSet()
            for (id in ids) inCat.getOrPut(id) { ArrayList() }.add(ch)
        }
        // The provider's names written as names (fd10: signs, codes and capitals off).
        // The provider's codes in front go, the country stays as a word when the name needs it (owner, 4 Dec: "AF Africa TV").
        catNames = providerCats.associate { c -> c.id to LiveCategories.shownName(c.name) { CategoryMap.read(it, ContentType.LIVE).name } }
        if (BuildConfig.GLINT_TEST) runCatching {
            java.io.File(getExternalFilesDir(null), "live_cats.tsv").bufferedWriter().use { w -> for (c in providerCats) w.write("${c.name}\t${catNames[c.id]}\n") }
        }
        recentList = rec
        val provider = providerCats.mapNotNull { c -> inCat[c.id]?.takeIf { it.isNotEmpty() }?.let { Triple(c.id, catNames[c.id] ?: c.name, it.toList()) } }
        // Groups the provider splits by quality or server ("beIN SPORT FHD / HD / SD", "beIN Sports Vega") shown as one (owner, 27 Nov).
        // Then A to Z (owner, 4 Dec); On now, Favourites, Recently watched and All channels stay on top.
        val mine = pinnedFirst(LiveCategories.sorted(LiveCategories.merge(provider)).map { (id, name, chs) -> Cat("cat:$id", name, chs) })
        if (mine.isNotEmpty()) { out += Cat("header", "YOUR CATEGORIES", emptyList(), header = true); out += mine }
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintSpeed", "live: ${all.size} copies in ${grouped.size} channels (${all.count { !it.image.isNullOrBlank() }} with a logo), grouped in ${groupedAt - began} ms, lists made in ${android.os.SystemClock.uptimeMillis() - groupedAt} ms")
        out
    }

    private var loadingRows: View? = null

    /**
     * Loading shapes in the channel column and the preview while the channels come (as on Movies and
     * Series: nothing jumps when they arrive; owner, 26 Nov: "no skeleton there").
     */
    private fun showLoading(on: Boolean) {
        val video = findViewById<View>(R.id.live_video)
        if (on) {
            if (loadingRows != null) return
            val d = resources.displayMetrics.density
            val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            repeat(9) { i ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding((6 * d).toInt(), (7 * d).toInt(), (6 * d).toInt(), (7 * d).toInt())
                }
                row.addView(View(this).also { Glint.skeleton(it) }, LinearLayout.LayoutParams((60 * d).toInt(), (34 * d).toInt()))
                row.addView(View(this).also { Glint.skeleton(it) }, LinearLayout.LayoutParams(((150 + (i * 37) % 90) * d).toInt(), (12 * d).toInt()).apply { leftMargin = (14 * d).toInt() })
                box.addView(row)
            }
            (chList.parent as ViewGroup).addView(box, 1, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            chList.visibility = View.GONE
            loadingRows = box
            Glint.skeleton(video)
            findViewById<View>(R.id.live_video_badge).visibility = View.INVISIBLE
        } else {
            loadingRows?.let { (it.parent as? ViewGroup)?.removeView(it) }
            loadingRows = null
            chList.visibility = View.VISIBLE
            Glint.clearSkeleton(video)
            video.setBackgroundResource(R.drawable.bg_g_live_video)
            // "LIVE" waits for the preview's first picture (onRenderedFirstFrame): TV 4 Dec, it showed over a
            // channel's letters with no video.
            liveBadge(player?.let { playingId != null && it.videoSize.width > 0 } == true)
        }
    }

    /** Now and next for a channel: from memory, else read from the store, and asked from the server when stale. */
    private fun guideOf(ch: Channels.Channel): Pair<Guide.Programme?, Guide.Programme?>? {
        nowNext[ch.guideId]?.let { known ->
            // Kept until its programme ends (review 27 Nov: "on now" never ran out).
            val now = known.first
            if (now == null || now.end > Guide.now()) return known
            nowNext.remove(ch.guideId)
        }
        onScreen += ch.guideId
        if (!asking.add(ch.guideId)) return null
        lifecycleScope.launch {
            val answer = withContext(Dispatchers.IO) {
                runCatching {
                    if (!GuideSources.owns(this@LiveActivity, ch.guideId) && guide.needsFetch(ch.guideId, 1)) askers.withPermit {
                        // Scrolled past while waiting: not asked (review 27 Nov: holding Down queued a thousand asks).
                        if (ch.guideId !in onScreen) return@withPermit
                        val got = runCatching { api.shortEpg(ch.best.id) }.onFailure { e -> if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintData", "live guide: short answer failed (${e.javaClass.simpleName})") }.getOrDefault(emptyList())
                        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintData", "live guide: ${got.size} programmes (${got.count { it.start != null && it.end != null }} with times), epg id ${if (ch.guideId.startsWith("name:")) "none" else "yes"}")
                        guide.put(ch.guideId, got.mapNotNull { e -> if (e.start != null && e.end != null) Guide.Programme(e.start, e.end, e.title, e.description) else null })
                    }
                    guide.nowNext(ch.guideId)
                }.getOrNull()
            }
            asking.remove(ch.guideId)
            nowNext[ch.guideId] = answer ?: (null to null)
            // After the list's own drawing (27 Nov: with guides kept, the answer can come while the row is being made,
            // and a change asked then stops the app).
            chList.post {
                val at = channels.indexOf(ch)
                if (at >= 0 && !chList.isComputingLayout) chList.adapter?.notifyItemChanged(at)
                if (previewed === ch) showPreview(ch, video = false)
            }
        }
        return null
    }

    private fun itemOf(ch: Channels.Channel): StreamItem? = items[ch.best.id]

    /**
     * A channel's name as shown: a name written all in capitals is written as a name ("AL FATH" ->
     * "Al Fath", "MAKKAH" -> "Makkah"), short letters kept ("MBC", "TV", "BBC"), as the categories are.
     */
    private fun shownName(ch: Channels.Channel): String {
        val n = ch.name
        val letters = n.filter { it.isLetter() && it.code < 0x0600 }
        if (letters.length < 4 || letters.any { !it.isUpperCase() }) return n
        return n.split(' ').joinToString(" ") { w ->
            val l = w.filter { it.isLetter() }
            when {
                l.length >= 4 || w.uppercase() in ARTICLES -> w.lowercase(java.util.Locale.ROOT).replaceFirstChar { it.titlecase(java.util.Locale.ROOT) }
                else -> w
            }
        }
    }

    private fun isFavourite(ch: Channels.Channel) = ("c:" + ch.key) in favourites || ch.copies.any { it.id in favourites }

    // ---- Categories ----

    private val chooseLater = Runnable { pendingCat?.let { choose(it, focusList = false) } }
    private var pendingCat: Cat? = null

    private fun choose(cat: Cat, focusList: Boolean) {
        if (cat.header) return
        val old = shown
        val changed = shown !== cat
        // Each category keeps its own place (owner, 26 Nov: the 13th line of one category landed on
        // the 13th of the next): a new category starts at its first channel, one left a moment ago
        // comes back where it was.
        if (changed) { old?.let { placeIn[it.key] = chFocusAt }; chFocusAt = (placeIn[cat.key] ?: 0).coerceIn(0, (cat.channels.size - 1).coerceAtLeast(0)) }
        shown = cat
        channels = cat.channels
        listTitle.text = android.text.SpannableStringBuilder(cat.name).apply {
            val at = length
            append("   " + TextRules.counted(cat.channels.size, "channel"))
            setSpan(android.text.style.ForegroundColorSpan(themeColor(R.attr.appTextSecondary)), at, length, 0)
            setSpan(android.text.style.RelativeSizeSpan(0.62f), at, length, 0)
        }
        if (changed) { chList.adapter?.notifyDataSetChanged(); chList.scrollToPosition(chFocusAt) }
        // Only the lines that change are drawn again: redrawing the whole column took the highlight
        // off it, and it fell on the top bar (seen on the TV, 26 Nov).
        if (changed) { cats.indexOf(old).takeIf { it >= 0 }?.let { catList.adapter?.notifyItemChanged(it) }; catList.adapter?.notifyItemChanged(cats.indexOf(cat)) }
        if (channels.isEmpty()) { showEmpty(cat); return }
        hideEmpty()
        if (focusList) chList.post { focusChannel(chFocusAt) }
        if (previewed == null || changed) showPreview(channels[chFocusAt], video = false)
    }

    private fun showEmpty(cat: Cat) {
        previewed = null
        stopVideo(release = false)
        findViewById<TextView>(R.id.live_p_name).text = ""
        findViewById<TextView>(R.id.live_p_copies).text = ""
        findViewById<TextView>(R.id.live_p_title).text = ""
        findViewById<TextView>(R.id.live_p_story).text = ""
        for (id in intArrayOf(R.id.live_p_time, R.id.live_p_left)) findViewById<TextView>(id).text = ""
        findViewById<View>(R.id.live_p_bar).visibility = View.INVISIBLE
        findViewById<ViewGroup>(R.id.live_p_buttons).removeAllViews()
        findViewById<View>(R.id.live_p_coming_title).visibility = View.GONE
        findViewById<ViewGroup>(R.id.live_p_coming).removeAllViews()
        // The message alone, in the middle of where the channels and the preview would be (mock-up 12):
        // no empty "LIVE" box above it, no blank column beside it (4 Dec).
        val box = when (cat.key) {
            FAVOURITES -> GlintState.box(this, R.drawable.ic_g_heart, "No favourite channels yet", "Hold OK on a channel to keep it here.")
            RECENT -> GlintState.box(this, R.drawable.ic_g_replay, "Nothing watched yet", "Channels you watch for a while show here.")
            else -> GlintState.box(this, R.drawable.ic_g_guide, "No channels here", null)
        }
        hideEmpty()
        val preview = findViewById<View>(R.id.live_preview)
        preview.visibility = View.INVISIBLE
        val root = findViewById<FrameLayout>(R.id.home_root)
        val over = FrameLayout(this).apply { tag = "live_empty" }
        over.addView(box, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.CENTER))
        root.addView(over, FrameLayout.LayoutParams(0, 0))
        fun place() {
            val o = IntArray(2).also { root.getLocationInWindow(it) }
            val l = IntArray(2).also { chList.getLocationInWindow(it) }
            val r = IntArray(2).also { preview.getLocationInWindow(it) }
            over.layoutParams = FrameLayout.LayoutParams(r[0] + preview.width - l[0], chList.height).apply { leftMargin = l[0] - o[0]; topMargin = l[1] - o[1] }
        }
        if (chList.height > 0) place() else chList.post { place() }
        findViewById<ImageView>(R.id.live_video_logo).setImageDrawable(null)
        findViewById<View>(R.id.live_video_letter).visibility = View.GONE
    }

    /** The empty-list message goes, the preview comes back. */
    private fun hideEmpty() {
        val root = findViewById<FrameLayout>(R.id.home_root)
        root.findViewWithTag<View>("live_empty")?.let { root.removeView(it) }
        findViewById<View>(R.id.live_preview).visibility = View.VISIBLE
    }

    // ---- Pinned categories (owner, 4 Dec: "hold OK on categories shall pin the category at the top like the
    // movies and series categories"): the pinned ones lead "Your categories", the first pinned first. ----

    private fun pinnedIds(): List<String> = prefs.pinnedCategories(ContentType.LIVE)

    /** [mine] with the pinned categories first (in pin order), the rest A to Z. */
    private fun pinnedFirst(mine: List<Cat>): List<Cat> {
        val pins = pinnedIds()
        val at = pins.withIndex().associate { "cat:" + it.value to it.index }
        val rest = mine.filter { it.key !in at }
        val order = LiveCategories.aToZ(rest.map { it.name })
        return mine.filter { it.key in at }.sortedBy { at[it.key] } + order.map { rest[it] }
    }

    private fun togglePin(cat: Cat) {
        val id = cat.key.removePrefix("cat:")
        val pins = pinnedIds()
        val now = if (id in pins) pins - id else pins + id
        prefs.setPinnedCategories(ContentType.LIVE, now)
        showToast(this, "\u200E" + (if (id in now) "Pinned: ${cat.name}" else "Unpinned: ${cat.name}"), android.widget.Toast.LENGTH_SHORT, name = cat.name)
        val head = cats.indexOfFirst { it.header }
        if (head < 0) return
        cats = cats.take(head + 1) + pinnedFirst(cats.drop(head + 1))
        catList.adapter?.notifyDataSetChanged()
        val i = cats.indexOf(cat)
        catList.scrollToPosition(i)
        catList.post { catList.findViewHolderForAdapterPosition(i)?.itemView?.requestFocus() }
    }

    private inner class CatAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        init { setHasStableIds(true) }
        override fun getItemId(position: Int) = cats[position].key.hashCode().toLong()
        override fun getItemCount() = cats.size
        override fun getItemViewType(position: Int) = if (cats[position].header) 1 else 0
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val d = resources.displayMetrics.density
            val row = LinearLayout(parent.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                minimumHeight = (32 * d).toInt()
                setPadding((12 * d).toInt(), (5 * d).toInt(), (12 * d).toInt(), (5 * d).toInt())
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = (2 * d).toInt() }
                if (viewType == 0) {
                    setBackgroundResource(R.drawable.bg_g_live_cat)
                    isFocusable = true
                    setTag(R.id.focus_fx, true)
                } else setPadding((12 * d).toInt(), (18 * d).toInt(), (12 * d).toInt(), (6 * d).toInt())
            }
            val name = TextView(parent.context, null, 0, if (viewType == 0) R.style.GText_Body else R.style.GText_Label).apply {
                // Category names are whole, on as many lines as they need (approved 3 Dec).
                ArabicLines.follow(this)
                isDuplicateParentStateEnabled = true
                setTextColor(androidx.core.content.ContextCompat.getColorStateList(context, if (viewType == 0) R.color.g_live_cat_text else R.color.g_live_text2))
                // The same size as the quick menu's and the other lists' lines (owner, 26 Nov: the page was bigger than the other tabs).
                textSize = if (viewType == 0) 14f else 11f
                if (viewType == 1) { letterSpacing = 0.12f; setTextColor(0xFF6E8CF0.toInt()) }
            }
            val count = TextView(parent.context, null, 0, R.style.GText_Label).apply {
                isDuplicateParentStateEnabled = true
                textSize = 13f
                setTextColor(androidx.core.content.ContextCompat.getColorStateList(context, R.color.g_live_text2))
            }
            row.addView(name, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(count, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            return object : RecyclerView.ViewHolder(row) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val cat = cats[position]
            val row = holder.itemView as LinearLayout
            val name = row.getChildAt(0) as TextView
            val count = row.getChildAt(1) as TextView
            name.text = cat.name
            count.text = if (cat.header || cat.key == ON_NOW) "" else "%,d".format(cat.channels.size)
            row.isActivated = cat === shown
            if (cat.header) return
            // The only mark in the list: a pin beside what was pinned (as on Movies and Series).
            val pinned = cat.key.startsWith("cat:") && cat.key.removePrefix("cat:") in pinnedIds()
            val d = resources.displayMetrics.density
            name.setCompoundDrawables(null, null, if (!pinned) null else androidx.core.content.ContextCompat.getDrawable(this@LiveActivity, R.drawable.ic_g_pin)?.mutate()
                ?.apply { setBounds(0, 0, (12 * d).toInt(), (12 * d).toInt()) }, null)
            name.compoundDrawablePadding = (6 * d).toInt()
            // The text's own colours: dark on the white highlight, light elsewhere.
            androidx.core.widget.TextViewCompat.setCompoundDrawableTintList(name, name.textColors)
            row.setOnLongClickListener { if (cat.key.startsWith("cat:")) { togglePin(cat); true } else false }
            row.setOnFocusChangeListener { _, has ->
                if (!has) return@setOnFocusChangeListener
                pendingCat = cat
                row.removeCallbacks(chooseLater)
                row.postDelayed(chooseLater, CATEGORY_REST_MS)
            }
            row.setOnClickListener { choose(cat, focusList = true) }
            row.setOnKeyListener { _, code, e ->
                if (e.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (code) {
                    KeyEvent.KEYCODE_DPAD_RIGHT -> { if (shown !== cat) choose(cat, focusList = true) else focusChannel(chFocusAt); true }
                    // The last category: Down stays (owner, 4 Dec: it went over to the channels).
                    KeyEvent.KEYCODE_DPAD_DOWN -> holder.bindingAdapterPosition == cats.size - 1
                    else -> false
                }
            }
        }
    }

    // ---- Channels ----

    private var chFocusAt = 0
    /** Where the highlight was in each category this visit. */
    private val placeIn = HashMap<String, Int>()

    private fun focusChannel(at: Int) {
        if (channels.isEmpty()) return
        val i = at.coerceIn(0, channels.size - 1)
        val vh = chList.findViewHolderForAdapterPosition(i)
        if (vh != null) vh.itemView.requestFocus() else { chList.scrollToPosition(i); chList.post { chList.findViewHolderForAdapterPosition(i)?.itemView?.requestFocus() } }
    }

    private val previewLater = Runnable { previewed?.let { showPreview(it, video = true) } }

    private inner class ChannelAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        init { setHasStableIds(true) }
        override fun getItemId(position: Int) = channels[position].best.id.hashCode().toLong()
        override fun getItemCount() = channels.size
        override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
            channels.getOrNull(holder.bindingAdapterPosition)?.let { onScreen.remove(it.guideId) }
        }
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_g_live_channel, parent, false)
            v.setTag(R.id.focus_fx, true)
            return object : RecyclerView.ViewHolder(v) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val ch = channels[position]
            val v = holder.itemView
            val item = itemOf(ch)
            setNumber(v.findViewById(R.id.live_num), item?.num)
            v.findViewById<TextView>(R.id.live_name).text = shownName(ch)
            bindTile(v.findViewById(R.id.live_logo), v.findViewById(R.id.live_letter), ch, item)
            val g = guideOf(ch)
            val now = g?.first
            // No guide (or not read yet): the line is the channel alone, no empty lines under it.
            (v.findViewById<View>(R.id.live_now).parent as View).visibility = if (now != null) View.VISIBLE else View.GONE
            v.findViewById<TextView>(R.id.live_now).text = now?.title?.let { ProgrammeTitle.name(it) }.orEmpty()
            setBar(v.findViewById(R.id.live_bar), v.findViewById(R.id.live_bar_fill), now)
            v.isActivated = ch === previewed
            v.setOnFocusChangeListener { _, has ->
                if (!has) return@setOnFocusChangeListener
                chFocusAt = holder.bindingAdapterPosition
                showPreview(ch, video = false)
                v.removeCallbacks(previewLater)
                v.postDelayed(previewLater, PREVIEW_REST_MS)
            }
            // Under a finger there is no highlight to rest on a channel: the first tap chooses it (its details and
            // preview on the right, as the highlight does on a TV), a tap on the chosen one watches it.
            v.setOnClickListener {
                if (Device.isTouch(this@LiveActivity) && ch !== previewed) {
                    chFocusAt = holder.bindingAdapterPosition
                    showPreview(ch, video = false)
                    v.removeCallbacks(previewLater)
                    v.postDelayed(previewLater, PREVIEW_REST_MS)
                } else watch(ch)
            }
            v.setOnLongClickListener { toggleFavourite(ch); true }
            v.setOnKeyListener { _, code, e ->
                if (e.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (code) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> { if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintData", "live: Left on a channel"); focusCategory(); true }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> { findViewById<ViewGroup>(R.id.live_p_buttons).let { b -> (b.getChildAt(0) as? ViewGroup)?.getChildAt(0)?.requestFocus() }; true }
                    // The last channel: Down stays (as the last category).
                    KeyEvent.KEYCODE_DPAD_DOWN -> holder.bindingAdapterPosition == channels.size - 1
                    else -> false
                }
            }
        }
    }

    private fun focusCategory() {
        val at = cats.indexOf(shown).coerceAtLeast(0)
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintData", "live: to category $at, holder ${catList.findViewHolderForAdapterPosition(at) != null}")
        catList.findViewHolderForAdapterPosition(at)?.itemView?.requestFocus() ?: run { catList.scrollToPosition(at); catList.post { catList.findViewHolderForAdapterPosition(at)?.itemView?.requestFocus() } }
    }

    /** The channel number on its logo (none: no tag). */
    private fun setNumber(v: TextView, num: String?) = Channels.numberTag(v, num)

    private fun bindTile(logo: ImageView, letter: TextView, ch: Channels.Channel, item: StreamItem?) {
        val url = item?.image?.takeIf { it.isNotBlank() }
        if (url != null) {
            letter.visibility = View.GONE
            logo.visibility = View.VISIBLE
            logo.load(url) {
                crossfade(false)
                listener(onError = { _, _ -> showLetter(logo, letter, ch) })
            }
        } else showLetter(logo, letter, ch)
    }

    /** No logo: the channel's first letters on a calm tone of its own. */
    private fun showLetter(logo: ImageView, letter: TextView, ch: Channels.Channel) {
        logo.setImageDrawable(null)
        logo.visibility = View.GONE
        letter.visibility = View.VISIBLE
        letter.text = Channels.letters(ch.name)
        val tone = TILE_TONES[Math.floorMod(ch.key.hashCode(), TILE_TONES.size)]
        letter.background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 8 * resources.displayMetrics.density; setColor(tone) }
    }

    private fun setBar(bar: View, fill: View, now: Guide.Programme?) {
        if (now == null || now.end <= now.start) { bar.visibility = if (bar.id == R.id.live_p_bar) View.GONE else View.INVISIBLE; return }
        bar.visibility = View.VISIBLE
        val frac = ((Guide.now() - now.start).toFloat() / (now.end - now.start)).coerceIn(0f, 1f)
        bar.post { fill.layoutParams.width = (bar.width * frac).toInt(); fill.requestLayout() }
    }

    private fun toggleFavourite(ch: Channels.Channel) {
        val item = itemOf(ch) ?: return
        val before = prefs.favorites(ContentType.LIVE)
        val now = prefs.toggleFavorite(item)
        fun follow() {
            favourites = prefs.favoriteIds(ContentType.LIVE)
            val at = channels.indexOf(ch)
            // With a payload: the row itself stays, and the highlight on it.
            if (at >= 0) chList.adapter?.notifyItemChanged(at, "fav")
            // And its button: the heart turns at once (review 10 Dec: it changed only at the next channel).
            if (previewed === ch) { showPreview(ch, video = false); buttons(ch) }
        }
        follow()
        FavouriteHold.tell(this, prefs, ContentType.LIVE, now, before) { follow() }
    }

    /** OK: the channel full screen, with sound; Up and Down in the player go through this list. */
    private fun watch(ch: Channels.Channel) {
        chList.removeCallbacks(previewLater)
        val list = channels.mapNotNull { itemOf(it) }
        val at = list.indexOfFirst { it.id == ch.best.id }.coerceAtLeast(0)
        stopVideo(release = true)
        Session.zapList = list
        Session.zapTitle = shown?.name
        startActivity(PlayerActivity.liveIntent(this, at))
    }

    private fun watchFrom(list: List<Channels.Channel>, ch: Channels.Channel, title: String) {
        chList.removeCallbacks(previewLater)
        val items = list.mapNotNull { itemOf(it) }
        stopVideo(release = true)
        Session.zapList = items
        Session.zapTitle = title
        startActivity(PlayerActivity.liveIntent(this, items.indexOfFirst { it.id == ch.best.id }.coerceAtLeast(0)))
    }

    private fun openGuide(ch: Channels.Channel) {
        chList.removeCallbacks(previewLater)
        val list = channels.mapNotNull { itemOf(it) }
        Session.zapList = list
        Session.zapTitle = shown?.name
        startActivity(GuideActivity.intent(this, list.indexOfFirst { it.id == ch.best.id }.coerceAtLeast(0), fromPlayer = false))
    }

    // ---- The preview ----

    /** The channel in the preview keeps a soft mark in the list while the highlight is on its buttons. */
    private fun markPreviewed() {
        for (i in 0 until chList.childCount) {
            val v = chList.getChildAt(i)
            val at = chList.getChildAdapterPosition(v)
            v.isActivated = at >= 0 && channels.getOrNull(at) === previewed
        }
    }

    private fun showPreview(ch: Channels.Channel, video: Boolean) {
        val changed = previewed !== ch
        previewed = ch
        if (changed) markPreviewed()
        val item = itemOf(ch)
        val g = nowNext[ch.guideId] ?: guideOf(ch)
        val now = g?.first
        findViewById<TextView>(R.id.live_p_name).text = TextRules.line(listOfNotNull(item?.num, shownName(ch)))
        val q = ch.best.facts.quality
        findViewById<TextView>(R.id.live_p_copies).text = when {
            ch.copies.size > 1 && q != null -> "Best copy $q  ·  ${ch.copies.size} copies"
            ch.copies.size > 1 -> "${ch.copies.size} copies"
            else -> q.orEmpty()
        }
        val (name, rest) = ProgrammeTitle.split(now?.title ?: shownName(ch))
        findViewById<TextView>(R.id.live_p_title).also { ArabicLines.follow(it) }.text = name
        // One line of facts (owner, 27 Nov): the type, then the hours; the minutes left on the right.
        findViewById<TextView>(R.id.live_p_time).text = now?.let { p ->
            TextRules.line(listOfNotNull(rest.takeIf { it.isNotEmpty() } ?: kindOf(ch, p)?.let { GuideKind.word(it) }, "${time.format(Date(p.start * 1000))} – ${time.format(Date(p.end * 1000))}"))
        }.orEmpty()
        (findViewById<View>(R.id.live_p_time).parent as View).visibility = if (now != null) View.VISIBLE else View.GONE
        facts(ch, if (now == null) item else null)
        findViewById<TextView>(R.id.live_p_left).text = now?.let { val m = ((it.end - Guide.now()) / 60).coerceAtLeast(0); if (m >= 60) lengthText(m.toInt(), long = true) + " left" else if (m < 1) "Ending now" else "$m min left" }.orEmpty()
        setBar(findViewById(R.id.live_p_bar), findViewById(R.id.live_p_bar_fill), now)
        findViewById<TextView>(R.id.live_p_story).apply { ArabicLines.follow(this); text = Guide.story(now?.description); visibility = if (text.isNullOrBlank()) View.GONE else View.VISIBLE }
        if (changed) {
            buttons(ch)
            bindTile(findViewById(R.id.live_video_logo), findViewById(R.id.live_video_letter), ch, item)
            liveBadge(false)
            findViewById<View>(R.id.live_video_logo).let { if (it.visibility == View.VISIBLE) it.alpha = 1f }
            stopVideo(release = false)
            coming(ch)
        }
        // Settings > Live TV and guide > Preview on the Live TV page: off keeps the logo, never the video (the
        // settings check of 27 Nov found the switch read only by the old 2.x list).
        if (video && prefs.channelPreview) playVideo(ch)
    }

    /**
     * No guide for this channel: what is known about it instead of an empty line (owner, 26 Nov):
     * its category, quality, language and copies, as quiet chips. [item] null: hidden (a guide is shown).
     */
    private fun facts(ch: Channels.Channel, item: StreamItem?) {
        val box = findViewById<ViewGroup>(R.id.live_p_facts)
        box.removeAllViews()
        if (item == null) { box.visibility = View.GONE; return }
        val words = listOfNotNull(
            item.categoryId?.let { catNames[it] },
            ch.best.facts.quality,
            ch.region?.let { LANGUAGES[it] ?: it },
            if (ch.copies.size > 1) "${ch.copies.size} copies" else null,
        ).distinct()
        if (words.isEmpty()) { box.visibility = View.GONE; return }
        val row = FlowRow(this)
        val gap = (8 * resources.displayMetrics.density).toInt()
        for (w in words) row.addView(Glint.chip(this, w), ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = gap; bottomMargin = gap })
        box.addView(row, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        box.visibility = View.VISIBLE
    }

    /** Nothing to come on this channel: the channels watched lately, OK plays one (look change 5). */
    private fun showRecent(ch: Channels.Channel) {
        val box = findViewById<LinearLayout>(R.id.live_p_recent)
        val title = findViewById<View>(R.id.live_p_recent_title)
        val list = recentList.filter { it !== ch }.take(3)
        title.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
        box.visibility = View.VISIBLE
        // pp9 (TV, 9 Dec): the three rows were made again at every channel the highlight rested on (50 ms a time,
        // a stutter in the list); the same channels keep the rows already made.
        if (list.size == recentShown.size && list.indices.all { list[it] === recentShown[it] } && box.childCount == list.size) return
        recentShown = list
        box.removeAllViews()
        val d = resources.displayMetrics.density
        for (r in list) {
            val row = LayoutInflater.from(this).inflate(R.layout.item_g_live_channel, box, false)
            row.setTag(R.id.focus_fx, true)
            setNumber(row.findViewById(R.id.live_num), itemOf(r)?.num)
            row.findViewById<TextView>(R.id.live_name).text = shownName(r)
            (row.findViewById<View>(R.id.live_now).parent as View).visibility = View.GONE
            bindTile(row.findViewById(R.id.live_logo), row.findViewById(R.id.live_letter), r, itemOf(r))
            row.setOnClickListener { watchFrom(list, r, "Recently watched") }
            box.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = (2 * d).toInt() })
        }
    }

    private var recentShown: List<Channels.Channel> = emptyList()

    private fun hideRecent() {
        // Only hidden: the rows stay made for the next channel with nothing to come (pp9).
        findViewById<LinearLayout>(R.id.live_p_recent).visibility = View.GONE
        findViewById<View>(R.id.live_p_recent_title).visibility = View.GONE
    }

    private fun kindOf(ch: Channels.Channel, p: Guide.Programme): GuideGridView.Kind? =
        GuideKind.of(itemOf(ch)?.categoryId?.let { catNames[it] }, ch.name, p.title)

    /** What the buttons were made for: the heart's state and whether Choose guide is there. */
    private var buttonsMade: Pair<Boolean, Boolean>? = null

    private fun buttons(ch: Channels.Channel) {
        val box = findViewById<ViewGroup>(R.id.live_p_buttons)
        // pp9 (TV, 9 Dec): the four buttons were made again at every step down the list (a slow frame each step).
        // They act on the channel shown (previewed), so they are made again only when they look different.
        val made = isFavourite(ch) to GuideSources.addresses(this).isNotEmpty()
        if (made == buttonsMade && box.childCount > 0 && box.findFocus() == null) return
        buttonsMade = made
        // Made again under the highlight (Favourite pressed): it returns to the same button.
        val focusAt = box.findFocus()?.let { f -> (f.parent as? ViewGroup)?.indexOfChild(f) } ?: -1
        box.removeAllViews()
        val row = FlowRow(this)
        val gap = (10 * resources.displayMetrics.density).toInt()
        fun add(v: View) = row.addView(v, ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = gap; bottomMargin = gap })
        val watch = Glint.pill(this, "Watch", R.drawable.ic_g_play_fill, main = true).apply { setOnClickListener { watch(previewed ?: ch) } }
        val fav = made.first
        // One row (owner, 27 Nov): Watch with its word, the others round symbols (their names read by TalkBack).
        val favourite = Glint.symbolPill(this, if (fav) R.drawable.ic_g_heart_fill else R.drawable.ic_g_heart, "Favourite").apply { setOnClickListener { toggleFavourite(previewed ?: ch) } }
        val guideButton = Glint.symbolPill(this, R.drawable.ic_g_guide, "TV guide").apply { setOnClickListener { openGuide(previewed ?: ch) } }
        // With guide addresses: the channel's guide can be chosen by hand (owner, 27 Nov).
        val choose = if (!made.second) null else Glint.symbolPill(this, R.drawable.ic_g_edit, "Choose guide").apply {
            setOnClickListener { v ->
                chooser = GuideChooser(this@LiveActivity, previewed ?: ch) { chooser = null; v.requestFocus() }.also { it.open() }
            }
        }
        for (b in listOfNotNull(watch, favourite, guideButton, choose)) {
            add(b)
            b.setOnKeyListener { v, code, e ->
                if (e.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                // Left from the first button goes back to the same channel in the list (as Back does).
                // Up stays: nothing is above the buttons, and the nearest line up was another channel (4 Dec on the TV).
                when {
                    code == KeyEvent.KEYCODE_DPAD_LEFT && v === watch -> { focusChannel(chFocusAt); true }
                    code == KeyEvent.KEYCODE_DPAD_UP -> true
                    else -> false
                }
            }
        }
        box.addView(row, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        if (focusAt >= 0) row.getChildAt(focusAt)?.requestFocus()
    }

    private var comingJob: kotlinx.coroutines.Job? = null

    /** The next two programmes, each with its type's colour edge as on the TV guide (owner, 27 Nov). */
    private fun coming(ch: Channels.Channel) {
        val box = findViewById<LinearLayout>(R.id.live_p_coming)
        val title = findViewById<View>(R.id.live_p_coming_title)
        box.removeAllViews()
        title.visibility = View.GONE
        hideRecent()
        comingJob?.cancel()
        comingJob = lifecycleScope.launch {
            // After the highlight rests (review 27 Nov: one full guide was asked at every step down the list).
            kotlinx.coroutines.delay(PREVIEW_REST_MS)
            val list = withContext(Dispatchers.IO) {
                runCatching {
                    if (!GuideSources.owns(this@LiveActivity, ch.guideId) && guide.needsFetch(ch.guideId, 24)) {
                        val got = runCatching { api.fullEpg(ch.best.id) }.getOrDefault(emptyList())
                        if (got.isNotEmpty()) guide.put(ch.guideId, got.map { Guide.Programme(it.start, it.end, it.title, it.description, it.startText, it.hasArchive) })
                    }
                    val now = Guide.now()
                    guide.listing(ch.guideId, now, now + 12 * 3600).filter { it.start > now }.take(2)
                }.getOrDefault(emptyList())
            }
            if (previewed !== ch) return@launch
            if (list.isEmpty()) { showRecent(ch); return@launch }
            nowNext.remove(ch.guideId)
            box.removeAllViews()
            title.visibility = View.VISIBLE
            val d = resources.displayMetrics.density
            for (p in list) {
                val line = LinearLayout(this@LiveActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(0, (6 * d).toInt(), 0, 0) }
                // The type's colour (none known: a quiet grey edge, so the lines stay in step).
                line.addView(View(this@LiveActivity).apply {
                    background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 2 * d; setColor(kindOf(ch, p)?.color ?: 0x40FFFFFF) }
                }, LinearLayout.LayoutParams((3 * d).toInt(), (16 * d).toInt()).apply { rightMargin = (10 * d).toInt() })
                line.addView(TextView(this@LiveActivity, null, 0, R.style.GText_Body).apply {
                    isSingleLine = true
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    textSize = 13f
                    text = android.text.SpannableStringBuilder(time.format(Date(p.start * 1000))).apply {
                        setSpan(android.text.style.ForegroundColorSpan(themeColor(R.attr.appTextSecondary)), 0, length, 0)
                        append("    ").append(ProgrammeTitle.name(p.title))
                    }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                box.addView(line)
            }
        }
    }

    // ---- The preview's video (muted; never on a weak TV) ----

    private fun playVideo(ch: Channels.Channel) {
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintData", "live preview: play asked (light $light, view ${playerView != null})")
        if (light) return
        // Never behind another screen (review 27 Nov: a preview asked just before OK played under the full screen).
        if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return
        val view = playerView ?: return
        if (playingId == ch.best.id && player != null) return
        val p = player ?: createPlayer().also { player = it; view.player = it }
        playingId = ch.best.id
        val formats = prefs.formats.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val hls = tsIsHls || prefs.streamType == 1 || (formats.isNotEmpty() && "ts" !in formats)
        p.setMediaItem(MediaItem.Builder().setUri(api.liveUrl(ch.best.id, if (hls) "m3u8" else "ts")).apply { if (hls) setMimeType(MimeTypes.APPLICATION_M3U8) }.build())
        p.prepare()
        p.playWhenReady = true
    }

    /**
     * The stream goes at once (providers often allow one connection: the next channel, or the full
     * screen, can only start once the server has let go of this one). [release]: the player too.
     */
    private fun stopVideo(release: Boolean) {
        playingId = null
        liveBadge(false)
        findViewById<View>(R.id.live_video_note)?.visibility = View.GONE
        player?.let { if (release) { it.release(); player = null; playerView?.player = null } else { it.stop(); it.clearMediaItems() } }
    }

    /** The preview's "LIVE" badge: only while its video is showing. */
    private fun liveBadge(on: Boolean) { findViewById<View>(R.id.live_video_badge)?.visibility = if (on) View.VISIBLE else View.INVISIBLE }

    private fun createPlayer(): ExoPlayer {
        val http = PlaybackTuning.http(connectTimeoutMs = 2_000, readTimeoutMs = 6_000)
        val loadControl = androidx.media3.exoplayer.DefaultLoadControl.Builder().setBufferDurationsMs(1_500, 4_000, 400, 800).build()
        val tracks = androidx.media3.exoplayer.trackselection.DefaultTrackSelector(this).apply {
            setParameters(buildUponParameters().setMaxVideoSizeSd().setForceLowestBitrate(true))
        }
        return ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(http).setLoadErrorHandlingPolicy(PlaybackTuning.QuickRetry(3, openRetries = 1)))
            .setLoadControl(loadControl)
            .setTrackSelector(tracks)
            .build().also { p ->
                p.volume = 0f
                p.addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(state: Int) { if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintData", "live preview: state $state") }
                    override fun onRenderedFirstFrame() {
                        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintData", "live preview: first picture")
                        // The picture is there: the logo or letters drawn while it loaded step aside.
                        findViewById<View>(R.id.live_video_logo)?.visibility = View.INVISIBLE
                        findViewById<View>(R.id.live_video_letter)?.visibility = View.INVISIBLE
                        if (loadingRows == null) liveBadge(true)
                    }
                    override fun onPlayerError(error: PlaybackException) {
                        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintData", "live preview: error ${error.errorCodeName}")
                        Diag.log("play", "live preview: ${error.errorCodeName}")
                        p.stop()
                        if (!tsIsHls && error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED) {
                            tsIsHls = true
                            playingId = null
                            previewed?.let { playVideo(it) }
                            return
                        }
                        playingId = null
                        liveBadge(false)
                        findViewById<TextView>(R.id.live_video_note)?.apply { text = "Preview not available"; visibility = View.VISIBLE }
                    }
                })
            }
    }


    override fun onDestroy() {
        stopVideo(release = true)
        super.onDestroy()
    }
}
