package com.osama.xtreamtv

import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.TextViewCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * The TV guide (Glint, approved picture lt-guide of 19 Nov; a page you go into, owner 26 Nov answer 9):
 * the highlighted programme on top (channel and type, the name and what it belongs to, one line of facts
 * ending with what OK does, two lines of story; owner 27 Nov: half the old height), the jumps (Now, Tonight 20:00, Tomorrow and the next
 * days), and the grid ([GuideGridView]): rows by channel, two hours across. Back returns where it came from.
 *
 * The channels are the list it was opened from ([Session.zapList]); their programmes come from the one guide
 * store ([GuideStore]: guide addresses and the provider's own guide).
 */
class GuideActivity : AppCompatActivity(), GuideGridView.Host {

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(Look.wrap(newBase))

    companion object {
        private const val EXTRA_INDEX = "index"
        private const val EXTRA_FROM_PLAYER = "from_player"

        fun intent(context: Context, index: Int, fromPlayer: Boolean): Intent =
            Intent(context, GuideActivity::class.java)
                .putExtra(EXTRA_INDEX, index)
                .putExtra(EXTRA_FROM_PLAYER, fromPlayer)

        private const val TEXT = 0xFFF2F4F8.toInt()
        private const val DIM = 0xFF9AA3B5.toInt()
    }

    private lateinit var api: XtreamApi
    private lateinit var zap: List<StreamItem>
    private lateinit var grid: GuideGridView
    private lateinit var channels: List<Channels.Channel>
    private val guide by lazy { GuideStore.get(this) }
    // The last 120 only (review 10 Dec: every logo ever shown was kept for the whole visit, tens of MB on a long list).
    private val logos = object : android.util.LruCache<Int, Drawable>(120) {
        override fun entryRemoved(evicted: Boolean, key: Int, old: Drawable, new: Drawable?) { if (new == null) logoAsked.remove(key) }
    }
    private val asked = HashSet<Int>()
    private val logoAsked = HashSet<Int>()
    private val categoryNames by lazy { Session.categoryCache[ContentType.LIVE].orEmpty().associate { it.id to it.name } }
    private var fromPlayer = false

    private lateinit var channelLine: TextView
    private lateinit var titleView: TextView
    private lateinit var subtitle: TextView
    private lateinit var factsLine: TextView
    private lateinit var story: TextView
    private lateinit var jumps: LinearLayout
    private lateinit var backdrop: ImageView
    private var clockView: TextView? = null
    private val tick = object : Runnable {
        override fun run() { clockView?.let { it.text = GlintTopBar.clockText(this@GuideActivity); it.postDelayed(this, 20_000) } }
    }
    private var shownRow = -1
    private var shownProgramme: Guide.Programme? = null

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun now() = System.currentTimeMillis() / 1000

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        api = Session.api(this) ?: return goToLogin()
        zap = Session.zapList
        if (zap.isEmpty()) return finish()
        fromPlayer = intent.getBooleanExtra(EXTRA_FROM_PLAYER, false)
        Appearance.apply(this)
        // One row per channel (a list may hold several copies of one channel).
        val playlist = Prefs(this).activeId.orEmpty()
        val grouped = LiveChannels.cachedOnly(playlist)
        val ids = zap.map { it.id }.toSet()
        channels = grouped?.filter { ch -> ch.copies.any { it.id in ids } }
            ?: Channels.group(zap.map { Channels.source(it) }) { h, _ -> Versions.playable(h) }
        build()
        ProviderNote.follow(this)
        val start = zap.getOrNull(intent.getIntExtra(EXTRA_INDEX, 0))?.id
        val row = channels.indexOfFirst { ch -> ch.copies.any { it.id == start } }.coerceAtLeast(0)
        grid.rows = channels.map { ch ->
            val item = itemOf(ch)
            GuideGridView.Row(ch.guideId, item?.num, ch.name, item?.image)
        }
        // In the problem report (r16): how much of this list has a guide at all (numbers only).
        val shown = channels.map { it.guideId }
        Thread({
            runCatching { val on = GuideStore.get(applicationContext).onNow(); Diag.log("guide", "guide page: ${shown.size} channels, ${shown.count { it in on }} with a programme now") }
        }, "guide-report").apply { priority = Thread.MIN_PRIORITY }.start()
        grid.focusRowAt(row)
        grid.jumpTo(now())
        grid.post { grid.requestFocus() }
        clockView?.post(tick)
    }

    override fun onDestroy() {
        clockView?.removeCallbacks(tick)
        super.onDestroy()
    }

    private val zapById by lazy { zap.associateBy { it.id } }

    /** The list's item for a channel (looked up, not searched: the grid asks for it at every frame). */
    private fun itemOf(ch: Channels.Channel): StreamItem? = zapById[ch.best.id] ?: ch.copies.firstNotNullOfOrNull { zapById[it.id] }

    // ---- The page ----

    private fun text(t: String, style: Int, color: Int) = TextView(this).apply {
        TextViewCompat.setTextAppearance(this, style)
        text = t
        setTextColor(color)
    }

    private fun build() {
        val edge = resources.getDimensionPixelSize(R.dimen.g_edge)
        val root = FrameLayout(this).apply {
            background = obtainStyledAttributes(intArrayOf(R.attr.appBackground)).let { a -> a.getDrawable(0).also { a.recycle() } }
        }
        // The picture at the top right: the channel's logo, small and soft (owner, 27 Nov: the big one looked blurred).
        backdrop = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER; alpha = 0.35f }
        root.addView(backdrop, FrameLayout.LayoutParams(dp(300), dp(150), Gravity.TOP or Gravity.END).apply { topMargin = dp(72); rightMargin = edge })

        val outer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(outer, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // The bar of a page you go into, the same as the title page's (mark, Glint, the date).
        layoutInflater.inflate(R.layout.view_g_page_bar, outer, true)
        clockView = outer.findViewById(R.id.clock)
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(edge, dp(4), edge, dp(12)) }
        outer.addView(page, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        // The top in half its old height (owner, 27 Nov): channel and type on one small line, the name, the
        // competition or episode under it, one line of facts, two lines of story. OK on a box does what the
        // old buttons did (watch, remind, watch from start); the facts line says which.
        val topW = dp(860)
        channelLine = text("", R.style.GText_Label, DIM)
        page.addView(channelLine)
        titleView = text("", R.style.GText_Title, TEXT).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(0, dp(4), 0, 0) }
        page.addView(titleView, LinearLayout.LayoutParams(topW, ViewGroup.LayoutParams.WRAP_CONTENT))
        subtitle = text("", R.style.GText_Body, DIM).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        page.addView(subtitle, LinearLayout.LayoutParams(topW, ViewGroup.LayoutParams.WRAP_CONTENT))
        factsLine = text("", R.style.GText_Label, DIM).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(0, dp(6), 0, 0) }
        page.addView(factsLine, LinearLayout.LayoutParams(topW, ViewGroup.LayoutParams.WRAP_CONTENT))
        // The story as on the title page: Body at 14, two lines.
        story = text("", R.style.GText_Body, 0xFFD4DAE6.toInt()).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); minLines = 2; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(0, dp(6), 0, 0); ArabicLines.follow(this); minHeight = (paint.fontMetricsInt.let { it.descent - it.ascent } * ArabicLines.ROOM * 2).toInt() + paddingTop + paddingBottom }   // two lines kept always: the grid below never moves (TV 4 Dec)
        page.addView(story, LinearLayout.LayoutParams(dp(820), ViewGroup.LayoutParams.WRAP_CONTENT))

        // The jumps (no colour key: the colours are the same everywhere and read without one).
        jumps = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(12), 0, dp(6)) }
        page.addView(jumps)
        fillJumps()

        grid = GuideGridView(this, this).apply { id = View.generateViewId() }
        page.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    private fun fillJumps() {
        jumps.removeAllViews()
        val cal = Calendar.getInstance()
        fun at(daysAhead: Int, hour: Int): Long = Calendar.getInstance().apply {
            add(Calendar.DAY_OF_YEAR, daysAhead); set(Calendar.HOUR_OF_DAY, hour); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0)
        }.timeInMillis / 1000
        val list = ArrayList<Pair<String, Long>>()
        list += "Now" to now()
        if (cal.get(Calendar.HOUR_OF_DAY) < 20) list += "Tonight 20:00" to at(0, 20)
        list += "Tomorrow" to at(1, 20)
        val dayName = SimpleDateFormat("EEE d", Locale.getDefault())
        for (d in 2..3) list += dayName.format(Date(at(d, 20) * 1000)) to at(d, 20)
        for ((label, t) in list) {
            val p = Glint.pill(this, label).apply {
                setOnClickListener { grid.jumpTo(t); grid.requestFocus() }
                setOnKeyListener { _, code, e ->
                    if (e.action == KeyEvent.ACTION_DOWN && code == KeyEvent.KEYCODE_DPAD_DOWN) { grid.requestFocus(); true } else false
                }
            }
            jumps.addView(p, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(10) })
        }
        // Find a show: Search opened on programmes (Live TV answer 5, Search approved 27 Nov).
        jumps.addView(Glint.pill(this, "Find a show", R.drawable.ic_g_search).apply {
            setOnClickListener { startActivity(SearchActivity.intent(this@GuideActivity, onTv = true)) }
            setOnKeyListener { _, code, e -> if (e.action == KeyEvent.ACTION_DOWN && code == KeyEvent.KEYCODE_DPAD_DOWN) { grid.requestFocus(); true } else false }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(14) })
    }

    // ---- The top: the highlighted programme ----

    private val clock get() = Clock.fmt()

    private fun dayWord(t: Long): String {
        // Whole local days apart (review 10 Dec: counted by day of the year, 31 December's "Tomorrow" was a weekday).
        fun day(ms: Long) = Calendar.getInstance().apply { timeInMillis = ms }.let { (ms + it.get(Calendar.ZONE_OFFSET) + it.get(Calendar.DST_OFFSET)) / 86_400_000L }
        return when (day(t * 1000) - day(System.currentTimeMillis())) { 0L -> "Today"; 1L -> "Tomorrow"; -1L -> "Yesterday"; else -> SimpleDateFormat("EEE d", Locale.getDefault()).format(Date(t * 1000)) }
    }

    private fun showTop(row: Int, p: Guide.Programme?) {
        shownRow = row; shownProgramme = p
        val ch = channels.getOrNull(row) ?: return
        val item = itemOf(ch)
        val k = p?.let { kind(row, it) }
        channelLine.text = TextRules.line(listOfNotNull(item?.num, ch.name, k?.let { GuideKind.word(it) }))
        val (name, rest) = ProgrammeTitle.split(p?.title ?: ch.name)
        titleView.text = name
        subtitle.text = rest
        subtitle.visibility = if (rest.isEmpty()) View.GONE else View.VISIBLE
        val t = now()
        val line = android.text.SpannableStringBuilder()
        fun dot() { if (line.isNotEmpty()) line.append("  ·  ") }
        if (p != null) {
            val live = p.start <= t && p.end > t
            if (live) {
                line.append("LIVE")
                line.setSpan(android.text.style.ForegroundColorSpan(0xFFFF6B6F.toInt()), 0, 4, 0)
                line.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, 4, 0)
            }
            dot(); line.append("${dayWord(p.start)} ${clock.format(Date(p.start * 1000))} – ${clock.format(Date(p.end * 1000))}")
            if (live) { dot(); line.append(leftText(p.end - t)) }
            else if (p.start > t) { dot(); line.append("in " + leftText(p.start - t).removeSuffix(" left")) }
            val ok = when {
                live -> "OK to watch"
                p.start > t -> if (item != null && GuideReminders.isSet(this, reminder(row, item, p))) "Reminder set  ·  OK to remove" else "OK to be reminded"
                canCatchUp(item, p) -> "OK to watch from the start"
                else -> null
            }
            ok?.let { dot(); val at = line.length; line.append(it); line.setSpan(android.text.style.ForegroundColorSpan(TEXT), at, line.length, 0) }
            story.text = Guide.story(p.description)
            story.visibility = if (story.text.isBlank()) View.INVISIBLE else View.VISIBLE
        } else {
            line.append("No guide for this channel  ·  OK to watch")
            story.text = ""; story.visibility = View.INVISIBLE
        }
        factsLine.text = line
        // The picture: the channel's logo, soft.
        if (item?.image.isNullOrBlank()) backdrop.setImageDrawable(null)
        else coil.Coil.imageLoader(this).enqueue(coil.request.ImageRequest.Builder(this).data(item?.image).target { d -> if (shownRow == row) backdrop.setImageDrawable(d) }.build())
    }

    private fun leftText(sec: Long): String {
        val m = (sec + 59) / 60
        return if (m >= 60) lengthText(m.toInt(), long = true) + " left" else "$m min left"
    }

    private fun canCatchUp(item: StreamItem?, p: Guide.Programme): Boolean =
        item != null && p.start <= now() && (p.archive || (item.archiveDays > 0 && p.start >= now() - item.archiveDays * 86_400L))

    private fun reminder(row: Int, item: StreamItem, p: Guide.Programme) = GuideReminders.Reminder(item.id, channels.getOrNull(row)?.name.orEmpty(), p.title, p.start)

    private fun toggleReminder(row: Int, p: Guide.Programme) {
        val ch = channels.getOrNull(row) ?: return
        val item = itemOf(ch) ?: return
        val on = GuideReminders.toggle(this, reminder(row, item, p))
        showTop(row, p)
        val said = if (on) "Reminder set  ·  ${clock.format(Date(p.start * 1000))}" else "Reminder removed"
        // b25 (owner, 4 Dec): with Undo; undoing toggles the same reminder back.
        MessagePill.showWithUndo(this, said, R.drawable.ic_g_bell) { GuideReminders.toggle(this, reminder(row, item, p)); showTop(row, p) }
    }

    private fun catchUp(row: Int, p: Guide.Programme) {
        val ch = channels.getOrNull(row) ?: return
        val item = itemOf(ch) ?: return
        val minutes = ((p.end - p.start + 59) / 60).toInt().coerceAtLeast(1)
        val start = p.startText?.takeIf { it.length >= 16 }?.let { it.substring(0, 10) + ":" + it.substring(11, 16).replace(':', '-') }
            ?: SimpleDateFormat("yyyy-MM-dd:HH-mm", Locale.US).format(Date(p.start * 1000))
        startActivity(PlayerActivity.catchupIntent(this, api.timeshiftUrl(item.id, start, minutes), "${ch.name}  ·  ${p.title}"))
    }

    private fun playLive(row: Int) {
        val ch = channels.getOrNull(row) ?: return
        val index = zap.indexOfFirst { it.id == ch.best.id }.takeIf { it >= 0 } ?: zap.indexOfFirst { z -> ch.copies.any { it.id == z.id } }
        if (index < 0) return
        if (fromPlayer) {
            // The live player underneath switches to this channel when it comes back.
            Session.pendingChannel = index
            finish()
        } else {
            startActivity(PlayerActivity.liveIntent(this, index))
        }
    }

    // ---- The grid's questions ----

    override fun focused(row: Int, programme: Guide.Programme?) {
        if (row == shownRow && programme == shownProgramme) return
        showTop(row, programme)
    }

    override fun picked(row: Int, programme: Guide.Programme?) {
        val t = now()
        when {
            programme == null || (programme.start <= t && programme.end > t) -> playLive(row)
            programme.start > t -> toggleReminder(row, programme)
            canCatchUp(channels.getOrNull(row)?.let { itemOf(it) }, programme) -> catchUp(row, programme)
            else -> showToast(this, "This programme has ended and is not kept to watch again", Toast.LENGTH_SHORT)
        }
    }

    /** Hold OK: a programme still to come is reminded, or no longer; anything else is OK's own. */
    override fun held(row: Int, programme: Guide.Programme?) {
        if (programme != null && programme.start > now()) toggleReminder(row, programme)
    }

    override fun leaveTop() { jumps.getChildAt(0)?.requestFocus() }

    override fun need(rows: IntRange) {
        val wanted = rows.filter { it !in asked && it in channels.indices }
        if (wanted.isEmpty()) return
        asked += wanted
        for (i in wanted) if (logoAsked.add(i)) loadLogo(i)
        lifecycleScope.launch {
            for (i in wanted) {
                val ch = channels[i]
                var failed = false
                val list = withContext(Dispatchers.IO) {
                    runCatching {
                        // The provider's own guide, asked when stale (guide addresses are read by GuideSources).
                        if (!ch.guideId.startsWith("name:") && !GuideSources.owns(this@GuideActivity, ch.guideId) && guide.needsFetch(ch.guideId, 24)) {
                            val got = runCatching { api.fullEpg(ch.best.id) }.onFailure { failed = true }.getOrDefault(emptyList())
                            if (got.isNotEmpty()) guide.put(ch.guideId, got.map { Guide.Programme(it.start, it.end, it.title, it.description, it.startText, it.hasArchive) })
                        }
                        guide.listing(ch.guideId, now() - 6 * 3600, now() + 3 * 86_400L)
                    }.getOrDefault(emptyList())
                }
                grid.rows.getOrNull(i)?.programmes = list
                grid.invalidate()
                // No answer: asked again in a minute when the row is still wanted (review 10 Dec: "No guide" stayed for the visit).
                if (failed) grid.postDelayed({ asked -= i }, 60_000)
                // The top follows the highlight, wherever it is (review 27 Nov: it showed "now" after a jump).
                if (i == grid.focusRow) grid.report()
            }
        }
    }

    private fun loadLogo(i: Int) {
        val url = channels.getOrNull(i)?.let { itemOf(it)?.image }?.takeIf { it.isNotBlank() } ?: return
        coil.Coil.imageLoader(this).enqueue(coil.request.ImageRequest.Builder(this).data(url).size(dp(96), dp(54)).target { d -> logos.put(i, d); grid.invalidate() }.build())
    }

    /** A logo that left the memory (only the last 120 are kept) is asked for again when its row comes back. */
    override fun logo(row: Int): Drawable? = logos.get(row) ?: run { if (logoAsked.add(row)) loadLogo(row); null }

    override fun kind(row: Int, p: Guide.Programme): GuideGridView.Kind? {
        val ch = channels.getOrNull(row) ?: return null
        return GuideKind.of(itemOf(ch)?.categoryId?.let { categoryNames[it] }, ch.name, p.title)
    }
}
