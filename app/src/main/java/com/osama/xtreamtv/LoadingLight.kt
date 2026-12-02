package com.osama.xtreamtv

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.View

/**
 * The one soft light that passes over every loading shape on the page together (approved 2 Dec, mock-up
 * loading_1..4; before, each row had its own). It is placed by the screen, not by the shape, so shapes in
 * different views are lit as one. Still shapes on weak TVs (Performance).
 */
class LoadingLight {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shift = Matrix()
    private val at = IntArray(2)
    private var madeFor = -1f
    private var still: Boolean? = null

    /** The light as it lies on [view] now, in the view's own coordinates; null where shapes stay still. */
    fun over(view: View?): Paint? {
        view ?: return null
        if (still ?: Look.isLightDevice(view.context).also { still = it }) return null
        val w = view.resources.displayMetrics.widthPixels.toFloat()
        if (w <= 0f) return null
        if (w != madeFor) {
            madeFor = w
            paint.shader = LinearGradient(0f, 0f, w * BAND, w * BAND * SLOPE, intArrayOf(0x00FFFFFF, 0x24FFFFFF, 0x00FFFFFF), null, Shader.TileMode.CLAMP)
        }
        view.getLocationInWindow(at)
        val phase = (SystemClock.uptimeMillis() % PERIOD_MS) / PERIOD_MS.toFloat()
        shift.setTranslate(-w * BAND * 1.4f + phase * w * (1f + BAND * 2.4f) - at[0], -at[1].toFloat())
        paint.shader.setLocalMatrix(shift)
        return paint
    }

    companion object {
        /** About 25 pictures a second is plenty for a soft light. */
        const val STEP_MS = 40L
        private const val PERIOD_MS = 2400L
        private const val BAND = 0.24f
        private const val SLOPE = 0.18f
    }
}

/** Loading shapes at given places (dp: x, y, width, height, corner), as a view's background. */
class SkeletonShapes(private val density: Float, private val shapes: List<FloatArray>) : Drawable() {
    private val base = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x1AFFFFFF }
    private val light = LoadingLight()
    private val rect = RectF()
    private val again = Runnable { invalidateSelf() }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val over = light.over(callback as? View)
        for (s in shapes) {
            rect.set(b.left + s[0] * density, b.top + s[1] * density, b.left + (s[0] + s[2]) * density, b.top + (s[1] + s[3]) * density)
            if (rect.left > b.right) continue
            canvas.drawRoundRect(rect, s[4] * density, s[4] * density, base)
            if (over != null) canvas.drawRoundRect(rect, s[4] * density, s[4] * density, over)
        }
        if (over != null) scheduleSelf(again, SystemClock.uptimeMillis() + LoadingLight.STEP_MS)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    companion object {
        /** The hero's words: the logo, the line of facts and two lines of story, where the real ones come. */
        fun hero(density: Float): SkeletonShapes {
            val list = arrayListOf(floatArrayOf(48f, 33f, 280f, 56f, 12f))
            list += floatArrayOf(48f, 106f, 320f, 16f, 8f)
            list += floatArrayOf(48f, 142f, 534f, 14f, 7f)
            list += floatArrayOf(48f, 166f, 426f, 14f, 7f)
            return SkeletonShapes(density, list)
        }
    }
}
