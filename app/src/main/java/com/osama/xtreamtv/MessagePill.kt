package com.osama.xtreamtv

import android.app.Activity
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast

/**
 * The app's short messages ("Added … to favorites", "Marked as watched", …) as a pill at the bottom
 * centre in the theme's own colours, instead of Android's grey pop-up that ignored the theme (approved
 * 2026-11-07, design A). Favorites get a gold ★ (added) or ☆ (removed). One at a time per screen.
 */
object MessagePill {
    private const val TAG = "message_pill"

    /** A message for the next screen to show (one said while its own screen was closing). */
    @Volatile private var pending: Pair<CharSequence, Int>? = null

    fun showOnNextScreen(text: CharSequence, length: Int) {
        pending = text to length
    }

    /** Called when any screen comes to the front (XtreamApp). */
    fun showPending(activity: Activity) {
        val p = pending ?: return
        pending = null
        activity.window?.decorView?.post { show(activity, p.first, p.second) }
    }

    /** When the last message was shown (diagnostics: a long-press that showed nothing). */
    @Volatile var lastShownAt = 0L
        private set

    fun show(activity: Activity, text: CharSequence, length: Int) {
        lastShownAt = android.os.SystemClock.uptimeMillis()
        val root = activity.window?.decorView as? ViewGroup ?: return
        root.findViewWithTag<View>(TAG)?.let { root.removeView(it) }
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val accent = activity.themeColor(R.attr.appAccent)
        val plain = text.toString()
        val label: CharSequence = when {
            // Our heart (full when added, outline when removed), not ★ / ☆ (design rule b9, 29 Nov).
            plain.startsWith("Added ") && (plain.contains(" to My list", ignoreCase = true) || plain.contains(" to Favourites", ignoreCase = true)) ->
                Glint.symbolText(activity, R.drawable.ic_g_heart_fill, "  $plain", (15f * activity.resources.displayMetrics.scaledDensity).toInt(), 0xFFFFFFFF.toInt())  // b21: solid white when added
            plain.startsWith("Removed ") && (plain.contains(" from My list", ignoreCase = true) || plain.contains(" from Favourites", ignoreCase = true)) ->
                Glint.symbolText(activity, R.drawable.ic_g_heart, "  $plain", (15f * activity.resources.displayMetrics.scaledDensity).toInt(), activity.themeColor(R.attr.appText))
            else -> text
        }
        val pill = TextView(activity).apply {
            tag = TAG
            androidx.core.widget.TextViewCompat.setTextAppearance(this, R.style.GText_Body)
            this.text = label
            textSize = 15f
            maxLines = 2
            gravity = Gravity.CENTER
            setTextColor(activity.themeColor(R.attr.appText))
            setPadding(dp(20), dp(10), dp(20), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(999).toFloat()
                // The theme's dark (or, in Daylight, light) panel, nearly solid, with an accent edge.
                setColor(activity.themeColor(R.attr.appOverlay) or 0xF0000000.toInt())
                setStroke(dp(1).coerceAtLeast(1), (accent and 0x00FFFFFF) or 0xB3000000.toInt())
            }
            elevation = dp(12).toFloat()
            alpha = 0f
            maxWidth = (activity.resources.displayMetrics.widthPixels * 0.7f).toInt()
        }
        root.addView(pill, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(44)
        })
        val stay = if (length == Toast.LENGTH_LONG) 3500L else 2000L
        pill.animate().alpha(1f).setDuration(GlintMotion.PILL_IN).start()
        pill.postDelayed({
            pill.animate().alpha(0f).setDuration(GlintMotion.PILL_OUT).withEndAction { (pill.parent as? ViewGroup)?.removeView(pill) }.start()
        }, stay)
    }

    // ---- A message whose change can be undone (approved 3 Dec; the highlight never moves to it, owner 3 Dec) ----

    /** The undo waiting for OK, and the screen it is on. */
    private class Waiting(val activity: java.lang.ref.WeakReference<Activity>, val box: View, val undo: () -> Unit)
    private var waiting: Waiting? = null
    private var eatUp = false

    /**
     * Keys while an "OK to undo" message shows, from every screen's keys (GlintSound). A new press of OK undoes; any
     * other button closes the message and does its own job. The press that brought the message (still held) is let go.
     */
    fun key(activity: Activity, event: android.view.KeyEvent): Boolean {
        val ok = event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == android.view.KeyEvent.KEYCODE_ENTER || event.keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER
        if (eatUp && ok) {
            if (event.action == android.view.KeyEvent.ACTION_UP) eatUp = false
            else if (event.repeatCount == 0) eatUp = false
            if (event.action == android.view.KeyEvent.ACTION_UP || event.repeatCount > 0) return true
        }
        val w = waiting ?: return false
        if (w.activity.get() !== activity || event.action != android.view.KeyEvent.ACTION_DOWN || event.repeatCount > 0) return false
        when (undoKey(ok, event.keyCode)) {
            UndoKey.UNDO -> { eatUp = true; close(); w.undo(); return true }
            UndoKey.CLOSE -> close()
            UndoKey.IGNORE -> {}
        }
        return false
    }

    internal enum class UndoKey { UNDO, CLOSE, IGNORE }

    /** Plain; unit tested. The volume keys leave the message alone. */
    internal fun undoKey(ok: Boolean, code: Int): UndoKey = when {
        ok -> UndoKey.UNDO
        code == android.view.KeyEvent.KEYCODE_VOLUME_UP || code == android.view.KeyEvent.KEYCODE_VOLUME_DOWN || code == android.view.KeyEvent.KEYCODE_VOLUME_MUTE || code == android.view.KeyEvent.KEYCODE_MUTE -> UndoKey.IGNORE
        else -> UndoKey.CLOSE
    }

    private fun close() {
        val box = waiting?.box ?: return
        waiting = null
        box.animate().cancel()
        box.animate().alpha(0f).setDuration(GlintMotion.PILL_OUT).withEndAction { (box.parent as? ViewGroup)?.removeView(box) }.start()
    }

    /**
     * "Removed … · OK to undo", with a thin line for the time left. For a change whose card has left the screen or that
     * one hold can't put back; a card still there is put back by holding OK again ([say]). [text] never names a title
     * (it goes into the problem report as it is).
     */
    fun showWithUndo(activity: Activity, text: CharSequence, symbol: Int = 0, seconds: Int = 5, onUndo: () -> Unit) =
        box(activity, text, symbol, seconds, onUndo)

    /** The message alone, with its symbol. */
    fun say(activity: Activity, text: CharSequence, symbol: Int = 0) = box(activity, text, symbol, 2, null)

    private fun box(activity: Activity, text: CharSequence, symbol: Int, seconds: Int, onUndo: (() -> Unit)?) {
        Diag.log("message", "$text${if (onUndo != null) " (OK undoes)" else ""} · on ${Diag.screen}")
        lastShownAt = android.os.SystemClock.uptimeMillis()
        val root = activity.window?.decorView as? ViewGroup ?: return
        waiting = null
        root.findViewWithTag<View>(TAG)?.let { root.removeView(it) }
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val accent = activity.themeColor(R.attr.appAccent)
        val ink = activity.themeColor(R.attr.appText)
        fun word(s: CharSequence, alpha: Float = 1f) = TextView(activity).apply {
            androidx.core.widget.TextViewCompat.setTextAppearance(this, R.style.GText_Body)
            this.text = s; textSize = 15f; maxLines = 1; setTextColor(ink); this.alpha = alpha
        }
        val line = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(10))
        }
        if (symbol != 0) line.addView(android.widget.ImageView(activity).apply {
            setImageResource(symbol)
            imageTintList = android.content.res.ColorStateList.valueOf(if (symbol == R.drawable.ic_g_heart_fill) 0xFFFFFFFF.toInt() else ink)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, android.widget.LinearLayout.LayoutParams(dp(18), dp(18)).apply { rightMargin = dp(10) })
        line.addView(word(text))
        // "Undo" in the light accent (mock-up 2b, approved 4 Dec); OK does it while the line runs.
        if (onUndo != null) line.addView(word("Undo").apply { setTextColor(androidx.core.graphics.ColorUtils.blendARGB(accent or 0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0.45f)) }, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(24) })
        val time = if (onUndo == null) null else View(activity).apply { setBackgroundColor(accent); pivotX = 0f }
        val pill = FrameLayout(activity).apply {
            tag = TAG
            background = GradientDrawable().apply {
                cornerRadius = dp(22).toFloat()
                setColor(activity.themeColor(R.attr.appOverlay) or 0xF0000000.toInt())
                setStroke(dp(1).coerceAtLeast(1), (accent and 0x00FFFFFF) or 0xB3000000.toInt())
            }
            clipToOutline = true
            elevation = dp(12).toFloat()
            alpha = 0f
            addView(line)
            if (time != null) {
                // As wide as the words: "match parent" would stretch the message over the whole screen.
                line.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
                addView(time, FrameLayout.LayoutParams(line.measuredWidth, dp(2), Gravity.BOTTOM))
            }
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        root.addView(pill, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(44)
        })
        pill.animate().alpha(1f).setDuration(GlintMotion.PILL_IN).start()
        val stay = seconds * 1000L
        time?.animate()?.scaleX(0f)?.setDuration(stay)?.setInterpolator(android.view.animation.LinearInterpolator())?.start()
        if (onUndo != null) {
            val w = Waiting(java.lang.ref.WeakReference(activity), pill, onUndo)
            waiting = w
            pill.postDelayed({ if (waiting === w) close() }, stay)
            pill.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {}
                override fun onViewDetachedFromWindow(v: View) { if (waiting === w) waiting = null }
            })
        } else pill.postDelayed({
            pill.animate().alpha(0f).setDuration(GlintMotion.PILL_OUT).withEndAction { (pill.parent as? ViewGroup)?.removeView(pill) }.start()
        }, stay)
    }

    // ---- The highlight when its card leaves ----

    /** A card's row and place, read before the change. */
    class Place(val row: androidx.recyclerview.widget.RecyclerView?, val at: Int)

    fun place(card: View?): Place {
        val row = card?.let { v -> generateSequence(v) { it.parent as? View }.firstNotNullOfOrNull { it.parent as? androidx.recyclerview.widget.RecyclerView } }
        return Place(row, card?.let { row?.findContainingViewHolder(it)?.bindingAdapterPosition } ?: -1)
    }

    /** The only card of its row is about to go: the highlight moves to the next row (or the one above) first. */
    fun leaveLast(place: Place) { if ((place.row?.adapter?.itemCount ?: 0) == 1) nextRow(place) }

    /** The highlight on the card now in [place]. */
    fun returnTo(place: Place) {
        val row = place.row ?: return
        val count = row.adapter?.itemCount ?: 0
        if (row.isShown && count > 0 && place.at >= 0) {
            val card = row.findViewHolderForAdapterPosition(place.at.coerceAtMost(count - 1))?.itemView
            if ((card ?: row).requestFocus()) return
        }
        nextRow(place)
    }

    private fun nextRow(place: Place) {
        val row = place.row ?: return
        val column = row.parent as? ViewGroup ?: return
        val mine = column.indexOfChild(row)
        val rows = (0 until column.childCount).filter { it != mine }.sortedBy { if (it > mine) it - mine else 10_000 + mine - it }
            .mapNotNull { column.getChildAt(it) as? androidx.recyclerview.widget.RecyclerView }
        for (r in rows) if (r.isShown && (r.getChildAt(0)?.requestFocus() == true)) return
    }
}
