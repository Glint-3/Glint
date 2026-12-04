package com.osama.xtreamtv

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.TextViewCompat

/**
 * The player's small notes (approved pictures player-14, 15, 17, 18, 20; owner, 23 Nov). One look
 * for all: Glint's dark panel, its words, its pills; they rise and fade in as the other cards do.
 */

/**
 * A dark pill in the middle of the picture: a turning ring, a line, a quieter line, and (for the
 * connection) one dot per try. "Connection lost · Reconnecting", "This copy did not play · Trying …".
 */
class NotePill(private val context: Context, private val root: FrameLayout) {
    private var view: View? = null
    private fun dp(v: Int) = (v * context.resources.displayMetrics.density).toInt()

    val isShown get() = view != null

    /**
     * pe5's early note (approved picture, 23 Nov): a small pill at the top right with a symbol, no turning
     * ring, while the video still plays; it goes by itself after [ms].
     */
    fun showCorner(title: String, symbol: Int, ms: Long = 6_000) {
        hide(animate = false)
        val pill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply { cornerRadius = dp(999).toFloat(); setColor(0xD10A0C12.toInt()); setStroke(dp(1), 0x24FFFFFF) }
            setPadding(dp(14), dp(8), dp(18), dp(8))
            elevation = dp(8).toFloat()
        }
        pill.addView(android.widget.ImageView(context).apply { setImageResource(symbol) }, LinearLayout.LayoutParams(dp(18), dp(18)).apply { rightMargin = dp(10) })
        pill.addView(TextView(context).apply { TextViewCompat.setTextAppearance(this, R.style.GText_Label); setTextColor(0xFFE8EAEE.toInt()); text = title })
        val edge = context.resources.getDimensionPixelSize(R.dimen.g_edge)
        root.addView(pill, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
            rightMargin = edge; topMargin = dp(36)
        })
        view = pill
        pill.alpha = 0f
        pill.animate().alpha(1f).setDuration(GlintMotion.PANEL_IN).withLayer().start()
        pill.postDelayed({ if (view === pill) hide() }, ms)
    }

    /** [tries]: dots, [done] of them lit; null: no dots. */
    fun show(title: String, sub: String?, done: Int = 0, tries: Int? = null, busy: Boolean = true) {
        hide(animate = false)
        val pill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply { cornerRadius = dp(999).toFloat(); setColor(0xE60A0C12.toInt()); setStroke(dp(1), 0x2EFFFFFF) }
            setPadding(dp(18), dp(12), dp(22), dp(12))
            elevation = dp(12).toFloat()
        }
        // b12: Glint's own symbol turning slowly, not Android's round spinner; still on a weak TV.
        if (busy) pill.addView(android.widget.ImageView(context).apply {
            setImageResource(R.drawable.ic_g_refresh)
            setColorFilter(0xFFFFFFFF.toInt())
            if (!Look.isLightDevice(context)) {
                startAnimation(android.view.animation.RotateAnimation(0f, 360f, android.view.animation.Animation.RELATIVE_TO_SELF, 0.5f, android.view.animation.Animation.RELATIVE_TO_SELF, 0.5f).apply {
                    duration = 1600; repeatCount = android.view.animation.Animation.INFINITE; interpolator = android.view.animation.LinearInterpolator()
                })
            }
        }, LinearLayout.LayoutParams(dp(22), dp(22)).apply { rightMargin = dp(14) })
        val words = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        words.addView(TextView(context).apply { TextViewCompat.setTextAppearance(this, R.style.GText_Body); setTextColor(0xFFFFFFFF.toInt()); text = title })
        if (!sub.isNullOrBlank()) words.addView(TextView(context).apply { TextViewCompat.setTextAppearance(this, R.style.GText_Label); setTextColor(0xCCFFFFFF.toInt()); text = sub })
        pill.addView(words)
        if (tries != null) {
            val dots = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            for (i in 0 until tries) dots.addView(View(context).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (i < done) 0xFFFFFFFF.toInt() else 0x59FFFFFF) }
            }, LinearLayout.LayoutParams(dp(7), dp(7)).apply { leftMargin = dp(6) })
            pill.addView(dots, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(16) })
        }
        root.addView(pill, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        view = pill
        pill.alpha = 0f
        pill.animate().alpha(1f).setDuration(GlintMotion.PANEL_IN).withLayer().start()
    }

    fun hide(animate: Boolean = true) {
        val v = view ?: return
        view = null
        if (!animate) { root.removeView(v); return }
        v.animate().cancel()
        v.animate().alpha(0f).setDuration(GlintMotion.PANEL_OUT).withLayer().withEndAction { root.removeView(v) }.start()
    }
}

/**
 * A card in the middle or at the foot of the picture: an optional symbol or logo, a title, a line, and
 * two or three buttons. One button can carry the ring: when it closes, that button acts by itself.
 * Every key is its own while it is up: Left and Right between the buttons, OK presses, Back is [onBack].
 */
class NoteCard(private val context: Context, private val root: FrameLayout) {
    class Button(val label: String, val main: Boolean, val ringMs: Long = 0, val act: () -> Unit)

    private var view: View? = null
    private var ring: ValueAnimator? = null
    private var onBack: () -> Unit = {}
    private var first: View? = null
    private fun dp(v: Int) = (v * context.resources.displayMetrics.density).toInt()

    val isShown get() = view != null
    var what: String? = null
        private set

    /** [atFoot]: a bar along the foot (slow connection), else a card in the middle. [logo]: drawn above the title when given. */
    fun show(what: String, symbol: Int, title: String, line: CharSequence?, buttons: List<Button>, atFoot: Boolean = false, logo: String? = null, note: String? = null, onBack: () -> Unit) {
        hide(animate = false)
        this.what = what
        this.onBack = onBack
        val card = LinearLayout(context).apply {
            orientation = if (atFoot) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { cornerRadius = dp(20).toFloat(); setColor(0xF2111419.toInt()); setStroke(dp(1), 0x1FFFFFFF) }
            setPadding(dp(if (atFoot) 20 else 36), dp(if (atFoot) 14 else 28), dp(if (atFoot) 16 else 36), dp(if (atFoot) 14 else 24))
            elevation = dp(16).toFloat()
        }
        if (logo != null) card.addView(android.widget.ImageView(context).apply {
            adjustViewBounds = true; maxHeight = dp(48); maxWidth = dp(220); scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            coil.Coil.imageLoader(context).enqueue(coil.request.ImageRequest.Builder(context).data(logo).target(this).build())
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) })
        else if (symbol != 0) card.addView(android.widget.ImageView(context).apply {
            setImageResource(symbol); imageTintList = android.content.res.ColorStateList.valueOf(0xE6FFFFFF.toInt())
        }, LinearLayout.LayoutParams(dp(26), dp(26)).apply { if (atFoot) rightMargin = dp(14) else bottomMargin = dp(12) })
        val words = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = if (atFoot) Gravity.START else Gravity.CENTER_HORIZONTAL }
        // In the middle: a set width the words fill and wrap in (they were measured on one line and cut, 23 Nov).
        val fill = if (atFoot) ViewGroup.LayoutParams.WRAP_CONTENT else ViewGroup.LayoutParams.MATCH_PARENT
        words.addView(TextView(context).apply {
            TextViewCompat.setTextAppearance(this, if (atFoot) R.style.GText_Body else R.style.GText_Title)
            setTextColor(0xFFFFFFFF.toInt()); text = title; gravity = if (atFoot) Gravity.START else Gravity.CENTER
        }, LinearLayout.LayoutParams(fill, ViewGroup.LayoutParams.WRAP_CONTENT))
        if (!line.isNullOrBlank()) words.addView(TextView(context).apply {
            TextViewCompat.setTextAppearance(this, if (atFoot) R.style.GText_Label else R.style.GText_Body)
            setTextColor(0xCCFFFFFF.toInt()); text = line; gravity = if (atFoot) Gravity.START else Gravity.CENTER
            setPadding(0, dp(if (atFoot) 2 else 8), 0, 0)
        }, LinearLayout.LayoutParams(fill, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.addView(words, LinearLayout.LayoutParams(fill, ViewGroup.LayoutParams.WRAP_CONTENT))
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        var ringView: PlayCard.Ring? = null
        var ringButton: Button? = null
        buttons.forEachIndexed { i, b ->
            val v: View = if (b.main) LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                isFocusable = true; isClickable = true
                setTag(R.id.focus_fx, true)
                setBackgroundResource(R.drawable.bg_g_pill_main)
                minimumHeight = context.resources.getDimensionPixelSize(R.dimen.g_pill_height)
                setPadding(dp(if (b.ringMs > 0) 12 else 20), 0, dp(20), 0)
                if (b.ringMs > 0) { val r = PlayCard.Ring(context); ringView = r; ringButton = b; addView(r, LinearLayout.LayoutParams(dp(24), dp(24)).apply { rightMargin = dp(8) }) }
                addView(TextView(context).apply { TextViewCompat.setTextAppearance(this, R.style.GText_Body); setTextColor(0xFFFFFFFF.toInt()); text = b.label })
                contentDescription = b.label
            } else Glint.pill(context, b.label, on = Glint.On.VIDEO).apply {
                if (b.ringMs > 0) {
                    val r = PlayCard.Ring(context); ringView = r; ringButton = b
                    // A ring on a quiet button: drawn beside its words.
                    compoundDrawablePadding = dp(8)
                }
            }
            v.setOnClickListener { act(b.act) }
            row.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { if (i > 0) leftMargin = dp(10) })
            if (i == 0) first = v
        }
        // A quiet button that carries the ring shows it as a line under the buttons (the ring itself stays on main buttons).
        card.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            if (atFoot) leftMargin = dp(24) else topMargin = dp(20)
        })
        if (!note.isNullOrBlank()) card.addView(TextView(context).apply {
            TextViewCompat.setTextAppearance(this, R.style.GText_Label); text = note; gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        root.addView(card, FrameLayout.LayoutParams(if (atFoot) ViewGroup.LayoutParams.WRAP_CONTENT else dp(560), ViewGroup.LayoutParams.WRAP_CONTENT,
            if (atFoot) Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL else Gravity.CENTER).apply { if (atFoot) bottomMargin = dp(40) })
        view = card
        card.alpha = 0f
        card.translationY = dp(20).toFloat()
        card.animate().alpha(1f).translationY(0f).setDuration(GlintMotion.PANEL_IN).withLayer().start()
        first?.post { first?.requestFocus() }
        val rv = ringView
        val rb = ringButton
        if (rv != null && rb != null && rv.parent != null) ring = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = rb.ringMs
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { rv.share = it.animatedValue as Float; rv.invalidate() }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: android.animation.Animator) { cancelled = true }
                override fun onAnimationEnd(animation: android.animation.Animator) { if (!cancelled && view === card) act(rb.act) }
            })
            start()
        } else if (rb != null) {
            // The ring's button is a quiet one: it acts when the time is up all the same.
            card.postDelayed({ if (view === card) act(rb.act) }, rb.ringMs)
        }
    }

    private fun act(what: () -> Unit) { hide(); what() }

    fun hide(animate: Boolean = true) {
        val v = view ?: return
        view = null
        what = null
        ring?.cancel(); ring = null
        if (!animate) { root.removeView(v); return }
        v.animate().cancel()
        v.animate().alpha(0f).translationY(20 * context.resources.displayMetrics.density).setDuration(GlintMotion.PANEL_OUT).withLayer().withEndAction { root.removeView(v) }.start()
    }

    fun key(event: KeyEvent, pass: (KeyEvent) -> Boolean): Boolean {
        val card = view ?: return false
        if (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_ESCAPE) {
            if (event.action == KeyEvent.ACTION_UP) act(onBack)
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
        val f = card.findFocus() ?: run { first?.requestFocus(); return true }
        runCatching { android.view.FocusFinder.getInstance().findNextFocus(card as ViewGroup, f, dir) }.getOrNull()?.requestFocus()
        return true
    }
}
