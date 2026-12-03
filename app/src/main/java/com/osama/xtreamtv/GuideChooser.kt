package com.osama.xtreamtv

import android.app.Activity
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.TextViewCompat

/**
 * "Choose guide" on Live TV (owner, 27 Nov): a channel's guide chosen by hand. A panel in the quick-menu
 * style over the preview: suggested guide channels first ([GuideFixes.suggest]), a search over every
 * guide address's channels, "No guide for this channel", and "Back to automatic" when a fix exists.
 * The choice is kept ([GuideFixes]) and the guides are read again at once.
 */
class GuideChooser(private val activity: Activity, private val channel: Channels.Channel, private val onDone: () -> Unit) {

    private val root = activity.findViewById<FrameLayout>(android.R.id.content)
    private var holder: LinearLayout? = null
    private lateinit var column: LinearLayout
    private lateinit var note: TextView
    private val all by lazy { GuideFixes.catalog(activity) }

    private fun dp(v: Int) = (v * activity.resources.displayMetrics.density).toInt()

    val isOpen get() = holder != null

    fun open() {
        val h = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(18))
            background = GradientDrawable().apply { cornerRadius = dp(20).toFloat(); setColor(0xFA111419.toInt()); setStroke(dp(1), 0x1FFFFFFF) }
            elevation = dp(24).toFloat()
            isClickable = true
        }
        h.addView(text("Guide for ${channel.name}", R.style.GText_Body, 0xFFF2F4F8.toInt()).apply {
            typeface = androidx.core.content.res.ResourcesCompat.getFont(activity, R.font.glint_sans_medium)
        })
        val fix = GuideFixes.of(activity, channel.guideId)
        note = text(when {
            fix?.second == GuideFixes.NONE -> "Set by you: no guide"
            fix != null -> "Set by you: ${all.firstOrNull { it.url == fix.first && it.id == fix.second }?.let { GuideFixes.shownName(it) } ?: fix.second}"
            else -> "Pick the channel in the guide that is this channel"
        }, R.style.GText_Label, 0xFF9AA3B5.toInt()).apply { setPadding(0, dp(2), 0, dp(10)) }
        h.addView(note)
        val search = EditText(activity).apply {
            hint = "Search the guides"
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_DONE
            setTextColor(0xFFF2F4F8.toInt()); setHintTextColor(0xFF6E7687.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_PX, activity.resources.getDimension(R.dimen.g_text_label))
            background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(0x14FFFFFF); setStroke(dp(1), 0x33FFFFFF) }
            setPadding(dp(14), dp(10), dp(14), dp(10))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { fill(s?.toString().orEmpty()) }
            })
        }
        h.addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })
        column = GlintList.column(activity)
        val (panel, shown) = GlintList.panel(activity, column, root.height - dp(320))
        // The panel's own background is the holder's: lines only.
        panel.background = null
        panel.elevation = 0f
        h.addView(panel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, GlintList.height(activity, maxOf(shown, 6))))
        root.addView(h, FrameLayout.LayoutParams(dp(560), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.TOP).apply {
            topMargin = dp(110); rightMargin = resources().getDimensionPixelSize(R.dimen.g_edge)
        })
        holder = h
        GlintList.appear(h)
        fill("")
        column.getChildAt(0)?.requestFocus()
    }

    private fun resources() = activity.resources

    /** The lines: search results when text is typed, else the suggestions; then the two fixed choices. */
    private fun fill(query: String) {
        column.removeAllViews()
        val found = if (query.trim().length >= 2) GuideFixes.search(query, all) else GuideFixes.suggest(channel.name, all)
        found.forEachIndexed { i, g ->
            val quiet = (GuideFixes.titlesNote(g) ?: GuideSources.label(g.url).substringAfter("·").trim()) + if (g.programmes == 0) "  ·  no programmes" else ""
            add(GuideFixes.shownName(g), quiet, i) { choose(g.url, g.id) }
        }
        if (found.isEmpty()) add(if (query.isBlank()) "No suggestions: search the guides above" else "Nothing found", null, 0) { }
        add("No guide for this channel", null, column.childCount) { choose(null, GuideFixes.NONE) }
        if (GuideFixes.of(activity, channel.guideId) != null) add("Back to automatic", null, column.childCount) { clear() }
    }

    private fun add(label: String, quiet: String?, i: Int, act: () -> Unit) {
        GlintList.add(column, GlintList.line(activity, label, quiet) { act() }.apply {
            setOnFocusChangeListener { _, f -> if (f) GlintList.showLine(column, i) }
        })
    }

    private fun choose(url: String?, id: String) {
        GuideFixes.set(activity, channel.guideId, url, id)
        // Shared with the family (a scrambled key, never the name; public addresses only).
        runCatching { LibraryGuides.shareFix(activity, channel.guideId, url, if (url == null) null else id) }
        GuideSources.runNow(activity)
        showToast(activity, if (url == null) "${channel.name}: no guide" else "Guide set. Its programmes come in a moment.", android.widget.Toast.LENGTH_SHORT, name = channel.name)
        close()
    }

    private fun clear() {
        GuideFixes.set(activity, channel.guideId, null, null)
        GuideSources.runNow(activity)
        showToast(activity, "${channel.name}: back to automatic", android.widget.Toast.LENGTH_SHORT, name = channel.name)
        close()
    }

    fun close() {
        holder?.let { root.removeView(it) }
        holder = null
        onDone()
    }

    /** Back closes the panel (the page's own Back is not used while it is open). */
    fun onKey(event: KeyEvent): Boolean {
        if (holder == null) return false
        if (event.keyCode == KeyEvent.KEYCODE_BACK) { if (event.action == KeyEvent.ACTION_UP) close(); return true }
        // The highlight stays in the panel (review 27 Nov: Left reached the list behind and changed the channel).
        val dir = when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> View.FOCUS_LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> View.FOCUS_RIGHT
            KeyEvent.KEYCODE_DPAD_UP -> View.FOCUS_UP
            KeyEvent.KEYCODE_DPAD_DOWN -> View.FOCUS_DOWN
            else -> return false
        }
        val h = holder ?: return false
        val next = activity.currentFocus?.focusSearch(dir)
        var v: View? = next
        while (v != null && v !== h) v = v.parent as? View
        return v == null
    }

    private fun text(t: String, style: Int, color: Int) = TextView(activity).apply {
        TextViewCompat.setTextAppearance(this, style)
        text = t
        setTextColor(color)
    }
}
