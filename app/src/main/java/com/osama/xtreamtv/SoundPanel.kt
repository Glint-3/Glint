package com.osama.xtreamtv

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.widget.TextViewCompat

/**
 * The panel of what to hear and read: Sound, Subtitles, Version, side by side (owner, 22 Nov night).
 * One piece, used by the title page and by the player (copies plan, step 6: the panel was built by
 * hand inside the title page, and the player had two dialogs of its own).
 *
 * It draws what the rules say ([CopyChoice.Panel]) and decides nothing itself:
 *  - a list never appears or disappears because of a pick; the lines are drawn again where they are;
 *  - each list moves on its own under its title when it is longer than the room under the panel;
 *  - the Version list is there only when the rules give versions;
 *  - the highlight stays inside the panel: a line that is gone gives it to the sound ticked.
 */
class SoundPanel(private val context: Context, private val root: FrameLayout) {
    /** A line under the Subtitles list that is not a subtitle ("On the picture already"). [small]: quieter, at the list's foot. */
    class Extra(val label: String, val note: String?, val small: Boolean, val onClick: () -> Unit)

    companion object {
        const val SOUND = "Sound"
        const val SUBTITLES = "Subtitles"
        const val VERSION = "Version"
        /** A version's line holds two rows of words. */
        const val VERSION_LINE_DP = 56
    }

    /** The lines' holder while the panel is open, else null. Its parent is the panel itself. */
    var body: LinearLayout? = null
        private set

    val isOpen get() = body != null

    /** Called for every line as it is made (the title page closes its lists when the highlight leaves them). */
    var watch: (View) -> Unit = {}

    private var model: () -> CopyChoice.Panel? = { null }
    private var onPick: (String, String) -> Unit = { _, _ -> }
    private var extra: () -> Extra? = { null }
    private var top = 0
    private var left = 0
    private var bottom: Int? = null
    private var centerOn: Int? = null
    private var scrim: View? = null

    /** The panel went away (Back, or [close]): the screen puts its highlight back. */
    var onClosed: () -> Unit = {}

    private fun dp(v: Int) = (v * context.resources.displayMetrics.density).toInt()

    /**
     * Opens the panel with its top left corner at [top], [left] inside [root] (moved left when it
     * would pass the screen's edge). [focusOn]: the line to highlight (its column and value), else
     * the sound ticked. [onPick]: a line was pressed, with its column and value; the caller keeps
     * the pick and calls [refill].
     */
    fun open(
        top: Int, left: Int, focusOn: String?, model: () -> CopyChoice.Panel?, extra: () -> Extra? = { null },
        bottom: Int? = null, dim: Boolean = false, centerOn: Int? = null, onPick: (String, String) -> Unit,
    ) {
        close()
        this.model = model; this.onPick = onPick; this.extra = extra; this.top = top; this.left = left; this.bottom = bottom; this.centerOn = centerOn
        // The player: the panel stands with its foot at [bottom] and grows upward; the picture is a
        // little darker under it, so the white highlight reads on a bright scene.
        if (dim) scrim = View(context).apply { setBackgroundColor(0x73000000) }.also { root.addView(it, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)) }
        val b = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        body = b
        val focus = fill(focusOn)
        val holder = FrameLayout(context).apply {
            background = GradientDrawable().apply { cornerRadius = dp(20).toFloat(); setColor(0xFF111419.toInt()); setStroke(dp(1), 0x1FFFFFFF) }
            clipToOutline = true
            elevation = dp(16).toFloat()
            addView(b)
        }
        root.addView(holder, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = top })
        place(holder)
        GlintList.appear(holder)
        (focus ?: fallback())?.let { v -> v.post { v.requestFocus() } }
    }

    /** The lines drawn again after a pick, with the highlight on [focusOn] (a column and a value) or, when that line is gone, on the sound ticked. */
    fun refill(focusOn: String?) {
        val b = body ?: return
        val line = fill(focusOn)
        (b.parent as? View)?.let { place(it) }
        (line ?: fallback())?.requestFocus()
    }

    fun close() {
        val b = body ?: return
        val holder = b.parent as? View
        (holder?.parent as? ViewGroup)?.removeView(holder)
        scrim?.let { root.removeView(it) }
        scrim = null
        body = null
        onClosed()
    }

    /**
     * The arrows move inside the panel and never out of it; Back closes it. Returns true when the
     * key was the panel's. (The title page keeps its own guard; the player uses this.)
     */
    fun key(event: KeyEvent): Boolean {
        val b = body ?: return false
        val dir = when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> View.FOCUS_UP
            KeyEvent.KEYCODE_DPAD_DOWN -> View.FOCUS_DOWN
            KeyEvent.KEYCODE_DPAD_LEFT -> View.FOCUS_LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> View.FOCUS_RIGHT
            else -> 0
        }
        if (event.keyCode == KeyEvent.KEYCODE_BACK) { if (event.action == KeyEvent.ACTION_UP) close(); return true }
        if (dir == 0) return false
        if (event.action != KeyEvent.ACTION_DOWN) return true
        val f = b.findFocus()
        if (f == null) { fallback()?.requestFocus(); return true }
        runCatching { android.view.FocusFinder.getInstance().findNextFocus(b, f, dir) }.getOrNull()?.requestFocus()
        return true
    }

    private fun fallback(): View? {
        val b = body ?: return null
        return b.findViewWithTag<View>(SOUND + model()?.soundNow) ?: b.getFocusables(View.FOCUS_DOWN).firstOrNull()
    }

    /** Keeps the panel on the screen: its left edge where asked, moved left when its width needs it. */
    private fun place(holder: View) {
        holder.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val lp = holder.layoutParams as FrameLayout.LayoutParams
        // Over the middle of its button when one is given (the player: the button sits mid-screen), else from its left edge.
        val from = centerOn?.let { it - holder.measuredWidth / 2 } ?: left
        val want = from.coerceAtMost(root.width - holder.measuredWidth - dp(48)).coerceAtLeast(dp(24))
        val wantTop = bottom?.let { (it - holder.measuredHeight).coerceAtLeast(dp(24)) } ?: top
        if (lp.leftMargin != want || lp.topMargin != wantTop) { lp.leftMargin = want; lp.topMargin = wantTop; holder.layoutParams = lp }
    }

    private fun fill(focusOn: String?): View? {
        val b = body ?: return null
        b.removeAllViews()
        val p = model() ?: return null
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintTitle", "panel: sound ${p.soundNow}, subtitles ${p.subtitlesNow} of ${p.subtitles.map { it.value }}, version ${p.versions.firstOrNull { it.value == p.versionNow }?.label} of ${p.versions.size}, plays a ${p.play.height}p copy (read ${p.play.read})")
        // Whole lines that fit under the panel's top, down to the screen's edge (worked out per list: a version's line is taller).
        val step = dp(GlintList.LINE_DP + GlintList.GAP_DP)
        var focus: View? = null

        /** A version: its name, its subtitles under it, its quality as a badge on the right (design 2). */
        fun version(l: CopyChoice.Line, ticked: Boolean): LinearLayout = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            isFocusable = true
            isClickable = true
            setTag(R.id.focus_fx, true)
            setPadding(dp(14), 0, dp(14), 0)
            background = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { cornerRadius = dp(999).toFloat(); setColor(0xF2FFFFFF.toInt()) })
                addState(intArrayOf(), GradientDrawable().apply { cornerRadius = dp(999).toFloat(); setColor(0) })
            }
            val colors = androidx.core.content.ContextCompat.getColorStateList(context, R.color.g_pill_text)
            val faint = if (l.dim) 0.45f else 1f
            addView(android.widget.ImageView(context).apply {
                setImageResource(R.drawable.ic_g_check)
                imageTintList = colors
                isDuplicateParentStateEnabled = true
                visibility = if (ticked) View.VISIBLE else View.INVISIBLE
            }, LinearLayout.LayoutParams(dp(18), dp(18)).apply { rightMargin = dp(12) })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                isDuplicateParentStateEnabled = true
                addView(TextView(context).apply {
                    TextViewCompat.setTextAppearance(this, R.style.GText_Body)
                    text = l.label
                    maxLines = 1
                    isDuplicateParentStateEnabled = true
                    setTextColor(colors)
                    alpha = faint
                })
                if (l.note != null) addView(TextView(context).apply {
                    TextViewCompat.setTextAppearance(this, R.style.GText_Label)
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.g_text_label))
                    text = l.note
                    maxLines = 1
                    isDuplicateParentStateEnabled = true
                    setTextColor(colors)
                    alpha = 0.6f * faint
                })
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (l.badge != null) addView(TextView(context).apply {
                TextViewCompat.setTextAppearance(this, R.style.GText_Label)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.g_text_label))
                text = l.badge
                isDuplicateParentStateEnabled = true
                setTextColor(colors)
                alpha = 0.85f * faint
                setPadding(dp(9), dp(2), dp(9), dp(2))
                background = GradientDrawable().apply { cornerRadius = dp(999).toFloat(); setColor(0); if (colors != null) setStroke(dp(1), colors) }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(18) })
            setOnClickListener { onPick(VERSION, l.value) }
        }

        fun list(title: String, lines: List<CopyChoice.Line>, current: String?, foot: Extra?, min: Int): View {
            val tall = title.startsWith(VERSION)
            val lineStep = if (tall) dp(VERSION_LINE_DP + GlintList.GAP_DP) else step
            val fit = ((root.height - top - dp(28) - dp(36)) / lineStep).coerceAtLeast(3)
            // As wide as its longest line (size rule: a short label always shows in full), never narrower than a comfortable list.
            val column = GlintList.column(context).apply { minimumWidth = dp(min) }
            val head = TextView(context).apply {
                TextViewCompat.setTextAppearance(this, R.style.GText_Label)
                text = title
                setPadding(dp(14), dp(2), 0, dp(6))
            }
            column.addView(head)
            for (l in lines) {
                val line = if (tall) version(l, l.value == current) else GlintList.line(context, l.label, l.note, tickable = true, ticked = l.value == current) { onPick(title, l.value) }
                val key = (if (tall) VERSION else title) + l.value
                line.tag = key
                line.contentDescription = l.label + (l.note?.let { ", $it" } ?: "") + (l.badge?.let { ", $it" } ?: "") + (if (l.value == current) ", chosen" else "")
                watch(line)
                if (tall) column.addView(line, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(VERSION_LINE_DP)).apply { bottomMargin = dp(GlintList.GAP_DP) })
                else GlintList.add(column, line)
                if (focusOn == key || (focusOn == null && focus == null && title == SOUND && l.value == current)) focus = line
            }
            if (foot != null) {
                val line = GlintList.line(context, foot.label, foot.note, tickable = true, ticked = false) { foot.onClick() }
                line.tag = title + "+"
                if (foot.small) for (i in 0 until line.childCount) (line.getChildAt(i) as? TextView)?.apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.g_text_label))
                    alpha = 0.6f
                }
                watch(line)
                GlintList.add(column, line)
                if (focusOn == title + "+") focus = line
            }
            val count = lines.size + if (foot != null) 1 else 0
            if (count <= fit) return column
            // Its title stays; the lines move under it as the highlight goes down.
            column.removeView(head)
            val scroll = ScrollView(context).apply {
                isVerticalScrollBarEnabled = false
                isVerticalFadingEdgeEnabled = true
                setFadingEdgeLength(dp(30))
                isFocusable = false
                addView(column)
            }
            return LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(head, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(GlintList.PAD_DP); topMargin = dp(GlintList.PAD_DP) })
                addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, fit * lineStep))
                addView(TextView(context).apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.g_text_label))
                    setTextColor(0x99FFFFFF.toInt())
                    text = "↓  ${count - fit} more"
                    setPadding(dp(GlintList.PAD_DP + 44), 0, 0, dp(6))
                })
            }
        }

        // A thin line between the lists, so each reads as its own group.
        fun add(v: View) {
            if (b.childCount > 0) b.addView(View(context).apply { setBackgroundColor(0x1FFFFFFF) },
                LinearLayout.LayoutParams(dp(1), ViewGroup.LayoutParams.MATCH_PARENT).apply { topMargin = dp(18); bottomMargin = dp(18) })
            b.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        if (p.sound.isNotEmpty()) add(list(SOUND, p.sound, p.soundNow, null, 150))
        val foot = extra()
        if (p.subtitles.isNotEmpty() || foot != null) add(list(SUBTITLES, p.subtitles, p.subtitlesNow, foot, 130))
        // "best picture first" is said when the versions differ in picture.
        val head = if (p.versions.mapNotNull { it.badge }.distinct().size > 1) "$VERSION  \u00b7  best picture first" else VERSION
        if (p.versions.isNotEmpty()) add(list(head, p.versions, p.versionNow, null, 220))
        return focus
    }
}
