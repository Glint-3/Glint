package com.osama.xtreamtv

import android.app.Activity
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat

/**
 * Glint's own keyboard for the Add playlist page (owner, 30 Nov: the TV's keyboard hid the Password field; approved
 * pictures 6-14a..c). It sits in [host] (where the phone panel is) while a field is typed, so the page keeps its shape
 * and nothing is covered. What is typed shows right above the keys. Every letter and number, a capitals key (or hold
 * OK on a letter: one capital), a symbols page, shortcuts for an address, and a blue key that moves on to the next
 * field. Every row goes round on itself: Left on its first key lands on its last, Right on its last lands on its first.
 */
class GlintKeyboard(
    private val a: Activity,
    private val host: LinearLayout,
    private val fields: List<Field>,
    private val onOpen: (Field) -> Unit,
    private val onClose: (last: Field, done: Boolean) -> Unit,
) {
    class Field(val label: String, val edit: EditText, val address: Boolean = false, val secret: Boolean = false)

    private val d = a.resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()
    private val gap get() = dp(5)

    var current: Field? = null
        private set
    val isOpen get() = current != null

    private var root: LinearLayout? = null
    private val hidden = ArrayList<View>()
    private var symbols = false
    private var capital = false
    private var showAll = false
    private var revealUntil = 0L
    private var line: TextView? = null
    private val letters = ArrayList<Pair<TextView, Char>>()
    /** Back went down while the keyboard was open: its release is ours too (else it would close the page). */
    private var swallowBackUp = false

    fun open(field: Field) {
        if (current == null) {
            hidden.clear()
            for (i in 0 until host.childCount) host.getChildAt(i).let { if (it.visibility == View.VISIBLE) { hidden += it; it.visibility = View.GONE } }
        }
        current = field
        symbols = false; capital = false; showAll = false
        onOpen(field)
        // Built once the panel has its new width (the page gives the keyboard more room while it is open).
        host.post { if (current === field) build(focusKey = "g") }
    }

    fun close(done: Boolean) {
        val f = current ?: return
        current = null
        root?.let { host.removeView(it) }; root = null
        hidden.forEach { it.visibility = View.VISIBLE }; hidden.clear()
        onClose(f, done)
    }

    /** Keys the page hears first while the keyboard is open: Back, Delete, the remote's numbers, a real keyboard. */
    fun handleKey(e: KeyEvent): Boolean {
        if (e.keyCode == KeyEvent.KEYCODE_BACK && e.action == KeyEvent.ACTION_UP && swallowBackUp) { swallowBackUp = false; return true }
        val f = current ?: return false
        if (e.action != KeyEvent.ACTION_DOWN) return e.keyCode == KeyEvent.KEYCODE_BACK
        when (e.keyCode) {
            KeyEvent.KEYCODE_BACK -> { swallowBackUp = true; if (f.edit.text.isEmpty()) close(false) else delete(); return true }
            KeyEvent.KEYCODE_DEL -> { delete(); return true }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> return false
        }
        val c = e.unicodeChar
        if (c in 33..126 || (c == 32 && e.keyCode == KeyEvent.KEYCODE_SPACE)) { type(c.toChar().toString()); return true }
        return false
    }

    // ---- Typing ----

    private fun type(s: String) {
        val f = current ?: return
        f.edit.append(s)
        if (f.secret) {
            revealUntil = android.os.SystemClock.uptimeMillis() + 900
            line?.postDelayed({ drawLine() }, 950)
        }
        if (capital) { capital = false; relabel() }
        drawLine()
    }

    private fun delete() {
        val f = current ?: return
        val t = f.edit.text
        if (t.isNotEmpty()) t.delete(t.length - 1, t.length)
        revealUntil = 0
        drawLine()
    }

    private fun drawLine() {
        val f = current ?: return
        val t = f.edit.text.toString()
        line?.text = when {
            !f.secret || showAll -> t
            t.isEmpty() -> ""
            android.os.SystemClock.uptimeMillis() < revealUntil -> "•".repeat(t.length - 1) + t.last()
            else -> "•".repeat(t.length)
        } + "▏"
    }

    private fun relabel() = letters.forEach { (v, c) -> v.text = (if (capital) c.uppercaseChar() else c).toString() }

    private fun next() {
        val f = current ?: return
        val i = fields.indexOf(f)
        if (i < 0 || i == fields.lastIndex) { close(true); return }
        open(fields[i + 1])
    }

    // ---- The keys ----

    private fun key(label: CharSequence, sp: Float = 17f, main: Boolean = false, onClick: () -> Unit): TextView =
        Glint.pill(a, label, main = main).apply {
            setPadding(0, 0, 0, 0); minHeight = 0; minWidth = 0
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            id = View.generateViewId()
            setOnClickListener { onClick() }
        }

    /** A key that is only a symbol (Delete, capitals), drawn as big as the letters beside it (owner, 30 Nov: too small). */
    private fun symbolKey(v: TextView, symbol: Int, width: Int, label: String) {
        val size = dp(26)
        val pic = ContextCompat.getDrawable(a, symbol)?.mutate() ?: return
        pic.setBounds(0, 0, size, size)
        v.setCompoundDrawablesRelative(pic, null, null, null)
        androidx.core.widget.TextViewCompat.setCompoundDrawableTintList(v, ContextCompat.getColorStateList(a, R.color.g_symbol_tint))
        v.compoundDrawablePadding = 0
        val side = ((width - size) / 2).coerceAtLeast(0)
        v.setPadding(side, 0, side, 0)
        v.contentDescription = label
    }

    private fun build(focusKey: String?) {
        val f = current ?: return
        root?.let { host.removeView(it) }
        letters.clear()
        val w = host.width - host.paddingLeft - host.paddingRight
        if (w <= 0) { host.post { build(focusKey) }; return }
        val kw = (w - 9 * gap) / 10
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        root = box
        // The keyboard takes the panel's whole height and its five rows of keys share it evenly: nothing can be cut
        // at the bottom, whatever the panel's height (30 Nov: the last row was squeezed by a few pixels on the TV).
        host.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val rows = ArrayList<List<View>>()
        var focusView: View? = null

        // What is typed, right above the keys (6-14a), with the eye on a password (6-14b).
        val top = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply { cornerRadius = dp(22).toFloat(); setColor(0x1FFFFFFF); setStroke(dp(2), 0xFFFFFFFF.toInt()) }
            setPadding(dp(18), 0, dp(6), 0)
        }
        top.addView(TextView(a).apply {
            text = f.label; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); setTextColor(0xFF9AA3B5.toInt())
            typeface = ResourcesCompat.getFont(a, R.font.glint_sans_regular); setPadding(0, 0, dp(12), 0)
        })
        val value = TextView(a).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f); setTextColor(0xFFF2F4F8.toInt()); isSingleLine = true
            ellipsize = TextUtils.TruncateAt.START
            typeface = ResourcesCompat.getFont(a, R.font.glint_sans_regular)
        }
        line = value
        top.addView(value, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        var eye: TextView? = null
        if (f.secret) {
            eye = key("") { showAll = !showAll; drawLine(); build("eye") }
            val side = (dp(32) - a.resources.getDimensionPixelSize(R.dimen.g_symbol)) / 2
            Glint.setSymbol(eye, if (showAll) R.drawable.ic_g_eye_off else R.drawable.ic_g_eye, ContextCompat.getColorStateList(a, R.color.g_symbol_tint))
            eye.compoundDrawablePadding = 0
            eye.setPadding(side.coerceAtLeast(0), 0, side.coerceAtLeast(0), 0)
            eye.contentDescription = if (showAll) "Hide the password" else "Show the password"
            top.addView(eye, LinearLayout.LayoutParams(dp(32), dp(32)))
            rows += listOf(eye)
            if (focusKey == "eye") focusView = eye
        }
        box.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)).apply { bottomMargin = dp(8) })

        fun addRow(views: List<Pair<View, Int>>, bottom: Int = gap) {
            val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_HORIZONTAL }
            val short = views.first().first.tag == "short"
            for ((i, p) in views.withIndex()) row.addView(p.first, LinearLayout.LayoutParams(p.second, if (short) dp(30) else ViewGroup.LayoutParams.MATCH_PARENT).apply { if (i > 0) leftMargin = gap })
            box.addView(row, (if (short) LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                else LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, 0, 1f)).apply { bottomMargin = bottom; gravity = Gravity.CENTER_HORIZONTAL })
            rows += views.map { it.first }
        }

        // Shortcuts for an address: one press each.
        if (f.address) addRow(listOf("http://", "https://", ".com", ".net", ":8080", ":80").map { s ->
            (key(s, 13f) { type(s) }.apply { tag = "short"; alpha = 0.92f } as View) to (kw * (if (s.length > 5) 1.75f else 1.4f)).toInt()
        }, bottom = dp(8))

        // Delete as a symbol: the word did not fit a one-letter key on the symbols page (owner, 30 Nov).
        fun del(width: Int) = key("") { delete() }.also { symbolKey(it, R.drawable.ic_g_backspace, width, "Delete") }
        if (!symbols) {
            for ((r, chars) in listOf("1234567890", "qwertyuiop", "asdfghjkl", "zxcvbnm").withIndex()) {
                val views = ArrayList<Pair<View, Int>>()
                if (r == 3) views += (key("") { capital = !capital; relabel() }.also {
                    symbolKey(it, R.drawable.ic_g_shift, (kw * 1.3f).toInt(), "Capital letter")
                    if (focusKey == "shift") focusView = it
                } as View) to (kw * 1.3f).toInt()
                for (ch in chars) {
                    val k = key(ch.toString()) { type((if (capital) ch.uppercaseChar() else ch).toString()) }
                    if (ch.isDigit()) k.alpha = 0.85f
                    else {
                        letters += k to ch
                        // Hold OK on a letter: one capital (6-14a).
                        k.setOnLongClickListener { type(ch.uppercaseChar().toString()); true }
                    }
                    if (focusKey == ch.toString()) focusView = k
                    views += (k as View) to kw
                }
                if (r == 3) views += (del((kw * 1.6f).toInt()) as View) to (kw * 1.6f).toInt()
                addRow(views)
            }
            relabel()
        } else {
            for ((r, chars) in listOf("1234567890", "!@#$%^&*()", "-_=+[]{};:", "'\",./?\\|~").withIndex()) {
                val views = ArrayList<Pair<View, Int>>()
                for (ch in chars) views += (key(ch.toString()) { type(ch.toString()) } as View) to kw
                if (r == 3) views += (del(kw) as View) to kw
                addRow(views)
            }
        }
        // The bottom row: the other page, the address marks, Space, and the blue key that moves on.
        val unit = (w - 8 * gap) / 12f
        val i = fields.indexOf(f)
        val blueText = if (i in 0 until fields.lastIndex) "Next: ${fields[i + 1].label}" else "Done"
        val bottom = ArrayList<Pair<View, Int>>()
        bottom += (key(if (symbols) "abc" else "#+=", 13f) { symbols = !symbols; capital = false; build("page") }.also { if (focusKey == "page") focusView = it } as View) to (unit * 1.3f).toInt()
        for (ch in ".:/-_@") bottom += (key(ch.toString()) { type(ch.toString()) } as View) to unit.toInt()
        bottom += (key("Space", 13f) { type(" ") } as View) to (unit * 1.5f).toInt()
        bottom += (key(blueText, 13f, main = true) { next() }.also { if (focusKey == "blue") focusView = it } as View) to (unit * 3.2f).toInt()
        addRow(bottom, bottom = 0)

        // Going round (6-14c): every row on itself; Up and Down stay inside the keyboard.
        for ((r, row) in rows.withIndex()) for ((k, v) in row.withIndex()) {
            v.nextFocusLeftId = row[(k - 1 + row.size) % row.size].id
            v.nextFocusRightId = row[(k + 1) % row.size].id
            if (r == 0) v.nextFocusUpId = v.id
            if (r == rows.lastIndex) v.nextFocusDownId = v.id
        }
        drawLine()
        (focusView ?: letters.firstOrNull { it.second == 'g' }?.first ?: rows.last().last()).let { v -> v.post { v.requestFocus() } }
    }
}
