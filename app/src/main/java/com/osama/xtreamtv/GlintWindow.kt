package com.osama.xtreamtv

import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat

/**
 * Glint's small windows (step 6, approved 29 Nov, picture 6-5): a frosted card in the middle of a dimmed screen, the
 * words centred, the choices as pills in one row. The safe choice (Cancel, Keep) is highlighted first, so a second
 * press of OK does nothing; only removing is soft red. No old Android boxes on Glint screens.
 */
object GlintWindow {
    private fun android.content.Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private const val TEXT = GlintInk.TEXT
    private const val SUB = GlintInk.SUB
    private const val DANGER = GlintInk.DANGER
    private const val DANGER_ON_WHITE = GlintInk.DANGER_ON_WHITE
    const val AMBER = 0xFFE0A340.toInt()

    /** A question: [yes] does it, [keep] (highlighted first) leaves everything as it is. */
    fun confirm(a: Activity, title: String, message: String?, yes: String, danger: Boolean = false, keep: String = "Cancel", yesSymbol: Int = 0, onYes: () -> Unit): Dialog {
        lateinit var d: Dialog
        val keepPill = Glint.pill(a, keep).apply { setOnClickListener { d.dismiss() } }
        val yesPill = Glint.pill(a, yes, yesSymbol).apply {
            setOnClickListener { d.dismiss(); onYes() }
            if (danger) setTextColor(ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(DANGER_ON_WHITE, DANGER)))
            if (danger && yesSymbol != 0) Glint.setSymbol(this, yesSymbol, textColors)
        }
        d = show(a, card(a, 0, 0, title, message, listOf(keepPill, yesPill)))
        keepPill.post { keepPill.requestFocus() }
        return d
    }

    /**
     * Something did not work, in plain words (approved picture 6-5): a symbol, what happened, what Glint does about it,
     * then [primary] (highlighted) and an optional [secondary]. Never an error code.
     */
    fun problem(a: Activity, symbol: Int, title: String, message: String?, primary: String, onPrimary: (() -> Unit)? = null,
                secondary: String? = null, onSecondary: (() -> Unit)? = null, symbolColor: Int = AMBER): Dialog {
        lateinit var d: Dialog
        val first = Glint.pill(a, primary).apply { setOnClickListener { d.dismiss(); onPrimary?.invoke() } }
        val pills = mutableListOf<View>(first)
        if (secondary != null) pills += Glint.pill(a, secondary).apply { setOnClickListener { d.dismiss(); onSecondary?.invoke() } }
        d = show(a, card(a, symbol, symbolColor, title, message, pills))
        first.post { first.requestFocus() }
        return d
    }

    /** A notice with one button (OK by default). */
    fun notice(a: Activity, title: String, message: String?, ok: String = "OK", symbol: Int = 0, onOk: (() -> Unit)? = null): Dialog =
        problem(a, symbol, title, message, ok, onOk, symbolColor = TEXT)

    /**
     * A few choices for one thing (a playlist's options, "Not interested"): the title, then the choices as list lines
     * in the quick menu style (one list style everywhere, 20 Nov), Cancel last. The first choice is highlighted.
     */
    fun choices(a: Activity, title: String, message: String?, options: List<Pair<String, () -> Unit>>, dangerLast: Boolean = false): Dialog {
        lateinit var d: Dialog
        val column = GlintList.column(a).apply { setPadding(0, a.dp(14), 0, 0) }
        val lines = options.mapIndexed { i, (label, act) ->
            GlintList.line(a, label) { d.dismiss(); act() }.also { line ->
                if (dangerLast && i == options.lastIndex) (line.getChildAt(line.childCount - 1) as? TextView)
                    ?.setTextColor(ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(DANGER_ON_WHITE, DANGER)))
            }
        }
        lines.forEach { GlintList.add(column, it) }
        GlintList.add(column, GlintList.line(a, "Cancel") { d.dismiss() })
        val box = card(a, 0, 0, title, message, emptyList(), left = true)
        box.addView(column, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        d = show(a, box, 440)
        lines.firstOrNull()?.post { lines.first().requestFocus() }
        return d
    }

    internal fun card(a: Activity, symbol: Int, symbolColor: Int, title: String, message: String?, pills: List<View>, left: Boolean = false): LinearLayout =
        LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            gravity = if (left) Gravity.START else Gravity.CENTER_HORIZONTAL
            setPadding(a.dp(30), a.dp(26), a.dp(30), a.dp(24))
            background = GradientDrawable().apply { cornerRadius = a.dp(24).toFloat(); setColor(GlintInk.CARD); setStroke(1, 0x1FFFFFFF) }
            elevation = a.dp(16).toFloat()
            if (symbol != 0) addView(android.widget.ImageView(a).apply {
                setImageDrawable(ContextCompat.getDrawable(a, symbol)?.mutate()?.apply { setTint(symbolColor) })
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(a.dp(30), a.dp(30)).apply { bottomMargin = a.dp(10) })
            addView(TextView(a).apply {
                text = title
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
                typeface = androidx.core.content.res.ResourcesCompat.getFont(a, R.font.glint_sans_light)
                setTextColor(TEXT)
                gravity = if (left) Gravity.START else Gravity.CENTER_HORIZONTAL
            })
            if (!message.isNullOrBlank()) addView(TextView(a).apply {
                text = message
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = androidx.core.content.res.ResourcesCompat.getFont(a, R.font.glint_sans_regular)
                setTextColor(SUB)
                setLineSpacing(0f, 1.3f)
                gravity = if (left) Gravity.START else Gravity.CENTER_HORIZONTAL
                setPadding(0, a.dp(8), 0, 0)
            })
            // The buttons in the middle, under the words (a FlowRow takes the whole width: they stood on the left); too wide for one line: they wrap.
            val wide = pills.sumOf { it.measure(0, 0); it.measuredWidth + a.dp(12) } > a.dp(420)
            if (pills.isNotEmpty()) addView((if (wide) FlowRow(a) else LinearLayout(a)).apply {
                if (this is LinearLayout) gravity = Gravity.CENTER_HORIZONTAL
                pills.forEach { addView(it, ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = a.dp(6); leftMargin = a.dp(6) }) }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = a.dp(20); gravity = Gravity.CENTER_HORIZONTAL })
        }

    internal fun show(a: Activity, box: View, widthDp: Int = 480): Dialog {
        val d = Dialog(a)
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        d.setContentView(box, ViewGroup.LayoutParams(a.dp(widthDp), ViewGroup.LayoutParams.WRAP_CONTENT))
        d.window?.setBackgroundDrawable(ColorDrawable(0))
        d.window?.setDimAmount(0.65f)
        d.show()
        d.window?.decorView?.let { TouchUi.window(a, it) }
        return d
    }
}
