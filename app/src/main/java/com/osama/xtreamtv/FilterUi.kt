package com.osama.xtreamtv

import android.app.Activity
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import coil.load

/**
 * The filter's two doors on the Movies and Series screen (approved 2026-11-12, pictures F1-F3):
 * - the quick line above the posters, one chip per section; OK on a chip lists its choices with their
 *   counts and a choice applies at once;
 * - the full panel (the Filter button, or Info held on the posters) with every section; nothing
 *   applies until "Show N", and Back closes it without changing anything.
 * Both read and write the same [TitleFilter.State], kept by the screen.
 */
class FilterUi(
    private val activity: Activity,
    private val type: ContentType,
    /** The current choices. */
    private val state: () -> TitleFilter.State,
    /** Counts for a state (off the screen's thread), delivered on the screen's thread. */
    private val count: (TitleFilter.State, (TitleFilter.Result) -> Unit) -> Unit,
    /**
     * The Movies and Series grid (3.0): the line shows only the filters that are on, each a Royal
     * chip with a cross; OK on one takes it off. (Elsewhere: one chip per section, OK lists its choices.)
     */
    private val removable: Boolean = false,
    /** A title to picture a choice in the panel (a genre's tile); none: the tile is plain. */
    private val face: ((TitleFilter.Section, String) -> StreamItem?)? = null,
    /** New choices from the line or the panel. */
    private val apply: (TitleFilter.State) -> Unit,
) {
    private fun dp(v: Int) = (v * activity.resources.displayMetrics.density).toInt()
    private val noun = if (type == ContentType.MOVIE) "movies" else "series"

    // ---- The line ----

    val line = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    val lineScroll = HorizontalScrollView(activity).apply {
        isHorizontalScrollBarEnabled = false
        isFillViewport = false
        FocusBox.usePadding(this)
        if (removable) setPadding(activity.resources.getDimensionPixelSize(R.dimen.g_edge), dp(4), dp(4), dp(2)) else setPadding(dp(4), dp(6), dp(4), dp(4))
        addView(line, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
    private val chips = LinkedHashMap<TitleFilter.Section, TextView>()

    init {
        for (s in TitleFilter.sections(type)) {
            val chip = choiceView(s.label).apply {
                tag = "filter_${s.name}"
                setOnClickListener { if (removable) apply(state().with(s, "")) else sectionList(s, this) }
            }
            chips[s] = chip
            line.addView(chip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(10) })
        }
        refreshLine()
    }

    /** The chips' words and highlight follow the choices. */
    fun refreshLine() {
        val st = state()
        for ((s, chip) in chips) {
            val v = st.get(s)
            chip.text = if (removable && v.isNotEmpty()) TitleFilter.lineLabel(s, v) + "   \u2715" else TitleFilter.lineLabel(s, v)
            chip.isActivated = v.isNotEmpty()
            if (removable) chip.visibility = if (v.isNotEmpty()) View.VISIBLE else View.GONE
        }
    }

    val chipViews: List<View> get() = chips.values.toList()

    /** The chip nearest to a horizontal position on screen (Up from the posters lands above them). */
    fun chipNear(screenX: Int): View? = chips.values.filter { it.visibility == View.VISIBLE }.minByOrNull { c ->
        val at = IntArray(2); c.getLocationOnScreen(at)
        kotlin.math.abs(at[0] + c.width / 2 - screenX)
    }

    private fun choiceView(text: String) = TextView(activity).apply {
        this.text = text
        // Glint: a frosted capsule, Royal when chosen, white under the highlight (DESIGN.md).
        androidx.core.widget.TextViewCompat.setTextAppearance(this, R.style.GText_Label)
        isSingleLine = true
        includeFontPadding = false
        setTextColor(ContextCompat.getColorStateList(activity, R.color.g_seg_text))
        setBackgroundResource(R.drawable.bg_g_cat_chip)
        setTag(R.id.focus_fx, true)
        gravity = Gravity.CENTER
        minHeight = dp(34)
        setPadding(dp(16), dp(6), dp(16), dp(6))
        isFocusable = true
        isClickable = true
    }

    private fun glassBox(): GradientDrawable = GradientDrawable().apply {
        // The same frosted panel as the quick menu.
        cornerRadius = dp(18).toFloat()
        setColor(0xF214161C.toInt())
        setStroke(dp(1).coerceAtLeast(1), 0x29FFFFFF)
    }

    private fun anyLabel(s: TitleFilter.Section) = if (s == TitleFilter.Section.WATCHED) "All" else "Any"
    private fun fmt(n: Int) = java.text.NumberFormat.getIntegerInstance(java.util.Locale.US).format(n)

    /** OK on a chip: that section's choices under it, each with its count; a choice applies at once. */
    private fun sectionList(s: TitleFilter.Section, chip: View) {
        count(state()) { result ->
            val choices = result.choices[s] ?: return@count
            val box = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(8), dp(8), dp(8), dp(8))
                background = glassBox()
            }
            val popup = PopupWindow(box, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, true)
            val current = state().get(s)
            var focusRow: View? = null
            for ((value, n) in choices.values) {
                val chosen = value == current
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setBackgroundResource(R.drawable.bg_g_seg_item)
                    setTag(R.id.focus_fx, true)
                    minimumWidth = dp(280)
                    setPadding(dp(14), dp(9), dp(14), dp(9))
                    isActivated = chosen
                    // A choice that would give nothing is shown dimmed and skipped (unless it is the current one).
                    isFocusable = n > 0 || chosen
                    isClickable = isFocusable
                    alpha = if (isFocusable) 1f else 0.45f
                    addView(TextView(activity).apply {
                        text = value.ifEmpty { anyLabel(s) }
                        androidx.core.widget.TextViewCompat.setTextAppearance(this, R.style.GText_Body)
                        setTextColor(ContextCompat.getColorStateList(activity, R.color.g_seg_text))
                        isDuplicateParentStateEnabled = true
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    addView(TextView(activity).apply {
                        text = fmt(n)
                        androidx.core.widget.TextViewCompat.setTextAppearance(this, R.style.GText_Label)
                        setTextColor(ContextCompat.getColorStateList(activity, R.color.g_seg_text))
                        isDuplicateParentStateEnabled = true
                        setPadding(dp(18), 0, 0, 0)
                    })
                    setOnClickListener {
                        popup.dismiss()
                        if (!chosen) apply(state().with(s, value))
                    }
                }
                if (chosen) focusRow = row
                box.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) })
            }
            // The list opens below the chip, or above it when there is more room there; a long list
            // (genres) scrolls inside, never past the screen's edge.
            val content = ScrollView(activity).apply {
                isVerticalScrollBarEnabled = false
                isFillViewport = true
                background = box.background
                box.background = null
                addView(box)
            }
            popup.contentView = content
            val at = IntArray(2); chip.getLocationOnScreen(at)
            val screenH = activity.resources.displayMetrics.heightPixels
            val below = screenH - (at[1] + chip.height) - dp(24)
            val above = at[1] - dp(24)
            content.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            val needed = content.measuredHeight
            val room = maxOf(below, above)
            popup.height = minOf(needed, room)
            popup.setBackgroundDrawable(ColorDrawable(0))
            popup.elevation = dp(12).toFloat()
            popup.isOutsideTouchable = true
            popup.setOnDismissListener { chip.requestFocus() }
            if (needed <= below || below >= above) popup.showAsDropDown(chip, 0, dp(6), Gravity.START)
            else popup.showAsDropDown(chip, 0, -(chip.height + popup.height + dp(6)), Gravity.START)
            box.post {
                val target = focusRow ?: (0 until box.childCount).map { box.getChildAt(it) }.firstOrNull { it.isFocusable }
                target?.requestFocus()
                target?.let { t -> content.post { content.smoothScrollTo(0, (t.top - dp(40)).coerceAtLeast(0)) } }
            }
        }
    }

    // ---- The full panel ----

    private var panel: PopupWindow? = null

    /**
     * The Filter panel (redesign approved 2026-11-17, `.uitest/reports/filter-redesign.png`): a
     * sheet from the right over the page, dimmed in one soft tone. Sections on the left, each with
     * what it is set to; the highlighted section's choices on the right (genres as picture tiles,
     * the other sections as large steps with how much of the list each keeps). A big live count,
     * the chosen filters as a line under the title, and the first posters of the result. Nothing
     * applies until "Show N"; Back closes it without changing anything. Royal only on Show.
     */
    fun openPanel(onClosed: () -> Unit) {
        if (panel?.isShowing == true) return
        var pending = state()
        var last: TitleFilter.Result? = null
        var section = TitleFilter.sections(type).first()
        var allGenres = false
        val screenW = activity.resources.displayMetrics.widthPixels
        val screenH = activity.resources.displayMetrics.heightPixels
        val edge = activity.resources.getDimensionPixelSize(R.dimen.g_edge)
        val white = 0xFFF2F4F8.toInt()
        val grey = 0xFFA0A6B2.toInt()
        val dim = 0xFF60656F.toInt()
        val accent = android.util.TypedValue().also { activity.theme.resolveAttribute(R.attr.appAccent, it, true) }.data
        fun text(size: Float, color: Int, weight: Int = 0) = TextView(activity).apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, size)
            setTextColor(color)
            includeFontPadding = false
            typeface = androidx.core.content.res.ResourcesCompat.getFont(activity, when (weight) { 1 -> R.font.glint_sans_medium; -1 -> R.font.glint_sans_light; else -> R.font.glint_sans_regular })
        }

        // The page behind: one quiet dark, deepening towards the sheet (as the quick menu).
        // Back, from anywhere in the panel, closes it the soft way (a plain popup vanished at once).
        var softClose: () -> Unit = {}
        val root = object : android.widget.FrameLayout(activity) {
            override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
                if (event.keyCode == android.view.KeyEvent.KEYCODE_BACK) { if (event.action == android.view.KeyEvent.ACTION_UP) softClose(); return true }
                return super.dispatchKeyEvent(event)
            }
        }.apply {
            background = android.graphics.drawable.GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(0x8C06070A.toInt(), 0xB306070A.toInt(), 0xF50B0C10.toInt(), 0xFA0B0C10.toInt()))
        }
        val sheet = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(30), edge, dp(26)) }
        root.addView(sheet, android.widget.FrameLayout.LayoutParams((screenW * 0.48f).toInt(), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END))

        // Head: "Filter", the live count, what is chosen.
        // (A row: the words on the left take what is left, the count on the right always its full
        // width. Laid out the other way the count lost its first figure: "9,818". Owner, 2026-11-17.)
        val head = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        val left = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val title = text(23f, white, -1).apply { this.text = "Filter" }
        left.addView(title)
        val chosenLine = FlowRow(activity)
        left.addView(chosenLine, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        head.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val countBox = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END }
        val bigCount = text(29f, white, -1).apply { isSingleLine = true; ellipsize = null; gravity = Gravity.END }
        val countWord = text(13f, grey).apply { this.text = "$noun match" }
        countBox.addView(bigCount, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        countBox.addView(countWord, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        head.addView(countBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(16) })
        sheet.addView(head)

        // Body: sections | choices.
        val body = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        sheet.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(22) })
        val sectionsCol = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        body.addView(sectionsCol, LinearLayout.LayoutParams(dp(158), ViewGroup.LayoutParams.MATCH_PARENT))
        val choicesScroll = ScrollView(activity).apply { isVerticalScrollBarEnabled = false; setPadding(dp(6), dp(6), dp(6), dp(6)) }.also { FocusBox.open(it) }
        val choicesBox = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        choicesScroll.addView(choicesBox)
        body.addView(choicesScroll, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { leftMargin = dp(18) })

        // The first posters of the result.
        // (In from the sheet's soft left edge, under the choices, and only as many as fit: the first
        // poster looked cut by the edge, owner 17 Nov.)
        val previewWord = text(13f, grey).apply { this.text = "First of them" }
        sheet.addView(previewWord, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10); leftMargin = dp(176) })
        val preview = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        sheet.addView(preview, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(64)).apply { topMargin = dp(8); leftMargin = dp(176) })

        // Show, Clear all, the hint.
        val buttons = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val show = text(13f, white, 1).apply {
            gravity = Gravity.CENTER; isFocusable = true; isClickable = true; setTag(R.id.focus_fx, true)
            background = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { cornerRadius = dp(999).toFloat(); setColor(accent); setStroke(dp(2), white) })
                addState(intArrayOf(), GradientDrawable().apply { cornerRadius = dp(999).toFloat(); setColor(accent) })
            }
        }
        val clear = text(13f, white).apply {
            this.text = "Clear all"; gravity = Gravity.CENTER; isFocusable = true; isClickable = true; setTag(R.id.focus_fx, true)
            setTextColor(ContextCompat.getColorStateList(activity, R.color.g_seg_text))
            background = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { cornerRadius = dp(999).toFloat(); setColor(white) })
                addState(intArrayOf(), GradientDrawable().apply { cornerRadius = dp(999).toFloat(); setColor(0); setStroke(dp(1), 0xFF5A5E6A.toInt()) })
            }
        }
        buttons.addView(show, LinearLayout.LayoutParams(dp(190), dp(36)))
        buttons.addView(clear, LinearLayout.LayoutParams(dp(92), dp(36)).apply { leftMargin = dp(10) })
        buttons.addView(text(13f, dim).apply { this.text = "Back closes without changing" }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(16) })
        sheet.addView(buttons, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) })

        val popup = PopupWindow(root, screenW, screenH, true)
        panel = popup
        fun valueOf(s: TitleFilter.Section) = pending.get(s).ifEmpty { anyLabel(s) }

        lateinit var drawChoices: (String?) -> Unit
        val sectionViews = LinkedHashMap<TitleFilter.Section, LinearLayout>()

        // The sections, each with what it stands at; the highlight on one shows its choices.
        for (s in TitleFilter.sections(type)) {
            val item = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                isFocusable = true; isClickable = true; setTag(R.id.focus_fx, true)
                setPadding(dp(14), dp(6), dp(12), dp(6))
                background = android.graphics.drawable.StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { cornerRadius = dp(999).toFloat(); setColor(white) })
                    addState(intArrayOf(), ColorDrawable(0))
                }
                tag = "sec_${s.name}"
            }
            val name = text(13f, white).apply { this.text = TitleFilter.panelLabel(s); tag = "name" }
            val value = text(13f, grey).apply { tag = "value" }
            val mark = View(activity).apply { tag = "mark"; background = GradientDrawable().apply { cornerRadius = dp(2).toFloat(); setColor(white) }; visibility = View.INVISIBLE }
            item.addView(name); item.addView(value, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(3) })
            item.setOnFocusChangeListener { v, has ->
                name.setTextColor(if (has) 0xFF0C0D11.toInt() else if (s == section) white else 0xFF9AA0AA.toInt())
                mark.visibility = if (!has && s == section) View.VISIBLE else View.INVISIBLE
                value.setTextColor(if (has) 0xFF464A56.toInt() else if (pending.get(s).isNotEmpty()) 0xFFFFD60A.toInt() else grey)
                // (Not while it only holds the highlight during a redraw.)
                if (v.getTag(R.id.focus_box) == true) { if (!has) v.setTag(R.id.focus_box, null); return@setOnFocusChangeListener }
                if (has && section != s) { section = s; allGenres = false; drawChoices(null) }
            }
            // Right, or OK, goes into the choices.
            item.setOnClickListener { (0 until choicesBox.childCount).asSequence().map { choicesBox.getChildAt(it) }.flatMap { c -> if (c is ViewGroup && !c.isFocusable) (0 until c.childCount).asSequence().map { c.getChildAt(it) } else sequenceOf(c) }.firstOrNull { it.isFocusable }?.requestFocus() }
            // The thin line: drawn at the item's left edge, over its padding.
            val holder = android.widget.FrameLayout(activity)
            sectionViews[s] = item
            holder.addView(item, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            holder.addView(mark, android.widget.FrameLayout.LayoutParams(dp(3), dp(22), Gravity.START or Gravity.CENTER_VERTICAL).apply { leftMargin = dp(2) })
            item.setTag(R.id.title, holder)
            sectionsCol.addView(holder, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(2) })
        }

        fun refreshHead(r: TitleFilter.Result) {
            bigCount.text = fmt(r.shown.size)
            show.text = "Show ${fmt(r.shown.size)} $noun"
            chosenLine.removeAllViews()
            for (s in TitleFilter.sections(type)) {
                val v = pending.get(s)
                if (v.isEmpty()) continue
                chosenLine.addView(text(13f, white).apply {
                    this.text = TitleFilter.lineLabel(s, v)
                    setPadding(dp(10), dp(5), dp(10), dp(5))
                    background = GradientDrawable().apply { cornerRadius = dp(999).toFloat(); setColor(0xFF16181E.toInt()); setStroke(dp(1), 0xFF50545F.toInt()) }
                }, ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(6); bottomMargin = dp(6) })
            }
            for ((s, v) in sectionViews) {
                (v.findViewWithTag<TextView>("value")).apply {
                    this.text = valueOf(s)
                    if (!v.isFocused) setTextColor(if (pending.get(s).isNotEmpty()) 0xFFFFD60A.toInt() else grey)
                }
                // The section whose choices show: its name bright, a thin line at its left; the others
                // quieter. (A grey pill stayed on "Watched" after Clear all and read as a highlight
                // left behind: owner, 2026-11-17.)
                v.isActivated = s == section
                if (!v.isFocused) v.findViewWithTag<TextView>("name").setTextColor(if (s == section) white else 0xFF9AA0AA.toInt())
                (v.getTag(R.id.title) as? View)?.findViewWithTag<View>("mark")?.visibility = if (s == section && !v.isFocused) View.VISIBLE else View.INVISIBLE
            }
            preview.removeAllViews()
            val fit = (((screenW * 0.48f).toInt() - edge - dp(176)) / dp(48)).coerceIn(3, 9)
            for (item in r.shown.take(fit)) {
                val p = android.widget.ImageView(activity).apply {
                    scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                    clipToOutline = true
                    outlineProvider = object : android.view.ViewOutlineProvider() { override fun getOutline(v: View, o: android.graphics.Outline) = o.setRoundRect(0, 0, v.width, v.height, dp(6).toFloat()) }
                }
                Posters.load(p, item, dp(42), dp(64))
                preview.addView(p, LinearLayout.LayoutParams(dp(42), dp(64)).apply { rightMargin = dp(6) })
            }
        }

        fun choose(s: TitleFilter.Section, value: String, focusTag: String) {
            pending = pending.with(s, value)
            count(pending) { r -> last = r; refreshHead(r); drawChoices(focusTag) }
        }

        drawChoices = draw@{ focusTag ->
            val r = last ?: return@draw
            // The highlight waits on this section while its choices are drawn again: taking away the
            // focused tile sent it to the first section ("Watched"), which then showed its own
            // choices instead (the walk, 17 Nov).
            if (focusTag != null && choicesBox.hasFocus()) sectionViews[section]?.let { holder ->
                holder.setTag(R.id.focus_box, true)
                holder.requestFocus()
            }
            choicesBox.removeAllViews()
            val s = section
            val choices = r.choices[s]?.values.orEmpty()
            val current = pending.get(s)
            if (s == TitleFilter.Section.GENRE && !allGenres) {
                // Genres as picture tiles: the nine most common (with the chosen one), three across.
                val named = choices.filter { it.first.isNotEmpty() }
                val top = named.take(9).let { t -> if (current.isNotEmpty() && t.none { it.first == current }) t.dropLast(1) + named.filter { it.first == current } else t }
                var rowBox: LinearLayout? = null
                for ((i, pair) in top.withIndex()) {
                    val (g, n) = pair
                    if (i % 3 == 0) { rowBox = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }; choicesBox.addView(rowBox) }
                    val chosen = g == current
                    val tile = android.widget.FrameLayout(activity).apply {
                        tag = "c_${s.name}_$g"; isFocusable = n > 0 || chosen; isClickable = true; setTag(R.id.focus_fx, true)
                        alpha = if (isFocusable) 1f else 0.4f
                        clipToOutline = true
                        outlineProvider = object : android.view.ViewOutlineProvider() { override fun getOutline(v: View, o: android.graphics.Outline) = o.setRoundRect(0, 0, v.width, v.height, dp(12).toFloat()) }
                        foreground = android.graphics.drawable.StateListDrawable().apply {
                            addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(0); setStroke(dp(3), white) })
                            addState(intArrayOf(android.R.attr.state_activated), GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(0); setStroke(dp(2), 0xCCFFFFFF.toInt()) })
                            addState(intArrayOf(), ColorDrawable(0))
                        }
                        isActivated = chosen
                        setBackgroundColor(0xFF16181E.toInt())
                    }
                    val pic = android.widget.ImageView(activity).apply { scaleType = android.widget.ImageView.ScaleType.CENTER_CROP }
                    face?.invoke(s, g)?.let { item -> Posters.load(pic, item, dp(96), dp(144)) }
                    tile.addView(pic, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                    tile.addView(View(activity).apply { background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x3307080B, 0x6607080B, 0xF207080B.toInt())) },
                        android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                    val words = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(9), 0, dp(6), dp(8)) }
                    words.addView(text(13f, white, 1).apply { this.text = g; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
                    words.addView(text(13f, 0xFFC8CCD6.toInt()).apply { this.text = fmt(n) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(3) })
                    tile.addView(words, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
                    if (chosen) tile.addView(android.widget.ImageView(activity).apply {
                        setImageResource(R.drawable.ic_g_check); imageTintList = android.content.res.ColorStateList.valueOf(0xFF0C0D11.toInt())
                        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(white) }; setPadding(dp(3), dp(3), dp(3), dp(3))
                    }, android.widget.FrameLayout.LayoutParams(dp(18), dp(18), Gravity.TOP or Gravity.END).apply { setMargins(0, dp(6), dp(6), 0) })
                    // OK on the chosen genre takes it off again.
                    tile.setOnClickListener { choose(s, if (chosen) "" else g, "c_${s.name}_$g") }
                    rowBox!!.addView(tile, LinearLayout.LayoutParams(0, dp(84), 1f).apply { setMargins(0, 0, dp(7), dp(7)) })
                }
                // the last row filled to three, so the tiles stay the same size
                rowBox?.let { while (it.childCount < 3) it.addView(View(activity), LinearLayout.LayoutParams(0, dp(84), 1f).apply { setMargins(0, 0, dp(7), dp(7)) }) }
                if (named.size > top.size) choicesBox.addView(text(13f, grey).apply {
                    this.text = "More genres  ›"; tag = "more"; isFocusable = true; isClickable = true; setTag(R.id.focus_fx, true)
                    setPadding(dp(10), dp(8), dp(10), dp(8))
                    background = android.graphics.drawable.StateListDrawable().apply {
                        addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { cornerRadius = dp(999).toFloat(); setColor(white) })
                        addState(intArrayOf(), ColorDrawable(0))
                    }
                    setOnFocusChangeListener { v, has -> (v as TextView).setTextColor(if (has) 0xFF0C0D11.toInt() else grey) }
                    setOnClickListener { allGenres = true; drawChoices("c_${s.name}_${named.getOrNull(9)?.first}") }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) })
            } else {
                // Steps: each choice a large line with how many and how much of the list it keeps.
                val total = choices.firstOrNull { it.first.isEmpty() }?.second ?: choices.maxOfOrNull { it.second } ?: 1
                for ((v, n) in choices) {
                    val chosen = v == current
                    val step = android.widget.RelativeLayout(activity).apply {
                        tag = "c_${s.name}_$v"; isFocusable = n > 0 || chosen; isClickable = true; setTag(R.id.focus_fx, true)
                        alpha = if (isFocusable) 1f else 0.4f
                        setPadding(dp(14), dp(9), dp(14), dp(9))
                        background = android.graphics.drawable.StateListDrawable().apply {
                            addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(white) })
                            addState(intArrayOf(android.R.attr.state_activated), GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(0xFF2A2D36.toInt()); setStroke(dp(2), white) })
                            addState(intArrayOf(), GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(0xFF16181E.toInt()) })
                        }
                        isActivated = chosen
                    }
                    val name = text(14f, white, 1).apply { this.text = v.ifEmpty { anyLabel(s) }; id = View.generateViewId() }
                    val many = text(13f, grey).apply { this.text = "${fmt(n)} $noun" }
                    step.addView(name)
                    step.addView(many, android.widget.RelativeLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { addRule(android.widget.RelativeLayout.BELOW, name.id); topMargin = dp(4) })
                    val track = android.widget.FrameLayout(activity).apply { background = GradientDrawable().apply { cornerRadius = dp(2).toFloat(); setColor(0xFF2C2F38.toInt()) } }
                    val bar = View(activity).apply { background = GradientDrawable().apply { cornerRadius = dp(2).toFloat(); setColor(white) } }
                    track.addView(bar, android.widget.FrameLayout.LayoutParams((dp(96) * (n.toFloat() / total.coerceAtLeast(1))).toInt().coerceIn(dp(3), dp(96)), ViewGroup.LayoutParams.MATCH_PARENT))
                    step.addView(track, android.widget.RelativeLayout.LayoutParams(dp(96), dp(4)).apply { addRule(android.widget.RelativeLayout.ALIGN_PARENT_END); addRule(android.widget.RelativeLayout.CENTER_VERTICAL) })
                    step.setOnFocusChangeListener { _, has ->
                        name.setTextColor(if (has) 0xFF0C0D11.toInt() else white)
                        many.setTextColor(if (has) 0xFF464A56.toInt() else grey)
                        (bar.background as GradientDrawable).setColor(if (has) 0xFF0C0D11.toInt() else white)
                        (track.background as GradientDrawable).setColor(if (has) 0xFFC8CCD6.toInt() else 0xFF2C2F38.toInt())
                    }
                    step.setOnClickListener { if (!chosen) choose(s, v, "c_${s.name}_$v") }
                    choicesBox.addView(step, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })
                }
                if (s == TitleFilter.Section.IMDB || s == TitleFilter.Section.TOMATOES) choicesBox.addView(text(13f, dim).apply {
                    this.text = "Scores are known for ${fmt(r.withFacts)} of ${fmt(r.shownTotal)} $noun"
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) })
            }
            focusTag?.let { t -> choicesBox.findViewWithTag<View>(t)?.let { v -> v.post { v.requestFocus() } } }
        }

        // Keys: Left from the choices goes back to their section; Up and Down stay in the column they are in.
        root.isFocusableInTouchMode = false
        // Out the way it came in: the sheet slides back to the right and the dark lifts (0.2 s), and
        // the page behind changes at the same moment (owner, 2026-11-17: no animation, not smooth).
        var closing = false
        fun leave(then: () -> Unit) {
            if (closing) return
            closing = true
            then()
            sheet.animate().translationX(dp(40).toFloat()).setDuration(GlintMotion.SIDE_OUT).setInterpolator(GlintMotion.LEAVE).start()
            root.animate().alpha(0f).setDuration(GlintMotion.SIDE_OUT).withEndAction { popup.dismiss() }.start()
        }
        softClose = { leave {} }
        show.setOnClickListener { leave { apply(pending) } }
        clear.setOnClickListener {
            pending = TitleFilter.State()
            count(pending) { r -> last = r; refreshHead(r); drawChoices(null) }
        }
        popup.setBackgroundDrawable(ColorDrawable(0))
        popup.isOutsideTouchable = true
        popup.setOnDismissListener { panel = null; onClosed() }
        root.setOnKeyListener(null)
        popup.showAtLocation(activity.window.decorView, Gravity.NO_GRAVITY, 0, 0)
        // From the quick menu the screen is already dark: only the sheet comes in, the dark stays
        // (it went light for a moment between the two). From the page: the dark comes in too.
        val fromMenu = QuickMenu.lastClosedAt > android.os.SystemClock.uptimeMillis() - 400
        // From the menu its dark is still lifting: this one comes up as that one goes, so the screen
        // neither lightens nor dips darker between the two (both were seen on the TV).
        root.alpha = if (fromMenu) 0.45f else 0f
        // The sheet comes in once it has its numbers (it showed empty for a moment before).
        sheet.alpha = 0f
        var shown = false
        fun bringIn() {
            if (shown) return
            shown = true
            sheet.animate().alpha(1f).translationX(0f).setDuration(GlintMotion.FILTER_IN).setInterpolator(GlintMotion.ARRIVE).start()
        }
        sheet.postDelayed({ bringIn() }, if (fromMenu) GlintMotion.FILTER_WAIT_FROM_MENU else GlintMotion.FILTER_WAIT)
        sheet.translationX = dp(40).toFloat()
        root.animate().alpha(1f).setDuration(GlintMotion.SCRIM_IN).start()
        count(pending) { r ->
            last = r
            refreshHead(r)
            drawChoices(null)
            sectionViews[section]?.requestFocus()
            bringIn()
        }
        // Left in the choices: back to the section they belong to.
        choicesBox.viewTreeObserver.addOnGlobalFocusChangeListener { _, now ->
            if (now != null && now.parent != null && generateSequence(now) { it.parent as? View }.any { it === choicesBox }) {
                now.setOnKeyListener { _, code, ev ->
                    if (ev.action != android.view.KeyEvent.ACTION_DOWN) false
                    else if (code == android.view.KeyEvent.KEYCODE_DPAD_LEFT && android.view.FocusFinder.getInstance().findNextFocus(choicesBox, now, View.FOCUS_LEFT) == null) {
                        sectionViews[section]?.requestFocus(); true
                    // Down from the last choices: onto Show, the main button (it landed on Clear all, under the tiles).
                    } else if (code == android.view.KeyEvent.KEYCODE_DPAD_DOWN && android.view.FocusFinder.getInstance().findNextFocus(choicesBox, now, View.FOCUS_DOWN) == null) {
                        show.requestFocus(); true
                    } else false
                }
            }
        }
    }
}
