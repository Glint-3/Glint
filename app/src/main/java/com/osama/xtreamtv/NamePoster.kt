package com.osama.xtreamtv

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.res.ResourcesCompat

/**
 * The card of a title that has no poster (or whose poster will not load): its name, set like a
 * title card, on a dark tone of its own (the same title always gets the same tone), with Glint's
 * sparkle small at the foot. Drawn, so it costs no download and no memory worth counting.
 * DESIGN.md, Pictures.
 */
class NamePoster(context: Context, private val name: String) : Drawable() {

    companion object {
        /** A dark tone picked by the name: one of a few quiet hues, [light] 0..1 of its strength. */
        fun tone(name: String, light: Float): Int {
            val hues = floatArrayOf(222f, 205f, 262f, 340f, 18f, 160f, 44f)
            val hue = hues[(name.hashCode() and 0x7fffffff) % hues.size]
            return android.graphics.Color.HSVToColor(floatArrayOf(hue, 0.42f, 0.16f + 0.30f * light))
        }
    }

    private val top = tone(name, 0.85f)
    private val foot = tone(name, 0.10f)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    // Made when first drawn: every poster asks for one of these, and almost none is ever shown.
    private val words by lazy(LazyThreadSafetyMode.NONE) { TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xF2FFFFFF.toInt()
        typeface = ResourcesCompat.getFont(context, R.font.glint_sans_medium)
    } }
    private val mark by lazy(LazyThreadSafetyMode.NONE) { ResourcesCompat.getDrawable(context.resources, R.drawable.ic_g_sparkle, null)?.mutate()?.apply { setTint(0x66FFFFFF) } }
    private var layout: StaticLayout? = null
    private var laidFor = 0

    override fun getIntrinsicWidth() = 400
    override fun getIntrinsicHeight() = 600

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.width() <= 0 || b.height() <= 0) return
        fill.shader = LinearGradient(0f, b.top.toFloat(), b.width() * 0.35f, b.bottom.toFloat(), top, foot, Shader.TileMode.CLAMP)
        canvas.drawRect(b, fill)
        val side = b.width() * 0.12f
        val room = (b.width() - 2 * side).toInt().coerceAtLeast(1)
        if (layout == null || laidFor != b.width()) {
            // As big as fits in four lines, between a tenth and a seventh of the card's width.
            var size = b.width() / 7f
            var made: StaticLayout
            do {
                words.textSize = size
                made = StaticLayout.Builder.obtain(name, 0, name.length, words, room).setAlignment(Layout.Alignment.ALIGN_CENTER).setLineSpacing(0f, ArabicLines.spacing(name, 1.08f))
                    .setMaxLines(4).setEllipsize(android.text.TextUtils.TruncateAt.END).build()
                size *= 0.9f
            } while ((made.lineCount > 3 || (0 until made.lineCount).any { made.getLineWidth(it) > room }) && size > b.width() / 11f)
            layout = made
            laidFor = b.width()
        }
        val l = layout!!
        canvas.save()
        canvas.translate(b.left + side, b.top + (b.height() - l.height) * 0.44f)
        l.draw(canvas)
        canvas.restore()
        mark?.let { m ->
            val s = (b.width() * 0.11f).toInt()
            val x = b.left + (b.width() - s) / 2
            val y = b.bottom - s - (b.height() * 0.07f).toInt()
            m.setBounds(x, y, x + s, y + s)
            m.draw(canvas)
        }
    }

    override fun setAlpha(alpha: Int) { fill.alpha = alpha; words.alpha = (alpha * 0.95f).toInt(); invalidateSelf() }
    override fun setColorFilter(filter: ColorFilter?) { fill.colorFilter = filter; invalidateSelf() }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.OPAQUE
}
