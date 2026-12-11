package com.osama.xtreamtv

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The top bar of the Movies and Series pages (`view_g_top_bar.xml`, the same file as Home's): the
 * clock, the tabs with this page's tab on, search, the quick menu, settings and the playlist.
 * Home wires its own (it has more to do there).
 *
 * A tab always leads to its page with Home right under it, however deep the screen it was pressed
 * on: Back from any page reaches Home in one or two presses, never through a pile of pages.
 */
class GlintTopBar(private val activity: AppCompatActivity, private val type: ContentType, private val search: Boolean = false) {

    companion object {
        /**
         * Premium pass pp1 (approved 18 Nov): deeper down a page the bar stays but goes quieter: the tabs 55% (this
         * page's own tab 90%), the buttons 50%, the mark, word and date 60%; back to full at the first row.
         */
        /**
         * Up on the top bar stays on it (owner, 28 Nov: on Movies, Up from the Movies tab went to an invisible spot on
         * the page, then Up again to the first poster). Nothing is above the bar.
         */
        fun stayOnUp(activity: android.app.Activity) {
            for (id in intArrayOf(R.id.tile_home, R.id.tile_movies, R.id.tile_series, R.id.tile_live, R.id.tile_search,
                    R.id.more_button, R.id.settings_button, R.id.playlist_chip)) activity.findViewById<View?>(id)?.nextFocusUpId = id
        }

        fun quietWhenDeep(activity: android.app.Activity) {
            val scroll = activity.findViewById<android.widget.ScrollView?>(R.id.home_scroll) ?: return
            val deepAt = (80 * activity.resources.displayMetrics.density).toInt()
            var quiet = false
            scroll.viewTreeObserver.addOnScrollChangedListener {
                val deep = scroll.scrollY > deepAt
                if (deep == quiet) return@addOnScrollChangedListener
                quiet = deep
                // A quiet tab or button is drawn once into a picture of its own and shown faded from it (TV trace, 8 Dec:
                // see-through, the eight were each drawn through an extra layer on every frame, a cost on every move down
                // a page). Looks the same. The picture goes when the bar is full again.
                fun fade(v: View?, a: Float, keep: Boolean = true) {
                    v ?: return
                    if (deep && keep) v.setLayerType(View.LAYER_TYPE_HARDWARE, null)
                    v.animate().alpha(if (deep) a else 1f).setDuration(if (deep) GlintMotion.TOP_BAR_QUIET_MS else GlintMotion.TOP_BAR_FULL_MS)
                        .withEndAction { if (!quiet && v.layerType != View.LAYER_TYPE_NONE) v.setLayerType(View.LAYER_TYPE_NONE, null) }.start()
                }
                activity.findViewById<ViewGroup?>(R.id.top_tabs)?.let { tabs ->
                    for (i in 0 until tabs.childCount) tabs.getChildAt(i).let { t -> fade(t, if (t.isActivated) 0.9f else 0.55f) }
                }
                // The approved values (18 Nov): buttons 50%, avatar 75%, date 60%, our mark (and its word) stay full.
                for (id in intArrayOf(R.id.tile_search, R.id.more_button, R.id.settings_button)) fade(activity.findViewById(id), 0.5f)
                fade(activity.findViewById(R.id.playlist_chip), 0.75f)
                fade(activity.findViewById(R.id.clock), 0.6f, keep = false)
            }
        }

        /** The date and time; with the sleep timer running, a moon and the minutes left after them. */
        fun clockText(context: android.content.Context): CharSequence {
            // Two lines (owner, 28 Nov, approved mock-up): the date small and grey above, the time below, white, at the
            // body size: the time is what is looked at. Settings > Look > Clock: 24 hours (default) or 12 hours.
            val now = Date()
            val date = SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(now)
            val time = SimpleDateFormat(if (Prefs(context).clock24) "HH:mm" else "h:mm a", Locale.getDefault()).format(now)
            val text = android.text.SpannableStringBuilder(date)
            text.setSpan(android.text.style.RelativeSizeSpan(0.82f), 0, date.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            text.setSpan(android.text.style.ForegroundColorSpan(0xFF969EAE.toInt()), 0, date.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            text.append('\n')
            val from = text.length
            text.append(time)
            // The sleep timer: a moon and the minutes left after the time.
            val left = GlintIdle.sleepTimerMinutesLeft()
            val moon = if (left > 0) androidx.core.content.ContextCompat.getDrawable(context, R.drawable.ic_g_moon)?.mutate() else null
            if (left > 0 && moon == null) text.append("      $left min")
            if (moon != null) {
                val size = (context.resources.getDimension(R.dimen.g_text_body) * 1.05f).toInt()
                moon.setBounds(0, 0, size, size)
                moon.setTint(0xFFF2F4F8.toInt())
                text.append("      ").append("m", android.text.style.ImageSpan(moon, android.text.style.ImageSpan.ALIGN_BASELINE), 0).append(" $left min")
            }
            text.setSpan(android.text.style.ForegroundColorSpan(0xFFF2F4F8.toInt()), from, text.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            return text
        }
    }

    private val clock: TextView = activity.findViewById(R.id.clock)
    private val tick = object : Runnable {
        override fun run() {
            clock.text = clockText(activity)
            clock.postDelayed(this, 20_000)
        }
    }

    /** This page's own tab (Up from the page's first control lands here). */
    val ownTab: Int = if (search) R.id.tile_search else when (type) { ContentType.SERIES -> R.id.tile_series; ContentType.LIVE -> R.id.tile_live; else -> R.id.tile_movies }

    init {
        fun still(v: View) {
            v.setTag(R.id.focus_fx, true)
            if (v is ViewGroup) for (i in 0 until v.childCount) still(v.getChildAt(i))
        }
        still(activity.findViewById(R.id.top_bar))
        val tint = androidx.core.content.ContextCompat.getColorStateList(activity, R.color.g_symbol_tint)
        for (id in intArrayOf(R.id.tile_search, R.id.more_button, R.id.settings_button)) {
            androidx.core.widget.ImageViewCompat.setImageTintList(activity.findViewById(id), tint)
        }
        activity.findViewById<View>(ownTab).isActivated = true
        quietWhenDeep(activity)
        stayOnUp(activity)
        ProviderNote.follow(activity)
        // On the Search page its button is lit in Royal, as a tab is on its own page (owner, 27 Nov); white
        // stays the highlight.
        if (search) activity.findViewById<android.widget.ImageView>(R.id.tile_search).apply {
            background = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(0xF2FFFFFF.toInt()) })
                addState(intArrayOf(), android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(activity.themeColor(R.attr.appAccent)) })
            }
            androidx.core.widget.ImageViewCompat.setImageTintList(this, android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(0xFF0B0D12.toInt(), activity.themeColor(R.attr.appOnAccent))))
        }
        val home = Intent(activity, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        // Every change of page is the same short fade (DESIGN.md, Polish): said here, where the
        // page is asked for; saying it only in the new page did not take on every way in.
        @Suppress("DEPRECATION")
        fun go(page: Intent) = PageFade.leave(activity, ownTab) { activity.startActivities(arrayOf(home, page)); activity.overridePendingTransition(0, 0) }
        activity.findViewById<View>(R.id.tile_home).apply {
            isFocusable = true
            setOnClickListener {
                // Back to Home: this page dims, Home comes up.
                PageFade.leave(activity, ownTab) {
                    activity.startActivity(home)
                    @Suppress("DEPRECATION")
                    activity.overridePendingTransition(0, 0)
                }
            }
        }
        activity.findViewById<View>(R.id.tile_movies).setOnClickListener {
            if (search || type != ContentType.MOVIE || activity !is CatalogActivity) go(CatalogActivity.intent(activity, ContentType.MOVIE))
        }
        activity.findViewById<View>(R.id.tile_series).setOnClickListener {
            if (type != ContentType.SERIES || activity !is CatalogActivity) go(CatalogActivity.intent(activity, ContentType.SERIES))
        }
        activity.findViewById<View>(R.id.tile_live).setOnClickListener {
            // Live TV (Glint, 26 Nov): its own page; the 2.x list stays only for the old ways in.
            if (activity !is LiveActivity) go(LiveActivity.intent(activity))
        }
        activity.findViewById<View>(R.id.tile_search).setOnClickListener { if (!search) activity.startActivity(Intent(activity, SearchActivity::class.java)) }
        activity.findViewById<View>(R.id.settings_button).setOnClickListener { PinLock.guardSettings(activity) { activity.startActivity(Intent(activity, SettingsActivity::class.java)) } }
        activity.findViewById<View>(R.id.more_button).setOnClickListener { QuickMenu.of(activity)?.toggle() }
        activity.findViewById<View>(R.id.playlist_chip).setOnClickListener {
            Session.clear()
            activity.startActivity(PlaylistsActivity.manageIntent(activity))
            activity.finishAffinity()
        }
        val prefs = Prefs(activity)
        prefs.activePlaylist?.let { p ->
            Appearance.bindAvatar(activity.findViewById(R.id.playlist_initial), prefs, p.id, p.name, letterSizeSp = 14f, emojiSizeSp = 16f)
        }
    }

    fun start() = tick.run()

    fun stop() { clock.removeCallbacks(tick) }
}
