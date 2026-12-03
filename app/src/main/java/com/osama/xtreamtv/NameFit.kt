package com.osama.xtreamtv

import android.text.Layout
import android.text.StaticLayout
import android.widget.TextView

/** Category names whole on their cards, on as many lines as they need (approved 3 Dec): never cut with "...". */
object NameFit {
    val SIZES = floatArrayOf(17f, 15f, 13f)

    /** The largest of [sizes] whose height fits [room]; the smallest when none does (the card then grows). */
    fun size(sizes: FloatArray, room: Int, heightAt: (Float) -> Int): Float = sizes.firstOrNull { heightAt(it) <= room } ?: sizes.last()

    /** The big name in the categories panel: long names are written smaller, so they stay whole. */
    fun bigSize(name: String): Float = when { name.length <= 18 -> 54f; name.length <= 34 -> 40f; else -> 30f }

    /** The height [name] takes in [view]'s letters at [sp], [width] px wide. */
    fun height(view: TextView, name: CharSequence, sp: Float, width: Int): Int {
        val paint = android.text.TextPaint(view.paint).apply { textSize = sp * view.resources.displayMetrics.scaledDensity }
        return StaticLayout.Builder.obtain(name, 0, name.length, paint, width.coerceAtLeast(1)).setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(false).setLineSpacing(0f, ArabicLines.spacing(name, 1f)).build().height
    }
}
