package com.osama.xtreamtv

import android.app.Activity
import android.content.pm.ActivityInfo
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ScrollView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.RecyclerView

/**
 * What a tablet or a phone needs on top of the TV screens (started 14 Dec 2026). Everything here asks
 * [Device] first and does nothing on a TV.
 */
object TouchUi {

    /**
     * In onCreate of every screen ([Look.applyBackground]): the whole glass is Glint's, as on a TV. Android's
     * status bar and its app bar come back with a swipe from the edge and leave again by themselves.
     */
    fun screen(activity: Activity) {
        if (!Device.isTouch(activity)) return
        // What was being downloaded goes on while the app is open.
        Downloads.kick(activity)
        // The page's top bar, once it is laid out: the way to Downloads, beside Search.
        activity.window.decorView.post { downloadsButton(activity) }
        // Either way up, never upright (the screens are the TV's).
        runCatching { activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE }
        val window = activity.window
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val decor = window.decorView
        fun hide() = WindowInsetsControllerCompat(window, decor).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        hide()
        // A list, the keyboard or another app in front brings the bars back: they go again when this screen is in front.
        decor.viewTreeObserver.addOnWindowFocusChangeListener { has -> if (has) hide() }
        // The TV's words in this device's own ([TouchWords]): looked at a moment after the screen draws something
        // new, at most once in that moment (waiting for the screen to settle left a line unchanged for seconds on a
        // page that keeps moving, such as the guide: 14 Dec).
        sayAsDevice(activity, decor)
    }

    /** A window over a page is a page of its own to Android: it gets this device's words too ("Room on this TV" stood on a tablet, 21 Dec). */
    fun window(activity: Activity, decor: View) {
        if (!Device.isTouch(activity)) return
        words(decor, if (Device.kind(activity) == Device.Kind.PHONE) "phone" else "tablet")   // before it is first seen
        sayAsDevice(activity, decor)
    }

    private fun sayAsDevice(activity: Activity, decor: View) {
        val device = if (Device.kind(activity) == Device.Kind.PHONE) "phone" else "tablet"
        var waiting = false
        var lastLook = 0L
        val words = Runnable { waiting = false; lastLook = android.os.SystemClock.uptimeMillis(); words(decor, device) }
        decor.viewTreeObserver.addOnPreDrawListener {
            // Soon after a still screen changes; on a screen that keeps drawing (a video, a moving row) a few times a
            // second at most, so the look costs nothing that can be felt (independent review, 14 Dec).
            if (!waiting) { waiting = true; decor.postDelayed(words, if (android.os.SystemClock.uptimeMillis() - lastLook > 400) 60 else 400) }
            true
        }
    }

    private fun words(view: View, device: String) {
        if (view is android.widget.EditText) return
        if (view is android.widget.TextView) {
            val text = view.text
            if (text.isNotEmpty() && TouchWords.mayApply(text)) {
                if (text is android.text.Spanned) {
                    // A text with marks in it (the guide's red LIVE, a symbol): only the words change, in place.
                    val changes = TouchWords.changes(text.toString(), device)
                    if (changes.isNotEmpty()) view.text = android.text.SpannableStringBuilder(text).apply { for ((from, to, words) in changes) replace(from, to, words) }
                } else {
                    val said = TouchWords.say(text.toString(), device)
                    if (said != text.toString()) view.text = said
                }
            }
            return
        }
        if (view is ViewGroup) for (i in 0 until view.childCount) words(view.getChildAt(i), device)
    }

    /**
     * Home's rows under a finger: when the finger lets go and the page has come to rest, it glides the last bit so a
     * row's title sits at the top, as the remote leaves it (never half a row cut by the hero: owner, 14 Dec). While
     * it moves, the rows fade out under the hero over a short distance.
     */
    fun settleOnRows(scroll: ScrollView, column: ViewGroup, onRest: ((RecyclerView) -> Unit)? = null) {
        if (!Device.isTouch(scroll.context)) return
        // A row dissolves as a whole while it slides up under the hero: no line across the posters at any moment,
        // moving or at rest (a fading edge left a hard strip above it: owner, 14 Dec).
        var fadedAt = Int.MIN_VALUE
        scroll.viewTreeObserver.addOnScrollChangedListener {
            val y = scroll.scrollY
            // (This hears every scroll in the window, a row's own sideways one too: only the page's counts.)
            if (y == fadedAt) return@addOnScrollChangedListener
            fadedAt = y
            for (i in 0 until column.childCount) {
                val child = column.getChildAt(i)
                if (child.visibility != View.VISIBLE) continue
                child.alpha = gone(y - child.top, child.height)
            }
        }
        var last = -1
        var still = 0
        val watch = object : Runnable {
            override fun run() {
                if (scroll.scrollY != last) { last = scroll.scrollY; still = 0; scroll.postDelayed(this, 60); return }
                if (++still < 2) { scroll.postDelayed(this, 60); return }
                // New room under the last row is laid out first, or the page stops short at its old end.
                if (roomForLast(scroll, column)) { still = 0; scroll.postDelayed(this, 60); return }
                val max = (column.height - scroll.height).coerceAtLeast(0)
                val rows = rows(column)
                val to = nearest(rows.map { it.second }, scroll.scrollY, max)
                if (to != scroll.scrollY) scroll.smoothScrollTo(0, to)
                // The hero has no highlight to follow under a finger: it follows the row the page rests on.
                (rows.firstOrNull { it.second.coerceIn(0, max) == to } ?: rows.firstOrNull()?.takeIf { to == 0 })?.let { onRest?.invoke(it.first) }
            }
        }
        scroll.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                // (The first touch goes to the card under the finger; this view sees the moves after it takes over.)
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> { scroll.removeCallbacks(watch); roomForLast(scroll, column) }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { scroll.removeCallbacks(watch); last = -1; still = 0; scroll.postDelayed(watch, 60) }
            }
            false
        }
    }

    /**
     * Room under the last row, so it too can come up to the top like every other row (the remote's own rule in
     * HomeActivity): without it the page ends with a row cut in half under the hero.
     */
    private fun roomForLast(scroll: ScrollView, column: ViewGroup): Boolean {
        var last: View? = null
        var title: View? = null
        for (i in 0 until column.childCount) {
            val row = column.getChildAt(i)
            if (row !is RecyclerView || row.visibility != View.VISIBLE || row.height == 0) continue
            last = row
            title = column.getChildAt(i - 1)?.takeIf { it.visibility == View.VISIBLE && it !is RecyclerView }
        }
        val row = last ?: return false
        val margin = title?.let { (it.layoutParams as? ViewGroup.MarginLayoutParams)?.topMargin } ?: 0
        val need = (scroll.height - (row.bottom - (title?.top ?: row.top)) - margin).coerceAtLeast((24 * scroll.resources.displayMetrics.density).toInt())
        if (column.paddingBottom == need) return false
        column.setPadding(column.paddingLeft, column.paddingTop, column.paddingRight, need)
        return true
    }

    /** Where each shown row rests: its title at the top (the row itself when it has no title). */
    private fun rows(column: ViewGroup): List<Pair<RecyclerView, Int>> {
        val out = ArrayList<Pair<RecyclerView, Int>>()
        for (i in 0 until column.childCount) {
            val row = column.getChildAt(i)
            if (row !is RecyclerView || row.visibility != View.VISIBLE || row.height == 0) continue
            val title = column.getChildAt(i - 1)?.takeIf { it.visibility == View.VISIBLE && it !is RecyclerView }
            out += row to (title?.top ?: row.top) - (title?.let { (it.layoutParams as? ViewGroup.MarginLayoutParams)?.topMargin } ?: 0)
        }
        return out
    }

    /**
     * The resting place nearest to [at] among [tops], never past [max] (the page's end, where it stays). Apart from
     * Android so it can be tested.
     */
    /** The first card fully in view in [row], for the hero ([settleOnRows]). */
    fun firstShown(row: RecyclerView): StreamItem? {
        val items = (row.adapter as? ItemAdapter)?.items ?: return null
        val lm = row.layoutManager as? androidx.recyclerview.widget.LinearLayoutManager
        val at = lm?.findFirstCompletelyVisibleItemPosition()?.takeIf { it >= 0 } ?: lm?.findFirstVisibleItemPosition() ?: 0
        return items.getOrNull(at.coerceAtLeast(0)) ?: items.firstOrNull()
    }

    /**
     * How much of a line of the page still shows when its top is [over] above the top of the rows' area: whole
     * until it starts to leave, gone when a third of its [height] has left.
     */
    internal fun gone(over: Int, height: Int): Float =
        if (over <= 0 || height <= 0) 1f else (1f - over / (height * 0.35f)).coerceIn(0f, 1f)

    internal fun nearest(tops: List<Int>, at: Int, max: Int): Int {
        if (at >= max) return max
        val places = (tops.map { it.coerceIn(0, max) } + 0 + max).distinct()
        return places.minByOrNull { Math.abs(it - at) } ?: at
    }

    /**
     * The download symbol in the top bar, beside Search (mock-up approved by the owner, 14 Dec): quiet when
     * nothing is being fetched, a ring that fills while a file arrives, a small dot when one finished since the
     * Downloads page was last open. Added here, never in the layout, so a TV's top bar is exactly as it was.
     */
    private fun downloadsButton(activity: Activity) {
        val search = activity.findViewById<View?>(R.id.tile_search) ?: return
        val bar = search.parent as? ViewGroup ?: return
        if (bar.findViewWithTag<View>(DOWNLOADS_TAG) != null) return
        val badge = DownloadBadge(activity.resources.displayMetrics.density)
        val button = android.widget.ImageView(activity, null, 0, R.style.GPill).apply {
            tag = DOWNLOADS_TAG
            contentDescription = "Downloads"
            setImageResource(R.drawable.ic_g_download)
            androidx.core.widget.ImageViewCompat.setImageTintList(this, androidx.core.content.ContextCompat.getColorStateList(activity, R.color.g_symbol_tint))
            setPadding(search.paddingLeft, search.paddingTop, search.paddingRight, search.paddingBottom)
            setTag(R.id.focus_fx, true)
            foreground = badge
            setOnClickListener { activity.startActivity(android.content.Intent(activity, DownloadsActivity::class.java)) }
        }
        bar.addView(button, bar.indexOfChild(search) + 1, ViewGroup.MarginLayoutParams(search.layoutParams as ViewGroup.MarginLayoutParams).let { m ->
            android.widget.LinearLayout.LayoutParams(m.width, m.height).apply { leftMargin = m.leftMargin; rightMargin = m.rightMargin }
        })
        val follow: () -> Unit = {
            val running = Downloads.all(activity).firstOrNull { it.state == Downloads.State.RUNNING }
            badge.show(running?.let { Downloads.percent(it.done, it.total) } ?: -1, Downloads.fresh)
        }
        button.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { Downloads.listen(follow); follow() }
            override fun onViewDetachedFromWindow(v: View) { Downloads.forget(follow) }
        })
        if (button.isAttachedToWindow) { Downloads.listen(follow); follow() }
    }

    private const val DOWNLOADS_TAG = "glint-downloads"

    /** The ring and the dot over the download symbol. */
    private class DownloadBadge(private val density: Float) : android.graphics.drawable.Drawable() {
        private var percent = -1
        private var dot = false
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        private val box = android.graphics.RectF()

        fun show(percent: Int, dot: Boolean) {
            if (percent == this.percent && dot == this.dot) return
            this.percent = percent; this.dot = dot
            invalidateSelf()
        }

        override fun draw(canvas: android.graphics.Canvas) {
            val b = bounds
            if (percent >= 0) {
                val w = 2.5f * density
                box.set(b.left + w / 2, b.top + w / 2, b.right - w / 2, b.bottom - w / 2)
                paint.style = android.graphics.Paint.Style.STROKE
                paint.strokeWidth = w
                paint.strokeCap = android.graphics.Paint.Cap.ROUND
                paint.color = 0x33FFFFFF
                canvas.drawOval(box, paint)
                paint.color = 0xFFF2F4F8.toInt()
                canvas.drawArc(box, -90f, 360f * percent.coerceIn(2, 100) / 100f, false, paint)
            } else if (dot) {
                paint.style = android.graphics.Paint.Style.FILL
                paint.color = 0xFF5FD38D.toInt()
                canvas.drawCircle(b.right - 6f * density, b.top + 6f * density, 4.5f * density, paint)
            }
        }

        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(filter: android.graphics.ColorFilter?) {}
        @Deprecated("Deprecated in Java") override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
    }
}
