package com.osama.xtreamtv

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat

/**
 * The pieces Settings is drawn from (approved 27 Nov, .uitest/mockups/settings/v3 and v4): the groups on the
 * left, a line (name, a quiet line under it, the value and an arrow, or a switch), the small headings, the page
 * title, the help panel and its pictures. SettingsActivity decides what goes where; these only draw.
 */
object SettingsUi {

    const val TEXT = 0xFFF2F4F8.toInt()
    const val DIM = 0xFF9AA3B5.toInt()
    const val GREEN = 0xFF3DDC84.toInt()
    const val AMBER = 0xFFF2B33D.toInt()
    const val RED = 0xFFFF6B6B.toInt()
    /** Danger lines (Clear, Remove): soft red, darker on the white highlight (approved 3). */
    private const val DANGER = 0xFFFF8E8E.toInt()
    private const val DANGER_ON_WHITE = 0xFFB3261E.toInt()

    fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun Context.dpf(v: Float) = v * resources.displayMetrics.density

    private fun font(c: Context, id: Int) = ResourcesCompat.getFont(c, id)

    private fun white(c: Context, radius: Int = 999) = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { cornerRadius = c.dp(radius).toFloat(); setColor(0xF7FFFFFF.toInt()) })
        addState(intArrayOf(android.R.attr.state_activated), GradientDrawable().apply { cornerRadius = c.dp(radius).toFloat(); setColor(0x1AFFFFFF) })
        addState(intArrayOf(), GradientDrawable().apply { cornerRadius = c.dp(radius).toFloat(); setColor(0) })
    }

    private fun pillText(c: Context): ColorStateList = ContextCompat.getColorStateList(c, R.color.g_pill_text)!!

    /** A group on the left: its symbol and name. The open group keeps a soft fill and a small dot at its end. */
    fun group(c: Context, name: String, icon: Int): LinearLayout = LinearLayout(c).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isFocusable = true
        isClickable = true
        setTag(R.id.focus_fx, true)
        background = white(c)
        setPadding(c.dp(14), 0, c.dp(14), 0)
        val colors = pillText(c)
        addView(ImageView(c).apply {
            setImageResource(icon)
            imageTintList = colors
            isDuplicateParentStateEnabled = true
            alpha = 0.9f
        }, LinearLayout.LayoutParams(c.dp(16), c.dp(16)).apply { rightMargin = c.dp(11) })
        addView(TextView(c).apply {
            text = name
            setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.g_text_body))
            typeface = font(c, R.font.glint_sans_regular)
            includeFontPadding = false
            setTextColor(colors)
            isDuplicateParentStateEnabled = true
            maxLines = 1
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        // The open group's small dot (shown by SettingsActivity on the open one).
        addView(View(c).apply {
            tag = "open_dot"
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x99FFFFFF.toInt()) }
            visibility = View.INVISIBLE
        }, LinearLayout.LayoutParams(c.dp(3), c.dp(3)))
    }

    /** The page title: the group's name, large, with one quiet line under it (approved 2). */
    fun pageTitle(c: Context, name: String, sub: String): View = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(c.dp(15), c.dp(2), 0, c.dp(4))
        addView(TextView(c).apply {
            text = name
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
            typeface = font(c, R.font.glint_sans_light)
            includeFontPadding = false
            setTextColor(TEXT)
        })
        addView(TextView(c).apply {
            text = sub
            setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.g_text_label))
            typeface = font(c, R.font.glint_sans_regular)
            setTextColor(DIM)
            setPadding(0, c.dp(5), 0, 0)
        })
    }

    /** A small heading inside a group, with its symbol. */
    fun head(c: Context, icon: Int, name: String): View = LinearLayout(c).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(c.dp(15), c.dp(18), 0, c.dp(4))
        addView(ImageView(c).apply { setImageResource(icon); imageTintList = ColorStateList.valueOf(DIM) }, LinearLayout.LayoutParams(c.dp(11), c.dp(11)).apply { rightMargin = c.dp(7) })
        addView(TextView(c).apply {
            text = name.uppercase()
            letterSpacing = 0.08f
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = font(c, R.font.glint_sans_regular)
            setTextColor(DIM)
        })
    }

    /** The hairline between two lines (approved 27 Nov); SettingsActivity hides it beside the highlighted line. */
    fun hairline(c: Context): View = View(c).apply {
        setBackgroundColor(0x12FFFFFF)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply { leftMargin = c.dp(15); rightMargin = c.dp(15) }
    }

    /** One line and the views SettingsActivity changes later. */
    class Line(val root: LinearLayout, val title: TextView, val sub: TextView, val value: TextView, val switch: SwitchView?, val chevron: ImageView?)

    /**
     * A line: the name with a quiet line under it on the left; on the right the value and an arrow ([opens]), or
     * a switch ([switch]). [danger]: soft red words. [status]: a small coloured dot before the value (approved 3).
     */
    fun line(c: Context, name: CharSequence, sub: String?, switch: Boolean = false, opens: Boolean = false, danger: Boolean = false, chooses: Boolean = false): Line {
        val root = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = true
            isClickable = true
            setTag(R.id.focus_fx, true)
            background = white(c)
            // One height for every line, with or without its quiet line (owner, 27 Nov: some lines were
            // smaller than others and they sat packed together).
            minimumHeight = c.dp(54)
            setPadding(c.dp(15), c.dp(8), c.dp(15), c.dp(8))
        }
        val colors = if (danger) ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(DANGER_ON_WHITE, DANGER)) else pillText(c)
        val words = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; isDuplicateParentStateEnabled = true }
        val title = TextView(c).apply {
            text = name
            setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.g_text_body))
            typeface = font(c, R.font.glint_sans_regular)
            includeFontPadding = false
            setTextColor(colors)
            isDuplicateParentStateEnabled = true
        }
        val subView = TextView(c).apply {
            text = sub
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = font(c, R.font.glint_sans_regular)
            setTextColor(colors)
            alpha = 0.62f
            isDuplicateParentStateEnabled = true
            setPadding(0, c.dp(3), 0, 0)
            visibility = if (sub.isNullOrEmpty()) View.GONE else View.VISIBLE
        }
        words.addView(title)
        words.addView(subView)
        root.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val value = TextView(c).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = font(c, R.font.glint_sans_regular)
            setTextColor(pillText(c))
            alpha = 0.62f
            isDuplicateParentStateEnabled = true
            maxLines = 1
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        root.addView(value, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = c.dp(14) })
        var sw: SwitchView? = null
        if (switch) {
            sw = SwitchView(c)
            root.addView(sw, LinearLayout.LayoutParams(c.dp(34), c.dp(20)).apply { leftMargin = c.dp(14) })
        }
        var chev: ImageView? = null
        // The mark says what OK does (owner, 27 Nov): › a page or a window opens; ⌄ a short list to pick from opens here.
        if (opens || chooses) {
            chev = ImageView(c).apply {
                setImageResource(if (chooses) R.drawable.ic_g_arrow_down else R.drawable.ic_g_arrow_right)
                imageTintList = pillText(c)
                alpha = 0.55f
                isDuplicateParentStateEnabled = true
            }
            root.addView(chev, LinearLayout.LayoutParams(c.dp(12), c.dp(12)).apply { leftMargin = c.dp(10) })
        }
        return Line(root, title, subView, value, sw, chev)
    }

    /** A name with the small blue dot that says it is no longer as it came (approved, with Reset this section). */
    fun changedName(c: Context, name: String, changed: Boolean): CharSequence {
        if (!changed) return name
        return SpannableStringBuilder(name).apply {
            append("  ●")
            setSpan(ForegroundColorSpan(0xFF5B8CFF.toInt()), length - 1, length, 0)
            setSpan(android.text.style.RelativeSizeSpan(0.6f), length - 1, length, 0)
        }
    }

    /** "● All good": a status dot in its colour before the words. */
    fun status(text: String, color: Int): CharSequence = SpannableStringBuilder("●  ").apply {
        setSpan(ForegroundColorSpan(color), 0, 1, 0)
        append(text)
    }

    /** Glint's switch: Royal with the knob on the right when on, a quiet grey track when off. */
    class SwitchView(context: Context) : View(context) {
        var on = false
            set(value) { field = value; invalidate() }
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val box = RectF()
        private val accent = context.themeColor(R.attr.appAccent)
        init { isDuplicateParentStateEnabled = true }
        override fun onDraw(canvas: Canvas) {
            // Whole pixels everywhere, so the dot sits exactly in the middle with the same ring all round
            // (owner, 27 Nov: the dot looked low and the ring uneven on the red switch).
            val h = height.toFloat(); val w = width.toFloat()
            box.set(0f, 0f, w, h)
            val focused = isFocused || (parent as? View)?.isFocused == true
            paint.color = if (on) accent else if (focused) 0x33000000 else 0x30FFFFFF
            canvas.drawRoundRect(box, h / 2, h / 2, paint)
            val ring = Math.round(context.dpf(3f)).toFloat()
            val r = Math.floor((h - 2 * ring) / 2.0).toFloat()
            val cy = h / 2
            val cx = if (on) w - ring - r else ring + r
            paint.color = if (!on && focused) 0xFF0B0D12.toInt() else 0xFFFFFFFF.toInt()
            canvas.drawCircle(cx, cy, r, paint)
        }
        override fun drawableStateChanged() { super.drawableStateChanged(); invalidate() }
    }

    // ---- The help panel (approved 1) ----

    /** Fills the help panel: an optional picture, the line's name, and its two plain sentences. */
    fun help(panel: LinearLayout, title: String, text: String, picture: View?) {
        val c = panel.context
        panel.removeAllViews()
        if (picture != null) panel.addView(picture, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = c.dp(10) })
        panel.addView(TextView(c).apply {
            this.text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = font(c, R.font.glint_sans_regular)
            setTextColor(TEXT)
        })
        panel.addView(TextView(c).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = font(c, R.font.glint_sans_regular)
            setTextColor(0xFFAEB5C4.toInt())
            setLineSpacing(0f, 1.25f)
            setPadding(0, c.dp(5), 0, 0)
        })
    }

    private fun mini(c: Context): FrameLayout = FrameLayout(c).apply {
        background = GradientDrawable().apply { cornerRadius = c.dp(10).toFloat(); setColor(0xFF0D1017.toInt()); setStroke(1, 0x14FFFFFF) }
        clipToOutline = true
    }

    private fun small(c: Context, t: CharSequence, sp: Float = 10f, color: Int = DIM) = TextView(c).apply {
        text = t
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        typeface = font(c, R.font.glint_sans_regular)
        setTextColor(color)
    }

    /** The three looks, the chosen one ringed. */
    fun looksPicture(c: Context, chosen: Int): View = LinearLayout(c).apply {
        orientation = LinearLayout.HORIZONTAL
        val fills = listOf(
            GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xFF18203A.toInt(), 0xFF07080B.toInt())),
            GradientDrawable().apply { setColor(0xFF000000.toInt()) },
            GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF3A2A6B.toInt(), 0xFF123631.toInt())),
        )
        listOf("A", "B", "C").forEachIndexed { i, n ->
            addView(FrameLayout(c).apply {
                background = fills[i].apply { cornerRadius = c.dp(8).toFloat(); setStroke(c.dp(if (i == chosen) 2 else 1), if (i == chosen) 0xFFFFFFFF.toInt() else 0x22FFFFFF) }
                addView(small(c, n, 10f, TEXT), FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply { leftMargin = c.dp(6); bottomMargin = c.dp(4) })
            }, LinearLayout.LayoutParams(0, c.dp(46), 1f).apply { if (i < 2) rightMargin = c.dp(6) })
        }
    }

    /** A row drawn small: with its Movies / Series switch, or mixed. */
    fun rowsPicture(c: Context, mixedChosen: Boolean): View = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply { cornerRadius = c.dp(10).toFloat(); setColor(0xFF0D1017.toInt()) }
        setPadding(c.dp(8), c.dp(7), c.dp(8), c.dp(8))
        fun posters(tones: IntArray) = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            for (t in tones) addView(View(c).apply { background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(t, 0xFF151A26.toInt())).apply { cornerRadius = c.dp(3).toFloat() } },
                LinearLayout.LayoutParams(0, c.dp(30), 1f).apply { rightMargin = c.dp(3) })
        }
        fun chip(t: String, on: Boolean) = small(c, t, 8f, TEXT).apply {
            setPadding(c.dp(5), c.dp(1), c.dp(5), c.dp(1))
            background = GradientDrawable().apply { cornerRadius = c.dp(8).toFloat(); setColor(if (on) c.themeColor(R.attr.appAccent) else 0x22FFFFFF) }
        }
        addView(small(c, if (!mixedChosen) "Movies / Series switch  · chosen" else "Movies / Series switch", 9f))
        addView(LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, c.dp(3), 0, c.dp(3)); addView(chip("Movies", true)); addView(View(c), LinearLayout.LayoutParams(c.dp(4), 1)); addView(chip("Series", false)) })
        addView(posters(intArrayOf(0xFF7A2E2E.toInt(), 0xFF3B4A6B.toInt(), 0xFF6B5A2E.toInt(), 0xFF2E5B4A.toInt(), 0xFF5A2E6B.toInt())))
        addView(small(c, if (mixedChosen) "Mixed  · chosen" else "Mixed", 9f).apply { setPadding(0, c.dp(7), 0, c.dp(3)) })
        addView(posters(intArrayOf(0xFF3B4A6B.toInt(), 0xFF7A2E2E.toInt(), 0xFF2E6B3A.toInt(), 0xFF6B5A2E.toInt(), 0xFF6B2E4A.toInt())))
    }

    /** A still with a sample subtitle at the size, background and colour chosen. */
    fun subtitlePicture(c: Context, size: Int, box: Boolean, yellow: Boolean, higher: Boolean): View = mini(c).apply {
        background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xFF3E5A78.toInt(), 0xFF6B5A44.toInt(), 0xFF2A2420.toInt())).apply { cornerRadius = c.dp(10).toFloat() }
        val sp = floatArrayOf(9f, 11f, 13f, 15f)[size.coerceIn(0, 3)]
        addView(small(c, "I am the one who knocks.", sp, if (yellow) 0xFFFFE14D.toInt() else 0xFFFFFFFF.toInt()).apply {
            setShadowLayer(c.dpf(2f), 0f, c.dpf(1f), 0xCC000000.toInt())
            if (box) { setBackgroundColor(PlayerActivity.SUBTITLE_BOX); setPadding(c.dp(4), c.dp(1), c.dp(4), c.dp(1)) }
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = c.dp(if (higher) 26 else 9) })
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, c.dp(92))
        minimumHeight = c.dp(92)
    }

    /** The accent dots, the chosen one ringed. */
    fun accentPicture(c: Context, colors: List<Int>, chosen: Int): View = LinearLayout(c).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(c.dp(4), c.dp(8), c.dp(4), c.dp(8))
        colors.forEachIndexed { i, col ->
            addView(View(c).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(col); if (i == chosen) setStroke(c.dp(2), 0xFFFFFFFF.toInt()) }
            }, LinearLayout.LayoutParams(c.dp(14), c.dp(14)).apply { rightMargin = c.dp(5) })
        }
    }

    /** Lines with a coloured dot each (Health, the connection check). */
    fun dotsPicture(c: Context, lines: List<Pair<String, Int>>, foot: String? = null): View = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply { cornerRadius = c.dp(10).toFloat(); setColor(0xFF0D1017.toInt()) }
        setPadding(c.dp(10), c.dp(8), c.dp(10), c.dp(8))
        for ((t, col) in lines) addView(small(c, status(t, col), 13f, TEXT).apply { setPadding(0, c.dp(2), 0, c.dp(2)) })
        if (foot != null) addView(small(c, foot, 13f).apply { setPadding(0, c.dp(5), 0, 0) })
    }

    /** "‹  Library and ratings" over a short page's title: where Back goes. */
    fun crumb(c: Context, group: String): View = TextView(c).apply {
        text = "‹   $group"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        typeface = font(c, R.font.glint_sans_regular)
        setTextColor(DIM)
        setPadding(c.dp(15), 0, 0, c.dp(4))
    }

    private fun panelBox(c: Context, title: String, message: String?): LinearLayout = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(c.dp(20), c.dp(18), c.dp(20), c.dp(14))
        background = GradientDrawable().apply { cornerRadius = c.dp(20).toFloat(); setColor(0xFA111419.toInt()); setStroke(1, 0x1FFFFFFF) }
        addView(TextView(c).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = font(c, R.font.glint_sans_light)
            setTextColor(TEXT)
        })
        if (!message.isNullOrBlank()) addView(TextView(c).apply {
            text = message
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = font(c, R.font.glint_sans_regular)
            setTextColor(0xFFAEB5C4.toInt())
            setLineSpacing(0f, 1.25f)
            setPadding(0, c.dp(6), 0, 0)
        })
    }

    private fun showPanel(a: android.app.Activity, box: View, widthDp: Int): android.app.Dialog {
        val d = android.app.Dialog(a)
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        d.setContentView(box, ViewGroup.LayoutParams(a.dp(widthDp), ViewGroup.LayoutParams.WRAP_CONTENT))
        d.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0))
        d.window?.setDimAmount(0.6f)
        d.show()
        return d
    }

    /**
     * A question in Glint's own panel (approved 27 Nov: no old Android boxes in Settings): the words, then [yes]
     * and Cancel as list lines. The highlight starts on Cancel, so a second press of OK does nothing.
     */
    fun ask(a: android.app.Activity, title: String, message: String, yes: String, danger: Boolean = false, onYes: () -> Unit) {
        val box = panelBox(a, title, message)
        val column = GlintList.column(a).apply { setPadding(0, a.dp(12), 0, 0) }
        lateinit var d: android.app.Dialog
        val yesLine = GlintList.line(a, yes) { d.dismiss(); onYes() }
        if (danger) (yesLine.getChildAt(yesLine.childCount - 1) as? TextView)?.setTextColor(ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(DANGER_ON_WHITE, DANGER)))
        val cancel = GlintList.line(a, "Cancel") { d.dismiss() }
        GlintList.add(column, yesLine)
        GlintList.add(column, cancel)
        box.addView(column)
        d = showPanel(a, box, 420)
        cancel.post { cancel.requestFocus() }
    }

    /** A short text to type (the TV's nickname) in the same panel: the field, then [save] and Cancel. */
    fun askText(a: android.app.Activity, title: String, message: String, now: String, max: Int, save: String, onSave: (String) -> Unit) {
        val box = panelBox(a, title, message)
        val field = android.widget.EditText(a).apply {
            setText(now)
            setSelection(now.length)
            isSingleLine = true
            filters = arrayOf(android.text.InputFilter.LengthFilter(max))
            hint = title
            setTextColor(TEXT)
            setHintTextColor(DIM)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = font(a, R.font.glint_sans_regular)
            setBackgroundResource(R.drawable.bg_g_search_bar)
            setPadding(a.dp(16), a.dp(9), a.dp(16), a.dp(9))
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
        }
        box.addView(field, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = a.dp(12) })
        val column = GlintList.column(a).apply { setPadding(0, a.dp(10), 0, 0) }
        lateinit var d: android.app.Dialog
        GlintList.add(column, GlintList.line(a, save) { d.dismiss(); onSave(field.text.toString()) })
        GlintList.add(column, GlintList.line(a, "Cancel") { d.dismiss() })
        box.addView(column)
        d = showPanel(a, box, 440)
        field.post { field.requestFocus() }
    }

    /** Full and Light side by side: see-through glass with a glow, or plain solid panels. */
    fun performancePicture(c: Context, light: Boolean): View = LinearLayout(c).apply {
        orientation = LinearLayout.HORIZONTAL
        fun tile(name: String, glass: Boolean, chosen: Boolean) = FrameLayout(c).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF2A3350.toInt(), 0xFF0D1017.toInt())).apply {
                cornerRadius = c.dp(8).toFloat(); setStroke(c.dp(if (chosen) 2 else 1), if (chosen) 0xFFFFFFFF.toInt() else 0x22FFFFFF)
            }
            addView(View(c).apply {
                background = GradientDrawable().apply {
                    cornerRadius = c.dp(5).toFloat()
                    if (glass) { setColor(0x33FFFFFF); setStroke(1, 0x55FFFFFF) } else setColor(0xFF1B2030.toInt())
                }
                if (glass) elevation = c.dp(4).toFloat()
            }, FrameLayout.LayoutParams(c.dp(40), c.dp(22), Gravity.CENTER).apply { bottomMargin = c.dp(6) })
            addView(small(c, name, 9f, TEXT), FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = c.dp(3) })
        }
        addView(tile("Full", true, !light), LinearLayout.LayoutParams(0, c.dp(54), 1f).apply { rightMargin = c.dp(6) })
        addView(tile("Light", false, light), LinearLayout.LayoutParams(0, c.dp(54), 1f))
    }

    /** The end of an episode with the Next episode card in its corner. */
    fun nextCardPicture(c: Context, seconds: Int): View = mini(c).apply {
        background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xFF26324A.toInt(), 0xFF11141C.toInt())).apply { cornerRadius = c.dp(10).toFloat() }
        addView(LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(c.dp(6), c.dp(4), c.dp(6), c.dp(5))
            background = GradientDrawable().apply { cornerRadius = c.dp(6).toFloat(); setColor(0xE6111419.toInt()) }
            addView(small(c, "Next episode", 8f, TEXT))
            addView(small(c, "in " + if (seconds % 60 == 0) "${seconds / 60} min" else if (seconds > 60) "1.5 min" else "$seconds s", 8f))
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply { rightMargin = c.dp(6); bottomMargin = c.dp(10) })
        addView(View(c).apply { setBackgroundColor(0xFFFFFFFF.toInt()) }, FrameLayout.LayoutParams(c.dp(120), c.dp(2), Gravity.BOTTOM or Gravity.START).apply { leftMargin = c.dp(6); bottomMargin = c.dp(4) })
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, c.dp(80))
        minimumHeight = c.dp(80)
    }

    /** A TV showing its code and a phone pointed at it (Use Phone's help). */
    fun phonePicture(c: Context): View = mini(c).apply {
        background = GradientDrawable().apply { cornerRadius = c.dp(10).toFloat(); setColor(0xFF0D1017.toInt()) }
        // The TV with a code on it.
        addView(FrameLayout(c).apply {
            background = GradientDrawable().apply { cornerRadius = c.dp(4).toFloat(); setColor(0xFF1B2232.toInt()); setStroke(1, 0x33FFFFFF) }
            addView(View(c).apply {
                background = GradientDrawable().apply { setColor(0xFFFFFFFF.toInt()); cornerRadius = c.dp(2).toFloat() }
            }, FrameLayout.LayoutParams(c.dp(26), c.dp(26), Gravity.CENTER))
            addView(View(c).apply { setBackgroundColor(0xFF0D1017.toInt()) }, FrameLayout.LayoutParams(c.dp(8), c.dp(8), Gravity.CENTER))
        }, FrameLayout.LayoutParams(c.dp(86), c.dp(52), Gravity.START or Gravity.CENTER_VERTICAL).apply { leftMargin = c.dp(14) })
        // The phone.
        addView(View(c).apply {
            background = GradientDrawable().apply { cornerRadius = c.dp(5).toFloat(); setColor(c.themeColor(R.attr.appAccent)); setStroke(c.dp(2), 0xFFE6E9F0.toInt()) }
            rotation = -12f
        }, FrameLayout.LayoutParams(c.dp(26), c.dp(46), Gravity.END or Gravity.CENTER_VERTICAL).apply { rightMargin = c.dp(22) })
        addView(small(c, "Same Wi-Fi", 13f), FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = c.dp(4) })
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, c.dp(78))
        minimumHeight = c.dp(78)
    }

    /** The frosted dark panel a list opens in (Settings' own, approved 27 Nov: not the old quick-list panel). */
    fun choicePanel(c: Context): LinearLayout = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(c.dp(8), c.dp(10), c.dp(8), c.dp(8))
        background = GradientDrawable().apply { cornerRadius = c.dp(18).toFloat(); setColor(0xF5161922.toInt()); setStroke(1, 0x1FFFFFFF) }
    }

    /** The panel's small heading: the setting's name. */
    fun choiceHead(c: Context, name: String): View = TextView(c).apply {
        text = name.uppercase()
        letterSpacing = 0.08f
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        typeface = font(c, R.font.glint_sans_regular)
        setTextColor(DIM)
        setPadding(c.dp(12), 0, c.dp(12), c.dp(8))
    }

    /** One choice: its name, an optional quiet line under it, and the tick of the one in use on the right. */
    fun choiceLine(c: Context, name: String, note: String?, ticked: Boolean): LinearLayout {
        val colors = pillText(c)
        return LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = true
            isClickable = true
            setTag(R.id.focus_fx, true)
            background = white(c, 999)
            minimumHeight = c.dp(if (note != null) 48 else 40)
            setPadding(c.dp(14), c.dp(6), c.dp(12), c.dp(6))
            val words = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; isDuplicateParentStateEnabled = true }
            words.addView(TextView(c).apply {
                text = name
                setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.g_text_body))
                typeface = font(c, R.font.glint_sans_regular)
                includeFontPadding = false
                setTextColor(colors)
                isDuplicateParentStateEnabled = true
            })
            if (note != null) words.addView(TextView(c).apply {
                text = note
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = font(c, R.font.glint_sans_regular)
                setTextColor(colors)
                alpha = 0.62f
                isDuplicateParentStateEnabled = true
                setPadding(0, c.dp(3), 0, 0)
            })
            addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(ImageView(c).apply {
                setImageResource(R.drawable.ic_g_check)
                imageTintList = ColorStateList.valueOf(c.themeColor(R.attr.appAccent))
                visibility = if (ticked) View.VISIBLE else View.INVISIBLE
            }, LinearLayout.LayoutParams(c.dp(16), c.dp(16)).apply { leftMargin = c.dp(12) })
        }
    }
}
