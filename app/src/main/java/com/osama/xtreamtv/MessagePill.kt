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
                Glint.symbolText(activity, R.drawable.ic_g_heart_fill, "  $plain", (15f * activity.resources.displayMetrics.scaledDensity).toInt(), accent)
            plain.startsWith("Removed ") && (plain.contains(" from My list", ignoreCase = true) || plain.contains(" from Favourites", ignoreCase = true)) ->
                Glint.symbolText(activity, R.drawable.ic_g_heart, "  $plain", (15f * activity.resources.displayMetrics.scaledDensity).toInt(), activity.themeColor(R.attr.appText))
            else -> text
        }
        val pill = TextView(activity).apply {
            tag = TAG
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
        pill.animate().alpha(1f).setDuration(150).start()
        pill.postDelayed({
            pill.animate().alpha(0f).setDuration(200).withEndAction { (pill.parent as? ViewGroup)?.removeView(pill) }.start()
        }, stay)
    }


    /**
     * The message with Undo (step 6, approved picture 6-5): "Removed … · Undo 5", for five seconds. The highlight moves
     * onto Undo while it shows (OK undoes), and goes back where it was when the time is up or another key is pressed.
     */
    fun showWithUndo(activity: Activity, text: CharSequence, onUndo: () -> Unit) {
        lastShownAt = android.os.SystemClock.uptimeMillis()
        val root = activity.window?.decorView as? ViewGroup ?: return
        root.findViewWithTag<View>(TAG)?.let { root.removeView(it) }
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val accent = activity.themeColor(R.attr.appAccent)
        val before = activity.currentFocus
        val box = android.widget.LinearLayout(activity).apply {
            tag = TAG
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(22), dp(6), dp(6), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(999).toFloat()
                setColor(activity.themeColor(R.attr.appOverlay) or 0xF0000000.toInt())
                setStroke(dp(1).coerceAtLeast(1), (accent and 0x00FFFFFF) or 0xB3000000.toInt())
            }
            elevation = dp(12).toFloat()
            alpha = 0f
        }
        box.addView(TextView(activity).apply { this.text = text; textSize = 15f; maxLines = 1; setTextColor(activity.themeColor(R.attr.appText)) })
        var left = 5
        val undo = Glint.pill(activity, "Undo  ·  5").apply { minHeight = dp(34) }
        box.addView(undo, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(14) })
        root.addView(box, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(44)
        })
        var done = false
        fun close(back: Boolean) {
            if (done) return
            done = true
            box.animate().alpha(0f).setDuration(200).withEndAction { (box.parent as? ViewGroup)?.removeView(box) }.start()
            if (back && before?.isAttachedToWindow == true) before.requestFocus()
        }
        val tick = object : Runnable {
            override fun run() {
                if (done) return
                left--
                if (left <= 0) { close(back = undo.isFocused); return }
                undo.text = "Undo  ·  $left"
                undo.postDelayed(this, 1000)
            }
        }
        undo.setOnClickListener { close(back = true); onUndo() }
        // Another key moves the highlight off Undo: the message goes and the highlight returns where it was.
        undo.setOnFocusChangeListener { _, has -> if (!has && !done) close(back = true) }
        undo.setOnKeyListener { _, code, e ->
            if (e.action == android.view.KeyEvent.ACTION_DOWN && code in intArrayOf(android.view.KeyEvent.KEYCODE_DPAD_UP, android.view.KeyEvent.KEYCODE_DPAD_DOWN, android.view.KeyEvent.KEYCODE_DPAD_LEFT, android.view.KeyEvent.KEYCODE_DPAD_RIGHT, android.view.KeyEvent.KEYCODE_BACK)) { close(back = true); true } else false
        }
        box.animate().alpha(1f).setDuration(150).start()
        undo.post { undo.requestFocus() }
        undo.postDelayed(tick, 1000)
    }
}
