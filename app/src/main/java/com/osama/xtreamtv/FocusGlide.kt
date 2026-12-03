package com.osama.xtreamtv

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.recyclerview.widget.RecyclerView

/**
 * The highlight glides from card to card (owner approved, 2026-11-17: it jumped, gone on one
 * poster and there on the next). One white ring, over the page, travels from the card the
 * highlight left to the card it is going to (following it if the row or the page is moving),
 * while that card's own ring is held back; at the end the card's own ring takes over, in the same
 * place. Cards of the rows only (posters, tiles, Top 10); everything else keeps its own highlight.
 * DESIGN.md, Highlight.
 */
class FocusGlide(private val activity: Activity, private val topLimit: (() -> Int)? = null) {

    private val content: ViewGroup = activity.findViewById(android.R.id.content)
    private val d = activity.resources.displayMetrics.density
    private val ring = View(activity).apply {
        background = GradientDrawable().apply { cornerRadius = 15 * d; setColor(0); setStroke((2 * d).toInt(), 0xFFFFFFFF.toInt()) }
        visibility = View.GONE
        isFocusable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        pivotX = 0f
        pivotY = 0f
    }
    private var target: View? = null
    private var run: ValueAnimator? = null
    private val from = RectF()
    private val to = RectF()
    private val now = RectF()
    private val spot = IntArray(2)

    init {
        content.addView(ring, FrameLayout.LayoutParams(1, 1))
        activity.window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { old, new -> move(old, new) }
    }

    /** A card of one of the page's rows. */
    private fun card(v: View?): Boolean {
        val row = v?.parent as? RecyclerView ?: return false
        return (row.parent as? View)?.id == R.id.home_rows && v.isShown && v.width > 0
    }

    /**
     * The view that draws a card's ring: the card itself, or (a Top 10 card: the big number beside
     * the poster) the poster's frame, which takes the card's state (20 Nov: the glide went round
     * the number too, and the poster's own ring showed beside it, like a shadow).
     */
    private fun ringOf(v: View): View {
        if (v.background != null) return v
        val g = v as? ViewGroup ?: return v
        for (i in 0 until g.childCount) {
            val c = g.getChildAt(i)
            if (c.isDuplicateParentStateEnabled && c.background != null && c.visibility == View.VISIBLE) return c
        }
        return v
    }

    private fun rect(card: View, out: RectF) {
        val v = ringOf(card)
        v.getLocationInWindow(spot)
        val x = spot[0].toFloat()
        val y = spot[1].toFloat()
        content.getLocationInWindow(spot)
        val sx = v.scaleX * (if (v !== card) card.scaleX else 1f)
        val sy = v.scaleY * (if (v !== card) card.scaleY else 1f)
        out.set(x - spot[0], y - spot[1], x - spot[0] + v.width * sx, y - spot[1] + v.height * sy)
    }

    private fun release() {
        target?.let { ringOf(it).background?.alpha = 255 }
        target = null
    }

    private fun move(old: View?, new: View?) {
        val moving = run?.isRunning == true
        if (new == null || !card(new) || (!moving && !card(old)) || !activity.hasWindowFocus()) {
            run?.cancel()
            ring.visibility = View.GONE
            release()
            return
        }
        if (moving) from.set(now) else rect(old!!, from)
        // Only to a neighbour (the next card, or the row above or below). A long way, such as Back
        // to the first row, it went right across the screen while the page was moving: it read as a
        // jump and stuttered (owner, 2026-11-17). Then the card simply takes the highlight.
        rect(new, to)
        // Along a row only: from one row to the next the ring travelling up or down while the page
        // moved looked cheap (owner, 2026-11-17). There the card simply takes the highlight.
        val far = kotlin.math.abs(to.centerY() - from.centerY()) > from.height() * 0.5f ||
            kotlin.math.abs(to.centerX() - from.centerX()) > from.width() * 2.6f
        if (far) {
            run?.cancel()
            ring.visibility = View.GONE
            release()
            return
        }
        run?.cancel()
        release()
        target = new
        ringOf(new).background?.alpha = 0
        // The ring takes the size of the card it goes to, once; on the way it is only moved and
        // scaled, which the graphics chip does by itself. (It was laid out again at every frame:
        // on the TV the frames came late and it showed as a row of rings, one after the other.
        // Owner, 2026-11-17.)
        rect(new, to)
        sizeTo(to.width().toInt(), to.height().toInt())
        now.set(from)
        place()
        ring.visibility = View.VISIBLE
        ring.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        run = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = GlintMotion.RING_GLIDE
            interpolator = android.view.animation.DecelerateInterpolator(1.6f)
            addUpdateListener { a ->
                val t = a.animatedValue as Float
                // Where the card is at this very moment: it grows, and its row or the page may be moving.
                rect(new, to)
                now.set(from.left + (to.left - from.left) * t, from.top + (to.top - from.top) * t, from.right + (to.right - from.right) * t, from.bottom + (to.bottom - from.bottom) * t)
                place()
            }
            addListener(object : AnimatorListenerAdapter() {
                var cancelled = false
                override fun onAnimationCancel(a: Animator) { cancelled = true }
                override fun onAnimationEnd(a: Animator) { if (!cancelled) { ring.visibility = View.GONE; ring.setLayerType(View.LAYER_TYPE_NONE, null); release() } }
            })
            start()
        }
    }

    private var sizeW = 1
    private var sizeH = 1

    private fun sizeTo(w: Int, h: Int) {
        sizeW = w.coerceAtLeast(1)
        sizeH = h.coerceAtLeast(1)
        val lp = ring.layoutParams
        if (lp.width != sizeW || lp.height != sizeH) { lp.width = sizeW; lp.height = sizeH; ring.layoutParams = lp }
    }

    /** The ring over [now]: moved and scaled only. */
    private fun place() {
        ring.translationX = now.left
        ring.translationY = now.top
        val sx = now.width() / sizeW
        val sy = now.height() / sizeH
        ring.scaleX = sx
        ring.scaleY = sy
        // Where the rows are cut off at the top (under a section's pinned line), so is the ring: it
        // went across the Sort and Filter buttons on its way between two rows (owner, 2026-11-17).
        val limit = topLimit?.invoke() ?: 0
        val over = ((limit - now.top) / sy.coerceAtLeast(0.01f)).toInt()
        val clip = if (over > 0) android.graphics.Rect(0, over.coerceAtMost(sizeH), sizeW, sizeH) else null
        if (clip != ring.clipBounds) ring.clipBounds = clip
    }
}
