package com.osama.xtreamtv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.TextPaint
import android.text.TextUtils
import android.view.KeyEvent
import android.view.View
import androidx.core.content.res.ResourcesCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The TV guide's grid (approved picture lt-guide, 19 Nov; owner 27 Nov: two hours across, one line per box,
 * six channels in view): rows by channel, a red line
 * for now, each programme with a thin colour edge by type and a white highlight when the remote is on it.
 *
 * One view draws everything (a weak TV draws one canvas faster than hundreds of boxes); the remote moves a
 * highlight over it: Left / Right along a row (the hours slide by half an hour at the edges), Up / Down between
 * rows at the same time. Up from the first row hands the focus back to the page ([Host.leaveTop]).
 */
class GuideGridView(context: Context, private val host: Host) : View(context) {

    /** One row: a channel, its number, logo, and its programmes once read (null: still being read). */
    class Row(val key: String, val number: String?, val name: String, val logo: String?, var programmes: List<Guide.Programme>? = null, val type: Kind? = null)

    enum class Kind(val color: Int) { SPORT(0xFF2EC4B6.toInt()), NEWS(0xFFF5A524.toInt()), MOVIE(0xFF8B7CF6.toInt()), KIDS(0xFFF472B6.toInt()) }

    interface Host {
        /** The highlight moved: the page's top shows this programme (null: a row with no guide). */
        fun focused(row: Int, programme: Guide.Programme?)
        /** OK on a programme (or on a row with no guide). */
        fun picked(row: Int, programme: Guide.Programme?)
        /** Hold OK. */
        fun held(row: Int, programme: Guide.Programme?)
        /** Up from the first row. */
        fun leaveTop()
        /** These rows are about to show: read their programmes if not yet. */
        fun need(rows: IntRange)
        /** A logo for a row (drawn when it arrives). */
        fun logo(row: Int): Drawable?
        /** A programme's type for its colour edge (channel category first, then title words). */
        fun kind(row: Int, p: Guide.Programme): Kind?
    }

    var rows: List<Row> = emptyList()
        set(value) { field = value; focusRow = focusRow.coerceIn(0, (value.size - 1).coerceAtLeast(0)); topRow = 0; invalidate(); askRows() }

    private fun dp(v: Float) = v * resources.displayMetrics.density
    private fun sp(v: Float) = v * resources.displayMetrics.scaledDensity

    private val leftCol = dp(250f)
    private val headerH = maxOf(dp(40f), resources.getDimension(R.dimen.g_text_label) * 3f)
    // One line of text per box (the time is on the page's top for the highlighted one); grows with the text
    // size setting (size rule).
    private val rowH = maxOf(dp(46f), resources.getDimension(R.dimen.g_text_body) * 2.6f)
    private val gap = dp(6f)
    private val radius = dp(10f)
    private val windowSec = 2 * 3600L
    private val half = 1800L
    /** From an empty row, a highlight within this of now goes back to now (fromEmptyRow); further away it stays. */
    private val EMPTY_ROW_BACK_SEC = 4 * 3600L

    /** The first hour shown (on a half hour), the highlighted row and the time the highlight follows. */
    var windowStart: Long = align(now() - half)
        private set
    var focusRow = 0
        private set
    private var focusTime = now()
    private var topRow = 0

    private val earliest get() = align(now() - 6 * 3600)
    private val latest get() = align(now() + 3 * 86_400L) - windowSec

    private fun now() = System.currentTimeMillis() / 1000
    private fun align(t: Long) = t - Math.floorMod(t, half)

    private val sans = ResourcesCompat.getFont(context, R.font.glint_sans_regular) ?: Typeface.DEFAULT
    private val medium = ResourcesCompat.getFont(context, R.font.glint_sans_medium) ?: Typeface.DEFAULT_BOLD
    // Programme titles at 14 in the boxes (owner, 27 Nov: more of each title fits); times at 13, the smallest
    // the app uses on a TV. Both follow the text size setting (14 is 7/8 of the body size).
    private val title = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = medium; textSize = resources.getDimension(R.dimen.g_text_body) * 0.875f; color = 0xFFF2F4F8.toInt() }
    /** The channel's name in the left column stays at the body size. */
    private val channelName = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = medium; textSize = resources.getDimension(R.dimen.g_text_body); color = 0xFFF2F4F8.toInt() }
    private val small = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = sans; textSize = resources.getDimension(R.dimen.g_text_label); color = 0xFF9AA3B5.toInt() }
    private val numberPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = sans; textSize = resources.getDimension(R.dimen.g_text_label); color = 0xFF9AA3B5.toInt() }
    private val headerPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = sans; textSize = resources.getDimension(R.dimen.g_text_label); color = 0xFF9AA3B5.toInt() }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val light = LoadingLight()
    private val LOADING = arrayOf(floatArrayOf(.24f, .35f, .18f, .23f), floatArrayOf(.41f, .19f, .40f), floatArrayOf(.18f, .18f, .29f, .35f),
        floatArrayOf(.51f, .49f), floatArrayOf(.22f, .38f, .40f), floatArrayOf(.31f, .28f, .41f), floatArrayOf(.18f, .44f, .38f))
    private val rect = RectF()
    private val clock = Clock.fmt()
    /** The widest time label in the chosen clock (b25: 12 hours is wider). */
    private val clockSample = if (Clock.pattern() == "HH:mm") "00:00" else "12:00 PM"

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        setTag(R.id.focus_fx, true)
    }

    // ---- Moving ----

    /** Show [t] (Now, Tonight 20:00, a day): the hours from there, the highlight on what is on then. */
    fun jumpTo(t: Long) {
        // Half an hour before the time asked, so the red line and what just started stay in sight.
        windowStart = align(t - half).coerceIn(earliest, latest)
        focusTime = t.coerceAtLeast(windowStart)
        invalidate(); report()
    }

    fun focusRowAt(i: Int) {
        if (rows.isEmpty()) return
        focusRow = i.coerceIn(0, rows.size - 1)
        keepRowShown(); invalidate(); report()
    }

    /**
     * Leaving a row with no programme under the highlight ("No guide for this channel"): the next row lands on
     * what is on now, not on whatever time the highlight had drifted to there (TV 4 Dec: Iqraa -> Al Nas TV
     * landed on a show at 21:30 instead of the one on now). If Right on the empty row had moved the hours on,
     * they come back to now too. Not when the highlight is far from now (Tomorrow, a later day): that stays.
     */
    private fun fromEmptyRow() {
        if (current() != null) return
        val n = now()
        if (kotlin.math.abs(focusTime - n) > EMPTY_ROW_BACK_SEC) return
        focusTime = n
        if (n < windowStart || n >= windowStart + windowSec) windowStart = align(n - half).coerceIn(earliest, latest)
    }

    private fun current(): Guide.Programme? =
        rows.getOrNull(focusRow)?.programmes?.firstOrNull { it.start <= focusTime && it.end > focusTime }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (rows.isEmpty()) return super.onKeyDown(keyCode, event)
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> { if (focusRow == 0) { host.leaveTop(); return true }; fromEmptyRow(); focusRow--; keepRowShown() }
            KeyEvent.KEYCODE_DPAD_DOWN -> { if (focusRow >= rows.size - 1) return true; fromEmptyRow(); focusRow++; keepRowShown() }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                val p = current()
                val target = (p?.start ?: focusTime) - 1
                if (target < earliest) return true
                // The programme before, from its own start (or the half hour before when there is none).
                val before = rows[focusRow].programmes?.lastOrNull { it.start <= target && it.end > target }
                // A long one that began long ago: the highlight goes back half an hour at a time, not to its start.
                focusTime = before?.let { maxOf(it.start, minOf(target, windowStart) - half + 1) } ?: (focusTime - half)
                if (focusTime < windowStart) windowStart = align(focusTime).coerceAtLeast(earliest)
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                val p = current()
                val target = p?.end ?: (focusTime + half)
                if (target >= latest + windowSec) return true
                focusTime = target
                while (focusTime >= windowStart + windowSec) windowStart += half
                // A long programme just entered: keep its start in sight when it fits.
                windowStart = windowStart.coerceIn(earliest, latest)
            }
            // OK acts when it is let go, so Hold OK can be told from it; a held key acts once.
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                if (event.repeatCount == 0) okDown = true
                else if (okDown && event.eventTime - event.downTime >= android.view.ViewConfiguration.getLongPressTimeout()) { okDown = false; host.held(focusRow, current()) }
                return true
            }
            else -> return super.onKeyDown(keyCode, event)
        }
        invalidate(); report()
        return true
    }

    private var okDown = false

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
            if (okDown) { okDown = false; host.picked(focusRow, current()) }
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    // ---- Under a finger (a tablet or a phone) ----

    private var dragX = 0f
    private var dragY = 0f

    /** The row under [y], or -1 above the rows or below the last one. */
    private fun rowAt(y: Float): Int {
        if (y < headerH) return -1
        val i = topRow + ((y - headerH) / (rowH + gap)).toInt()
        return if (i in rows.indices) i else -1
    }

    /** The moment under [x]; on the channel's own column, the moment the highlight is on. */
    private fun timeAt(x: Float): Long =
        if (x < leftCol) focusTime else windowStart + ((x - leftCol) / (width - leftCol).coerceAtLeast(1f) * windowSec).toLong()

    /** Puts the highlight on the cell under the finger; true when it was there already. */
    private fun choose(x: Float, y: Float): Boolean? {
        val row = rowAt(y)
        if (row < 0) return null
        val t = timeAt(x)
        val under = rows[row].programmes?.firstOrNull { it.start <= t && it.end > t }
        val same = row == focusRow && under === current()
        focusRow = row
        focusTime = t
        if (!isFocused) requestFocus()
        invalidate(); report()
        return same
    }

    private val finger by lazy { android.view.GestureDetector(context, object : android.view.GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: android.view.MotionEvent): Boolean { dragX = 0f; dragY = 0f; return true }
        // The first tap chooses a programme (its details at the top), a tap on the chosen one opens it: OK on a TV.
        override fun onSingleTapUp(e: android.view.MotionEvent): Boolean {
            if (choose(e.x, e.y) == true) host.picked(focusRow, current())
            return true
        }
        override fun onLongPress(e: android.view.MotionEvent) {
            if (choose(e.x, e.y) != null) { performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); host.held(focusRow, current()) }
        }
        // A drag moves the hours (sideways, half an hour at a time) or the channels (up and down, a row at a time).
        override fun onScroll(e1: android.view.MotionEvent?, e2: android.view.MotionEvent, dx: Float, dy: Float): Boolean {
            if (rows.isEmpty()) return false
            parent?.requestDisallowInterceptTouchEvent(true)
            dragX += dx; dragY += dy
            val halfW = (width - leftCol) * half / windowSec
            val hours = steps(dragX, halfW)
            if (hours != 0) { dragX -= hours * halfW; windowStart = (windowStart + hours * half).coerceIn(earliest, latest) }
            val down = steps(dragY, rowH + gap)
            if (down != 0) {
                dragY -= down * (rowH + gap)
                topRow = (topRow + down).coerceIn(0, (rows.size - visibleRows()).coerceAtLeast(0))
                askRows()
            }
            if (hours != 0 || down != 0) invalidate()
            return true
        }
    }) }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: android.view.MotionEvent): Boolean =
        // Only on a tablet or a phone: on a TV (also one with a mouse) the grid is as it always was.
        if (Device.isTouch(context)) finger.onTouchEvent(event) || super.onTouchEvent(event) else super.onTouchEvent(event)

    companion object {
        /** How many whole [unit]s a drag of [moved] has covered (towards zero). */
        internal fun steps(moved: Float, unit: Float): Int = if (unit <= 0f) 0 else (moved / unit).toInt()
    }

    /** The page's top told what the highlight is on (also when a row's programmes arrive). */
    fun report() { host.focused(focusRow, current()) }

    private fun visibleRows(): Int = ((height - headerH) / (rowH + gap)).toInt().coerceAtLeast(1)

    private fun keepRowShown() {
        val n = visibleRows()
        if (focusRow < topRow) topRow = focusRow
        if (focusRow >= topRow + n) topRow = focusRow - n + 1
        askRows()
    }

    private fun askRows() {
        if (rows.isEmpty()) return
        val n = visibleRows()
        host.need(topRow until minOf(rows.size, topRow + n + 4))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { super.onSizeChanged(w, h, oldw, oldh); askRows() }

    // ---- Drawing ----

    private fun x(t: Long): Float {
        val gridW = width - leftCol
        return leftCol + (t - windowStart).toFloat() / windowSec * gridW
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val now = now()
        val we = windowStart + windowSec
        // The hours along the top.
        var t = windowStart
        // (an hour that would sit under the red time label is left out)
        val nowX = if (now in windowStart until we) x(now) else -1e6f
        val labelHalf = headerPaint.measureText(clockSample) / 2 + dp(10f)
        while (t < we) {
            val hx = x(t) + dp(6f)
            if (hx + headerPaint.measureText(clockSample) < nowX - labelHalf || hx > nowX + labelHalf) canvas.drawText(clock.format(Date(t * 1000)), hx, headerH * 0.62f, headerPaint)
            t += half
        }
        // Rows.
        val n = visibleRows()
        for (i in topRow until minOf(rows.size, topRow + n + 1)) {
            val top = headerH + (i - topRow) * (rowH + gap)
            if (top > height) break
            drawRow(canvas, i, top, now, we)
        }
        // Now: a red line with its time.
        if (now in windowStart until we) {
            val nx = x(now)
            fill.color = 0xFFE5484D.toInt()
            canvas.drawRect(nx - dp(1f), headerH, nx + dp(1f), height.toFloat(), fill)
            val label = clock.format(Date(now * 1000))
            val w = headerPaint.measureText(label) + dp(16f)
            rect.set(nx - w / 2, dp(6f), nx + w / 2, headerH - dp(8f))
            canvas.drawRoundRect(rect, rect.height() / 2, rect.height() / 2, fill)
            val c = headerPaint.color
            headerPaint.color = 0xFFFFFFFF.toInt()
            canvas.drawText(label, nx - (w - dp(16f)) / 2, rect.centerY() + headerPaint.textSize * 0.35f, headerPaint)
            headerPaint.color = c
        }
    }

    private fun drawRow(canvas: Canvas, i: Int, top: Float, now: Long, we: Long) {
        val row = rows[i]
        // The channel: logo (or its letters) with its number on it, as on the Live TV page, then the name.
        val logoH = minOf(dp(36f), rowH - dp(8f)); val logoW = logoH * 16f / 9f
        rect.set(0f, top + (rowH - logoH) / 2, logoW, top + (rowH + logoH) / 2)
        fill.color = 0xFF1A1D26.toInt()
        canvas.drawRoundRect(rect, dp(8f), dp(8f), fill)
        val d = host.logo(i)
        if (d != null) {
            val pad = dp(4f)
            d.setBounds((rect.left + pad).toInt(), (rect.top + pad / 2).toInt(), (rect.right - pad).toInt(), (rect.bottom - pad * 1.5f).toInt())
            d.draw(canvas)
        } else {
            val letters = Channels.letters(row.name)
            // A long number ("732", 4 Dec on the TV) covered the letters: they sit above its tag.
            val lift = if ((row.number?.length ?: 0) >= 3) (numberPaint.textSize + dp(2f)) / 2 else 0f
            canvas.drawText(letters, rect.centerX() - title.measureText(letters) / 2, rect.centerY() + title.textSize * 0.35f - lift, title)
        }
        row.number?.let { n ->
            val tw = numberPaint.measureText(n) + dp(8f)
            val th = numberPaint.textSize + dp(2f)
            val tag = RectF(rect.left, rect.bottom - th, rect.left + tw, rect.bottom)
            fill.color = 0xCC0B0D12.toInt()
            canvas.drawRoundRect(tag, dp(5f), dp(5f), fill)
            val c = numberPaint.color
            numberPaint.color = 0xFFF2F4F8.toInt()
            canvas.drawText(n, tag.left + dp(4f), tag.bottom - dp(1f) - numberPaint.descent(), numberPaint)
            numberPaint.color = c
        }
        val textX = logoW + dp(12f)
        val textW = leftCol - textX - dp(12f)
        canvas.drawText(TextUtils.ellipsize(row.name, channelName, textW, TextUtils.TruncateAt.END).toString(), textX, top + rowH / 2 + channelName.textSize * 0.35f, channelName)

        val progs = row.programmes
        val left = leftCol; val right = width.toFloat()
        if (progs == null) {
            // Loading shapes while the row is read: lengths like programmes', different row by row (approved 2 Dec).
            fill.color = 0xFF14171F.toInt()
            val over = light.over(this)
            var l = left
            for (share in LOADING[i % LOADING.size]) {
                val w = (right - left) * share
                rect.set(l, top, l + w - gap, top + rowH)
                canvas.drawRoundRect(rect, radius, radius, fill)
                if (over != null) canvas.drawRoundRect(rect, radius, radius, over)
                l += w
            }
            if (over != null) postInvalidateDelayed(LoadingLight.STEP_MS)
            return
        }
        val shown = progs.filter { it.end > windowStart && it.start < we }
        if (shown.isEmpty()) {
            val focusedHere = i == focusRow && hasFocus()
            fill.color = if (focusedHere) 0xF2FFFFFF.toInt() else 0xFF14171F.toInt()
            rect.set(left, top, right, top + rowH); canvas.drawRoundRect(rect, radius, radius, fill)
            small.color = if (focusedHere) 0xFF3A4150.toInt() else 0xFF6E7687.toInt()
            val words = if (progs.isEmpty()) "No guide for this channel  ·  OK to watch" else "Nothing in these hours"
            // The red "now" line never runs through the words (4 Dec): they start after it when it would.
            var tx = left + dp(18f)
            val nx = if (now in windowStart until we) x(now) else -1e6f
            if (nx > tx - dp(8f) && nx < tx + small.measureText(words) + dp(8f)) tx = nx + dp(14f)
            canvas.drawText(words, tx, top + rowH * 0.58f, small)
            small.color = 0xFF9AA3B5.toInt()
            return
        }
        // A sliver (a programme ending just after the left edge, or a few minutes long) is not drawn: it read as a
        // stray mark; the box after it starts where it began, so the row never shows a hole (owner, 27 Nov). A narrow
        // box has no colour edge, only its shape.
        var from: Float? = null
        for (p in shown) {
            val l = from ?: (maxOf(x(p.start), left) + gap / 2)
            val r = minOf(x(p.end), right) - gap / 2
            if (r - l < dp(28f)) { from = l; continue }
            from = null
            val focused = i == focusRow && hasFocus() && p.start <= focusTime && p.end > focusTime
            rect.set(l, top, r, top + rowH)
            fill.color = if (focused) 0xF2FFFFFF.toInt() else 0xFF1A1D26.toInt()
            canvas.drawRoundRect(rect, radius, radius, fill)
            if (r - l >= dp(56f)) host.kind(i, p)?.let { k ->
                fill.color = k.color
                rect.set(l + dp(8f), top + dp(11f), l + dp(11f), top + rowH - dp(11f))
                canvas.drawRoundRect(rect, dp(2f), dp(2f), fill)
            }
            val tx = l + dp(19f)
            val tw = r - tx - dp(8f)
            // One line: the name. Too short a box for a few letters shows only its colour (no "P…").
            if (tw > dp(44f)) {
                title.color = if (focused) 0xFF0B0D12.toInt() else 0xFFF2F4F8.toInt()
                canvas.drawText(TextUtils.ellipsize(ProgrammeTitle.name(p.title), title, tw, TextUtils.TruncateAt.END).toString(), tx, top + rowH / 2 + title.textSize * 0.35f, title)
                title.color = 0xFFF2F4F8.toInt()
            }
            // On now: a thin line of how far it has gone.
            if (now in p.start until p.end) {
                val frac = (now - p.start).toFloat() / (p.end - p.start)
                val by = top + rowH - dp(5f)
                fill.color = if (focused) 0x330B0D12 else 0x33FFFFFF
                canvas.drawRect(tx, by, r - dp(14f), by + dp(2f), fill)
                fill.color = if (focused) 0xFF0B0D12.toInt() else 0xFFF2F4F8.toInt()
                canvas.drawRect(tx, by, tx + (r - dp(14f) - tx) * frac, by + dp(2f), fill)
            }
        }
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        invalidate()
        if (gainFocus) report()
    }

    /** Redraw every minute (the red line moves, programmes end). */
    private val tick = object : Runnable {
        override fun run() { invalidate(); postDelayed(this, 60_000) }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); postDelayed(tick, 60_000) }
    override fun onDetachedFromWindow() { removeCallbacks(tick); super.onDetachedFromWindow() }
}
