package com.osama.xtreamtv

import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.TextViewCompat
import coil.load

/**
 * The Downloads page (tablets and phones; second mock-up, owner 14 Dec: "not looking good as list"):
 * how full the device is, one large card for what is being fetched now with what waits under it, and
 * what is ready as a row of posters. A series is one poster; a tap opens its episodes as wide cards.
 * It needs no internet: it reads the device's own list and the posters kept beside the files.
 * Tap plays; press and hold removes, with Undo; Edit removes with one tap each.
 */
class DownloadsActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: android.content.Context) = super.attachBaseContext(Look.wrap(newBase))

    companion object {
        /** Opened by itself because the device has no internet: the page says so. */
        const val EXTRA_OFFLINE = "offline"
        private const val TEXT = 0xFFF2F4F8.toInt()
        private const val DIM = 0xFF9AA3B5.toInt()
        private const val CARD = 0xFF141924.toInt()
        private const val LINE = 0xFF232A39.toInt()
        private const val GOOD = 0xFF5FD38D.toInt()
        private const val BADGE = 0xD90B0D12.toInt()
    }

    private lateinit var list: LinearLayout
    private lateinit var title: TextView
    private lateinit var back: ImageView
    private lateinit var room: TextView
    private lateinit var fill: View
    private lateinit var edit: TextView
    private val prefs by lazy { Prefs(this) }
    /** Removed, with Undo still on screen: gone from the page, the files deleted when the Undo has passed. */
    private val leaving = LinkedHashSet<String>()
    /** The series whose episodes are shown, or null for the whole page. */
    private var series: String? = null
    private var editing = false
    /** What the page was built from: while it is the same, only the numbers move. */
    private var shape = ""
    private val moving = ArrayList<() -> Unit>()
    private val changed: () -> Unit = { if (shapeNow() == shape) moving.forEach { it() } else build() }
    // For "about 4 min left": where the running one stood when it was first seen.
    private var paceKey = ""
    private var paceAt = 0L
    private var paceDone = 0L

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Appearance.apply(this)
        val edge = resources.getDimensionPixelSize(R.dimen.g_edge)
        val root = FrameLayout(this).apply {
            background = obtainStyledAttributes(intArrayOf(R.attr.appBackground)).let { a -> a.getDrawable(0).also { a.recycle() } }
        }
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(edge, dp(24), edge, 0) }
        root.addView(page, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        back = ImageView(this).apply {
            setImageResource(R.drawable.ic_g_arrow_left)
            setColorFilter(TEXT)
            contentDescription = "Back to Downloads"
            setPadding(0, dp(8), dp(14), dp(8))
            visibility = View.GONE
            setOnClickListener { series = null; build() }
        }
        top.addView(back, LinearLayout.LayoutParams(dp(40), dp(40)))
        title = text("Downloads", R.style.GText_Title, TEXT)
        top.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        room = text("", R.style.GText_Label, DIM)
        top.addView(room)
        // How full the device is, as a short bar.
        val bar = FrameLayout(this).apply { background = round(0xFF1E2431.toInt(), 3) }
        fill = View(this).apply { background = round(themeColor(R.attr.appAccent), 3) }
        bar.addView(fill, FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT))
        top.addView(bar, LinearLayout.LayoutParams(dp(150), dp(6)).apply { leftMargin = dp(14); rightMargin = dp(16) })
        edit = Glint.pill(this, "Edit", R.drawable.ic_g_edit).apply { setOnClickListener { editing = !editing; build() } }
        top.addView(edit)
        page.addView(top)
        if (intent.getBooleanExtra(EXTRA_OFFLINE, false)) page.addView(text("No internet. These are on this device and ready to watch.", R.style.GText_Body, DIM).apply { setPadding(0, dp(8), 0, 0) })
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; isFillViewport = true }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(6), 0, dp(32)) }
        scroll.addView(list, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        page.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    override fun onStart() {
        super.onStart()
        Downloads.fresh = false
        Downloads.listen(changed)
        Downloads.kick(this)
        build()
    }

    override fun onStop() {
        Downloads.forget(changed)
        // An Undo not taken by now is a yes.
        for (key in leaving) Downloads.remove(this, key)
        leaving.clear()
        super.onStop()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            series != null -> { series = null; build() }
            editing -> { editing = false; build() }
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    private fun shown() = Downloads.all(this).filter { it.key !in leaving }

    private fun shapeNow() = "$series|$editing|" + shown().joinToString(",") { "${it.key}:${it.state}:${it.note}" }

    private fun build() {
        val all = shown()
        shape = shapeNow()
        moving.clear()
        val used = all.sumOf { java.io.File(it.file).length() }
        val free = (getExternalFilesDir("downloads") ?: filesDir).usableSpace
        room.text = listOf(Downloads.sizeText(used).let { if (it.isEmpty()) "" else "$it used" }, "${Downloads.sizeText(free)} free").filter { it.isNotEmpty() }.joinToString("  ·  ")
        fill.layoutParams = (fill.layoutParams as FrameLayout.LayoutParams).apply { width = if (used + free <= 0) 0 else maxOf(if (used > 0) dp(4) else 0, (dp(150) * used / (used + free)).toInt()) }
        edit.text = if (editing) "Done" else "Edit"
        edit.visibility = if (all.isEmpty()) View.GONE else View.VISIBLE
        list.removeAllViews()
        // A series whose last episode was removed has no page of its own any more.
        if (series != null && all.none { it.entry.type == ContentType.SERIES && it.entry.title == series }) series = null
        val open = series
        back.visibility = if (open != null) View.VISIBLE else View.GONE
        title.text = open ?: "Downloads"
        if (open != null) return episodes(all.filter { it.entry.type == ContentType.SERIES && it.entry.title == open })
        if (all.isEmpty()) {
            list.addView(text("Films and episodes you download are kept here, to watch with no internet.", R.style.GText_Body, DIM).apply { setPadding(0, dp(24), 0, dp(6)) })
            list.addView(text("Open a film or a series and tap Download.", R.style.GText_Body, DIM))
            return
        }
        val (ready, coming) = all.partition { it.state == Downloads.State.DONE }
        if (coming.isNotEmpty()) {
            heading("Downloading now  ·  one at a time, on Wi-Fi")
            val first = coming.firstOrNull { it.state == Downloads.State.RUNNING } ?: coming.first()
            list.addView(now(first))
            val rest = coming.filter { it !== first }
            if (rest.isNotEmpty()) list.addView(waiting(rest))
        }
        if (ready.isNotEmpty()) {
            heading("Ready to watch")
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val tiles = ArrayList<Pair<String, View>>()
            for (film in ready.filter { it.entry.type != ContentType.SERIES }) tiles.add(film.entry.title to filmTile(film))
            // A series is one poster, whatever number of its episodes is here (those still coming are behind it too).
            for ((name, eps) in all.filter { it.entry.type == ContentType.SERIES }.groupBy { it.entry.title }) {
                if (eps.none { it.state == Downloads.State.DONE }) continue
                tiles.add(name to seriesTile(name, eps))
            }
            for (t in tiles.sortedBy { it.first.lowercase() }) row.addView(t.second)
            if (!editing) row.addView(moreTile())
            list.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) })
        }
    }

    // ---- What is being fetched now ----

    private fun now(item: Downloads.Item): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = round(CARD, 16, LINE)
            setPadding(dp(12), dp(12), dp(16), dp(12))
        }
        card.addView(picture(item.entry, 10), LinearLayout.LayoutParams(dp(84), dp(122)))
        val words = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), 0, dp(18), 0) }
        words.addView(text(item.entry.title, R.style.GText_Body, TEXT).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
        item.entry.subtitle?.let { words.addView(text(it, R.style.GText_Label, DIM).apply { setPadding(0, dp(2), 0, 0) }) }
        val track = FrameLayout(this).apply { background = round(LINE, 3) }
        val done = View(this).apply { background = round(TEXT, 3) }
        track.addView(done, FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT))
        words.addView(track, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(5)).apply { topMargin = dp(14); bottomMargin = dp(10) })
        val status = text("", R.style.GText_Label, DIM)
        words.addView(status)
        card.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val button = when {
            editing -> Glint.pill(this, "Remove", R.drawable.ic_g_trash)
            item.state == Downloads.State.RUNNING -> Glint.pill(this, "Pause", R.drawable.ic_g_pause)
            item.state == Downloads.State.FAILED -> Glint.pill(this, "Try again", R.drawable.ic_g_refresh)
            item.state == Downloads.State.QUEUED -> Glint.pill(this, "Waiting", R.drawable.ic_g_clock)
            else -> Glint.pill(this, "Go on", R.drawable.ic_g_download)
        }
        button.setOnClickListener { if (editing) remove(listOf(item), name(item)) else tapped(item) }
        card.addView(button)
        card.setOnLongClickListener { remove(listOf(item), name(item)); true }
        val move = {
            val percent = Downloads.percent(item.done, item.total)
            track.post { done.layoutParams = (done.layoutParams as FrameLayout.LayoutParams).apply { width = track.width * percent / 100 }; done.requestLayout() }
            status.text = when {
                item.state != Downloads.State.RUNNING || item.note.isNotEmpty() -> Downloads.status(item)
                else -> listOf("$percent%", amount(item), left(item)).filter { it.isNotEmpty() }.joinToString("  ·  ")
            }
        }
        move()
        moving.add(move)
        return card
    }

    private fun amount(item: Downloads.Item): String =
        if (item.total <= 0) Downloads.sizeText(item.done) else "${Downloads.sizeText(item.done).ifEmpty { "0 MB" }} of ${Downloads.sizeText(item.total)}"

    /** "about 4 min left", once a few seconds of this download have been seen. */
    private fun left(item: Downloads.Item): String {
        val t = SystemClock.elapsedRealtime()
        if (paceKey != item.key || item.done < paceDone) { paceKey = item.key; paceAt = t; paceDone = item.done; return "" }
        val took = t - paceAt
        val got = item.done - paceDone
        if (took < 4000 || got <= 0 || item.total <= 0) return ""
        val seconds = (item.total - item.done) * took / got / 1000
        return when {
            seconds < 60 -> "less than a minute left"
            seconds < 5400 -> "about ${(seconds + 30) / 60} min left"
            else -> "about ${(seconds + 1800) / 3600} h left"
        }
    }

    /** What waits its turn: short chips in a row that wraps. Press and hold one to remove it. */
    private fun waiting(rest: List<Downloads.Item>): View {
        val row = FlowRow(this)
        row.addView(text("Next", R.style.GText_Label, DIM).apply { gravity = Gravity.CENTER_VERTICAL; minHeight = dp(34) }, margin(4, 12))
        val oneTitle = rest.map { it.entry.title }.distinct().size == 1
        for (item in rest.take(6)) {
            val part = item.entry.subtitle?.substringBefore("  ")?.takeIf { it.isNotBlank() }
            val words = (if (part == null) item.entry.title else if (oneTitle) part else "${item.entry.title} · $part") +
                when (item.state) { Downloads.State.PAUSED -> "  ·  paused"; Downloads.State.FAILED -> "  ·  try again"; else -> "" }
            row.addView(text(words, R.style.GText_Label, TEXT).apply {
                background = round(CARD, 17, LINE)
                gravity = Gravity.CENTER_VERTICAL
                minHeight = dp(34)
                maxLines = 1
                setPadding(dp(14), 0, dp(14), 0)
                isClickable = true
                setOnClickListener { if (editing) remove(listOf(item), name(item)) else tapped(item) }
                setOnLongClickListener { remove(listOf(item), name(item)); true }
            }, margin(0, 8))
        }
        if (rest.size > 6) row.addView(text("+ ${rest.size - 6} more", R.style.GText_Label, DIM).apply { gravity = Gravity.CENTER_VERTICAL; minHeight = dp(34) }, margin(4, 0))
        return FrameLayout(this).apply { setPadding(0, dp(10), 0, 0); addView(row) }
    }

    private fun margin(left: Int, right: Int) = ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(left); rightMargin = dp(right); bottomMargin = dp(8) }

    // ---- What is ready: posters ----

    private fun tile(picture: View, name: String, under: String, onTap: () -> Unit, onHold: () -> Unit): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            setOnClickListener { onTap() }
            setOnLongClickListener { onHold(); true }
        }
        box.addView(picture, LinearLayout.LayoutParams(dp(132), dp(192)))
        box.addView(text(name, R.style.GText_Label, TEXT).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(dp(2), dp(8), 0, 0) }, LinearLayout.LayoutParams(dp(132), ViewGroup.LayoutParams.WRAP_CONTENT))
        box.addView(text(under, R.style.GText_Label, DIM).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(dp(2), dp(2), 0, 0) }, LinearLayout.LayoutParams(dp(132), ViewGroup.LayoutParams.WRAP_CONTENT))
        return FrameLayout(this).apply { setPadding(0, 0, dp(16), 0); addView(box) }
    }

    private fun size(items: List<Downloads.Item>) = Downloads.sizeText(items.sumOf { it.total.takeIf { t -> t > 0 } ?: it.done })

    private fun count(n: Int) = if (n == 1) "1 episode" else "$n episodes"

    private fun filmTile(item: Downloads.Item): View {
        val frame = picture(item.entry, 12)
        frame.addView(badge(if (editing) R.drawable.ic_g_trash else R.drawable.ic_g_check, if (editing) TEXT else GOOD), corner())
        // Stopped part-way: a short line, as on Continue watching.
        val watched = prefs.isWatched(item.key)
        if (!editing && !watched && prefs.position(item.key) > 0) frame.addView(resumeLine(), resumePlace())
        val under = listOf(if (watched) "Watched" else "Film", size(listOf(item))).filter { it.isNotEmpty() }.joinToString("  ·  ")
        return tile(frame, item.entry.title, under, { if (editing) remove(listOf(item), item.entry.title) else play(item) }, { remove(listOf(item), item.entry.title) })
    }

    private fun seriesTile(name: String, eps: List<Downloads.Item>): View {
        val ready = eps.filter { it.state == Downloads.State.DONE }
        val frame = picture(eps.first().entry, 12)
        frame.addView(badge(if (editing) R.drawable.ic_g_trash else R.drawable.ic_g_check, if (editing) TEXT else GOOD), corner())
        frame.addView(text(count(ready.size), R.style.GText_Label, TEXT).apply {
            background = round(BADGE, 12)
            setPadding(dp(9), dp(3), dp(9), dp(3))
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply { leftMargin = dp(8); bottomMargin = dp(8) })
        val under = listOf("Series", size(ready)).filter { it.isNotEmpty() }.joinToString("  ·  ")
        val all = { remove(eps, "$name, ${count(eps.size)}") }
        return tile(frame, name, under, { if (editing) all() else { series = name; build() } }, all)
    }

    /** The last card: the way to more. */
    private fun moreTile(): View {
        val frame = FrameLayout(this).apply { background = round(CARD, 12, 0xFF2C3446.toInt()) }
        frame.addView(ImageView(this).apply { setImageResource(R.drawable.ic_g_plus); setColorFilter(DIM) }, FrameLayout.LayoutParams(dp(30), dp(30), Gravity.CENTER))
        return tile(frame, "Find more", "Movies and Series", {
            if (Downloads.offline(this)) MessagePill.say(this, "No internet. Movies and Series open when it is back", R.drawable.ic_g_wifi)
            else startActivity(CatalogActivity.intent(this, ContentType.MOVIE))
        }, {})
    }

    // ---- One series: its episodes as wide cards, season by season ----

    private fun episodes(eps: List<Downloads.Item>) {
        val ready = eps.filter { it.state == Downloads.State.DONE }
        val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(4), 0, 0) }
        line.addView(text(listOf(count(ready.size), size(ready)).filter { it.isNotEmpty() }.joinToString("  ·  "), R.style.GText_Label, DIM),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        // Its own page, for more episodes: only when the playlist's lists are in memory (they are not with no internet).
        val id = eps.firstNotNullOfOrNull { it.entry.seriesId }
        val item = Session.streamCache["${ContentType.SERIES.name}:__all__"]?.firstOrNull { it.id == id }
        if (item != null && !editing) line.addView(Glint.pill(this, "Get more episodes", R.drawable.ic_g_download).apply { setOnClickListener { startActivity(TitleActivity.intent(this@DownloadsActivity, item)) } })
        list.addView(line)
        for ((season, inSeason) in eps.groupBy { order(it.entry.subtitle) / 10_000 }.toSortedMap()) {
            heading(if (season in 1..9999) "Season $season" else "Episodes")
            val row = FlowRow(this)
            for (ep in inSeason.sortedWith(compareBy({ order(it.entry.subtitle) }, { it.entry.subtitle.orEmpty() }))) row.addView(episodeCard(ep), ViewGroup.MarginLayoutParams(dp(196), ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(14); bottomMargin = dp(16) })
            list.addView(row)
        }
    }

    private fun episodeCard(item: Downloads.Item): View {
        val number = (order(item.entry.subtitle) % 10_000).takeIf { order(item.entry.subtitle) != Int.MAX_VALUE }
        val frame = FrameLayout(this).apply { background = round(0xFF161B27.toInt(), 12, LINE); clipToOutline = true }
        // The episode's own picture, kept with the download; the number alone when there is none.
        val kept = Downloads.posterFile(this, item.still)?.takeIf { it.isFile && it.length() > 0 }
        if (kept != null || !item.still.isNullOrBlank()) {
            val image = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            frame.addView(image, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            if (kept != null) image.load(kept) else image.load(item.still)
        }
        frame.addView(text(number?.toString() ?: "", R.style.GText_Title, TEXT).apply { setPadding(dp(12), dp(8), 0, 0); setShadowLayer(dp(4).toFloat(), 0f, dp(1).toFloat(), 0xCC000000.toInt()) })
        val ready = item.state == Downloads.State.DONE
        val mark = text("", R.style.GText_Label, TEXT).apply {
            gravity = Gravity.CENTER
            background = round(BADGE, 13)
            minWidth = dp(26)
            minHeight = dp(26)
            setPadding(dp(8), 0, dp(8), 0)
        }
        if (editing || ready) frame.addView(badge(if (editing) R.drawable.ic_g_trash else R.drawable.ic_g_check, if (editing) TEXT else GOOD), corner())
        else frame.addView(mark, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply { topMargin = dp(8); rightMargin = dp(8) })
        val watched = prefs.isWatched(item.key)
        val started = prefs.position(item.key) > 0
        if (ready && !editing && !watched && started) frame.addView(resumeLine(), resumePlace())
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            setOnClickListener { if (editing) remove(listOf(item), name(item)) else tapped(item) }
            setOnLongClickListener { remove(listOf(item), name(item)); true }
        }
        box.addView(frame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(110)))
        val label = item.entry.subtitle?.substringAfter("  ", "")?.trim().orEmpty().ifEmpty { number?.let { "Episode $it" } ?: item.entry.subtitle.orEmpty() }
        box.addView(text(label, R.style.GText_Label, TEXT).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(dp(2), dp(8), 0, 0) })
        val under = text("", R.style.GText_Label, DIM).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(dp(2), dp(2), 0, 0) }
        box.addView(under)
        val move = {
            under.text = if (!ready) Downloads.status(item)
            else listOf(if (watched) "Watched" else if (started) "Started" else "", size(listOf(item))).filter { it.isNotEmpty() }.joinToString("  ·  ")
            mark.text = when (item.state) {
                Downloads.State.RUNNING -> "${Downloads.percent(item.done, item.total)}%"
                Downloads.State.QUEUED -> "Next"
                Downloads.State.PAUSED -> "Paused"
                Downloads.State.FAILED -> "Again"
                Downloads.State.DONE -> ""
            }
        }
        move()
        moving.add(move)
        return box
    }

    // ---- Small pieces ----

    /** The title's poster: the copy kept beside the download, else its address, else its first letter. */
    private fun picture(entry: WatchEntry, radius: Int): FrameLayout {
        val frame = FrameLayout(this).apply { background = round(0xFF1A2030.toInt(), radius); clipToOutline = true }
        frame.addView(text(entry.title.trim().take(1).uppercase(), R.style.GText_Title, DIM).apply { gravity = Gravity.CENTER }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val image = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        frame.addView(image, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val kept = Downloads.posterFile(this, entry.image)?.takeIf { it.isFile && it.length() > 0 }
        if (kept != null) image.load(kept) else if (!entry.image.isNullOrBlank()) image.load(entry.image)
        return frame
    }

    private fun badge(symbol: Int, colour: Int) = ImageView(this).apply {
        setImageResource(symbol)
        setColorFilter(colour)
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(BADGE) }
        setPadding(dp(5), dp(5), dp(5), dp(5))
    }

    private fun corner() = FrameLayout.LayoutParams(dp(26), dp(26), Gravity.TOP or Gravity.END).apply { topMargin = dp(8); rightMargin = dp(8) }

    private fun resumeLine() = View(this).apply { background = round(themeColor(R.attr.appAccent), 2) }

    private fun resumePlace() = FrameLayout.LayoutParams(dp(56), dp(3), Gravity.BOTTOM or Gravity.END).apply { rightMargin = dp(10); bottomMargin = dp(10) }

    private fun round(colour: Int, radius: Int, stroke: Int = 0) = GradientDrawable().apply {
        setColor(colour)
        cornerRadius = dp(radius).toFloat()
        if (stroke != 0) setStroke(dp(1), stroke)
    }

    /** "S2 E11  Name" sorts by its numbers, not by its letters. */
    private fun order(label: String?): Int {
        val m = Regex("S(\\d+) E(\\d+)").find(label.orEmpty()) ?: return Int.MAX_VALUE
        return m.groupValues[1].toInt().coerceAtMost(9999) * 10_000 + m.groupValues[2].toInt().coerceAtMost(9998)
    }

    private fun name(i: Downloads.Item) = listOfNotNull(i.entry.title, i.entry.subtitle).joinToString("  ·  ")

    private fun heading(words: String) = list.addView(text(words, R.style.GText_Label, DIM).apply { setPadding(dp(2), dp(22), 0, dp(10)) })

    private fun tapped(item: Downloads.Item) {
        when (item.state) {
            Downloads.State.DONE -> play(item)
            Downloads.State.RUNNING -> Downloads.pause(this, item.key)
            Downloads.State.PAUSED, Downloads.State.FAILED -> Downloads.resume(this, item.key)
            // Waiting on a Wi-Fi that counts the data: a tap is the yes for now.
            Downloads.State.QUEUED -> if (Downloads.network(this) == Downloads.Net.HOTSPOT) { Downloads.allowMetered = true; MessagePill.say(this, "Downloading on this Wi-Fi for now", R.drawable.ic_g_wifi); Downloads.kick(this) }
            else MessagePill.say(this, "It starts when the one before it is done", R.drawable.ic_g_clock)
        }
    }

    private fun play(item: Downloads.Item) {
        val url = Downloads.playable(this, item.key)
        if (url == null) {
            // The file is gone (the device's storage was cleared): fetch it again.
            MessagePill.say(this, "The file is no longer on this device. Downloading it again", R.drawable.ic_g_download)
            Downloads.resume(this, item.key)
            return
        }
        val start = if (prefs.isWatched(item.key)) 0L else prefs.position(item.key)
        startActivity(PlayerActivity.vodIntent(this, url, name(item), item.key, start, item.entry, askResume = false))
    }

    private var removals = 0
    private val removalOf = HashMap<String, Int>()

    /** Off the page at once; the files go when the Undo has passed. */
    private fun remove(items: List<Downloads.Item>, name: String) {
        val keys = items.map { it.key }
        leaving.addAll(keys)
        build()
        MessagePill.showWithUndo(this, "Removed $name", R.drawable.ic_g_trash) { leaving.removeAll(keys.toSet()); build() }
        // Each removal has its own clock: Undo then Remove again must not be finished early by the first one.
        val turn = ++removals
        for (k in keys) removalOf[k] = turn
        list.postDelayed({ for (k in keys) if (removalOf[k] == turn && leaving.remove(k)) { removalOf.remove(k); Downloads.remove(applicationContext, k) } }, 5500)
    }

    private fun text(t: String, style: Int, color: Int) = TextView(this).apply {
        TextViewCompat.setTextAppearance(this, style)
        text = t
        setTextColor(color)
    }
}
