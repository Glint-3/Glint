package com.osama.xtreamtv

import android.app.Activity
import android.app.Application
import android.graphics.Rect
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import java.lang.ref.WeakReference

/**
 * Test builds only (r2, 9 Dec: "names cropped, every screen, real playlist"): lists every word on the screen in front
 * that is shortened with "…" or cut by its box, in the system log under GlintCut.
 *   adb shell am broadcast -a com.osama.xtreamtv.debug.CUT -p <package>
 * Removed with the other test helpers at the clean-up (r13).
 */
object CutText {
    private var front: WeakReference<Activity>? = null

    fun init(app: Application) {
        if (!BuildConfig.GLINT_TEST) return
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) { front = WeakReference(a) }
            override fun onActivityCreated(a: Activity, s: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, s: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
        app.registerReceiver(object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context, i: android.content.Intent) {
                val a = front?.get() ?: return
                a.window.decorView.post { report(a) }
            }
        }, android.content.IntentFilter("com.osama.xtreamtv.debug.CUT"), if (android.os.Build.VERSION.SDK_INT >= 33) android.content.Context.RECEIVER_EXPORTED else 0)
    }

    private fun report(a: Activity) {
        val screen = a.javaClass.simpleName.removeSuffix("Activity")
        val found = ArrayList<String>()
        var seen = 0
        val shown = Rect()
        fun walk(v: View) {
            if (!v.isShown) return
            if (v is ViewGroup) for (k in 0 until v.childCount) walk(v.getChildAt(k))
            if (v !is TextView || v.text.isNullOrBlank() || v.alpha < 0.05f) return
            if (!v.getGlobalVisibleRect(shown) || shown.width() < 4 || shown.height() < 4) return
            val layout = v.layout ?: return
            seen++
            val why = when {
                (0 until layout.lineCount).any { layout.getEllipsisCount(it) > 0 } -> "shortened"
                (0 until layout.lineCount).any { layout.getLineWidth(it) > v.width - v.totalPaddingLeft - v.totalPaddingRight + 1 } && !v.isHorizontalScrollBarEnabled -> "cut at the side"
                layout.height > v.height - v.totalPaddingTop - v.totalPaddingBottom + 2 -> "cut at the bottom"
                else -> return
            }
            val id = runCatching { v.resources.getResourceEntryName(v.id) }.getOrNull() ?: v.javaClass.simpleName
            found += "$why: \"${v.text.toString().replace('\n', ' ').take(60)}\" ($id at ${shown.left},${shown.top})"
        }
        walk(a.window.decorView)
        android.util.Log.i("GlintCut", "$screen: ${found.size} cut of $seen words on screen")
        found.forEach { android.util.Log.i("GlintCut", "$screen  $it") }
    }
}
