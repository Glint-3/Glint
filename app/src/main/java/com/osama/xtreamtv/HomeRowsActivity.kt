package com.osama.xtreamtv

import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.TextViewCompat

/**
 * Home rows (Glint, approved 2026-11-13, B: an eye with Shown / Hidden). The rows Home shows, top to
 * bottom, then "More rows you can add" (the hidden ones). Right shows or hides a row in one press; OK
 * picks a shown row up, Up / Down move it, OK drops it, Back puts it back; OK on a hidden row shows
 * it. A live preview of Home on the right; Reset to default at the end. Saved at once.
 *
 * The same page arranges the Movies page and the Series page ([EXTRA_PAGE], owner 27 Nov: "arrange series and
 * movies", plan m13): their rows, their names and their own preview.
 */
class HomeRowsActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: android.content.Context) = super.attachBaseContext(Look.wrap(newBase))

    private lateinit var prefs: Prefs
    private lateinit var list: LinearLayout
    private lateinit var preview: LinearLayout
    private lateinit var hint: TextView
    private var order = mutableListOf<String>()
    private var hidden = mutableSetOf<String>()
    /** The row picked up, and the order before it was (Back puts it back). */
    private var moving: String? = null
    private var orderBefore: List<String> = emptyList()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    /** Which page's rows: "home", or the Movies or Series page. */
    private val which by lazy { intent.getStringExtra(EXTRA_PAGE) ?: HOME }
    private val catalogType get() = if (which == SERIES) ContentType.SERIES else ContentType.MOVIE
    private val where get() = when (which) { MOVIES -> "the Movies page"; SERIES -> "the Series page"; else -> "Home" }
    private val defaults get() = when (which) { MOVIES -> Prefs.CATALOG_ROWS_MOVIE; SERIES -> Prefs.CATALOG_ROWS_SERIES; else -> Prefs.HOME_ROWS }
    private fun name(key: String) = if (which == HOME) Prefs.HOME_ROW_NAMES[key] ?: key else Prefs.catalogRowName(key, which == SERIES)
    private val shown get() = order.filter { it !in hidden }
    private val offList get() = order.filter { it in hidden }
    /** Everything the highlight walks through, top to bottom. */
    private val stops get() = shown + offList + RESET

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        Appearance.apply(this)
        order = (if (which == HOME) prefs.homeRowOrder else prefs.catalogRowOrder(catalogType)).toMutableList()
        hidden = (if (which == HOME) prefs.homeRowHidden else prefs.catalogRowHidden(catalogType)).toMutableSet()

        val edge = resources.getDimensionPixelSize(R.dimen.g_edge)
        val root = FrameLayout(this).apply {
            background = obtainStyledAttributes(intArrayOf(R.attr.appBackground)).let { a -> a.getDrawable(0).also { a.recycle() } }
        }
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(edge, dp(28), edge, dp(20)) }
        root.addView(page, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        page.addView(TextView(this).apply { TextViewCompat.setTextAppearance(this, R.style.GText_Title); text = when (which) { MOVIES -> "Movies page rows"; SERIES -> "Series page rows"; else -> "Home rows" }; setTextColor(0xFFF2F4F8.toInt()) })
        hint = TextView(this).apply {
            TextViewCompat.setTextAppearance(this, R.style.GText_Body)
            setTextColor(0xFF9AA3B5.toInt())
            setPadding(0, dp(4), 0, dp(16))
        }
        page.addView(hint)

        val body = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        page.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val scroll = FocusScrollView(this).apply { isVerticalScrollBarEnabled = false; showEdges = true }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(4), dp(4), dp(4), dp(4)) }
        scroll.addView(list, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        body.addView(scroll, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.1f))

        // The live preview: what Home will look like, in a frosted panel.
        preview = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
            background = GradientDrawable().apply {
                cornerRadius = resources.getDimension(R.dimen.g_corner_card)
                setColor(0x0FFFFFFF)
                setStroke(dp(1), 0x1FFFFFFF)
            }
        }
        body.addView(preview, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.9f).apply { leftMargin = dp(32) })

        // The keys, in one line at the bottom.
        val keys = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(14), 0, 0) }
        // Key hints as small frosted pills, the key bright and what it does quieter (owner, 2026-11-15).
        for ((key, what) in (if (Device.isTouch(this)) listOf("Tap" to "Pick up, then put down", "Press and hold" to "Show or hide") else listOf("Up, Down" to "Choose", "Right" to "Show or hide", "OK" to "Move a row", "Back" to "Done"))) {
            keys.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(7), dp(16), dp(7))
                background = GradientDrawable().apply {
                    cornerRadius = dp(999).toFloat()
                    setColor(0x1FFFFFFF)
                    setStroke(dp(1), 0x1AFFFFFF)
                }
                addView(TextView(context).apply {
                    text = key
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.g_text_label))
                    typeface = androidx.core.content.res.ResourcesCompat.getFont(context, R.font.glint_sans_medium)
                    setTextColor(0xFFF2F4F8.toInt())
                })
                addView(TextView(context).apply {
                    text = what
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.g_text_label))
                    typeface = androidx.core.content.res.ResourcesCompat.getFont(context, R.font.glint_sans_regular)
                    setTextColor(0xFF9AA3B5.toInt())
                    setPadding(dp(8), 0, 0, 0)
                })
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(10) })
        }
        page.addView(keys)
        // Settings' own background (owner, 27 Nov: every page opened from Settings follows it).
        SettingsBackdrop.attach(this, root)
        setContentView(root)
        build(shown.firstOrNull() ?: stops.first())
    }

    /** The list and the preview again, the highlight on [focusKey]. */
    private fun build(focusKey: String) {
        list.removeAllViews()
        for (key in shown) list.addView(rowItem(key, off = false))
        if (offList.isNotEmpty()) {
            list.addView(TextView(this).apply {
                TextViewCompat.setTextAppearance(this, R.style.GText_Label)
                text = "More rows you can add"
                setTextColor(0xFF9AA3B5.toInt())
                setPadding(dp(12), dp(18), 0, dp(6))
            })
            for (key in offList) list.addView(rowItem(key, off = true))
        }
        list.addView(Glint.pill(this, "Reset to default", R.drawable.ic_g_restore).apply {
            tag = RESET
            setOnClickListener { reset() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(18); leftMargin = dp(4) })
        // Under a finger: a tap picks a row up, a tap on another row puts it there; press and hold does what ▶ does.
        hint.text = if (Device.isTouch(this)) moving?.let { "Moving ${name(it)}: tap where it should go, or tap it again to leave it here" }
            ?: "Tap a row to pick it up, then tap where it should go. Press and hold shows or hides one."
        else moving?.let { "Moving ${name(it)}: ▲ ▼ to move, OK to drop, Back to put it back" }
            ?: "${shown.size} of ${order.size} rows on $where. ▶ shows or hides a row; OK picks one up to move it."
        showPreview()
        list.post { list.findViewWithTag<View>(focusKey)?.requestFocus() }
    }

    /** One row of the list: a symbol, its name, and an eye with Shown / Hidden. */
    private fun rowItem(key: String, off: Boolean): View {
        val isMoving = key == moving
        val textColors = ContextCompat.getColorStateList(this, R.color.g_pill_text)
        return LinearLayout(this).apply {
            tag = key
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = true
            isClickable = true
            setTag(R.id.focus_fx, true)
            minimumHeight = dp(48)
            setPadding(dp(14), dp(8), dp(16), dp(8))
            background = if (isMoving) GradientDrawable().apply {
                cornerRadius = resources.getDimension(R.dimen.g_corner_card)
                setColor((themeColor(R.attr.appAccent) and 0x00FFFFFF) or 0x33000000)
                setStroke(dp(2), themeColor(R.attr.appAccent))
            } else ContextCompat.getDrawable(context, R.drawable.bg_g_row_item)
            addView(ImageView(context).apply {
                setImageResource(if (isMoving) R.drawable.ic_g_sort else R.drawable.ic_g_menu)
                imageTintList = if (isMoving) android.content.res.ColorStateList.valueOf(0xFFFFFFFF.toInt()) else textColors
                isDuplicateParentStateEnabled = true
                alpha = if (off) 0.5f else 1f
            }, LinearLayout.LayoutParams(dp(20), dp(20)).apply { rightMargin = dp(14) })
            addView(TextView(context).apply {
                TextViewCompat.setTextAppearance(this, R.style.GText_Body)
                text = name(key)
                maxLines = 1
                isDuplicateParentStateEnabled = true
                // Being moved: white on the Royal outline (the highlight's dark text vanished there).
                if (isMoving) setTextColor(0xFFFFFFFF.toInt())
                else setTextColor(if (off) ContextCompat.getColorStateList(context, R.color.g_pill_text) else textColors)
                alpha = if (off) 0.7f else 1f
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (isMoving) addView(Glint.chip(context, "Moving", bright = true))
            else {
                addView(ImageView(context).apply {
                    setImageResource(if (off) R.drawable.ic_g_eye_off else R.drawable.ic_g_eye)
                    imageTintList = textColors
                    isDuplicateParentStateEnabled = true
                }, LinearLayout.LayoutParams(dp(20), dp(20)).apply { rightMargin = dp(8) })
                addView(TextView(context).apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.g_text_label))
                    text = if (off) "Hidden" else "Shown"
                    isDuplicateParentStateEnabled = true
                    setTextColor(textColors)
                })
            }
            setOnClickListener { press(key) }
            if (Device.isTouch(this@HomeRowsActivity)) setOnLongClickListener { if (moving == null && key != RESET) { toggle(key); true } else false }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(4) }
        }
    }

    /**
     * The preview: Home as it will be, to scale (owner, 2026-11-16: the posters at their real height
     * for the preview's size, not small strips). Everything is Home's own size times one scale: the
     * preview's width over the screen's. A small hero, then the first rows, each a line of cards.
     */
    private fun showPreview() {
        preview.removeAllViews()
        // Not measured yet: drawn once it has its width.
        if (preview.width == 0) { preview.post { if (preview.width > 0) showPreview() }; return }
        val inner = preview.width - preview.paddingLeft - preview.paddingRight
        val scale = inner.toFloat() / resources.displayMetrics.widthPixels
        fun px(homeDp: Float) = (homeDp * resources.displayMetrics.density * scale).toInt().coerceAtLeast(1)
        preview.addView(TextView(this).apply {
            TextViewCompat.setTextAppearance(this, R.style.GText_Label)
            text = "${where.replaceFirstChar { it.uppercase() }} will look like this"
            setTextColor(0xFF9AA3B5.toInt())
        })
        // The hero: the top part of Home down to the first row (shown shorter, the rows are the point here).
        preview.addView(View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF2A3550.toInt(), 0xFF07080B.toInt())).apply { cornerRadius = dp(10).toFloat() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(170f)).apply { topMargin = dp(10); bottomMargin = dp(6) })
        val rows = shown
        val fits = 3
        for (key in rows.take(fits)) {
            preview.addView(TextView(this).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.g_text_label))
                text = name(key)
                setTextColor(if (key == moving) 0xFF9DB8FF.toInt() else 0xFFC9CFDA.toInt())
                setPadding(px(48f), dp(6), 0, dp(4))
            })
            // Home's own cards: a poster is 112 by 168 with 8 between; Top 10 leaves room for its big
            // number (190 from one poster to the next); a channel card is wide and low.
            val strip = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(px(48f), 0, 0, 0) }
            // The Movies and Series pages' own shapes: wide tiles for genres and languages, banners for
            // collections, small tiles for categories, wide cards for new episodes and Continue watching.
            val (w, h, gap) = when (key) {
                "channels" -> Triple(160f, 90f, 12f)
                "trending", "top" -> Triple(112f, 168f, 78f)
                "genres", "languages" -> Triple(200f, 112f, 12f)
                "collections" -> Triple(300f, 130f, 12f)
                "categories" -> Triple(150f, 84f, 10f)
                "new_episodes" -> Triple(260f, 120f, 12f)
                "continue" -> if (which == HOME) Triple(112f, 168f, 8f) else Triple(200f, 112f, 12f)
                else -> Triple(112f, 168f, 8f)
            }
            var used = px(48f)
            while (used + px(w) <= inner) {
                strip.addView(View(this).apply {
                    background = GradientDrawable().apply {
                        cornerRadius = px(12f).toFloat()
                        setColor(if (key == moving) (themeColor(R.attr.appAccent) and 0x00FFFFFF) or 0x55000000 else 0x24FFFFFF)
                    }
                }, LinearLayout.LayoutParams(px(w), px(h)).apply { if (key == "trending" || key == "top") leftMargin = px(70f); rightMargin = px(if (key == "trending" || key == "top") 8f else gap) })
                used += px(w) + px(gap)
            }
            preview.addView(strip)
        }
        if (rows.size > fits) preview.addView(TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.g_text_label))
            text = "and ${rows.size - fits} more rows below"
            setTextColor(0xFF5F6779.toInt())
            setPadding(0, dp(10), 0, 0)
        })
        if (rows.isEmpty()) preview.addView(TextView(this).apply {
            TextViewCompat.setTextAppearance(this, R.style.GText_Body)
            text = if (which == HOME) "No rows: Home shows only its top part." else "No rows: ${where} shows only All of it, from A to Z."
            setTextColor(0xFF9AA3B5.toInt())
            setPadding(0, dp(8), 0, 0)
        })
    }

    private fun save() {
        if (which == HOME) {
            prefs.homeRowOrder = order
            prefs.homeRowHidden = hidden.toSet()
        } else {
            prefs.setCatalogRowOrder(catalogType, order)
            prefs.setCatalogRowHidden(catalogType, hidden.toSet())
        }
    }

    /** OK: a shown row is picked up (or dropped); a hidden one is shown. */
    private fun press(key: String) {
        when {
            key == RESET -> reset()
            moving != null -> {
                // A finger has no ▲ ▼: the row picked up goes where the next tap lands, among the shown rows.
                val m = moving!!
                if (Device.isTouch(this) && key != m && key in shown && m in shown) {
                    val after = order.indexOf(m) < order.indexOf(key)
                    order.remove(m)
                    order.add(order.indexOf(key) + if (after) 1 else 0, m)
                }
                // (With a remote the highlight stays where it is, as it always did.)
                moving = null; save(); build(if (Device.isTouch(this)) m else key)
            }
            key in hidden -> toggle(key)
            else -> { moving = key; orderBefore = order.toList(); build(key) }
        }
    }

    private fun toggle(key: String) {
        if (!hidden.remove(key)) hidden.add(key)
        save()
        build(key)
    }

    private fun reset() {
        moving = null
        order = defaults.toMutableList()
        hidden = mutableSetOf()
        save()
        showToast(this, "The rows of $where are back to the first order, all shown", android.widget.Toast.LENGTH_SHORT)
        build(RESET)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val key = currentFocus?.tag as? String
        if (event.action != KeyEvent.ACTION_DOWN || key == null) return super.dispatchKeyEvent(event)
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (event.repeatCount == 0) press(key)
                return true
            }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                val step = if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP) -1 else 1
                if (moving == key) {
                    // A row being moved stays among the shown rows.
                    val s = shown
                    val to = s.indexOf(key) + step
                    if (to in s.indices) {
                        order.remove(key)
                        order.add(order.indexOf(s[to]) + if (step > 0) 1 else 0, key)
                        build(key)
                    }
                    return true
                }
                val all = stops
                val at = all.indexOf(key)
                val next = all.getOrNull(at + step) ?: return true
                list.findViewWithTag<View>(next)?.requestFocus()
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (moving == null && key != RESET && event.repeatCount == 0) toggle(key)
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> return true
            KeyEvent.KEYCODE_BACK -> if (moving != null) {
                // Back while moving: the row goes back where it was.
                order = orderBefore.toMutableList()
                moving = null
                build(key)
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    companion object {
        private const val RESET = "__reset__"
        const val EXTRA_PAGE = "page"
        const val HOME = "home"
        const val MOVIES = "movies"
        const val SERIES = "series"
        fun intent(context: android.content.Context, page: String) = android.content.Intent(context, HomeRowsActivity::class.java).putExtra(EXTRA_PAGE, page)
    }
}
