package com.osama.xtreamtv

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable

/**
 * b22 "readable over any picture" (TV 4 Dec: a black film logo on the hero's dark shade was nearly invisible).
 * The hero's words sit on the dark side of the picture, so a dark logo gets a soft light glow behind its
 * letters; a light logo is left as it is. Worked out once per logo and kept.
 */
object LogoLight {
    /** Keyed by the logo's picture, not its drawable: the picture cache hands the same picture back in a new drawable each time
     *  (TV 4 Dec: every hero change copied the logo off the graphics chip and read 4,000 dots on the screen's thread). */
    // pp9 (TV, 9 Dec): the answer was kept weakly too, so it was thrown away as soon as the logo left the
    // screen and worked out again on the screen's thread at the next move (84 ms). It is kept as long as the logo is.
    private val done = java.util.WeakHashMap<Bitmap, Drawable>()
    /** Logos found light: nothing to do (kept weakly, so the answer goes with the picture). */
    private val light = java.util.WeakHashMap<Bitmap, Boolean>()

    /** Average brightness of the logo's own pixels (0 black, 1 white) below which it counts as dark. */
    private const val DARK = 0.25f

    fun fix(res: Resources, d: Drawable): Drawable {
        val key = (d as? BitmapDrawable)?.bitmap ?: return d
        synchronized(this) {
            if (light[key] == true) return d
            done[key]?.let { return it }
        }
        // (Outside the lock: it is the slow part, and may run off the screen's thread, see [known].)
        val out = runCatching { make(res, d) }.getOrNull()
        synchronized(this) { if (out == null) light[key] = true else done[key] = out }
        return out ?: d
    }

    /**
     * Whether [fix] already has this logo's answer. The hero works a new logo out off the screen's thread before
     * showing it (TV, 5 Dec: on the screen's thread it took about 25 ms at each new title, in the middle of the move).
     */
    fun known(d: Drawable): Boolean {
        val key = (d as? BitmapDrawable)?.bitmap ?: return true
        return synchronized(this) { light[key] == true || done[key] != null }
    }

    private fun make(res: Resources, d: Drawable): Drawable? {
        val src = (d as? BitmapDrawable)?.bitmap ?: return null
        val bmp = if (android.os.Build.VERSION.SDK_INT >= 26 && src.config == Bitmap.Config.HARDWARE) src.copy(Bitmap.Config.ARGB_8888, false) ?: return null else src
        if (brightness(bmp) >= DARK) return null
        val pad = (bmp.height * 0.08f).toInt().coerceAtLeast(4)
        val out = Bitmap.createBitmap(bmp.width + 2 * pad, bmp.height + 2 * pad, Bitmap.Config.ARGB_8888)
        // The copy takes the logo's own density: a canvas enlarges a picture whose density differs from its own, so on a
        // TV whose interface size is not the screen's own the logo was drawn larger than its copy and cut at the right
        // and the bottom (TV, 11 Dec: a two-line logo showed its first line only, cut after eight letters).
        out.density = bmp.density
        val canvas = Canvas(out)
        val shape = bmp.extractAlpha()
        val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xB3FFFFFF.toInt()
            maskFilter = BlurMaskFilter(pad * 0.9f, BlurMaskFilter.Blur.NORMAL)
        }
        canvas.drawBitmap(shape, pad.toFloat(), pad.toFloat(), glow)
        canvas.drawBitmap(shape, pad.toFloat(), pad.toFloat(), glow)
        shape.recycle()
        canvas.drawBitmap(bmp, pad.toFloat(), pad.toFloat(), null)
        return BitmapDrawable(res, out)
    }

    /** The mean brightness of the logo's visible pixels, from a sample of at most about 4,000. */
    internal fun brightness(bmp: Bitmap): Float {
        val step = maxOf(1, kotlin.math.sqrt((bmp.width.toFloat() * bmp.height) / 4000f).toInt())
        var sum = 0f
        var n = 0
        var y = 0
        while (y < bmp.height) {
            var x = 0
            while (x < bmp.width) {
                val p = bmp.getPixel(x, y)
                if ((p ushr 24) > 128) {
                    sum += (0.2126f * ((p shr 16) and 0xFF) + 0.7152f * ((p shr 8) and 0xFF) + 0.0722f * (p and 0xFF)) / 255f
                    n++
                }
                x += step
            }
            y += step
        }
        return if (n == 0) 1f else sum / n
    }
}
