package com.osama.xtreamtv

import android.widget.TextView

/**
 * More room between the lines of Arabic text (approved 3 Dec: line height about 1.25 to 1.6), for stories and
 * names that take more than one line. Text in other letters keeps the line height it has.
 */
object ArabicLines {
    const val ROOM = 1.28f

    /** Text mostly in Arabic letters (an Arabic story with a Latin name in it is Arabic). */
    fun mostly(text: CharSequence?): Boolean {
        if (text == null) return false
        var arabic = 0; var other = 0
        for (c in text) when {
            c in '\u0600'..'\u06FF' || c in '\u0750'..'\u077F' || c in '\uFB50'..'\uFDFF' || c in '\uFE70'..'\uFEFF' -> if (c.isLetter()) arabic++
            c.isLetter() -> other++
        }
        return arabic > other
    }

    /** The line spacing for [text] in a view whose own is [own]. */
    fun spacing(text: CharSequence?, own: Float): Float = if (mostly(text)) maxOf(own, 1f) * ROOM else own

    /**
     * [view] takes the room its text needs, now and whenever its text changes. Checked just before each drawing,
     * not with a text listener: a listener makes Android keep the text in a form whose lines never end in "…"
     * (r2, 9 Dec: Home's story stopped mid-sentence, cut by its box, with no "…").
     */
    fun follow(view: TextView?) {
        if (view == null || view.getTag(R.id.arabic_lines) != null) return
        val own = view.lineSpacingMultiplier
        view.setTag(R.id.arabic_lines, own)
        var fitted: CharSequence? = null
        fun fit(): Boolean {
            val text = view.text
            if (text === fitted) return true
            fitted = text
            val want = spacing(text, own)
            if (view.lineSpacingMultiplier == want) return true
            view.setLineSpacing(view.lineSpacingExtra, want)
            return false
        }
        view.viewTreeObserver.addOnPreDrawListener { !view.isShown || fit() }
        fit()
    }
}
