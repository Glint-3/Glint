package com.osama.xtreamtv

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.widget.TextViewCompat

/**
 * Every list that opens from a button (the quick choices, More, and the pages to come) in the quick
 * menu's style (owner, 20 Nov late: "this general rule for all the sliding taps"; a column of glass
 * pills read as the old app): one solid dark panel, plain lines, the white highlight only on the
 * line you are on, a symbol or a tick on the left, quiet words on the right. Only whole lines show;
 * a longer list moves a line at a time with a soft fade where more follow.
 */
object GlintList {

    /** A line and the gap under it. */
    const val LINE_DP = 44
    const val GAP_DP = 2
    const val PAD_DP = 8

    private fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /**
     * One line. [symbol]: drawn on the left (0 for none); [ticked] with [tickable]: the tick of the
     * one in use (the others keep its room, so the words line up); [note]: quiet words on the right.
     */
    fun line(context: Context, text: String, note: String? = null, symbol: Int = 0, tickable: Boolean = false, ticked: Boolean = false, onClick: () -> Unit): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = true
            isClickable = true
            // Its own highlight (white, dark words): none of the app's general glow under it.
            setTag(R.id.focus_fx, true)
            setPadding(context.dp(14), 0, context.dp(18), 0)
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { cornerRadius = context.dp(999).toFloat(); setColor(0xF2FFFFFF.toInt()) })
                addState(intArrayOf(), GradientDrawable().apply { cornerRadius = context.dp(999).toFloat(); setColor(0) })
            }
            val colors = ContextCompat.getColorStateList(context, R.color.g_pill_text)
            val icon = if (symbol != 0) symbol else if (tickable) R.drawable.ic_g_check else 0
            if (icon != 0) addView(ImageView(context).apply {
                setImageResource(icon)
                imageTintList = colors
                isDuplicateParentStateEnabled = true
                visibility = if (symbol != 0 || ticked) View.VISIBLE else View.INVISIBLE
            }, LinearLayout.LayoutParams(context.dp(18), context.dp(18)).apply { rightMargin = context.dp(12) })
            addView(TextView(context).apply {
                TextViewCompat.setTextAppearance(this, R.style.GText_Body)
                this.text = text
                maxLines = 1
                isDuplicateParentStateEnabled = true
                setTextColor(colors)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (note != null) addView(TextView(context).apply {
                TextViewCompat.setTextAppearance(this, R.style.GText_Label)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.g_text_label))
                this.text = note
                maxLines = 1
                isDuplicateParentStateEnabled = true
                setTextColor(colors)
                alpha = 0.6f
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = context.dp(18) })
            setOnClickListener { onClick() }
        }

    /** The column the lines go in. */
    fun column(context: Context): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val p = context.dp(PAD_DP)
        setPadding(p, p, p, p)
    }

    fun add(column: LinearLayout, line: View) =
        column.addView(line, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, column.context.dp(LINE_DP)).apply { bottomMargin = column.context.dp(GAP_DP) })

    /**
     * The panel round [column], sized to whole lines: as many as fit in [roomPx] (at least 3).
     * Returns the panel and how many lines show. The panel moves by whole lines only ([showLine]).
     */
    fun panel(context: Context, column: LinearLayout, roomPx: Int): Pair<ScrollView, Int> {
        val step = context.dp(LINE_DP + GAP_DP)
        val pad = context.dp(PAD_DP)
        val count = column.childCount
        val shown = minOf(count, ((roomPx - pad * 2) / step).coerceAtLeast(3))
        val panel = object : ScrollView(context) {
            override fun computeScrollDeltaToGetChildRectOnScreen(rect: android.graphics.Rect?): Int = 0
        }.apply {
            isVerticalScrollBarEnabled = false
            isVerticalFadingEdgeEnabled = count > shown
            setFadingEdgeLength(context.dp(36))
            isFocusable = false
            // Solid, so the page behind never shows through its lines (owner, 20 Nov).
            background = GradientDrawable().apply {
                cornerRadius = context.dp(20).toFloat()
                setColor(0xFA111419.toInt())
                setStroke(context.dp(1), 0x1FFFFFFF)
            }
            clipToOutline = true
            elevation = context.dp(16).toFloat()
            addView(column)
        }
        panel.tag = intArrayOf(0, shown)
        return panel to shown
    }

    /** The panel's height for [shown] lines. */
    fun height(context: Context, shown: Int) = shown * context.dp(LINE_DP + GAP_DP) + context.dp(PAD_DP) * 2 - context.dp(GAP_DP)

    /** It comes in softly from just above. */
    fun appear(panel: View) {
        panel.alpha = 0f
        panel.translationY = -panel.context.dp(8).toFloat()
        panel.animate().alpha(1f).translationY(0f).setDuration(GlintMotion.LIST_IN).setInterpolator(android.view.animation.DecelerateInterpolator()).start()
    }

    /** Keeps line [i] of the panel holding [column] in sight, moving by whole lines. */
    fun showLine(column: LinearLayout, i: Int) {
        val panel = column.parent as? ScrollView ?: return
        val state = panel.tag as? IntArray ?: return
        if (i < state[0]) state[0] = i
        if (i >= state[0] + state[1]) state[0] = i - state[1] + 1
        panel.smoothScrollTo(0, state[0] * column.context.dp(LINE_DP + GAP_DP))
    }
}
