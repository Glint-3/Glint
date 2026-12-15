package com.osama.xtreamtv

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The player under a finger (owner, 14 Dec 2026: "the most important thing for the tablet"; the whole set
 * approved the same day). Only on a tablet or a phone ([Device]); the remote's keys stay as they are.
 *
 *  - tap: the controls come and go
 *  - double tap left / right: back / forward; in the middle: play or pause
 *  - swipe up in the middle: episodes (a series), more like this (a film), channels (live TV); swipe down: away
 *  - slide up or down at the left edge: brightness; at the right edge: volume
 *  - pinch out / in: fill the screen / fit the picture
 *  - press and hold: twice the speed while held (not live TV)
 *  - live TV: swipe left / right: next / previous channel
 *  - Lock (a button in the toolbar: owner, 14 Dec): touches do nothing until Unlock, so a hand on the glass changes
 *    nothing; a touch while locked shows Unlock for a moment, in the toolbar's corner
 */
class PlayerTouch(private val activity: Activity, private val view: View, private val actions: Actions) {

    interface Actions {
        val live: Boolean
        fun tap()
        fun playPause()
        fun jump(forward: Boolean)
        fun up()
        fun down()
        fun channel(next: Boolean)
        fun fill(on: Boolean)
        /** True when the speed was changed (false: nothing is playing that can go faster). */
        fun fast(on: Boolean): Boolean
        /** Lock was switched: the controls and panels leave when it goes on. */
        fun locked(on: Boolean) {}
    }

    private enum class Drag { NONE, BRIGHTNESS, VOLUME, PAGE, CHANNEL }

    private val slop = ViewConfiguration.get(activity).scaledTouchSlop
    private val audio = activity.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var drag = Drag.NONE
    private var downX = 0f
    private var downY = 0f
    private var startLevel = 0f
    private var fast = false
    private var pinching = false
    private var note: TextView? = null
    private var locked = false
    /** True while the screen is locked: nothing under a finger may act. */
    val isLocked get() = locked
    private var lock: TextView? = null
    private val hideLock = Runnable { lock?.animate()?.alpha(0f)?.setDuration(GlintMotion.PILL_OUT)?.withEndAction { lock?.visibility = View.GONE }?.start() }
    private val hideNote = Runnable { note?.animate()?.alpha(0f)?.setDuration(GlintMotion.PILL_OUT)?.start() }

    private val taps = GestureDetector(activity, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean { actions.tap(); return true }
        override fun onDoubleTap(e: MotionEvent): Boolean {
            when (third(e.x / view.width.coerceAtLeast(1))) {
                -1 -> actions.jump(false)
                1 -> actions.jump(true)
                else -> actions.playPause()
            }
            return true
        }
        override fun onLongPress(e: MotionEvent) {
            if (drag != Drag.NONE || pinching || actions.live) return
            if (actions.fast(true)) { fast = true; say("2x", keep = true) }
        }
    })

    private val pinch = ScaleGestureDetector(activity, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        private var from = 1f
        override fun onScaleBegin(d: ScaleGestureDetector): Boolean { pinching = true; from = d.currentSpan; return true }
        override fun onScaleEnd(d: ScaleGestureDetector) {
            val change = d.currentSpan / from.coerceAtLeast(1f)
            if (change > 1.15f) { actions.fill(true); say("Fills the screen") }
            else if (change < 0.87f) { actions.fill(false); say("Fits the picture") }
        }
    })

    fun install() {
        hintOnce()
        view.setOnTouchListener { v, e ->
            // Locked: a touch only brings the Unlock button for a moment.
            if (locked) { if (e.actionMasked == MotionEvent.ACTION_UP) { showLock(); v.performClick() }; return@setOnTouchListener true }
            pinch.onTouchEvent(e)
            if (!pinching) taps.onTouchEvent(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { drag = Drag.NONE; pinching = false; downX = e.x; downY = e.y }
                MotionEvent.ACTION_MOVE -> if (!pinching && e.pointerCount == 1) moved(e)
                MotionEvent.ACTION_UP -> { if (e.pointerCount == 1) lifted(e); v.performClick() }
                MotionEvent.ACTION_CANCEL -> ended()
            }
            true
        }
    }

    private fun moved(e: MotionEvent) {
        val dx = e.x - downX
        val dy = e.y - downY
        if (drag == Drag.NONE) {
            if (abs(dx) < slop * 2 && abs(dy) < slop * 2) return
            endFast()
            drag = if (abs(dy) >= abs(dx)) when (edge(downX / view.width.coerceAtLeast(1))) {
                -1 -> Drag.BRIGHTNESS.also { startLevel = brightness() }
                1 -> Drag.VOLUME.also { startLevel = audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) }
                else -> Drag.PAGE
            } else if (actions.live) Drag.CHANNEL else Drag.PAGE
        }
        when (drag) {
            Drag.BRIGHTNESS -> level(startLevel, -dy / view.height.coerceAtLeast(1)).let { l ->
                activity.window.attributes = activity.window.attributes.apply { screenBrightness = l.coerceAtLeast(0.02f) }
                say("Brightness ${(l * 100).roundToInt()}%", keep = true)
            }
            Drag.VOLUME -> level(startLevel, -dy / view.height.coerceAtLeast(1)).let { l ->
                val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, (l * max).roundToInt(), 0) }
                say("Volume ${(l * 100).roundToInt()}%", keep = true)
            }
            else -> Unit
        }
    }

    private fun lifted(e: MotionEvent) {
        val dx = e.x - downX
        val dy = e.y - downY
        when (drag) {
            // A clear swipe, mostly one way: a short or slanted one is nothing.
            Drag.PAGE -> if (abs(dy) > view.height * SWIPE && abs(dy) > abs(dx) * 1.5f) { if (dy < 0) actions.up() else actions.down() }
            Drag.CHANNEL -> if (abs(dx) > view.width * SWIPE && abs(dx) > abs(dy) * 1.5f) actions.channel(dx < 0)
            else -> Unit
        }
        ended()
    }

    private fun ended() {
        endFast()
        if (drag == Drag.BRIGHTNESS || drag == Drag.VOLUME) { view.removeCallbacks(hideNote); view.postDelayed(hideNote, 700) }
        drag = Drag.NONE
        pinching = false
    }

    private fun endFast() {
        if (!fast) return
        fast = false
        actions.fast(false)
        view.removeCallbacks(hideNote)
        hideNote.run()
    }

    /** The screen's brightness now, 0 to 1 (the window's own when Glint has set it, else Android's). */
    private fun brightness(): Float {
        val own = activity.window.attributes.screenBrightness
        if (own >= 0f) return own
        return runCatching { android.provider.Settings.System.getInt(activity.contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS) / 255f }.getOrDefault(0.5f)
    }

    /** The toolbar's Lock button was tapped. */
    fun lockNow() {
        if (locked) return
        locked = true
        actions.locked(true)
        say("Locked  ·  touch the screen to unlock")
    }

    /** The Unlock button, in the toolbar's corner for a few seconds. */
    private fun showLock() {
        val d = activity.resources.displayMetrics.density
        val button = lock ?: TextView(activity).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            setPadding((18 * d).toInt(), (10 * d).toInt(), (18 * d).toInt(), (10 * d).toInt())
            background = GradientDrawable().apply { cornerRadius = 22 * d; setColor(0xB3101216.toInt()); setStroke((1 * d).toInt().coerceAtLeast(1), 0x40FFFFFF) }
            isFocusable = false
            setOnClickListener {
                locked = false
                actions.locked(false)
                say("Unlocked")
                view.removeCallbacks(hideLock); hideLock.run()
            }
            (activity.findViewById<View>(android.R.id.content) as? FrameLayout)?.addView(this,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.BOTTOM).apply { rightMargin = (40 * d).toInt(); bottomMargin = (44 * d).toInt() })
            lock = this
        }
        button.text = "Unlock"
        button.animate().cancel()
        button.visibility = View.VISIBLE
        button.alpha = 1f
        button.bringToFront()
        view.removeCallbacks(hideLock)
        view.postDelayed(hideLock, 3000)
    }

    /** The gestures in one line, the first time a video plays on this device. */
    private fun hintOnce() {
        val prefs = activity.getSharedPreferences("touch", Context.MODE_PRIVATE)
        if (prefs.getBoolean("player_hint", false)) return
        view.postDelayed({
            // Counted as shown only once it is on screen (leaving the player at once kept it for the next video).
            prefs.edit().putBoolean("player_hint", true).apply()
            say(if (actions.live) "Swipe up for channels  ·  swipe sideways to change channel  ·  slide the edges for brightness and volume"
                else "Double tap the sides to jump  ·  swipe up for more  ·  slide the edges for brightness and volume", keep = true)
            view.postDelayed(hideNote, 6000)
        }, 1500)
    }

    /** A short word at the top of the picture ("Volume 60%"); [keep]: it stays until the finger lifts. */
    fun say(text: String, keep: Boolean = false) {
        val d = activity.resources.displayMetrics.density
        val label = note ?: TextView(activity).apply {
            setTextColor(Color.WHITE)
            textSize = 15f
            setPadding((18 * d).toInt(), (9 * d).toInt(), (18 * d).toInt(), (9 * d).toInt())
            background = GradientDrawable().apply { cornerRadius = 22 * d; setColor(0xB3101216.toInt()) }
            isFocusable = false
            isClickable = false
            (activity.findViewById<View>(android.R.id.content) as? FrameLayout)?.addView(this,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = (56 * d).toInt() })
            note = this
        }
        label.text = text
        label.animate().cancel()
        label.alpha = 1f
        label.bringToFront()
        view.removeCallbacks(hideNote)
        if (!keep) view.postDelayed(hideNote, 900)
    }

    companion object {
        /** A swipe counts from this share of the screen. */
        const val SWIPE = 0.12f

        /** Which third of the picture a double tap fell in: -1 left, 0 middle, 1 right. */
        internal fun third(x: Float): Int = if (x < 1f / 3) -1 else if (x > 2f / 3) 1 else 0

        /** Where an up-or-down slide began: -1 the left edge (brightness), 1 the right edge (volume), 0 the middle. */
        internal fun edge(x: Float): Int = if (x < 0.22f) -1 else if (x > 0.78f) 1 else 0

        /** A level 0 to 1 after sliding [moved] of the screen's height up (+) or down (-) from [start]: the whole height is the whole range. */
        internal fun level(start: Float, moved: Float): Float = (start + moved * 1.2f).coerceIn(0f, 1f)
    }
}
