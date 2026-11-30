package com.osama.xtreamtv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import android.view.ViewOutlineProvider
import androidx.core.content.res.ResourcesCompat

/**
 * A poster with nothing on it (DESIGN.md: clean posters): 2:3, corners of 12, no award ribbon.
 * A picture in another shape fills the card and is trimmed at the sides (centerCrop), never stretched.
 */
class CleanPosterView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : PosterImageView(context, attrs) {

    override val drawsAward = false

    /** The other posters of a row while one is highlighted: darker, still solid. */
    var dimmed: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            if (value) setColorFilter(0xFF8C8C8C.toInt(), android.graphics.PorterDuff.Mode.MULTIPLY) else clearColorFilter()
        }

    init {
        val radius = resources.getDimension(R.dimen.g_corner_card)
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, radius)
        }
        clipToOutline = true
        // A picture that hasn't arrived (or never will) is a quiet dark tile.
        setBackgroundColor(0x14FFFFFF)
    }
}

/**
 * The big outlined place number of a Top 10 card: thin white outline, nothing inside, so the
 * poster beside it stays the loudest thing.
 */
class OutlineNumberView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        // As approved (2026-11-13): heavy figures about as tall as the poster, a soft white outline,
        // tucked behind the poster's left edge (the card overlaps them).
        strokeWidth = 2f * resources.displayMetrics.density
        color = 0x8CFFFFFF.toInt()
        typeface = ResourcesCompat.getFont(context, R.font.glint_sans_medium)
        isFakeBoldText = true
        textSize = 150f * resources.displayMetrics.density
        letterSpacing = -0.04f
    }

    var number: Int = 0
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
            invalidate()
        }

    /** Titles not in the playlist yet: the number is dimmer. */
    var dim: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            paint.color = if (value) 0x40FFFFFF else 0x8CFFFFFF.toInt()
            invalidate()
        }

    private val text get() = number.toString()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = paint.measureText(text) + paint.strokeWidth * 2
        // Digits only: from the baseline up to the top of the figures.
        val h = -paint.fontMetrics.ascent * 0.78f + paint.strokeWidth * 2
        setMeasuredDimension(w.toInt() + 1, h.toInt() + 1)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawText(text, paint.strokeWidth, height - paint.strokeWidth * 1.5f, paint)
    }
}

/**
 * A row still loading (DESIGN.md: loading shapes): rounded card shapes where its posters will be,
 * with a slow light passing over them, drawn as the row's background so it costs nothing to show.
 * The posters take exactly these places, so nothing moves when they arrive.
 */
class SkeletonRowDrawable(
    private val density: Float,
    /** From the row's left edge to the first card's picture, the picture's size and the step to the next, in dp. */
    private val firstDp: Float, private val widthDp: Float, private val heightDp: Float, private val stepDp: Float,
    private val topDp: Float, private val radiusDp: Float,
) : android.graphics.drawable.Drawable() {
    private val base = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x1AFFFFFF }
    private val band = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = android.graphics.RectF()
    private val shift = android.graphics.Matrix()
    private var shaderWidth = -1f

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val w = b.width().toFloat()
        if (w != shaderWidth) {
            shaderWidth = w
            band.shader = android.graphics.LinearGradient(0f, 0f, w * 0.5f, 0f, intArrayOf(0x00FFFFFF, 0x24FFFFFF, 0x00FFFFFF), null, android.graphics.Shader.TileMode.CLAMP)
        }
        val phase = (android.os.SystemClock.uptimeMillis() % 2400L) / 2400f
        shift.setTranslate(b.left - w * 0.5f + phase * w * 1.5f, 0f)
        band.shader?.setLocalMatrix(shift)
        val r = radiusDp * density
        var x = b.left + firstDp * density
        val top = b.top + topDp * density
        while (x < b.right) {
            rect.set(x, top, x + widthDp * density, top + heightDp * density)
            canvas.drawRoundRect(rect, r, r, base)
            canvas.drawRoundRect(rect, r, r, band)
            x += stepDp * density
        }
        scheduleSelf({ invalidateSelf() }, android.os.SystemClock.uptimeMillis() + 40)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}

/** The last card of a long Home row: a quiet glass tile with an arrow and "See all" (or "and 12 more"). */
class SeeAllDrawable(context: Context, private val label: String) : android.graphics.drawable.Drawable() {
    private val d = context.resources.displayMetrics.density
    private val tile = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x1FFFFFFF }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.3f * d; color = 0xCCFFFFFF.toInt() }
    private val arrow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.6f * d; color = 0xFFFFFFFF.toInt(); strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF2F4F8.toInt(); textSize = 15f * d; textAlign = Paint.Align.CENTER
        typeface = ResourcesCompat.getFont(context, R.font.glint_sans_regular)
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        canvas.drawRect(b, tile)
        val cx = b.exactCenterX()
        val cy = b.exactCenterY() - 12 * d
        val r = 22 * d
        canvas.drawCircle(cx, cy, r, ring)
        canvas.drawLine(cx - 8 * d, cy, cx + 8 * d, cy, arrow)
        canvas.drawLine(cx + 2 * d, cy - 6 * d, cx + 8 * d, cy, arrow)
        canvas.drawLine(cx + 2 * d, cy + 6 * d, cx + 8 * d, cy, arrow)
        canvas.drawText(label, cx, cy + r + 24 * d, text)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}

/** A step's mark in "Getting Home ready": a quiet dot waiting, softly pulsing while working. */
class SkeletonDot(private val density: Float, private val moving: Boolean = false) : android.graphics.drawable.Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun draw(canvas: Canvas) {
        val b = bounds
        val r = 5f * density
        val a = if (moving) (0.45 + 0.55 * (0.5 + 0.5 * kotlin.math.sin(android.os.SystemClock.uptimeMillis() / 260.0))).toFloat() else 0.25f
        paint.color = android.graphics.Color.argb((a * 255).toInt(), 255, 255, 255)
        canvas.drawCircle(b.exactCenterX(), b.exactCenterY(), r, paint)
        if (moving) scheduleSelf({ invalidateSelf() }, android.os.SystemClock.uptimeMillis() + 40)
    }

    override fun getIntrinsicWidth() = (20 * density).toInt()
    override fun getIntrinsicHeight() = (20 * density).toInt()
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}

/**
 * A thin progress line (DESIGN.md: Royal for progress) on a faint track. [share] 0..1 fills it;
 * -1 = how much is unknown: a short Royal piece slides along it.
 */
class ProgressLineDrawable(private val density: Float, accent: Int) : android.graphics.drawable.Drawable() {
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x1FFFFFFF }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
    private val rect = android.graphics.RectF()
    private var shown = 0f
    private var lastAt = 0L

    /**
     * How far it is, 0..1; -1 when it can't be told (a server that doesn't say a list's size). The
     * line always fills forwards at its own steady pace (owner, 2026-11-15: it jumped): it glides
     * to each new value, creeps on while waiting for the next, and never goes back.
     */
    var share: Float = 0f
        set(value) { field = value; if (value == 0f || value <= SLIDING) shown = 0f; invalidateSelf() }

    companion object {
        /** [share] for a step with no measure at all: the sliding piece. */
        const val SLIDING = -2f
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val r = b.height() / 2f
        rect.set(b); canvas.drawRoundRect(rect, r, r, track)
        if (share <= SLIDING) {
            // A step that can't tell how far it is: a short piece slides along the line.
            val w = b.width() * 0.22f
            val phase = (android.os.SystemClock.uptimeMillis() % 1400L) / 1400f
            val x = b.left - w + phase * (b.width() + w)
            rect.set(maxOf(b.left.toFloat(), x), b.top.toFloat(), minOf(b.right.toFloat(), x + w), b.bottom.toFloat())
            if (rect.width() > 0) canvas.drawRoundRect(rect, r, r, fill)
            scheduleSelf({ invalidateSelf() }, android.os.SystemClock.uptimeMillis() + 33)
            return
        }
        val now = android.os.SystemClock.uptimeMillis()
        val dt = if (lastAt == 0L) 0f else (now - lastAt).coerceIn(0L, 60L) / 1000f
        lastAt = now
        when {
            // Unknown: a steady creep that slows as it goes, never reaching the end on its own.
            share < 0f -> shown += (0.9f - shown).coerceAtLeast(0f) * 0.35f * dt
            // Behind: glide up to it (faster when far behind, never a jump).
            shown < share -> shown = minOf(share, shown + maxOf(0.18f, (share - shown) * 2.5f) * dt)
            // At it and not done: creep on a little while the next value comes.
            share < 1f -> shown += (minOf(share + 0.05f, 0.97f) - shown).coerceAtLeast(0f) * 0.3f * dt
        }
        if (shown > 0f) {
            rect.set(b.left.toFloat(), b.top.toFloat(), b.left + b.width() * minOf(shown, 1f), b.bottom.toFloat())
            canvas.drawRoundRect(rect, r, r, fill)
        }
        if (share != 0f && shown < 1f) scheduleSelf({ invalidateSelf() }, now + 33) else lastAt = 0L
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}
