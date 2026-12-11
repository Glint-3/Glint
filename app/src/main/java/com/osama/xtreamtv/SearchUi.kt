package com.osama.xtreamtv

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.widget.TextViewCompat
import coil.load

/**
 * The pieces the Search page is built from (approved 27 Nov, .uitest/mockups/search): row titles, the top result
 * card, programme cards, people, browse tiles and the quiet "nothing found" page. SearchActivity decides what
 * goes where; these only draw.
 */
object SearchUi {

    const val TEXT = 0xFFF2F4F8.toInt()
    const val DIM = 0xFF9AA3B5.toInt()
    const val LIVE = 0xFFFF6B6F.toInt()

    fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    fun text(c: Context, t: CharSequence, style: Int, color: Int = TEXT, sp: Float? = null) = TextView(c).apply {
        TextViewCompat.setTextAppearance(this, style)
        text = t
        setTextColor(color)
        if (sp != null) setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
    }

    /** "Movies  4": a row title with its count, as on Home. */
    fun rowTitle(c: Context, name: String, count: Int? = null, note: String? = null): TextView {
        val s = SpannableStringBuilder(name)
        val extra = listOfNotNull(count?.let { java.text.NumberFormat.getIntegerInstance().format(it) }, note).joinToString("  ·  ")
        if (extra.isNotEmpty()) {
            s.append("   ")
            val at = s.length
            s.append(extra)
            s.setSpan(ForegroundColorSpan(DIM), at, s.length, 0)
            s.setSpan(android.text.style.RelativeSizeSpan(0.8f), at, s.length, 0)
        }
        return text(c, s, R.style.GText_Title, TEXT, 20f).apply { setPadding(0, c.dp(22), 0, c.dp(4)) }
    }

    /** The typed letters in white inside a name (approved C): the first word start that matches. */
    fun marked(name: String, typed: String, base: Int): CharSequence {
        val q = typed.trim()
        if (q.isEmpty()) return name
        val lower = name.lowercase()
        val ql = q.lowercase()
        var at = if (lower.startsWith(ql)) 0 else lower.indexOf(" $ql").let { if (it >= 0) it + 1 else -1 }
        if (at < 0) at = lower.indexOf(ql)
        if (at < 0) return name
        return SpannableStringBuilder(name).apply {
            setSpan(ForegroundColorSpan(base), 0, length, 0)
            setSpan(ForegroundColorSpan(0xFFFFFFFF.toInt()), at, at + q.length, 0)
            setSpan(StyleSpan(android.graphics.Typeface.BOLD), at, at + q.length, 0)
        }
    }

    /** A row that scrolls sideways (programmes, people, tiles). */
    fun sideRow(c: Context): Pair<HorizontalScrollView, LinearLayout> {
        val inner = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, c.dp(8), c.dp(8), c.dp(8)) }
        val scroll = HorizontalScrollView(c).apply {
            isHorizontalScrollBarEnabled = false
            isFocusable = false
            addView(inner)
        }
        return scroll to inner
    }

    private fun card(c: Context, radius: Int = 14): GradientDrawable = GradientDrawable().apply {
        cornerRadius = c.dp(radius).toFloat(); setColor(0x0FFFFFFF)
    }

    /** A focusable card: frosted, white with dark words when highlighted (Glint's one highlight). */
    fun focusCard(c: Context, onClick: () -> Unit, onLong: (() -> Unit)? = null) = LinearLayout(c).apply {
        isFocusable = true
        isClickable = true
        setTag(R.id.focus_fx, true)
        background = android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { cornerRadius = c.dp(14).toFloat(); setColor(0xF2FFFFFF.toInt()) })
            addState(intArrayOf(), card(c))
        }
        setOnClickListener { onClick() }
        if (onLong != null) setOnLongClickListener { onLong(); true }
    }

    private fun focusText(c: Context, t: CharSequence, style: Int, sp: Float, dim: Boolean = false) = text(c, t, style, TEXT, sp).apply {
        setTextColor(ContextCompat.getColorStateList(c, if (dim) R.color.g_pill_text else R.color.g_pill_text))
        if (dim) alpha = 0.75f
        isDuplicateParentStateEnabled = true
    }

    /**
     * A programme on TV: the type's colour edge, "LIVE · channel" or "21:00 · channel", the name, and what OK does
     * (approved 15). [progress]: how far a programme on now has gone (null: not on now).
     */
    fun programme(c: Context, whenLine: CharSequence, title: CharSequence, okLine: String, edge: Int?, progress: Float?, onClick: () -> Unit): View {
        val box = focusCard(c, onClick).apply { orientation = LinearLayout.HORIZONTAL; setPadding(c.dp(12), c.dp(12), c.dp(16), c.dp(12)) }
        box.addView(View(c).apply { background = GradientDrawable().apply { cornerRadius = c.dp(2).toFloat(); setColor(edge ?: 0x40FFFFFF) } },
            LinearLayout.LayoutParams(c.dp(3), ViewGroup.LayoutParams.MATCH_PARENT).apply { rightMargin = c.dp(12) })
        val words = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; isDuplicateParentStateEnabled = true }
        words.addView(focusText(c, whenLine, R.style.GText_Label, 13f, dim = true).apply { isSingleLine = true })
        words.addView(focusText(c, title, R.style.GText_Body, 15f).apply { isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(0, c.dp(2), 0, c.dp(2)) })
        words.addView(focusText(c, okLine, R.style.GText_Label, 13f, dim = true).apply { isSingleLine = true })
        if (progress != null) words.addView(FrameLayout(c).apply {
            setBackgroundColor(0x33FFFFFF)
            isDuplicateParentStateEnabled = true
            addView(View(c).apply { setBackgroundColor(TEXT) }, FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT))
            post { (getChildAt(0).layoutParams as FrameLayout.LayoutParams).width = (width * progress.coerceIn(0f, 1f)).toInt(); getChildAt(0).requestLayout() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, c.dp(2)).apply { topMargin = c.dp(6) })
        box.addView(words, LinearLayout.LayoutParams(c.dp(230), ViewGroup.LayoutParams.WRAP_CONTENT))
        return box
    }

    /** A person: the face circle (from the top of the portrait), the name, role and count. */
    fun person(c: Context, name: String, role: String, photo: String?, width: Int = c.dp(136), onClick: () -> Unit): View {
        val box = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            isFocusable = true
            isClickable = true
            setTag(R.id.focus_fx, true)
            setPadding(c.dp(8), c.dp(6), c.dp(8), c.dp(6))
            setOnClickListener { onClick() }
        }
        val size = c.dp(84)
        val face = FrameLayout(c).apply {
            background = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0); setStroke(c.dp(3), 0xFFFFFFFF.toInt()) })
                // A thin soft outline at rest: a dark photo kept its round shape on the dark page (10 Dec).
                addState(intArrayOf(), GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0); setStroke(c.dp(1), 0x33FFFFFF) })
            }
            isDuplicateParentStateEnabled = true
            setPadding(c.dp(4), c.dp(4), c.dp(4), c.dp(4))
        }
        val inner = FrameLayout(c)
        inner.addView(TextView(c).apply {
            text = name.split(' ').filter { it.isNotBlank() }.take(2).joinToString("") { it.take(1) }.uppercase()
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setTextColor(TEXT)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x26FFFFFF) }
        }, FrameLayout.LayoutParams(size, size))
        Tmdb.photoUrl(photo)?.let { url ->
            val img = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            inner.addView(img, FrameLayout.LayoutParams(size, size))
            img.load(url) { transformations(FaceCircle()); crossfade(false); listener(onError = { _, _ -> img.visibility = View.GONE }) }
        }
        face.addView(inner)
        // Its own size, in the middle: left to the card's width the ring was an oval and the photo sat at its
        // left end, off the middle of the name under it (TV, 10 Dec).
        box.addView(face, LinearLayout.LayoutParams(size + c.dp(8), size + c.dp(8)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        box.addView(text(c, name, R.style.GText_Body, TEXT, 14f).apply { gravity = Gravity.CENTER; maxLines = 2; setPadding(0, c.dp(6), 0, 0); ArabicLines.follow(this) },
            LinearLayout.LayoutParams(width - c.dp(16), ViewGroup.LayoutParams.WRAP_CONTENT))
        box.addView(text(c, role, R.style.GText_Label, DIM, 13f).apply { gravity = Gravity.CENTER; isSingleLine = true },
            LinearLayout.LayoutParams(width - c.dp(16), ViewGroup.LayoutParams.WRAP_CONTENT))
        return box
    }

    /** A browse tile: its name, a quiet count, and up to three posters fanned in its corner (approved 6). */
    fun tile(c: Context, name: String, note: String?, tone: Int, posters: List<String>, big: String? = null, width: Int = c.dp(200), onClick: () -> Unit): View {
        // Taller tiles and bigger posters (owner, 27 Nov: the same fan, a little bigger), the posters below the counts.
        val w = width; val h = c.dp(150)
        val box = FrameLayout(c).apply {
            isFocusable = true
            isClickable = true
            // Its own white ring only: none of the app's general glow under it (owner, 27 Nov: a blue glow).
            setTag(R.id.focus_fx, true)
            foreground = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { cornerRadius = c.dp(16).toFloat(); setColor(0); setStroke(c.dp(3), 0xFFFFFFFF.toInt()) })
                addState(intArrayOf(), GradientDrawable().apply { cornerRadius = c.dp(16).toFloat(); setColor(0) })
            }
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(tone, 0xFF0B0D12.toInt())).apply { cornerRadius = c.dp(16).toFloat() }
            clipToOutline = true
            setOnClickListener { onClick() }
        }
        val words = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(c.dp(16), c.dp(12), c.dp(8), 0) }
        words.addView(text(c, name, R.style.GText_Title, TEXT, 18f))
        if (note != null) words.addView(text(c, note, R.style.GText_Label, 0x99FFFFFF.toInt(), 13f))
        box.addView(words)
        if (big != null) box.addView(TextView(c).apply {
            text = big
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 72f)
            typeface = androidx.core.content.res.ResourcesCompat.getFont(c, R.font.glint_sans_extralight)
            setTextColor(0x00FFFFFF)
            paint.style = android.graphics.Paint.Style.STROKE
            paint.strokeWidth = c.dp(1).toFloat() * 1.5f
            setTextColor(0xD9FFFFFF.toInt())
            includeFontPadding = false
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.BOTTOM).apply { rightMargin = c.dp(14); bottomMargin = -c.dp(10) })
        val pw = c.dp(60); val ph = c.dp(90)
        posters.take(3).forEachIndexed { i, url ->
            val img = ImageView(c).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                rotation = when (i) { 0 -> -12f; 2 -> 12f; else -> 0f }
                elevation = if (i == 1) c.dp(6).toFloat() else c.dp(3).toFloat()
                clipToOutline = true
                background = GradientDrawable().apply { cornerRadius = c.dp(5).toFloat(); setColor(0xFF1E2536.toInt()) }
            }
            box.addView(img, FrameLayout.LayoutParams(pw, ph, Gravity.END or Gravity.BOTTOM).apply {
                rightMargin = c.dp(16) + (2 - i) * c.dp(26); bottomMargin = if (i == 1) -c.dp(16) else -c.dp(26)
            })
            img.load(url) { crossfade(false); size(pw, ph) }
        }
        box.layoutParams = ViewGroup.MarginLayoutParams(w, h).apply { rightMargin = c.dp(14); bottomMargin = c.dp(14) }
        return box
    }
}
