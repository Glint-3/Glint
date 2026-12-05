package com.osama.xtreamtv

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.View
import android.view.ViewTreeObserver
import android.widget.ImageView

/**
 * The hero's big picture (Home, Movies, Series). It also paints the page's own background behind itself, and skips
 * it while a whole, solid picture covers the screen: the TV then paints the screen once less on every frame (TV,
 * 5 Dec: pixel for pixel the same; alone it did not lower the late frames, which fall in the picture change, where
 * the background is needed). The choice is made
 * each time the picture is drawn, so during a picture change, or with no picture, the background is there exactly
 * as before.
 */
class HeroArtView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : ImageView(context, attrs) {

    /** The page's background, taken over from the page once it is a finished picture or a plain colour. */
    private var pageBg: Drawable? = null
    private val inverse = Matrix()

    private val takeOver = ViewTreeObserver.OnPreDrawListener {
        adoptPageBackground()
        true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (pageBg == null) viewTreeObserver.addOnPreDrawListener(takeOver)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(takeOver)
        super.onDetachedFromWindow()
    }

    /**
     * Once the page's background is one finished picture (LookEffects paints the glow into one) or one solid colour,
     * this view draws it instead of the page. Anything else (the moving background, a glow not yet painted) stays
     * with the page, as before.
     */
    private fun adoptPageBackground() {
        if (pageBg != null) { viewTreeObserver.removeOnPreDrawListener(takeOver); return }
        val page = parent as? View ?: return
        val bg = page.background
        val usable = bg is BitmapDrawable || (bg is ColorDrawable && bg.alpha == 255)
        if (bg == null || !usable || width != page.width || height != page.height || left != 0 || top != 0) return
        viewTreeObserver.removeOnPreDrawListener(takeOver)
        pageBg = bg
        page.background = null
        // The window's own fill lies under the page too, wholly hidden (LookEffects drops it for a finished glow).
        (context as? Activity)?.window?.setBackgroundDrawable(null)
        invalidate()
    }

    /** A whole, solid picture that hides everything behind it. */
    private fun covers(): Boolean {
        if (alpha < 1f || visibility != VISIBLE) return false
        val d = drawable as? BitmapDrawable ?: return false
        val b = d.bitmap ?: return false
        return d.alpha == 255 && !b.hasAlpha() && scaleType == ScaleType.CENTER_CROP && scaleX >= 1f && scaleY >= 1f &&
            translationX == 0f && translationY == 0f
    }

    override fun onDraw(canvas: Canvas) {
        val bg = pageBg
        val covered = bg != null && covers()
        if (bg != null && !covered) {
            // In the page's place and size, whatever this view's own slow zoom (the drift) is just now.
            val save = canvas.save()
            if (!matrix.isIdentity && matrix.invert(inverse)) canvas.concat(inverse)
            bg.setBounds(0, 0, width, height)
            bg.draw(canvas)
            canvas.restoreToCount(save)
        }
        super.onDraw(canvas)
    }
}
