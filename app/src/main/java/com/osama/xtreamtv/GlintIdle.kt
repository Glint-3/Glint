package com.osama.xtreamtv

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import java.lang.ref.WeakReference

/**
 * What happens when nobody touches the remote (owner, 2026-11-13):
 *
 *  - While Glint is in front, the TV's own screensaver stays off (the screen is kept awake).
 *  - After a rest, a screen may play one muted trailer, then show the ambient picture frame
 *    (those belong to the screen: see HomeIdle).
 *  - After [Prefs.sleepHours] without a key, the screen fades to black and the keep-awake is let
 *    go, so the TV's own sleep takes over. Any key brings the screen back.
 *
 * The power button or the screen going off pauses the screen in front, which stops everything at
 * once. The player looks after its own screen (a film keeps it awake while it plays).
 */
object GlintIdle {

    /** When the remote was last used (uptime). Screens read it to know how long it has been quiet. */
    @Volatile var lastKeyAt = SystemClock.uptimeMillis()
        private set

    private val main = Handler(Looper.getMainLooper())
    private var front: WeakReference<Activity>? = null
    private var curtain: View? = null

    /** True while the black sleep curtain is down. */
    val asleep get() = curtain != null

    private val sleepCheck = object : Runnable {
        override fun run() {
            val activity = front?.get() ?: return
            val limit = Prefs(activity).sleepHours.coerceIn(1, 12) * 3_600_000L
            val quiet = SystemClock.uptimeMillis() - lastKeyAt
            if (quiet >= limit) sleep(activity) else main.postDelayed(this, (limit - quiet).coerceAtLeast(1_000L))
        }
    }

    // ---- Sleep timer (the quick menu): after the chosen minutes, the same fade to black ----

    /** When the sleep timer ends (uptime); 0 when it is off. */
    @Volatile private var sleepTimerAt = 0L
    /** The screen in front, the player too (the timer acts on whatever is showing). */
    private var showing: WeakReference<Activity>? = null
    /** The player stops its film when the timer ends. */
    @Volatile var onSleepTimer: (() -> Unit)? = null

    private val sleepTimer = Runnable {
        sleepTimerAt = 0L
        onSleepTimer?.invoke()
        showing?.get()?.let { a ->
            Diag.log("idle", "sleep timer ended")
            sleep(a)
        }
    }

    /** Minutes left on the sleep timer (rounded up); 0 when off. */
    fun sleepTimerMinutesLeft(): Int = if (sleepTimerAt == 0L) 0 else (((sleepTimerAt - SystemClock.uptimeMillis()).coerceAtLeast(0) + 59_999) / 60_000).toInt()

    /** Starts the sleep timer for [minutes], or turns it off with 0. */
    fun setSleepTimer(minutes: Int) {
        main.removeCallbacks(sleepTimer)
        sleepTimerAt = if (minutes <= 0) 0L else SystemClock.uptimeMillis() + minutes * 60_000L
        if (minutes > 0) main.postDelayed(sleepTimer, minutes * 60_000L)
    }

    fun init(application: Application) {
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                showing = WeakReference(activity)
                if (activity is PlayerActivity) return
                front = WeakReference(activity)
                // Back in front (also after the screen was off): the quiet time starts again.
                lastKeyAt = SystemClock.uptimeMillis()
                activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                main.removeCallbacks(sleepCheck)
                main.post(sleepCheck)
            }

            override fun onActivityPaused(activity: Activity) {
                if (front?.get() !== activity) return
                main.removeCallbacks(sleepCheck)
                lift()
                front = null
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    /**
     * A remote key was pressed on [activity]. True when the key only woke the screen from the
     * sleep curtain (it must not also act on what is underneath).
     */
    fun onKey(activity: Activity): Boolean {
        lastKeyAt = SystemClock.uptimeMillis()
        if (!asleep) return false
        lift()
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        main.removeCallbacks(sleepCheck)
        main.post(sleepCheck)
        return true
    }

    /** Fade to black and let the TV's own sleep take over. */
    private fun sleep(activity: Activity) {
        if (asleep || activity.isFinishing) return
        val root = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        val black = View(activity).apply {
            setBackgroundColor(0xFF000000.toInt())
            alpha = 0f
            isClickable = true
        }
        root.addView(black, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        black.animate().alpha(1f).setDuration(GlintMotion.SLEEP_FADE).start()
        curtain = black
        GlintSound.muted = true
        activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        Diag.log("idle", "sleep fade after ${Prefs(activity).sleepHours} h without a key")
    }

    private fun lift() {
        val black = curtain ?: return
        curtain = null
        (black.parent as? ViewGroup)?.removeView(black)
        GlintSound.muted = false
    }

    /** The screen has only now become visible (Home behind its start screen): quiet time starts here. */
    fun touch() { lastKeyAt = SystemClock.uptimeMillis() }

    /** Debug builds: pretend the remote has been quiet for [seconds]. */
    internal fun pretendQuiet(seconds: Int) {
        lastKeyAt = SystemClock.uptimeMillis() - seconds * 1000L
        main.removeCallbacks(sleepCheck)
        main.post(sleepCheck)
    }
}
