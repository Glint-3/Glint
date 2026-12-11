package com.osama.xtreamtv

import android.content.Context
import android.content.res.ColorStateList
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * One shape for a page with nothing to show (approved 3 Dec): a grey symbol, a thin line saying what it is, a grey
 * line saying what to do, and one or two pills. Loading is the page's own skeleton shapes.
 */
object GlintState {
    private fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    fun box(c: Context, symbol: Int, head: String, line: String?, pills: List<View> = emptyList()): LinearLayout = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        addView(ImageView(c).apply {
            setImageResource(symbol)
            imageTintList = ColorStateList.valueOf(0xFF9AA3B5.toInt())
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(c.dp(40), c.dp(40)).apply { bottomMargin = c.dp(20) })
        addView(TextView(c).apply {
            text = head
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f)
            typeface = androidx.core.content.res.ResourcesCompat.getFont(c, R.font.glint_sans_light)
            setTextColor(GlintInk.TEXT)
            gravity = Gravity.CENTER
        })
        if (!line.isNullOrBlank()) addView(TextView(c).apply {
            text = line
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = androidx.core.content.res.ResourcesCompat.getFont(c, R.font.glint_sans_regular)
            setTextColor(0xFF9AA3B5.toInt())
            setLineSpacing(0f, 1.25f)
            gravity = Gravity.CENTER
            maxWidth = c.dp(400)
            setPadding(0, c.dp(11), 0, 0)
        })
        if (pills.isNotEmpty()) addView(FlowRow(c).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            pills.forEach { addView(it, ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = c.dp(5); rightMargin = c.dp(5) }) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = c.dp(21) })
    }

    /** The problem shape, with Try again (the page's main colour) and the connection check. */
    fun problem(c: Context, e: Throwable, onAgain: () -> Unit): LinearLayout {
        val (head, line) = Problem.state(c, e)
        // In the report (cleaned by Redact) and counted for the family dashboard's daily line.
        Diag.log("error", "a list could not be loaded on ${Diag.screen}: ${e.javaClass.simpleName} ${e.message.orEmpty().take(160)}")
        FamilyReports.count("lists_failed")
        return problem(c, head, line, onAgain)
    }

    fun problem(c: Context, head: String, line: String?, onAgain: () -> Unit): LinearLayout = box(c, R.drawable.ic_g_wifi_off, head, line, listOf(
        Glint.pill(c, "Try again", R.drawable.ic_g_refresh, main = true).apply { setOnClickListener { onAgain() } },
        Glint.pill(c, "Connection check").apply { setOnClickListener {
            // It opens Settings: the Settings PIN first (review 10 Dec).
            val open = { c.startActivity(SettingsActivity.openAt(c, "help", "connection")) }
            (c as? android.app.Activity)?.let { PinLock.guardSettings(it, open) } ?: open()
        } },
    ))

    /** The first pill of a box, for the highlight. */
    fun firstPill(box: LinearLayout): View? = (box.getChildAt(box.childCount - 1) as? FlowRow)?.getChildAt(0)
}
