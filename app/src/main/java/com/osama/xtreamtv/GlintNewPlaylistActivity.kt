package com.osama.xtreamtv

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.TextViewCompat

/**
 * "Getting your new playlist ready" (owner approved 6 Dec 2026, mock-ups np-a..d with all 11 suggestions): after a
 * playlist is added on a TV with a family library code. Steps on the left (playlist read, matched from your library,
 * downloading the new ones, Home first), three plain numbers (already in your library, new to this TV, not known yet),
 * the person's own posters filling the wall on the right as the library code page does.
 * - Nothing missing: no download, the main button at once, Home by itself after 10 s (np-b).
 * - Above 5 MB: asks first, "Download now" / "Later, on Wi-Fi" (np-c).
 * - No internet / not enough room: one way forward each; known titles never wait (np-d).
 * The work is [NewPlaylistJob]: it goes on when the page is left, and stops while a film plays.
 */
class GlintNewPlaylistActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(Look.wrap(newBase))

    companion object {
        fun intent(context: Context): Intent = Intent(context, GlintNewPlaylistActivity::class.java)
        /** Nothing missing: Home opens by itself after this long (np-b). */
        const val AUTO_HOME_MS = 10_000L
    }

    private lateinit var left: LinearLayout
    private lateinit var right: LinearLayout
    private var footer: TextView? = null
    private var stepsBox: LinearLayout? = null
    private var tilesBox: LinearLayout? = null
    private var actionBox: LinearLayout? = null
    private var progressFill: View? = null
    private var progressTrack: FrameLayout? = null
    private var mainButton: TextView? = null
    private val wall = ArrayList<ImageView>()
    private val wallOrder = intArrayOf(6, 0, 13, 9, 2, 11, 4, 14, 7, 1, 12, 5, 10, 3, 8)
    private var wallShown = 0
    private var nextPosterAt = 0L
    private var shown: NewPlaylistJob.Step? = null
    private var autoHome: Runnable? = null
    private val watch: (NewPlaylistJob.State) -> Unit = { show(it) }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun mb(bytes: Long) = if (bytes < 1_048_576) "%.1f MB".format(bytes / 1_048_576.0) else "${(bytes + 524_288) / 1_048_576} MB"
    private fun n(v: Int) = "%,d".format(v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Appearance.apply(this)
        val frame = FrameLayout(this).apply {
            val tv = android.util.TypedValue()
            if (theme.resolveAttribute(R.attr.appBackground, tv, true) && tv.resourceId != 0) setBackgroundResource(tv.resourceId)
        }
        val root = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(38), dp(28), dp(38), dp(48)) }
        frame.addView(root, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        footer = TextView(this).apply { TextViewCompat.setTextAppearance(this, R.style.GText_Label); textSize = 13f }
        frame.addView(footer, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply { rightMargin = dp(38); bottomMargin = dp(18) })
        left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.52f))
        root.addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.48f).apply { leftMargin = dp(24) })
        setContentView(frame)
        build()
        Diag.log("ui", "new playlist page opened")
        NewPlaylistJob.watchers.add(watch)
        if (NewPlaylistJob.state.step == NewPlaylistJob.Step.IDLE || NewPlaylistJob.state.step == NewPlaylistJob.Step.READY) NewPlaylistJob.start(this)
        show(NewPlaylistJob.state)
    }

    override fun onDestroy() {
        NewPlaylistJob.watchers.remove(watch)
        pulse?.cancel(); pulse = null
        autoHome?.let { window.decorView.removeCallbacks(it) }
        super.onDestroy()
    }

    private fun text(parent: ViewGroup, s: CharSequence, style: Int, sizeSp: Float? = null, color: Int? = null, top: Int = 0): TextView =
        TextView(this).apply {
            TextViewCompat.setTextAppearance(this, style)
            text = s
            sizeSp?.let { textSize = it }
            color?.let { setTextColor(it) }
            parent.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) })
        }

    private fun panel(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(0x10FFFFFF); setStroke(dp(1), 0x22FFFFFF) }
        setPadding(dp(18), dp(14), dp(18), dp(14))
    }

    private fun build() {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        left.addView(row)
        text(row, "GLINT", R.style.GText_Body, 15f)
        text(row, "   Adding a playlist · step 2 of 2", R.style.GText_Label, 13f)
        text(left, "Getting your new playlist ready", R.style.GText_Display, 34f, top = 30)
        text(left, "Your family library already knows most of it. Only what is missing is downloaded.", R.style.GText_Body, 16f, themeColor(R.attr.appTextSecondary), 8).apply { maxWidth = dp(520) }
        stepsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        left.addView(stepsBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(22) })
        tilesBox = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        left.addView(tilesBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) })
        actionBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        left.addView(actionBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(22) })
        buildWall()
    }

    private fun buildWall() {
        right.removeAllViews(); wall.clear(); wallShown = 0; wallTried = 0; wallFilled = 0
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        right.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(80) })
        for (r in 0 until 3) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            grid.addView(row)
            for (c in 0 until 5) {
                val iv = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true; setBackgroundResource(R.drawable.bg_g_skeleton); setTag(R.id.g_skeleton, true) }
                row.addView(iv, LinearLayout.LayoutParams(0, dp(112), 1f).apply { if (c < 4) rightMargin = dp(10); bottomMargin = dp(10) })
                wall.add(iv)
            }
        }
        grid.post { for (iv in wall) if (iv.width > 0) iv.layoutParams = (iv.layoutParams as LinearLayout.LayoutParams).apply { height = iv.width * 3 / 2 }; grid.requestLayout() }
    }

    /** A step: 2 done (blue circle, tick), 1 now (ring with a dot), 0 next (dim ring). */
    private fun step(parent: LinearLayout, words: String, state: Int, green: Boolean = false): LinearLayout {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        parent.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) })
        val mark = FrameLayout(this)
        when (state) {
            2 -> {
                mark.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (green) 0xFF2EA062.toInt() else themeColor(R.attr.appAccent)) }
                mark.addView(ImageView(this).apply { setImageResource(R.drawable.ic_g_check); setColorFilter(0xFFFFFFFF.toInt()) }, FrameLayout.LayoutParams(dp(12), dp(12), Gravity.CENTER))
            }
            1 -> {
                mark.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(dp(2), 0xFFF2F4F8.toInt()) }
                mark.addView(View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFFF2F4F8.toInt()) } }, FrameLayout.LayoutParams(dp(7), dp(7), Gravity.CENTER))
            }
            else -> mark.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(dp(2), 0x55FFFFFF) }
        }
        val holder = FrameLayout(this)
        holder.addView(mark, FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER))
        val grown = kotlin.math.ceil(18 * GlintMotion.STEP_PULSE_GROW).toInt()
        row.addView(holder, LinearLayout.LayoutParams(dp(grown), dp(grown)).apply { rightMargin = dp(14 - (grown - 18) / 2) })
        if (state == 1 && pulse == null && !Look.isLightDevice(this)) {
            pulse = android.animation.ObjectAnimator.ofPropertyValuesHolder(mark,
                android.animation.PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, GlintMotion.STEP_PULSE_GROW), android.animation.PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, GlintMotion.STEP_PULSE_GROW),
                android.animation.PropertyValuesHolder.ofFloat(View.ALPHA, 1f, GlintMotion.STEP_PULSE_DIM)).apply {
                duration = GlintMotion.STEP_PULSE; repeatMode = android.animation.ValueAnimator.REVERSE; repeatCount = android.animation.ValueAnimator.INFINITE
                interpolator = GlintMotion.SOFT; start()
            }
        }
        text(row, words, R.style.GText_Body, 16f, if (state == 0) themeColor(R.attr.appTextSecondary) else 0xFFF2F4F8.toInt())
        return row
    }

    private fun tile(parent: LinearLayout, number: String, words: String, small: String, bar: Int) {
        val t = panel()
        parent.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(10) })
        val inner = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        t.addView(inner)
        inner.addView(View(this).apply { setBackgroundColor(bar) }, LinearLayout.LayoutParams(dp(3), ViewGroup.LayoutParams.MATCH_PARENT).apply { rightMargin = dp(12) })
        val words2 = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        inner.addView(words2)
        text(words2, number, R.style.GText_Title, 24f)
        text(words2, words, R.style.GText_Body, 14f, top = 4)
        text(words2, small, R.style.GText_Label, 12f, top = 2)
    }

    private fun show(s: NewPlaylistJob.State) {
        if (isFinishing) return
        val st = s.step
        val steps = stepsBox ?: return
        val firstTime = shown != st
        shown = st
        if (!firstTime && (st == NewPlaylistJob.Step.MATCHING || st == NewPlaylistJob.Step.DOWNLOADING)) { updateWorking(s); fillWall(s.posters); return }
        pulse?.cancel(); pulse = null
        steps.removeAllViews()
        tilesBox?.removeAllViews()
        if (firstTime) actionBox?.removeAllViews()
        val matched = st.ordinal >= NewPlaylistJob.Step.ASK.ordinal
        val nothingNew = matched && s.newFilms == 0 && st != NewPlaylistJob.Step.NO_INTERNET && st != NewPlaylistJob.Step.NO_ROOM
        when {
            st == NewPlaylistJob.Step.NO_INTERNET || st == NewPlaylistJob.Step.NO_ROOM -> { problem(s); fillWall(s.posters); return }
            nothingNew && (st == NewPlaylistJob.Step.READY || st == NewPlaylistJob.Step.HOME) -> {
                // np-b: every title already known.
                step(steps, if (s.unknown == 0) "Every title is already in your library" else "Everything known is already in your library", 2, green = true)
                text(steps, "${n(s.known)} titles matched · nothing to download", R.style.GText_Body, 15f, themeColor(R.attr.appTextSecondary)).apply { (layoutParams as LinearLayout.LayoutParams).leftMargin = dp(32) }
                if (s.unknown > 0) text(steps, "${n(s.unknown)} not known yet · checked again every day", R.style.GText_Label, 13f, top = 4).apply { (layoutParams as LinearLayout.LayoutParams).leftMargin = dp(32) }
                if (firstTime) {
                    homeButton(main = true)
                    autoHome = Runnable { if (!isFinishing) goHome() }.also { window.decorView.postDelayed(it, AUTO_HOME_MS) }
                    footer?.text = "Opens by itself after 10 seconds"
                }
                fillWall(s.posters); return
            }
        }
        step(steps, if (st == NewPlaylistJob.Step.READING) "Reading your playlist" else "Playlist read · ${n(s.titles)} titles", if (st == NewPlaylistJob.Step.READING) 1 else 2)
        val m = step(steps, if (matched) "Matched from your library · ${n(s.known)}" else "Matching with your library", when { matched -> 2; st == NewPlaylistJob.Step.MATCHING -> 1; else -> 0 })
        if (st == NewPlaylistJob.Step.MATCHING) { workingText = m.getChildAt(1) as? TextView; progressBar(steps, s) }
        val dl = when (st) {
            NewPlaylistJob.Step.ASK -> "Details for ${n(s.newFilms)} new titles"
            NewPlaylistJob.Step.DOWNLOADING -> "Downloading the new ones · ${mb(s.bytesDone)} of ${mb(s.bytesAll)}"
            else -> if (matched) "New ones downloaded · ${mb(s.bytesAll)}" else "Downloading the new ones"
        }
        val d = step(steps, dl, when (st) { NewPlaylistJob.Step.ASK, NewPlaylistJob.Step.DOWNLOADING -> 1; NewPlaylistJob.Step.HOME, NewPlaylistJob.Step.READY -> 2; else -> 0 })
        if (st == NewPlaylistJob.Step.DOWNLOADING) { workingText = d.getChildAt(1) as? TextView; progressBar(steps, s) }
        if (st != NewPlaylistJob.Step.ASK) step(steps, "Home first, then the rest", when (st) { NewPlaylistJob.Step.HOME -> 1; NewPlaylistJob.Step.READY -> 2; else -> 0 })
        if (matched && st != NewPlaylistJob.Step.ASK) tilesBox?.let { tb ->
            tile(tb, n(s.known), "Already in your library", "nothing to download", themeColor(R.attr.appAccent))
            tile(tb, n(s.newFilms), "New to this TV", "${mb(s.bytesAll)} of details", 0xFFF2F4F8.toInt())
            tile(tb, n(s.unknown), "Not known yet", "checked again every day", 0x55FFFFFF)
        }
        if (firstTime) when (st) {
            NewPlaylistJob.Step.ASK -> ask(s)
            NewPlaylistJob.Step.READY -> homeButton(main = true)
            else -> {
                homeButton(main = false)
                footer?.text = "You can leave this page: it carries on, and stops while a film plays"
            }
        }
        fillWall(s.posters)
    }

    private fun progressBar(parent: LinearLayout, s: NewPlaylistJob.State) {
        val track = FrameLayout(this).apply { background = GradientDrawable().apply { cornerRadius = dp(2).toFloat(); setColor(0x26FFFFFF) } }
        parent.addView(track, LinearLayout.LayoutParams(dp(300), dp(3)).apply { leftMargin = dp(32); topMargin = -dp(6); bottomMargin = dp(12) })
        val fill = View(this).apply { background = GradientDrawable().apply { cornerRadius = dp(2).toFloat(); setColor(0xFFF2F4F8.toInt()) } }
        val share = shareOf(s)
        track.addView(fill, FrameLayout.LayoutParams((dp(300) * share).toInt(), ViewGroup.LayoutParams.MATCH_PARENT))
        progressTrack = track; progressFill = fill
    }

    private var workingText: TextView? = null
    private var pulse: android.animation.Animator? = null

    private fun shareOf(s: NewPlaylistJob.State): Float = when (s.step) {
        NewPlaylistJob.Step.MATCHING -> if (s.titles > 0) s.done.toFloat() / s.titles else 0f
        else -> if (s.bytesAll > 0) s.bytesDone.toFloat() / s.bytesAll else 0f
    }.coerceIn(0f, 1f)

    /** The step working now: its words and bar move with the count (owner, 6 Dec: "Matching" looked stuck). */
    private fun updateWorking(s: NewPlaylistJob.State) {
        workingText?.text = if (s.step == NewPlaylistJob.Step.MATCHING) "Matching with your library · ${n(s.done)} of ${n(s.titles)}"
            else "Downloading the new ones · ${mb(s.bytesDone)} of ${mb(s.bytesAll)}"
        val track = progressTrack ?: return
        val fill = progressFill ?: return
        fill.layoutParams = (fill.layoutParams as FrameLayout.LayoutParams).apply { width = (dp(300) * shareOf(s)).toInt() }
        fill.requestLayout()
        track.invalidate()
    }

    private fun homeButton(main: Boolean) {
        val box = actionBox ?: return
        box.removeAllViews()
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        box.addView(row)
        val b = Glint.pill(this, "Continue to Home", main = main).apply { setOnClickListener { goHome() }; if (!main) alpha = 0.55f }
        row.addView(b)
        if (!main) text(row, "as soon as Home is filled", R.style.GText_Label, 13f).apply { (layoutParams as LinearLayout.LayoutParams).leftMargin = dp(16) }
        mainButton = b
        b.requestFocus()
    }

    /** np-c: above 5 MB, asked first. */
    private fun ask(s: NewPlaylistJob.State) {
        val box = actionBox ?: return
        box.removeAllViews()
        val card = panel()
        box.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        text(card, "About ${mb(s.bytesAll)} to download", R.style.GText_Title, 22f)
        text(card, "Larger than usual: this playlist has many titles your TV has not seen before.", R.style.GText_Body, 15f, themeColor(R.attr.appTextSecondary), 8).apply { maxWidth = dp(440) }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        box.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(18) })
        val now = Glint.pill(this, "Download now", main = true).apply { setOnClickListener { NewPlaylistJob.downloadNow(this@GlintNewPlaylistActivity) } }
        row.addView(now)
        row.addView(Glint.pill(this, "Later, on Wi-Fi").apply { setOnClickListener { NewPlaylistJob.later(); goHome() } },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(10) })
        footer?.text = "Later: the matched titles work now, the rest come with the daily update"
        now.requestFocus()
    }

    /** np-d: one way forward each; the known titles never wait. */
    private fun problem(s: NewPlaylistJob.State) {
        stepsBox?.removeAllViews(); tilesBox?.removeAllViews()
        val box = actionBox ?: return
        box.removeAllViews()
        val card = panel()
        box.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val first: TextView
        if (s.step == NewPlaylistJob.Step.NO_ROOM) {
            text(card, "Not enough room on this TV", R.style.GText_Title, 22f)
            text(card, "The new titles need about ${mb(s.bytesAll)}. Free up some space, or carry on without them.", R.style.GText_Body, 15f, themeColor(R.attr.appTextSecondary), 8).apply { maxWidth = dp(520) }
            first = Glint.pill(this, "Free up space", main = true).apply { setOnClickListener { openStorage() } }
            row.addView(first)
            row.addView(Glint.pill(this, "Continue to Home").apply { setOnClickListener { goHome() } }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(10) })
        } else {
            text(card, "No internet", R.style.GText_Title, 22f)
            val words = if (s.titles > 0 && s.known > 0) "${n(s.known)} titles are ready from your library. The ${n(s.newFilms)} new ones download when it is back."
                else "Your titles are ready to watch. Their details download when the internet is back."
            text(card, words, R.style.GText_Body, 15f, themeColor(R.attr.appTextSecondary), 8).apply { maxWidth = dp(520) }
            first = Glint.pill(this, "Continue to Home", main = true).apply { setOnClickListener { goHome() } }
            row.addView(first)
        }
        card.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(18) })
        footer?.text = ""
        first.requestFocus()
    }

    private var wallTried = 0
    private var wallFilled = 0

    /** Each poster that loads takes the next box (scattered order); one that fails gives its turn to the next. */
    private fun fillWall(posters: List<String>) {
        while (wallTried < posters.size && wallShown < wall.size) {
            val url = Tmdb.cardPosterUrl(posters[wallTried]) ?: run { wallTried++; null } ?: continue
            wallTried++; wallShown++
            coil.Coil.imageLoader(this).enqueue(coil.request.ImageRequest.Builder(this).data(url).target(
                onSuccess = { d ->
                    if (isFinishing || wallFilled >= wall.size) return@target
                    val iv = wall[wallOrder.getOrElse(wallFilled) { wallFilled }]
                    wallFilled++
                    val now = android.os.SystemClock.uptimeMillis()
                    val at = maxOf(now, nextPosterAt)
                    nextPosterAt = at + GlintMotion.POSTER_STAGGER
                    iv.postDelayed({
                        Glint.clearSkeleton(iv); iv.setImageDrawable(d); iv.alpha = 0f
                        iv.scaleX = GlintMotion.POSTER_GROW_FROM; iv.scaleY = GlintMotion.POSTER_GROW_FROM
                        iv.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(GlintMotion.POSTER_IN).setInterpolator(GlintMotion.SOFT).start()
                    }, at - now)
                },
                onError = { wallShown--; fillWall(posters) },
            ).build())
        }
    }

    private fun openStorage() {
        for (action in listOf(Settings.ACTION_INTERNAL_STORAGE_SETTINGS, Settings.ACTION_SETTINGS)) {
            try { startActivity(Intent(action)); return } catch (e: ActivityNotFoundException) { } catch (e: SecurityException) { }
        }
    }

    private fun goHome() {
        autoHome?.let { window.decorView.removeCallbacks(it) }; autoHome = null
        // Leaving before "Download now" is the same as "Later" (the hotspot rule: nothing big downloads unasked).
        if (NewPlaylistJob.state.step == NewPlaylistJob.Step.ASK) NewPlaylistJob.later()
        startActivity(Intent(this, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        finish()
        @Suppress("DEPRECATION") overridePendingTransition(R.anim.g_page_in, R.anim.g_page_out)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) { goHome(); return true }
        return super.onKeyDown(keyCode, event)
    }
}
