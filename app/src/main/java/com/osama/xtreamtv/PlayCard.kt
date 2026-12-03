package com.osama.xtreamtv

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.widget.TextViewCompat
import coil.load

/**
 * The player's card at the bottom right (approved pictures player-12 and player-22; owner, 23 Nov):
 * a picture, a quiet line saying what it is, a name, a line of facts, and two buttons. One shape
 * for "Next episode" and for "Continue watching".
 *
 * Its main button carries a thin white ring closing round its play symbol: when the ring is full
 * the main button acts by itself. The same ring on both cards (the owner: "why the ring of next
 * episode not like the resume watching").
 *
 * While it is up every key is its own: Left and Right move between the two buttons, OK presses the
 * one highlighted, Back is [Content.onBack]. It rises and fades in, and goes out a little quicker.
 */
class PlayCard(private val context: Context, private val root: FrameLayout) {
    class Content(
        val what: String,
        val name: String,
        val line: String?,
        val picture: String?,
        /** How far the picture's progress line is filled (0..1), or null for none. */
        val watched: Float?,
        val main: String,
        val second: String,
        val secondSymbol: Int,
        /** How long the ring takes to close; the main button then acts by itself. */
        val ringMs: Long,
        val onMain: () -> Unit,
        val onSecond: () -> Unit,
        val onBack: () -> Unit,
    )

    private var holder: View? = null
    private var mainButton: View? = null
    private var image: ImageView? = null
    private var nameView: TextView? = null
    private var lineView: TextView? = null
    private var ring: ValueAnimator? = null
    private var content: Content? = null

    val isOpen get() = holder != null

    /** A word for which card is up ("Next episode"), or null. */
    val what get() = content?.what

    private fun dp(v: Int) = (v * context.resources.displayMetrics.density).toInt()

    fun show(c: Content) {
        hide(animate = false)
        content = c
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { cornerRadius = dp(20).toFloat(); setColor(0xF2111419.toInt()); setStroke(dp(1), 0x1FFFFFFF) }
            setPadding(dp(12), dp(12), dp(16), dp(12))
            elevation = dp(16).toFloat()
        }
        val top = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val frame = FrameLayout(context).apply {
            background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(0xFF1B1F27.toInt()) }
            clipToOutline = true
        }
        val picture = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        image = picture
        frame.addView(picture, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        if (c.watched != null) frame.addView(Progress(context, c.watched), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(14), Gravity.BOTTOM))
        if (c.picture != null) picture.load(c.picture) { crossfade(true) }
        top.addView(frame, LinearLayout.LayoutParams(dp(144), dp(81)))
        // Wide enough for "Continue watching" and a name on one line each (the first build wrapped them).
        val words = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, dp(8), 0); minimumWidth = dp(210) }
        words.addView(TextView(context).apply { TextViewCompat.setTextAppearance(this, R.style.GText_Label); text = c.what; maxLines = 1 })
        words.addView(TextView(context).apply {
            nameView = this
            TextViewCompat.setTextAppearance(this, R.style.GText_Body)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTextColor(0xFFFFFFFF.toInt())
            text = c.name
            // As wide as its words; a really long name goes onto a second line, never cut after a few letters (the size rule).
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            maxWidth = dp(300)
            setPadding(0, dp(3), 0, dp(3))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        words.addView(TextView(context).apply {
            lineView = this
            TextViewCompat.setTextAppearance(this, R.style.GText_Label); setTextColor(0xD9FFFFFF.toInt()); text = c.line.orEmpty(); maxLines = 1
            visibility = if (c.line.isNullOrBlank()) View.GONE else View.VISIBLE
        })
        top.addView(words, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // As wide as its own words: the card grows with a long name (it was held to the buttons' width and cut the name: "4 · The Ha…").
        card.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val buttons = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val ringView = Ring(context)
        val main = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = true
            isClickable = true
            setTag(R.id.focus_fx, true)
            setBackgroundResource(R.drawable.bg_g_pill_main)
            minimumHeight = context.resources.getDimensionPixelSize(R.dimen.g_pill_height)
            setPadding(dp(12), 0, dp(20), 0)
            contentDescription = c.main
            addView(ringView, LinearLayout.LayoutParams(dp(24), dp(24)).apply { rightMargin = dp(8) })
            addView(TextView(context).apply { TextViewCompat.setTextAppearance(this, R.style.GText_Body); setTextColor(0xFFFFFFFF.toInt()); text = c.main })
            setOnClickListener { act(c.onMain) }
        }
        mainButton = main
        val second = Glint.pill(context, c.second, c.secondSymbol, on = Glint.On.VIDEO).apply { setOnClickListener { act(c.onSecond) } }
        buttons.addView(main, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(8) })
        buttons.addView(second)
        // The row's ends hold the highlight.
        main.id = View.generateViewId(); second.id = View.generateViewId()
        main.nextFocusLeftId = main.id; second.nextFocusRightId = second.id
        card.addView(buttons, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })

        root.addView(card, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
            rightMargin = context.resources.getDimensionPixelSize(R.dimen.g_edge); bottomMargin = dp(44)
        })
        holder = card
        card.alpha = 0f
        card.translationY = dp(20).toFloat()
        card.animate().alpha(1f).translationY(0f).setDuration(GlintMotion.PANEL_IN).withLayer().start()
        main.post { main.requestFocus() }
        ring = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = c.ringMs.coerceAtLeast(1_000)
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { ringView.share = it.animatedValue as Float; ringView.invalidate() }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: android.animation.Animator) { cancelled = true }
                override fun onAnimationEnd(animation: android.animation.Animator) { if (!cancelled && content === c) act(c.onMain) }
            })
            start()
        }
    }

    /** The name and the line of facts, when the library's answer came after the card opened. */
    fun words(name: String?, line: String?) {
        if (!name.isNullOrBlank()) nameView?.text = name
        if (!line.isNullOrBlank()) lineView?.apply { text = line; visibility = View.VISIBLE }
        // A longer name needs a wider card: a text view that fills its column does not ask for that by
        // itself ("4 · The Happiness of …" on the emulator, 23 Nov).
        nameView?.requestLayout()
        holder?.requestLayout()
    }

    /** The picture, when it was not known as the card opened. */
    fun picture(url: String?) { if (url != null) image?.load(url) { crossfade(true) } }

    private fun act(what: () -> Unit) {
        hide()
        what()
    }

    fun hide(animate: Boolean = true) {
        val card = holder ?: return
        holder = null
        mainButton = null
        image = null
        nameView = null
        lineView = null
        content = null
        ring?.cancel()
        ring = null
        if (!animate) { root.removeView(card); return }
        card.animate().cancel()
        card.animate().alpha(0f).translationY(dp(20).toFloat()).setDuration(GlintMotion.PANEL_OUT).withLayer().withEndAction { root.removeView(card) }.start()
    }

    /** Every key while the card is up. [pass]: what OK and the rest do (the screen's own handling: it presses the button highlighted). */
    fun key(event: KeyEvent, pass: (KeyEvent) -> Boolean): Boolean {
        val card = holder ?: return false
        val c = content ?: return false
        if (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_ESCAPE) {
            if (event.action == KeyEvent.ACTION_UP) act(c.onBack)
            return true
        }
        val dir = when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> View.FOCUS_LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> View.FOCUS_RIGHT
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> -1
            else -> 0
        }
        if (dir == 0) return pass(event)
        if (dir == -1 || event.action != KeyEvent.ACTION_DOWN) return true
        val f = card.findFocus()
        if (f == null) { mainButton?.requestFocus(); return true }
        runCatching { android.view.FocusFinder.getInstance().findNextFocus(card as ViewGroup, f, dir) }.getOrNull()?.requestFocus()
        return true
    }

    /** The ring closing round a play symbol: white, thin. */
    class Ring(context: Context) : View(context) {
        var share = 0f
        private val d = context.resources.displayMetrics.density
        private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.6f * d; color = 0x59FFFFFF }
        private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.6f * d; color = 0xFFFFFFFF.toInt(); strokeCap = Paint.Cap.ROUND }
        private val play = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
        private val box = RectF()
        private val tri = Path()
        override fun onDraw(c: Canvas) {
            val inset = 1.5f * d
            box.set(inset, inset, width - inset, height - inset)
            c.drawOval(box, track)
            c.drawArc(box, -90f, 360f * share, false, arc)
            val cx = width / 2f; val cy = height / 2f; val r = width * 0.17f
            tri.reset(); tri.moveTo(cx - r * 0.7f, cy - r); tri.lineTo(cx + r, cy); tri.lineTo(cx - r * 0.7f, cy + r); tri.close()
            c.drawPath(tri, play)
        }
    }

    /** The thin line at the foot of the picture: how far it was watched. */
    private class Progress(context: Context, private val share: Float) : View(context) {
        private val d = context.resources.displayMetrics.density
        private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x59FFFFFF }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.themeColor(R.attr.appAccent) }
        override fun onDraw(c: Canvas) {
            val left = 10 * d; val right = width - 10 * d; val y = height - 7 * d; val r = 1.5f * d
            c.drawRoundRect(left, y - r, right, y + r, r, r, track)
            c.drawRoundRect(left, y - r, left + (right - left) * share.coerceIn(0.03f, 1f), y + r, r, r, fill)
        }
    }
}
