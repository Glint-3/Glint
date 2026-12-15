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
 * The quick menu's options (owner, 2026-11-15), arranged like Home rows: the options in the menu, top
 * to bottom, then "More options you can add". Right adds or removes one in one press; OK picks one up,
 * Up / Down move it, OK drops it, Back puts it back. The first [QuickMenu.MAIN] are the menu's main
 * section, the next [QuickMenu.MORE] its second; no more than those fit. A live preview on the right;
 * Reset to default at the end. Saved at once.
 */
class QuickMenuRowsActivity : AppCompatActivity() {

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
    private fun name(key: String) = QuickMenu.option(key).name
    private val room get() = QuickMenu.MAIN + QuickMenu.MORE
    private val shown get() = order.filter { it !in hidden }
    private val offList get() = order.filter { it in hidden }
    /** Everything the highlight walks through, top to bottom. */
    private val stops get() = shown + offList + RESET

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        Appearance.apply(this)
        order = prefs.quickMenuOrder.toMutableList()
        hidden = prefs.quickMenuHidden.toMutableSet()

        val edge = resources.getDimensionPixelSize(R.dimen.g_edge)
        val root = FrameLayout(this).apply {
            background = obtainStyledAttributes(intArrayOf(R.attr.appBackground)).let { a -> a.getDrawable(0).also { a.recycle() } }
        }
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(edge, dp(28), edge, dp(20)) }
        root.addView(page, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        page.addView(TextView(this).apply { TextViewCompat.setTextAppearance(this, R.style.GText_Title); text = "Quick menu"; setTextColor(0xFFF2F4F8.toInt()) })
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
        for ((key, what) in (if (Device.isTouch(this)) listOf("Tap" to "Pick up, then put down", "Press and hold" to "Add or remove") else listOf("Up, Down" to "Choose", "Right" to "Add or remove", "OK" to "Move an option", "Back" to "Done"))) {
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
        for ((i, key) in shown.withIndex()) {
            // The line between the menu's two sections, as in the menu itself.
            if (i == QuickMenu.MAIN) list.addView(View(this).apply { setBackgroundColor(0x1FFFFFFF) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply { topMargin = dp(6); bottomMargin = dp(10); leftMargin = dp(12); rightMargin = dp(12) })
            list.addView(rowItem(key, off = false))
        }
        if (offList.isNotEmpty()) {
            list.addView(TextView(this).apply {
                TextViewCompat.setTextAppearance(this, R.style.GText_Label)
                text = "More options you can add"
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
            ?: "Tap a row to pick it up, then tap where it should go. Press and hold adds or removes one."
        else moving?.let { "Moving ${name(it)}: ▲ ▼ to move, OK to drop, Back to put it back" }
            ?: "${shown.size} of $room places used: ${QuickMenu.MAIN} in the main section, ${QuickMenu.MORE} in the second. ▶ adds or removes; OK picks one up to move it."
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
                setImageResource(if (isMoving) R.drawable.ic_g_sort else QuickMenu.option(key).symbol)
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
                    text = if (off) "Not in the menu" else "In the menu"
                    isDuplicateParentStateEnabled = true
                    setTextColor(textColors)
                })
            }
            setOnClickListener { press(key) }
            if (Device.isTouch(this@QuickMenuRowsActivity)) setOnLongClickListener { if (moving == null && key != RESET) { toggle(key); true } else false }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(4) }
        }
    }

    /** The preview: the menu as it will be (the Resume card, a line, the main section, a line, the second). */
    private fun showPreview() {
        preview.removeAllViews()
        preview.addView(TextView(this).apply {
            TextViewCompat.setTextAppearance(this, R.style.GText_Label)
            text = "The menu will look like this"
            setTextColor(0xFF9AA3B5.toInt())
        })
        fun line() = preview.addView(View(this).apply { setBackgroundColor(0x1FFFFFFF) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply { topMargin = dp(8); bottomMargin = dp(6) })
        preview.addView(TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.g_text_label))
            text = "Resume  ·  what you watched last"
            setTextColor(0xFFC9CFDA.toInt())
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(12), 0)
            background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(0x24FFFFFF) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)).apply { topMargin = dp(10) })
        line()
        for ((i, key) in shown.withIndex()) {
            if (i == QuickMenu.MAIN) line()
            preview.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(5), 0, dp(5))
                addView(ImageView(context).apply {
                    setImageResource(QuickMenu.option(key).symbol)
                    imageTintList = android.content.res.ColorStateList.valueOf(if (key == moving) 0xFF9DB8FF.toInt() else 0xFFC9CFDA.toInt())
                }, LinearLayout.LayoutParams(dp(16), dp(16)).apply { rightMargin = dp(10) })
                addView(TextView(context).apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.g_text_label))
                    text = name(key)
                    setTextColor(if (key == moving) 0xFF9DB8FF.toInt() else 0xFFC9CFDA.toInt())
                })
            })
        }
        if (shown.isEmpty()) preview.addView(TextView(this).apply {
            TextViewCompat.setTextAppearance(this, R.style.GText_Body)
            text = "No options: the menu shows only Resume."
            setTextColor(0xFF9AA3B5.toInt())
            setPadding(0, dp(8), 0, 0)
        })
    }

    private fun save() {
        prefs.quickMenuOrder = order
        prefs.quickMenuHidden = hidden.toSet()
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
        // Adding one when the menu is full: it says so and nothing changes.
        if (key in hidden && shown.size >= room) {
            showToast(this, "The menu is full ($room options). Remove one first.", android.widget.Toast.LENGTH_SHORT)
            return
        }
        if (!hidden.remove(key)) hidden.add(key)
        // An option just added goes to the end of the menu.
        if (key !in hidden) { order.remove(key); order.add(order.indexOfLast { it !in hidden } + 1, key) }
        save()
        build(key)
    }

    private fun reset() {
        moving = null
        order = QuickMenu.KEYS.toMutableList()
        hidden = QuickMenu.OFF_AT_FIRST.toMutableSet()
        save()
        showToast(this, "The quick menu is back to its first options", android.widget.Toast.LENGTH_SHORT)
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
    }
}
