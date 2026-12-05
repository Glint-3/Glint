package com.osama.xtreamtv

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.widget.TextViewCompat

/**
 * Glint's shared pieces (DESIGN.md): frosted pills, chips, score chips and loading shapes.
 * Every screen builds from these, so a pill or a chip looks and behaves the same everywhere.
 */
object Glint {

    /** The version people see on any screen: "3.0.1", never a build or test number (owner, 5 Dec). Reports keep the build. */
    val version: String get() = BuildConfig.VERSION_NAME.substringBefore(" test").trim()

    /** Where a pill sits: on a normal screen, or over video (dark glass, readable on any scene). */
    enum class On { SCREEN, VIDEO }

    private fun Context.px(dp: Int) = (dp * resources.displayMetrics.density).toInt()

    private fun font(context: Context, id: Int) = ResourcesCompat.getFont(context, id)

    /**
     * A frosted pill button: fine-line symbol (optional) and a word. [main] is the screen's one
     * Royal button. Highlighted, it turns white with dark text (the main one keeps its colour
     * and gains a white ring).
     */
    fun pill(context: Context, text: CharSequence, symbol: Int = 0, main: Boolean = false, on: On = On.SCREEN): TextView =
        TextView(context).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.g_text_body))
            typeface = font(context, R.font.glint_sans_regular)
            includeFontPadding = false
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = null // Short labels always show in full (the size rule).
            minHeight = resources.getDimensionPixelSize(R.dimen.g_pill_height)
            setPadding(context.px(if (symbol != 0) 16 else 20), context.px(8), context.px(20), context.px(8))
            isFocusable = true
            isFocusableInTouchMode = false
            isClickable = true
            // A pill turns white; it does not rise or grow (cards do).
            setTag(R.id.focus_fx, true)
            setBackgroundResource(
                when {
                    main -> R.drawable.bg_g_pill_main
                    on == On.VIDEO -> R.drawable.bg_g_pill_video
                    else -> R.drawable.bg_g_pill
                },
            )
            val colors = when {
                // Dark words on a light accent (owner, 27 Nov: white on gold or teal did not read).
                main -> ColorStateList.valueOf(context.themeColor(R.attr.appOnAccent))
                on == On.VIDEO -> ContextCompat.getColorStateList(context, R.color.g_pill_text_video)
                else -> ContextCompat.getColorStateList(context, R.color.g_pill_text)
            }
            setTextColor(colors)
            if (symbol != 0) setSymbol(this, symbol, colors)
        }

    /** A round pill with only a symbol (player transport, top bar). [label] is read by TalkBack. */
    fun symbolPill(context: Context, symbol: Int, label: CharSequence, main: Boolean = false, on: On = On.SCREEN): TextView =
        pill(context, "", symbol, main, on).apply {
            contentDescription = label
            compoundDrawablePadding = 0
            val size = resources.getDimensionPixelSize(R.dimen.g_pill_height)
            minWidth = size
            val side = (size - resources.getDimensionPixelSize(R.dimen.g_symbol)) / 2
            setPadding(side, 0, side, 0)
        }

    /**
     * One of our symbols inside a line of text, at [sizePx], in [color] at [alpha] (design rule b9: no text glyphs
     * such as ★ ⚠ ▶ on screens). The symbol, then [text] after it.
     */
    fun symbolText(context: Context, symbol: Int, text: CharSequence, sizePx: Int, color: Int, alpha: Int = 255): CharSequence {
        val d = ContextCompat.getDrawable(context, symbol)?.mutate() ?: return text
        d.setBounds(0, 0, sizePx, sizePx)
        d.setTint(color)
        d.alpha = alpha
        return android.text.SpannableStringBuilder(" ").apply {
            setSpan(android.text.style.ImageSpan(d, android.text.style.ImageSpan.ALIGN_BASELINE), 0, 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            append(text)
        }
    }

    /** The moon beside a clock over the video while Night comfort is on. */
    fun moon(clock: TextView, on: Boolean) {
        if ((clock.getTag(R.id.night_moon) == true) == on) return
        clock.setTag(R.id.night_moon, on)
        val d = clock.resources.displayMetrics.density
        val moon = if (!on) null else ContextCompat.getDrawable(clock.context, R.drawable.ic_g_moon)?.mutate()?.apply { setBounds(0, 0, (18 * d).toInt(), (18 * d).toInt()); setTint(clock.currentTextColor) }
        clock.compoundDrawablePadding = (9 * d).toInt()
        clock.setCompoundDrawables(moon, null, null, null)
    }

    /** The symbol before a pill's or chip's word, in the word's colour. */
    fun setSymbol(view: TextView, symbol: Int, colors: ColorStateList?) {
        val size = view.resources.getDimensionPixelSize(R.dimen.g_symbol)
        val d = ContextCompat.getDrawable(view.context, symbol)?.mutate() ?: return
        d.setBounds(0, 0, size, size)
        view.setCompoundDrawablesRelative(d, null, null, null)
        view.compoundDrawablePadding = view.context.px(8)
        TextViewCompat.setCompoundDrawableTintList(view, colors)
    }

    /**
     * A chip: a fact about a title (year, length, genre), never a button. Thin outline, soft grey
     * text. [color] is only for scores and awards; [bright] marks the best value (4K).
     */
    fun chip(context: Context, text: CharSequence, symbol: Int = 0, color: Int? = null, bright: Boolean = false): TextView =
        TextView(context).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.g_text_label))
            typeface = font(context, R.font.glint_sans_regular)
            includeFontPadding = false
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = null
            setPadding(context.px(10), context.px(4), context.px(10), context.px(4))
            isFocusable = false
            val ink = color ?: if (bright) context.themeColor(R.attr.appText) else context.themeColor(R.attr.appTileCount)
            setTextColor(ink)
            background = GradientDrawable().apply {
                cornerRadius = context.px(999).toFloat()
                setColor(if (color != null) (ink and 0x00FFFFFF) or 0x14000000 else 0)
                setStroke(context.px(1), if (color != null || bright) (ink and 0x00FFFFFF) or 0x73000000 else 0x33FFFFFF)
            }
            if (symbol != 0) {
                setSymbol(this, symbol, ColorStateList.valueOf(ink))
                compoundDrawablePadding = context.px(5)
            }
        }

    /** "IMDb 7.9" in IMDb yellow: the word, never their logo. */
    fun imdbChip(context: Context, score: String): TextView =
        chip(context, "IMDb $score", color = ContextCompat.getColor(context, R.color.g_imdb))

    /** Shown while the IMDb score is still on its way: grey and labelled, so it is never mistaken for IMDb. */
    fun tmdbChip(context: Context, score: String): TextView = chip(context, "TMDB $score")

    /**
     * Rotten Tomatoes percent with our own symbols: a red tomato when fresh (60 and above; with a
     * tick when certified fresh), a soft green splat when rotten.
     */
    fun tomatoChip(context: Context, percent: Int, certified: Boolean = false): TextView {
        val fresh = percent >= 60
        return chip(
            context, "$percent%",
            symbol = if (!fresh) R.drawable.ic_g_splat else if (certified) R.drawable.ic_g_tomato_check else R.drawable.ic_g_tomato,
            color = ContextCompat.getColor(context, if (fresh) R.color.g_fresh else R.color.g_rotten),
        )
    }

    /** The award banner on a title's page: a champagne pill with a fine trophy. */
    fun awardChip(context: Context, text: CharSequence): TextView =
        chip(context, text, symbol = R.drawable.ic_g_trophy, color = ContextCompat.getColor(context, R.color.g_champagne)).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.g_text_body))
            setPadding(context.px(14), context.px(6), context.px(16), context.px(6))
        }

    /**
     * A loading shape: holds the place of what is coming, at the same size, so nothing jumps when
     * it arrives. A slow light passes over it; on weak TVs (Performance) the shape stays still.
     * Call [clearSkeleton] when the real content is set.
     */
    fun skeleton(view: View) {
        if (Look.isLightDevice(view.context)) view.setBackgroundResource(R.drawable.bg_g_skeleton)
        else view.background = ShimmerDrawable(view.resources.getDimension(R.dimen.g_corner_card))
        view.setTag(R.id.g_skeleton, true)
    }

    fun clearSkeleton(view: View) {
        if (view.getTag(R.id.g_skeleton) == true) {
            view.background = null
            view.setTag(R.id.g_skeleton, null)
        }
    }
}
