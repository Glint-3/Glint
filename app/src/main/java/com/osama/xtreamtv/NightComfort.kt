package com.osama.xtreamtv

import android.content.Context
import android.graphics.Canvas
import android.view.View

/**
 * Night comfort (approved 3 Dec): a softer picture for watching in the dark, off as it comes. A warm and a dark sheet
 * over the video only; the controls and panels keep their colours. The film itself is never changed.
 */
object NightComfort {
    const val OFF = 0
    const val WARM = 1
    const val DIM = 2
    const val BOTH = 3
    val NAMES = listOf("Off", "Warm", "Dim", "Warm and dim")
    val STRENGTHS = listOf("Soft", "Medium", "Strong")
    /** The hours it can start by itself (-1: never); it ends at [UNTIL]. */
    val HOURS = listOf(-1, 20, 21, 22, 23)
    const val UNTIL = 6

    fun hourName(h: Int) = if (h < 0) "Never" else "$h:00"
    fun fromWords(h: Int) = if (h < 0) "Never" else "$h:00 to 0$UNTIL:00"

    /** [mode]: turned on by hand. [last]: what it was last, used when it starts by itself. [skip]: the night it was turned off on. */
    data class State(val mode: Int, val last: Int, val from: Int, val skip: Long)

    /** The night (the day it began) when [day], [hour] is inside the hours of [from]; null outside them. */
    fun night(from: Int, day: Long, hour: Int): Long? = when {
        from < 0 -> null
        hour >= from -> day
        hour < UNTIL -> day - 1
        else -> null
    }

    /** What is on now. */
    fun active(s: State, day: Long, hour: Int): Int {
        if (s.mode != OFF) return s.mode
        val n = night(s.from, day, hour) ?: return OFF
        return if (n == s.skip) OFF else s.last
    }

    /**
     * [to] chosen by hand. In its own hours Off lasts for that night only, and another look is the one those hours
     * keep (it still ends by itself in the morning).
     */
    fun pick(s: State, to: Int, day: Long, hour: Int): State {
        val n = night(s.from, day, hour)
        val last = if (to == OFF) s.last else to
        return if (n != null) s.copy(mode = OFF, last = last, skip = if (to == OFF) n else NONE) else s.copy(mode = to, last = last)
    }

    const val NONE = -1L

    private fun strong(strength: Int) = floatArrayOf(0.6f, 1f, 1.45f)[strength.coerceIn(0, 2)]

    /** The warm sheet's colour, see-through (0: none). Dark orange, so black stays close to black. */
    fun warm(mode: Int, strength: Int): Int = if (mode and WARM == 0) 0 else argb(0.30f * strong(strength), 0x582400)

    /** The dark sheet's colour. */
    fun dim(mode: Int, strength: Int): Int = if (mode and DIM == 0) 0 else argb(0.30f * strong(strength), 0)

    private fun argb(alpha: Float, rgb: Int) = ((alpha.coerceIn(0f, 0.6f) * 255).toInt() shl 24) or rgb

    private fun now(): Pair<Long, Int> {
        val c = java.util.Calendar.getInstance()
        val day = (c.timeInMillis + c.get(java.util.Calendar.ZONE_OFFSET) + c.get(java.util.Calendar.DST_OFFSET)) / 86_400_000L
        return day to c.get(java.util.Calendar.HOUR_OF_DAY)
    }

    fun active(prefs: Prefs): Int = now().let { (d, h) -> active(prefs.nightState, d, h) }
    fun pick(prefs: Prefs, to: Int) = now().let { (d, h) -> prefs.nightState = pick(prefs.nightState, to, d, h) }

    /** The two sheets, drawn over the video. */
    class Sheet(context: Context) : View(context) {
        private var warm = 0
        private var dim = 0
        init { isFocusable = false; isClickable = false; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO; visibility = GONE }

        /** True when something shows. */
        fun set(mode: Int, strength: Int): Boolean {
            val w = warm(mode, strength); val d = dim(mode, strength)
            if (w != warm || d != dim) { warm = w; dim = d; invalidate() }
            val on = w != 0 || d != 0
            visibility = if (on) VISIBLE else GONE
            return on
        }

        override fun onDraw(canvas: Canvas) {
            if (warm != 0) canvas.drawColor(warm)
            if (dim != 0) canvas.drawColor(dim)
        }
    }
}
