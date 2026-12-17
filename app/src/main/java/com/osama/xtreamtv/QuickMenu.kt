package com.osama.xtreamtv

import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.widget.TextViewCompat
import androidx.lifecycle.lifecycleScope
import coil.load
import kotlinx.coroutines.launch

/**
 * The quick menu (Glint; this shape approved by the owner 2026-11-16, "do all and build it").
 *
 * A column on the right, under the menu button, on a screen darkened as one quiet tone that grows
 * deeper towards the column: no panel, no lines, no band. The dark runs to the very top; the
 * top bar's buttons stay bright on it and the menu button is lit.
 *  - "Continue watching": one card (Left and Right go through what is being watched);
 *  - then at most [LINES] lines in groups parted by space alone: what this page offers (Movies and
 *    Series: Sort, Filter), what is for now (sleep timer, guide, search, playlist), upkeep
 *    (refresh, updates, mark a problem, settings, share).
 * Every line that has something to say says it on the right ("A to Z", "Off", "3 h ago").
 * Which lines, and their order inside a group: Settings > Quick menu ([QuickMenuRowsActivity]).
 * It always opens with the highlight on its first line (Up goes to the card). Back, Left, the menu
 * button or INFO again closes it.
 *
 * Made to be used by any browsing screen: the screen gives what only it can do through [Host].
 */
class QuickMenu(private val activity: AppCompatActivity, private val host: Host) {

    interface Host {
        /** Play what Continue watching has first. */
        fun resume(entry: WatchEntry)
        fun refreshLists()
        fun openGuide()
        fun switchPlaylist()
        fun openSearch()
    }

    class Option(val key: String, val name: String, val symbol: Int)

    /** An option only this page has (Movies and Series: Sort, Filter): shown first, above the usual ones. */
    /**
     * An option only this page has. [stays]: OK acts and the menu stays open, its line saying the new
     * state ([statusNow]): Sort steps through the orders while the list changes behind (owner,
     * 2026-11-17: "what if I don't want the newest").
     */
    class PageOption(val name: String, val symbol: Int, val status: String = "", val stays: Boolean = false,
                     val statusNow: (() -> String)? = null, val run: () -> Unit)

    interface Page {
        fun quickOptions(): List<PageOption>
        /** The menu opens: the page notes where the highlight is. */
        fun quickOpening() {}
        /** The menu closed and the highlight could not go back where it was: the page puts it back. */
        fun quickFocusLost() {}
        /** The menu closes: true when the page puts the highlight somewhere itself (a new order starts at its top). */
        fun quickReturn(): Boolean = false
    }

    companion object {
        /** The column's width: about a quarter of the screen, as in the approved drawing. */
        private const val PANEL_DP = 288
        /** Lines at most (the card apart): more than this stops being quick. */
        const val LINES = 8
        /** The lines that are about now; the others are upkeep. */
        private val NOW = setOf("sleep", "guide", "search", "playlists")
        const val MAIN = 5
        const val MORE = 3

        /** Every option the menu can show, in the first order. */
        val OPTIONS = listOf(
            Option("sleep", "Sleep timer", R.drawable.ic_g_moon),
            Option("guide", "TV guide", R.drawable.ic_g_guide),
            Option("refresh", "Refresh lists", R.drawable.ic_g_refresh),
            Option("updates", "Updates", R.drawable.ic_g_download),
            Option("mark", "Mark a problem", R.drawable.ic_g_flag),
            Option("settings", "Settings", R.drawable.ic_g_settings),
            Option("playlists", "Switch playlist", R.drawable.ic_g_user),
            Option("search", "Search", R.drawable.ic_g_search),
            Option("share", "Share report", R.drawable.ic_g_share),
        )
        val KEYS = OPTIONS.map { it.key }

        /** Not in the menu until added in Settings. */
        val OFF_AT_FIRST = setOf("playlists", "search", "share")

        fun option(key: String) = OPTIONS.first { it.key == key }

        // ---- On every page ----

        private val menus = java.util.WeakHashMap<android.app.Activity, QuickMenu>()

        /** The menu has been drawn once in this run of the app ([warm]). */
        private var warmed = false

        /** A screen with its own way of doing things (Home reloads its rows) gives its own menu. */
        fun register(activity: AppCompatActivity, menu: QuickMenu) { menus[activity] = menu; forgetWhenClosed(activity) }

        /** A menu holds its page, so the page is let go when it closes (it was kept for ever, with its rows and pictures). */
        private fun forgetWhenClosed(activity: AppCompatActivity) {
            activity.lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
                override fun onDestroy(owner: androidx.lifecycle.LifecycleOwner) { menus.remove(activity) }
            })
        }

        /** The page's menu; none where there is no playlist yet, and none over the player (it has its own). */
        fun of(activity: AppCompatActivity): QuickMenu? {
            if (activity is PlayerActivity || activity is PlaylistsActivity || activity is LoginActivity) return null
            if (activity.isDestroyed) return menus[activity]
            return menus[activity] ?: QuickMenu(activity, EveryPage(activity)).also { menus[activity] = it; forgetWhenClosed(activity) }
        }

        /**
         * A key on any page: INFO (a short press) opens or closes the menu; while it is open it takes
         * the keys it uses. True when the key was used here.
         */
        fun handleKey(activity: AppCompatActivity, event: KeyEvent): Boolean {
            val open = menus[activity]?.takeIf { it.isOpen }
            if (event.keyCode == KeyEvent.KEYCODE_INFO) {
                val menu = open ?: of(activity) ?: return false
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled && event.eventTime - event.downTime < 600) menu.toggle()
                return true
            }
            return open?.onKey(event) ?: false
        }

        /** What the menu does on a page that has nothing of its own to add. */
        private class EveryPage(private val activity: AppCompatActivity) : Host {
            private val api get() = Session.api(activity)
            override fun resume(entry: WatchEntry) { api?.let { activity.resumeWatching(entry, it) } }
            override fun refreshLists() {
                api?.refreshListsNow()
                showToast(activity, "Checking the provider for newer lists", android.widget.Toast.LENGTH_SHORT)
            }
            override fun openGuide() {
                val api = api ?: return
                activity.lifecycleScope.launch {
                    val channels = runCatching { Session.all(api, ContentType.LIVE) }.getOrDefault(emptyList())
                    if (channels.isEmpty()) { showToast(activity, "No channels to show", android.widget.Toast.LENGTH_SHORT); return@launch }
                    Session.zapList = channels
                    Session.zapTitle = "All channels"
                    activity.startActivity(GuideActivity.intent(activity, 0, fromPlayer = false))
                }
            }
            override fun switchPlaylist() = activity.startActivity(PlaylistsActivity.manageIntent(activity))
            override fun openSearch() = activity.startActivity(Intent(activity, SearchActivity::class.java))
        }

        /** When a menu last closed (the Filter panel opening from it keeps the dark on). */
        @Volatile var lastClosedAt = 0L

        /** Minutes the Sleep timer steps through with each OK. */
        private val SLEEP_STEPS = listOf(0, 30, 60, 90, 120)
    }

    private val prefs = Prefs(activity)
    private var root: FrameLayout? = null
    private var focusBefore: View? = null

    val isOpen get() = root != null

    private fun dp(v: Int) = (v * activity.resources.displayMetrics.density).toInt()

    fun toggle() { if (isOpen) close() else open() }

    /**
     * pp9 (TV, 9 Dec): the first opening waited about 0.45 s while the TV drew the menu's shapes for the first time
     * (later openings were smooth). Once, on a quiet moment, the menu is drawn unseen (0.4 % visible, no highlight
     * can reach it) and taken away two frames later, so that first drawing is done before anyone asks for it.
     */
    fun warm(tries: Int = 0) {
        if (warmed || isOpen || activity.isFinishing || activity.isDestroyed) return
        // Not in front yet (the start's hand-off): a little later.
        if (!activity.hasWindowFocus()) { if (tries < 10) activity.window.decorView.postDelayed({ warm(tries + 1) }, 3_000L); return }
        warmed = true
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintSpeed", "quick menu: drawn once unseen (try $tries)")
        val content = activity.findViewById<ViewGroup>(android.R.id.content)
        val scrim = FrameLayout(activity).apply {
            background = dimming()
            alpha = 0.004f
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        content.addView(scrim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val panel = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        scrim.addView(panel, FrameLayout.LayoutParams(dp(PANEL_DP), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.RIGHT).apply { rightMargin = dp(38); topMargin = dp(90) })
        runCatching { fill(panel) }
        resumeBox = null
        resumeCount = null
        val frames = android.view.Choreographer.getInstance()
        frames.postFrameCallback { frames.postFrameCallback { frames.postFrameCallback { content.removeView(scrim) } } }
    }

    fun open() {
        if (isOpen) return
        val content = activity.findViewById<ViewGroup>(android.R.id.content)
        focusBefore = activity.currentFocus
        (activity as? Page)?.quickOpening()
        val origin = IntArray(2).also { content.getLocationInWindow(it) }
        val bar = activity.findViewById<View?>(R.id.top_bar)?.takeIf { it.isShown && it.height > 0 }
        val top = bar?.let { b -> IntArray(2).also { b.getLocationInWindow(it) }[1] - origin[1] + b.height + dp(12) } ?: dp(30)
        val scrim = FrameLayout(activity).apply {
            isClickable = true
            background = dimming()
            alpha = 0f
        }
        content.addView(scrim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // The top bar's buttons stay bright on the dark, and the menu button is lit: the dark is
        // one piece to the very top (a clear strip for the bar read as a band: owner, 2026-11-16).
        for (id in intArrayOf(R.id.tile_search, R.id.more_button, R.id.settings_button, R.id.playlist_chip)) {
            val v = activity.findViewById<View?>(id)?.takeIf { it.isShown && it.width > 0 && it.height > 0 } ?: continue
            val at = IntArray(2).also { v.getLocationInWindow(it) }
            val copy = ImageView(activity)
            if (id == R.id.more_button) {
                copy.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFFFFFFFF.toInt()) }
                copy.setImageResource(R.drawable.ic_g_menu)
                copy.imageTintList = android.content.res.ColorStateList.valueOf(0xFF0B0C10.toInt())
                copy.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, v.paddingBottom)
            } else runCatching {
                val picture = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888)
                v.draw(android.graphics.Canvas(picture))
                copy.setImageBitmap(picture)
            }
            scrim.addView(copy, FrameLayout.LayoutParams(v.width, v.height).apply { leftMargin = at[0] - origin[0]; topMargin = at[1] - origin[1] })
        }
        val panel = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        scrim.addView(panel, FrameLayout.LayoutParams(dp(PANEL_DP), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.RIGHT).apply { rightMargin = dp(38); topMargin = top })
        root = scrim
        this.panel = panel
        fill(panel)
        content.viewTreeObserver.addOnGlobalFocusChangeListener(keepInside)
        // A little longer than before: the TV drew only three frames of a 0.24 s slide (measured).
        scrim.animate().alpha(1f).setDuration(GlintMotion.MENU_SCRIM_IN).start()
        // It slides in from the side it lives on.
        panel.translationX = dp(48).toFloat()
        panel.animate().translationX(0f).setDuration(GlintMotion.MENU_IN).setInterpolator(GlintMotion.ARRIVE).start()
        // pp8 (to try on the TV): the lines follow one by one, top to bottom. Full look only; a key moves on at once
        // (only the look waits, the highlight is already there).
        if (!Look.isLightDevice(activity)) for (i in 0 until panel.childCount) panel.getChildAt(i).apply {
            alpha = 0f
            translationX = dp(GlintMotion.MENU_LINE_DP.toInt()).toFloat()
            animate().alpha(1f).translationX(0f).setStartDelay(i * GlintMotion.MENU_LINE_STEP)
                .setDuration(GlintMotion.MENU_LINE_IN).setInterpolator(GlintMotion.SETTLE).start()
        }
        GlintSound.muted = false
    }

    private var panel: LinearLayout? = null

    private fun inMenu(v: View): Boolean { var p: View? = v; while (p != null) { if (p === panel) return true; p = p.parent as? View }; return false }

    /**
     * While the menu is open the highlight stays in it. A page still filling its rows behind it (Home in its
     * first seconds, or after newer lists arrive) puts the highlight back on its own card otherwise: the owner
     * saw Home's first row light up under the open menu (11 Dec).
     */
    private val keepInside = android.view.ViewTreeObserver.OnGlobalFocusChangeListener { old, new ->
        val column = panel ?: return@OnGlobalFocusChangeListener
        if (new == null || inMenu(new)) return@OnGlobalFocusChangeListener
        val back = old?.takeIf { inMenu(it) && it.isFocusable } ?: (0 until column.childCount).map { column.getChildAt(it) }.firstOrNull { it.isFocusable }
        column.post { if (panel === column && activity.currentFocus?.let { inMenu(it) } != true) back?.requestFocus() }
    }

    /**
     * The dark over the screen: one quiet tone over the whole page, growing deeper in a long soft
     * edge towards the column on the right. No step anywhere, top to bottom the same. One small
     * picture, stretched.
     */
    private fun dimming(): android.graphics.drawable.Drawable {
        val w = 96
        val pixels = IntArray(w * 2)
        for (x in 0 until w) {
            val t = ((x.toFloat() / (w - 1) - 0.22f) / 0.50f).coerceIn(0f, 1f)
            val soft = t * t * (3 - 2 * t)
            val color = ((255 * (0.56f + 0.38f * soft)).toInt() shl 24) or 0x05060A
            pixels[x] = color
            pixels[w + x] = color
        }
        val bitmap = android.graphics.Bitmap.createBitmap(pixels, w, 2, android.graphics.Bitmap.Config.ARGB_8888)
        return android.graphics.drawable.BitmapDrawable(activity.resources, bitmap).apply { isFilterBitmap = true }
    }

    /** [animated]: the column slides back to the right and the dark lifts (0.18 s) instead of vanishing at once. */
    fun close(animated: Boolean = false) {
        val view = root ?: return
        activity.findViewById<ViewGroup>(android.R.id.content).viewTreeObserver.removeOnGlobalFocusChangeListener(keepInside)
        lastClosedAt = android.os.SystemClock.uptimeMillis()
        val column = panel
        root = null
        panel = null
        resumeBox = null
        resumeCount = null
        // The highlight goes back BEFORE the menu is taken away. (Taking it away first sent the
        // highlight to the page's first button for a moment, and the page slid to its top and back:
        // the "jump" and the lost highlight of 17 Nov.) If that poster is gone, the page finds the place.
        val was = focusBefore
        focusBefore = null
        val page = activity as? Page
        if (page?.quickReturn() != true) {
            val back = was?.takeIf { it.isAttachedToWindow && it.isShown }?.requestFocus() == true
            if (!back) page?.quickFocusLost()
        }
        // Nothing in the leaving menu can take the highlight again.
        (view as? ViewGroup)?.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        if (animated) {
            view.isClickable = false
            column?.animate()?.translationX(dp(48).toFloat())?.setDuration(GlintMotion.MENU_OUT)?.setInterpolator(GlintMotion.LEAVE)?.start()
            view.animate().alpha(0f).setDuration(GlintMotion.MENU_OUT).withEndAction { (view.parent as? ViewGroup)?.removeView(view) }.start()
        } else (view.parent as? ViewGroup)?.removeView(view)
    }

    /** The lines shown, as the owner ordered them in Settings; [room] of them at most. */
    private fun shown(room: Int = LINES): List<String> = prefs.quickMenuOrder.filter { it !in prefs.quickMenuHidden }.take(room.coerceAtLeast(0))

    private fun fill(panel: LinearLayout) {
        panel.removeAllViews()
        val label = activity.resources.getDimension(R.dimen.g_text_label)
        // Everything being watched, the last one first: Left and Right on the card choose among them.
        // One per film or series, as Home's row groups them (TV 4 Dec: "1 of 4" beside a row of 3 cards: two copies of
        // one title were counted twice). The library is asked only once it is in memory (this runs on the screen's thread).
        val watching = (prefs.continueWatching(ContentType.MOVIE) + prefs.continueWatching(ContentType.SERIES)).sortedByDescending { it.updated }
        val names = HashMap<String, Pair<String, Int?>>()
        resumeEntries = ContinueRow.onePerWork(watching) { ContinueRow.workOf(it, Ratings.loaded, names) }.map { it.shown }.take(12)
        resumeAt = 0
        var resumeCard: View? = null
        if (resumeEntries.isNotEmpty()) {
            val head = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(4), 0, dp(4), dp(8)) }
            head.addView(TextView(activity).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_PX, label)
                text = "Continue watching"
                setTextColor(0xB3FFFFFF.toInt())
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            head.addView(TextView(activity).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_PX, label)
                setTextColor(0xB3FFFFFF.toInt())
                resumeCount = this
            })
            panel.addView(head)
            resumeCard = resumeCard()
            panel.addView(resumeCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(110)).apply { bottomMargin = dp(20) })
        }
        val rows = ArrayList<View>()
        pageRuns.clear()
        // Three groups, parted by space alone: this page, now, upkeep.
        // A tablet or a phone has Downloads here, first (a TV never has this line).
        val downloads = if (Device.isTouch(activity)) listOf(PageOption("Downloads", R.drawable.ic_g_download) {
            activity.startActivity(android.content.Intent(activity, DownloadsActivity::class.java)) }) else emptyList()
        val own = (downloads + (activity as? Page)?.quickOptions().orEmpty()).take(LINES)
        // Settings is always the menu's last line, on every page, whatever else is shown (owner, 2026-11-17).
        val keys = shown(LINES).filter { it != "settings" }.take((LINES - own.size - 1).coerceAtLeast(0)) + "settings"
        val groups = listOf(
            own.mapIndexed { i, o -> pageRuns["page:$i"] = o.run; pageOptions["page:$i"] = o; row(Option("page:$i", o.name, o.symbol), o.status) },
            keys.filter { it in NOW }.map { row(option(it)) },
            keys.filter { it !in NOW }.map { row(option(it)) },
        ).filter { it.isNotEmpty() }
        for ((g, group) in groups.withIndex()) for ((i, view) in group.withIndex()) {
            rows.add(view)
            panel.addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = if (i == 0 && g > 0) dp(19) else dp(1) })
        }
        // The highlight opens on the first line, every time; Up from there is the card.
        val first = rows.firstOrNull() ?: resumeCard
        panel.post { first?.requestFocus() }
    }

    private var resumeCount: TextView? = null

    private var resumeEntries: List<WatchEntry> = emptyList()
    private var resumeAt = 0
    private var resumeBox: FrameLayout? = null

    /**
     * What is being watched: the title's picture across the card, its logo (as on Home) or name, the
     * episode, the time left, how far in. With several titles, Left and Right go through them
     * (owner, 2026-11-15) and the card says which one of how many.
     */
    private fun resumeCard(): View = FrameLayout(activity).apply {
        tag = "resume"
        isFocusable = true
        isClickable = true
        setTag(R.id.focus_fx, true)
        clipToOutline = true
        outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(v: View, o: android.graphics.Outline) = o.setRoundRect(0, 0, v.width, v.height, dp(18).toFloat())
        }
        setBackgroundColor(0x1FFFFFFF)
        resumeBox = this
        setOnFocusChangeListener { v, has -> v.findViewWithTag<View>("ring")?.visibility = if (has) View.VISIBLE else View.INVISIBLE }
        setOnClickListener { resumeEntries.getOrNull(resumeAt)?.let { e -> close(); host.resume(e) } }
        showResume()
    }

    /** The card's content for the title at [resumeAt]. */
    private fun showResume() {
        val box = resumeBox ?: return
        val entry = resumeEntries.getOrNull(resumeAt) ?: return
        val focused = box.hasFocus()
        box.removeAllViews()
        val context = activity
        val picture = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        box.addView(picture, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // The title's wide picture and logo when the TV knows them (the same as Home's), else its poster and name.
        val item = StreamItem(entry.type, entry.key, entry.title, entry.image, null, entry.ext, null, null, ratingId = entry.seriesId ?: entry.id)
        val art = TitleArt.knownArt(activity, item)
        picture.load(art?.backdropUrl ?: entry.image)
        box.addView(View(context).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x33080A0E, 0xE6080A0E.toInt()))
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val label = context.resources.getDimension(R.dimen.g_text_label)
        resumeCount?.text = if (resumeEntries.size > 1) "${resumeAt + 1} of ${resumeEntries.size}" else ""
        val words = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), 0, dp(18), dp(14)) }
        val line = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM }
        // Beside the name or the logo: only the episode ("S1 E4"), not the title again.
        // Always said the same way, "S1 · E1", whatever the file was called ("s01e01": owner, 21 Nov).
        val episode = entry.subtitle?.let { sub -> Regex("S0*([0-9]+)[ .]*E0*([0-9]+)", RegexOption.IGNORE_CASE).find(sub)?.let { "S${it.groupValues[1]} · E${it.groupValues[2]}" } ?: sub.substringBefore("  ") }
        val name = TextView(context).apply {
            TextViewCompat.setTextAppearance(this, R.style.GText_Body)
            text = TextRules.line(listOfNotNull(entry.title, episode))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(0xFFF2F4F8.toInt())
        }
        val logo = ImageView(context).apply {
            adjustViewBounds = true
            maxHeight = dp(30)
            maxWidth = dp(170)
            scaleType = ImageView.ScaleType.FIT_START
            visibility = View.GONE
        }
        line.addView(logo, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(10) })
        line.addView(name, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        art?.logoUrl?.let { url ->
            logo.load(url) {
                // The logo in: it stands for the name, and only the episode stays as words.
                listener(onSuccess = { _, _ -> logo.visibility = View.VISIBLE; name.text = episode.orEmpty() })
            }
        }
        line.addView(TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, label)
            text = entry.progressText()
            setTextColor(0xCCFFFFFF.toInt())
            setPadding(dp(10), 0, 0, 0)
        })
        words.addView(line)
        val fraction = entry.progressFraction()
        if (fraction >= 0f) words.addView(FrameLayout(context).apply {
            background = GradientDrawable().apply { cornerRadius = dp(2).toFloat(); setColor(0x4DFFFFFF) }
            addView(View(context).apply {
                background = GradientDrawable().apply { cornerRadius = dp(2).toFloat(); setColor(0xFFFFFFFF.toInt()) }
                // Approved animation 7 (2026-11-18): when the card first appears, its progress line grows
                // from the start to where you stopped (0.6 s, slowing at the end); once per opening of the
                // menu, never on every highlight. Smooth (light) TVs show it at once.
                val now = android.os.SystemClock.uptimeMillis()
                val full = ((dp(PANEL_DP) - dp(36)) * fraction).toInt().coerceAtLeast(dp(4))
                if (!Look.isLightDevice(context) && now - lastProgressFill > 3_000) {
                    lastProgressFill = now
                    val bar = this
                    android.animation.ValueAnimator.ofInt(dp(4), full).apply {
                        startDelay = GlintMotion.MENU_BAR_WAIT; duration = GlintMotion.BAR_FILL
                        interpolator = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)
                        addUpdateListener { a -> bar.layoutParams?.let { lp -> lp.width = a.animatedValue as Int; bar.layoutParams = lp } }
                        // Starts short (the menu is still sliding in), then grows.
                        bar.post { bar.layoutParams?.let { lp -> lp.width = dp(4); bar.layoutParams = lp }; start() }
                    }
                }
            }, FrameLayout.LayoutParams(((dp(PANEL_DP) - dp(36)) * fraction).toInt().coerceAtLeast(dp(4)), ViewGroup.LayoutParams.MATCH_PARENT))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)).apply { topMargin = dp(6) })
        box.addView(words, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        // The highlight: a white ring (a card's highlight).
        box.addView(View(context).apply {
            tag = "ring"
            background = GradientDrawable().apply { cornerRadius = dp(18).toFloat(); setColor(0); setStroke(dp(2), 0xFFFFFFFF.toInt()) }
            visibility = if (focused) View.VISIBLE else View.INVISIBLE
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    /** One option: its symbol and name, and on the right what it stands at; white when highlighted. */
    private fun row(o: Option, says: String? = null): View = LinearLayout(activity).apply {
        tag = o.key
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isFocusable = true
        isClickable = true
        // Its own highlight (white, dark words): none of the app's general glow under it.
        setTag(R.id.focus_fx, true)
        minimumHeight = dp(40)
        setPadding(dp(16), dp(6), dp(18), dp(6))
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { cornerRadius = dp(999).toFloat(); setColor(0xF2FFFFFF.toInt()) })
            addState(intArrayOf(), GradientDrawable().apply { cornerRadius = dp(999).toFloat(); setColor(0) })
        }
        val colors = ContextCompat.getColorStateList(context, R.color.g_pill_text)
        addView(ImageView(context).apply {
            setImageResource(o.symbol)
            imageTintList = colors
            isDuplicateParentStateEnabled = true
        }, LinearLayout.LayoutParams(dp(19), dp(19)).apply { rightMargin = dp(14) })
        addView(TextView(context).apply {
            TextViewCompat.setTextAppearance(this, R.style.GText_Body)
            // On a title's page the problem to mark is that title's.
            text = if (o.key == "mark" && (activity is TitleActivity || activity is MissingTitleActivity)) "Problem with this title" else o.name
            maxLines = 1
            isDuplicateParentStateEnabled = true
            setTextColor(colors)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        // Settings: the same notification dot as the gear button in the top bar (red, yellow or blue),
        // when there is something to look at. Worked out off the screen's thread.
        if (o.key == "settings") {
            val dot = View(context).apply { visibility = View.GONE }
            addView(dot, LinearLayout.LayoutParams(dp(9), dp(9)).apply { rightMargin = dp(4) })
            activity.lifecycleScope.launch {
                val color = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { Diag.dotColor() }.getOrNull() } ?: return@launch
                dot.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
                dot.visibility = View.VISIBLE
            }
        }
        addView(TextView(context).apply {
            tag = "status"
            setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.g_text_label))
            isDuplicateParentStateEnabled = true
            setTextColor(colors)
            alpha = 0.7f
            text = says ?: status(o.key)
            // The lists' age is read from storage: off the screen's thread, the words follow a moment later.
            if (says == null && o.key == "refresh") {
                val line = this
                val api = Session.api(activity)
                if (api != null) kotlin.concurrent.thread(name = "lists-age") {
                    val words = age(runCatching { api.listsSavedAt() }.getOrDefault(0L))
                    line.post { if (line.text.toString() != words) line.text = words }
                }
            }
        })
        setOnClickListener { press(o.key, this) }
    }

    private fun status(key: String): String = when (key) {
        "sleep" -> GlintIdle.sleepTimerMinutesLeft().let { if (it <= 0) "Off" else "$it min" }
        // How old the lists are.
        "refresh" -> age(Session.api(activity)?.listsSavedAtKnown() ?: 0L)
        else -> ""
    }

    private fun age(at: Long): String {
        if (at <= 0) return ""
        val min = (System.currentTimeMillis() - at) / 60_000
        return when { min < 2 -> "Just now"; min < 60 -> "$min min ago"; min < 48 * 60 -> "${min / 60} h ago"; else -> "${min / 1440} days ago" }
    }

    private val pageRuns = HashMap<String, () -> Unit>()
    private val pageOptions = HashMap<String, PageOption>()

    private fun press(key: String, row: View) {
        pageOptions[key]?.takeIf { it.stays }?.let { o ->
            o.run()
            row.findViewWithTag<TextView>("status")?.text = o.statusNow?.invoke() ?: ""
            return
        }
        // Another panel takes over (Filter): the menu slides away as it comes in.
        pageRuns[key]?.let { run -> close(animated = true); run(); return }
        when (key) {
            // Each OK steps the timer on; the menu stays, so the choice is seen.
            "sleep" -> {
                val left = GlintIdle.sleepTimerMinutesLeft()
                val next = SLEEP_STEPS.firstOrNull { it > left + 1 } ?: 0
                GlintIdle.setSleepTimer(next)
                row.findViewWithTag<TextView>("status")?.text = status("sleep")
                // Beside the clock too, at once.
                activity.findViewById<TextView?>(R.id.clock)?.text = GlintTopBar.clockText(activity)
            }
            "guide" -> { close(); host.openGuide() }
            // In place: the menu stays and the line says what is happening.
            "refresh" -> {
                val was = Session.listsVersion
                host.refreshLists()
                val says = row.findViewWithTag<TextView>("status")
                says?.text = "Checking\u2026"
                val began = android.os.SystemClock.uptimeMillis()
                val watch = object : Runnable {
                    override fun run() {
                        if (!isOpen || says == null || !says.isAttachedToWindow) return
                        // A newer list arrived; or every check ended with nothing newer (or no answer: the saved lists stay).
                        when {
                            Session.listsVersion != was -> says.text = "Just now"
                            android.os.SystemClock.uptimeMillis() - began > 3_000 && !XtreamApi.refreshingLists() -> says.text = "Nothing newer"
                            else -> says.postDelayed(this, 700)
                        }
                    }
                }
                says?.postDelayed(watch, 700)
            }
            "updates" -> { close(); Updates.checkNow(activity, activity.lifecycleScope) }
            "mark" -> { close(); DiagUi.mark("the quick menu", activity) }
            "settings" -> { close(); PinLock.guardSettings(activity) { activity.startActivity(Intent(activity, SettingsActivity::class.java)) } }
            "playlists" -> { close(); host.switchPlaylist() }
            "search" -> { close(); host.openSearch() }
            "share" -> { close(); DiagUi.shareFlow(activity) }
        }
    }

    /** A key while the menu is open: true when it was used here. Back or Left closes; nothing reaches the screen behind. */
    fun onKey(event: KeyEvent): Boolean {
        if (!isOpen) return false
        // On the Resume card with several titles: Left and Right choose which one.
        if (resumeEntries.size > 1 && resumeBox?.hasFocus() == true &&
            (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT || event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                val to = (resumeAt + if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1).coerceIn(0, resumeEntries.size - 1)
                if (to != resumeAt) { resumeAt = to; showResume() }
                else if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT && event.repeatCount == 0) close()
            }
            return true
        }
        when (event.keyCode) {
            // It lives on the right: Left leaves it, as Back does.
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_INFO -> {
                if (event.action == KeyEvent.ACTION_UP) close(animated = true)
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> return true
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (event.action != KeyEvent.ACTION_DOWN) return true
                // Up and Down stay inside the menu, and stop at its ends.
                val panel = panel ?: return true
                val stops = (0 until panel.childCount).map { panel.getChildAt(it) }.filter { it.isFocusable }
                val at = stops.indexOf(activity.currentFocus)
                stops.getOrNull(at + if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP) -1 else 1)?.requestFocus()
                return true
            }
        }
        return false
    }
}

/** When the Continue watching card last filled its progress line (animation 7: once per opening). */
@Volatile private var lastProgressFill = 0L
