package com.osama.xtreamtv

import android.app.Activity
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView

/**
 * The short fade between pages (approved 2026-11-17): the page being left dissolves into the page
 * arriving, with nothing dark in between. The page being left is kept as a picture; the page
 * arriving shows that picture over itself and lets it fade away. (The system's own page
 * animations are not shown on the owner's TV, and dimming to dark and back read as a black
 * screen between the pages: owner, 2026-11-17.) DESIGN.md, Polish.
 */
object PageFade {
    private const val FADE_MS = GlintMotion.TAB_CHANGE
    /** The longest the picture of the page before waits for a quiet moment. */
    private const val LATEST_MS = 450L
    private const val STILL_LATEST_MS = 450L
    /** A picture older than this is not shown: the page it was taken for never came. */
    private const val FRESH_MS = 2500L

    /** The tab of the page being left (0: none): the marker slides from it to the arriving page's tab. */
    private var fromTab = 0
    private var picture: Bitmap? = null
    private var takenAt = 0L
    /** The two pages share their picture (a title opening from Home): the picture of the page before fades without growing. */
    private var still = false
    private val main = Handler(Looper.getMainLooper())

    /** The page as it is now is kept as a picture, then [then] (opening the next page, or closing this one). */
    fun leave(activity: Activity, tab: Int = 0, still: Boolean = false, then: () -> Unit) {
        fromTab = tab
        this.still = still
        val root = activity.window.decorView
        if (Build.VERSION.SDK_INT < 26 || root.width <= 0 || root.height <= 0) { picture = null; then(); return }
        var done = false
        fun go(b: Bitmap?) {
            if (done) return
            done = true
            picture = b
            takenAt = SystemClock.uptimeMillis()
            then()
        }
        try {
            // Half size for a tab's quick fade. Full size when the two pages share the picture (a title
            // opening from Home): it stands still until the page is ready, and at half size the hero
            // looked blurred before the page opened (owner, 4 Dec).
            val div = if (still) 1 else 2
            val b = Bitmap.createBitmap(root.width / div, root.height / div, Bitmap.Config.ARGB_8888)
            PixelCopy.request(activity.window, b, { result -> go(if (result == PixelCopy.SUCCESS) b else null) }, main)
            // Never wait on it: the page opens anyway.
            main.postDelayed({ go(null) }, 150)
        } catch (e: Exception) {
            go(null)
        }
    }

    private fun slideMarker(activity: Activity, content: ViewGroup, from: Int, to: Int) {
        if (from == 0 || to == 0 || from == to) return
        // Only between two word tabs: Search is a round symbol, not a word (leaving Search for Home by its tab
        // stopped the app: 14 Dec, found on the tablet, where a tab is one tap away).
        val a = activity.findViewById<View?>(from) as? android.widget.TextView ?: return
        val b = activity.findViewById<View?>(to) as? android.widget.TextView ?: return
        if (!a.isShown || !b.isShown || a.width == 0 || b.width == 0) return
        val origin = IntArray(2).also { content.getLocationInWindow(it) }
        fun at(v: View) = IntArray(2).also { v.getLocationInWindow(it) }.let { it[0] - origin[0] to it[1] - origin[1] }
        val (ax, ay) = at(a)
        val (bx, _) = at(b)
        val accent = android.util.TypedValue().also { activity.theme.resolveAttribute(R.attr.appAccent, it, true) }.data
        val made = ArrayList<View>()
        // One pill at the size of the wider tab, scaled across: moved and scaled only, no layout on the way.
        val wide = maxOf(a.width, b.width)
        val pill = View(activity).apply {
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = a.height / 2f; setColor(accent) }
            pivotX = 0f
        }
        content.addView(pill, FrameLayout.LayoutParams(wide, a.height).apply { topMargin = ay })
        made += pill
        // The two names it passes under stay readable on it.
        for (v in listOf(a, b)) {
            val (x, y) = at(v)
            val name = android.widget.TextView(activity).apply {
                text = v.text
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, v.textSize)
                typeface = v.typeface
                gravity = android.view.Gravity.CENTER
                setTextColor(0xFFFFFFFF.toInt())
                includeFontPadding = v.includeFontPadding
                setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, v.paddingBottom)
            }
            content.addView(name, FrameLayout.LayoutParams(v.width, v.height).apply { leftMargin = x; topMargin = y })
            made += name
        }
        // This page's own marker waits until the sliding one has arrived.
        b.isActivated = false
        pill.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        fun put(t: Float) {
            pill.translationX = ax + (bx - ax) * t
            pill.scaleX = (a.width + (b.width - a.width) * t) / wide
        }
        put(0f)
        android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = FADE_MS + 40
            interpolator = android.view.animation.DecelerateInterpolator(1.6f)
            addUpdateListener { an -> put(an.animatedValue as Float) }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(an: android.animation.Animator) {
                    b.isActivated = true
                    for (v in made) (v.parent as? ViewGroup)?.removeView(v)
                }
            })
            start()
        }
    }

    /** The page arriving: the picture of the page before lies over it and fades away. */
    fun arrive(activity: Activity, tab: Int = 0) { arrive(activity, tab, held = false) }

    /**
     * As [arrive]; with [held] the picture stays until the returned call lifts it (the page's own
     * moment: a title page's words drawn), at the latest after GlintMotion.TITLE_WAIT_MAX.
     * Null: no picture of the page before.
     */
    fun arrive(activity: Activity, tab: Int, held: Boolean): (() -> Unit)? {
        val b = picture ?: return null
        picture = null
        if (SystemClock.uptimeMillis() - takenAt > FRESH_MS || b.isRecycled) return null
        return cover(activity, b, tab, held)
    }

    private fun cover(activity: Activity, b: Bitmap, tab: Int, held: Boolean): () -> Unit {
        val content = activity.findViewById<ViewGroup>(android.R.id.content)
        content.findViewWithTag<View>("page_fade")?.let { content.removeView(it) }
        val over = ImageView(activity).apply {
            tag = "page_fade"
            scaleType = ImageView.ScaleType.FIT_XY
            setImageBitmap(b)
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        content.addView(over, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // No layer of its own (pp9): a picture fading alone needs none, and the layer was one more full screen to draw
        // at every frame of the fade.
        // "The frame stays" (owner chose B, 2026-11-17): the top bar is the same on both pages, so
        // nothing of it seems to change; only the blue marker slides from the tab left to this
        // page's tab, over the fading picture.
        // The picture lifts only once the page under it has drawn itself and the TV has a quiet
        // moment (Home does its returning work first: lifting during it stuttered; owner,
        // 2026-11-17), and at the latest after LATEST_MS. It fades while growing very slightly,
        // as if it were lifted off the page.
        var started = false
        fun lift() {
            if (started) return
            started = true
            TitleOpen.mark("cover lifts")
            if (!held) TitleOpen.endMarks()
            slideMarker(activity, content, fromTab, tab)
            over.pivotX = over.width / 2f
            over.pivotY = over.height * 0.35f
            val grow = if (still) 1f else 1.035f
            over.animate().alpha(0f).scaleX(grow).scaleY(grow).setDuration(if (still) GlintMotion.TITLE_COVER_OUT else FADE_MS)
                .setInterpolator(android.view.animation.PathInterpolator(0.25f, 0.1f, 0.25f, 1f))
                .withEndAction { (over.parent as? ViewGroup)?.removeView(over); over.setImageDrawable(null) }.start()
        }
        if (held) {
            over.postDelayed({ lift() }, GlintMotion.TITLE_WAIT_MAX)
            return { over.post { lift() } }
        }
        // A title page closing onto Home (still): Home is the page under it already, so it waits less.
        over.postDelayed({ lift() }, if (still) STILL_LATEST_MS else LATEST_MS)
        // A title page closing onto Home or Movies (still): the page's returning work waits for the fade, so the
        // picture lifts once its first frame is drawn. pp9 (TV, 9 Dec): it lifted ON that frame, the one where the
        // TV puts the page's pictures back on the graphics chip (100-450 ms), so the fade's first steps stuttered.
        if (still) {
            android.view.Choreographer.getInstance().postFrameCallback {
                android.view.Choreographer.getInstance().postFrameCallback { over.post { lift() } }
            }
            return { over.post { lift() } }
        }
        // Two frames drawn, then the first quiet moment of the screen's thread.
        android.view.Choreographer.getInstance().postFrameCallback {
            android.view.Choreographer.getInstance().postFrameCallback {
                Looper.myQueue().addIdleHandler { over.post { lift() }; false }
            }
        }
        return { over.post { lift() } }
    }
}
