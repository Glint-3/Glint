package com.osama.xtreamtv

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import coil.load
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The live player's panel when OK is pressed (approved mock-up lt-live-zap, 26 Nov): one dark-glass
 * panel at the bottom with the logo (or the channel's letters), its number, the name with the red
 * Live sign, what is on with its time and what is left, a white progress line, Next and Later on
 * the right, and under them four dark-glass pills reached with Down: Channels, TV guide, Favourite,
 * Sound and subtitles. The clock and the picture's quality at the top right.
 *
 * It only draws; the player says what to show ([show], [guide]) and what the pills do ([Host]).
 */
class LiveOverlay(private val context: Context, private val root: FrameLayout, private val host: Host) {

    companion object {
        private val ARTICLES = setOf("AL", "EL", "THE", "OF", "AND", "DE", "LA", "LE")

        /** A channel's name as Live TV shows it: the channel rule's name, capitals written as a name ("AL FATH" -> "Al Fath"). */
        fun displayName(raw: String): String {
            val n = Channels.read(raw).name.ifBlank { raw }
            val letters = n.filter { it.isLetter() && it.code < 0x0600 }
            if (letters.length < 4 || letters.any { !it.isUpperCase() }) return n
            return n.split(' ').joinToString(" ") { w ->
                val l = w.filter { it.isLetter() }
                if (l.length >= 4 || w.uppercase() in ARTICLES) w.lowercase(Locale.ROOT).replaceFirstChar { it.titlecase(Locale.ROOT) } else w
            }
        }
    }

    interface Host {
        fun channels()
        fun guide()
        fun favourite(): Boolean
        fun sound()
    }

    private val d = context.resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()
    private val time get() = Clock.fmt()

    /** Night comfort is on: the moon beside the clock. */
    fun moon(on: Boolean) = Glint.moon(clock, on)

    private val clock = text(22f, 0xFFF2F4F8.toInt(), R.font.glint_sans_light)
    private val quality = text(13f, 0xFFF2F4F8.toInt(), R.font.glint_sans_regular).apply {
        background = glass(999f); setPadding(dp(10), dp(3), dp(10), dp(3)); visibility = View.GONE
    }
    private val logo = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER; setPadding(dp(8), dp(6), dp(8), dp(6)) }
    private val letter = text(22f, 0xFFF2F4F8.toInt(), R.font.glint_sans_light).apply { gravity = Gravity.CENTER; visibility = View.GONE }
    private val number = text(15f, 0xFFC9CFDA.toInt(), R.font.glint_sans_light).apply { gravity = Gravity.CENTER }
    private val name = text(16f, 0xFFF2F4F8.toInt(), R.font.glint_sans_regular).apply { isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END }
    private val live = text(13f, 0xFFFFFFFF.toInt(), R.font.glint_sans_regular).apply {
        text = "LIVE"; setPadding(dp(8), dp(2), dp(8), dp(2))
        // b9: a drawn dot, not the text bullet "●".
        setCompoundDrawablesRelativeWithIntrinsicBounds(GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFFFFFFFF.toInt()); setSize(dp(6), dp(6)) }, null, null, null)
        compoundDrawablePadding = dp(5)
        background = GradientDrawable().apply { cornerRadius = 999f; setColor(0xFFE5484D.toInt()) }
    }
    private val now = text(24f, 0xFFF2F4F8.toInt(), R.font.glint_sans_extralight).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
    private val when_ = text(13f, 0xFF9AA3B5.toInt(), R.font.glint_sans_regular)
    private val left = text(13f, 0xFF9AA3B5.toInt(), R.font.glint_sans_regular)
    private val bar = FrameLayout(context).apply { setBackgroundColor(0x46FFFFFF) }
    private val fill = View(context).apply { setBackgroundColor(0xFFF2F4F8.toInt()) }
    private val later = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val divider = View(context).apply { setBackgroundColor(0x28FFFFFF) }
    private val pills = FlowRow(context)
    private val favPill: TextView
    private val panel: LinearLayout

    init {
        root.removeAllViews()
        // Top: a soft shade so the clock reads on any picture.
        root.addView(View(context).apply { setBackgroundResource(R.drawable.shade_top) }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(110), Gravity.TOP))
        root.addView(View(context).apply { setBackgroundResource(R.drawable.shade_bottom) }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(260), Gravity.BOTTOM))
        val top = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(quality, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(16) })
        top.addView(clock)
        root.addView(top, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply { topMargin = dp(24); rightMargin = dp(40) })

        panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = glass(24f * d)
            setPadding(dp(20), dp(16), dp(20), dp(14))
        }
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        // Left: the logo (or letters) and the number under it.
        val tileBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        val tile = FrameLayout(context).apply { background = GradientDrawable().apply { cornerRadius = 10 * d; setColor(0xFF1A1D26.toInt()); setStroke(dp(1), 0x1FFFFFFF) } }
        tile.addView(logo, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        tile.addView(letter, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        tileBox.addView(tile, LinearLayout.LayoutParams(dp(110), dp(62)))
        tileBox.addView(number, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        row.addView(tileBox)
        // Middle: name and Live, what is on, its time and what is left, the progress line.
        val mid = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val nameRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        nameRow.addView(name, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(10) })
        nameRow.addView(live)
        mid.addView(nameRow)
        mid.addView(now, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        val timeRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        timeRow.addView(when_, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        timeRow.addView(left)
        mid.addView(timeRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        bar.addView(fill, FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT))
        mid.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)).apply { topMargin = dp(8) })
        row.addView(mid, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(20) })
        // Right: Next and Later.
        row.addView(divider, LinearLayout.LayoutParams(dp(1), ViewGroup.LayoutParams.MATCH_PARENT).apply { leftMargin = dp(20); rightMargin = dp(20) })
        row.addView(later, LinearLayout.LayoutParams(dp(340), ViewGroup.LayoutParams.WRAP_CONTENT))
        panel.addView(row)
        // The pills, reached with Down.
        val gap = dp(10)
        fun pill(label: String, symbol: Int, on: () -> Unit): TextView = Glint.pill(context, label, symbol, on = Glint.On.VIDEO).apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
            minHeight = dp(34); minimumHeight = dp(34)
            setPadding(dp(14), dp(4), dp(16), dp(4))
            isFocusable = true
            setOnClickListener { on() }
            pills.addView(this, ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = gap })
        }
        pill("Channels", R.drawable.ic_g_menu) { host.channels() }
        pill("TV guide", R.drawable.ic_g_guide) { host.guide() }
        favPill = pill("Favourite", R.drawable.ic_g_heart) { setFavourite(host.favourite()) }
        pill("Sound and subtitles", R.drawable.ic_g_subtitles) { host.sound() }
        val foot = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        foot.addView(pills, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        foot.addView(text(13f, 0xFF9AA3B5.toInt(), R.font.glint_sans_regular).apply { text = "Up / Down: next channel" })
        panel.addView(foot, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14); leftMargin = dp(130) })
        root.addView(panel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply { leftMargin = dp(24); rightMargin = dp(24); bottomMargin = dp(20) })
    }

    private fun text(sp: Float, color: Int, font: Int) = TextView(context).apply {
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(color)
        includeFontPadding = false
        typeface = androidx.core.content.res.ResourcesCompat.getFont(context, font)
    }

    private fun glass(radius: Float) = GradientDrawable().apply {
        cornerRadius = radius
        setColor(androidx.core.content.ContextCompat.getColor(context, R.color.g_video_glass))
        setStroke(dp(1), androidx.core.content.ContextCompat.getColor(context, R.color.g_video_glass_edge))
    }

    /** A channel: its number, name, logo or letters, favourite and quality. The guide follows with [guide]. */
    fun show(item: StreamItem, shownName: String, favourite: Boolean, qualityLabel: String?) {
        clock.text = time.format(Date())
        quality.text = qualityLabel.orEmpty()
        quality.visibility = if (qualityLabel.isNullOrEmpty()) View.GONE else View.VISIBLE
        number.text = item.num.orEmpty()
        name.text = shownName
        category = item.categoryId?.let { id -> Session.categoryCache[ContentType.LIVE]?.firstOrNull { it.id == id }?.name }
        channelName = shownName
        val url = item.image?.takeIf { it.isNotBlank() }
        if (url != null) {
            letter.visibility = View.GONE; logo.visibility = View.VISIBLE
            logo.load(url) { crossfade(false); listener(onError = { _, _ -> letters(shownName) }) }
        } else letters(shownName)
        setFavourite(favourite)
        guide(null, emptyList())
    }

    private fun letters(n: String) {
        logo.setImageDrawable(null); logo.visibility = View.GONE; letter.visibility = View.VISIBLE
        letter.text = Channels.letters(n)
    }

    private var category: String? = null
    private var channelName = ""

    /** The type's colour edge, as on the TV guide and the Live TV page (owner, 27 Nov); grey when unsure. */
    private fun edge(p: Guide.Programme) = View(context).apply {
        background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(2).toFloat(); setColor(GuideKind.of(category, channelName, p.title)?.color ?: 0x40FFFFFF) }
    }

    /** What is on now and what comes after (none: the line says so quietly). */
    fun guide(on: Guide.Programme?, after: List<Guide.Programme>) {
        if (on == null) {
            now.text = "No guide for this channel"
            now.setTextColor(0xFF9AA3B5.toInt())
            when_.text = ""; left.text = ""
            bar.visibility = View.INVISIBLE
        } else {
            // The match as the name; the competition and the type on the time line (owner, 27 Nov).
            val (title, rest) = ProgrammeTitle.split(on.title)
            now.text = title
            now.setTextColor(0xFFF2F4F8.toInt())
            val k = GuideKind.of(category, channelName, on.title)
            val words = TextRules.line(listOfNotNull("${time.format(Date(on.start * 1000))} – ${time.format(Date(on.end * 1000))}", rest.takeIf { it.isNotEmpty() } ?: k?.let { GuideKind.word(it) }))
            when_.text = android.text.SpannableStringBuilder("┃  ").apply {
                setSpan(android.text.style.ForegroundColorSpan(k?.color ?: 0x40FFFFFF), 0, 1, 0)
                append(words)
            }
            val m = ((on.end - Guide.now()) / 60).coerceAtLeast(0)
            left.text = if (m >= 60) lengthText(m.toInt(), long = true) + " left" else "$m min left"
            bar.visibility = View.VISIBLE
            val frac = ((Guide.now() - on.start).toFloat() / (on.end - on.start).coerceAtLeast(1)).coerceIn(0f, 1f)
            bar.post { fill.layoutParams.width = (bar.width * frac).toInt(); fill.requestLayout() }
        }
        later.removeAllViews()
        divider.visibility = if (after.isEmpty()) View.GONE else View.VISIBLE
        later.visibility = divider.visibility
        for ((i, p) in after.take(3).withIndex()) {
            val line = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            line.addView(text(13f, 0xFF9AA3B5.toInt(), R.font.glint_sans_regular).apply { text = if (i == 0) "Next" else "Later" }, LinearLayout.LayoutParams(dp(46), ViewGroup.LayoutParams.WRAP_CONTENT))
            line.addView(edge(p), LinearLayout.LayoutParams(dp(3), dp(16)).apply { rightMargin = dp(10) })
            // The times line up in a column as wide as the longest time in the chosen clock ("10:20 PM" is
            // wider than "22:20", b25), with room before the name; never a fixed width that cuts it.
            line.addView(text(13f, 0xFF9AA3B5.toInt(), R.font.glint_sans_regular).apply {
                text = time.format(Date(p.start * 1000))
                minWidth = paint.measureText(if (Clock.pattern() == "HH:mm") "00:00" else "12:00 PM").toInt() + dp(12)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            line.addView(text(14f, if (i == 0) 0xFFF2F4F8.toInt() else 0xFFC9CFDA.toInt(), R.font.glint_sans_regular).apply { text = ProgrammeTitle.name(p.title); isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END })
            later.addView(line, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })
        }
    }

    fun setQuality(label: String?) {
        quality.text = label.orEmpty()
        quality.visibility = if (label.isNullOrEmpty()) View.GONE else View.VISIBLE
    }

    private fun setFavourite(on: Boolean) {
        Glint.setSymbol(favPill, if (on) R.drawable.ic_g_heart_fill else R.drawable.ic_g_heart, favPill.textColors)
    }

    /** The highlight is on one of the pills. */
    fun inPills(focused: View?): Boolean = focused != null && focused.parent === pills

    /** Down from the panel: onto the first pill. */
    fun focusPills() { pills.getChildAt(0)?.requestFocus() }
}
