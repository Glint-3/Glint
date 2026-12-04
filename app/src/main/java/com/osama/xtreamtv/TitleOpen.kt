package com.osama.xtreamtv

import android.app.Activity
import android.content.Intent
import android.view.View

/**
 * Opening a title (t16, approved 3 Dec 2026, mock-up .uitest/mockups/b_round/7_opening_a_title.png):
 * OK on a poster, Home's rows go while the picture and the words stay; the title page comes with
 * the same picture, its buttons and rows rising in under the words; the page is whole by 0.4 s.
 * Back plays it in reverse. Timings: GlintMotion (TITLE_*).
 */
object TitleOpen {
    /** Test builds: when OK was pressed, and each step of the opening after it (logcat GlintOpen). */
    private var okAt = 0L
    fun mark(step: String) {
        if (!BuildConfig.GLINT_TEST || okAt == 0L) return
        android.util.Log.i("GlintOpen", "$step at ${android.os.SystemClock.uptimeMillis() - okAt} ms")
    }
    /** Home opens [intent] (made by DetailsActivity.intent): its [rows] fade first when it is the title page. */
    fun from(activity: Activity, rows: View, intent: Intent) {
        if (intent.component?.className != TitleActivity::class.java.name) { activity.startActivity(intent); return }
        // A second OK during the 0.12 s opens nothing twice.
        if (rows.getTag(R.id.title_open_busy) == true) return
        rows.setTag(R.id.title_open_busy, true)
        okAt = android.os.SystemClock.uptimeMillis()
        mark("OK")
        rows.animate().cancel()
        // Home as it is now (the picture and the words, no rows) is kept as a picture: the title page
        // shows it until its own words are drawn (TV build 216: the page came in black, then the
        // picture without its words, then the words). The page is asked for only once the picture is
        // taken: started at once (build 220), it took the one worker both pages share, and Home never
        // finished its fade or its picture.
        // The rows fade as one drawn layer (with no layer the whole of Home is drawn again each frame).
        rows.animate().alpha(0f).setStartDelay(0).setDuration(GlintMotion.TITLE_ROWS_OUT).setInterpolator(GlintMotion.SOFT).withLayer().withEndAction {
            mark("rows gone")
            // Two frames later, so the picture has the rows gone (TV build 217: it caught them half faded).
            rows.postOnAnimation { rows.postOnAnimation {
                mark("picture asked for")
                PageFade.leave(activity, still = true) {
                    if (activity.isFinishing) return@leave
                    mark("Home's picture taken, page asked for")
                    activity.startActivity(intent)
                    @Suppress("DEPRECATION") activity.overridePendingTransition(0, 0)
                }
            } }
        }.start()
    }

    /** Home again: its rows come back (whatever left them faded). */
    fun rowsBack(rows: View) {
        rows.setTag(R.id.title_open_busy, false)
        if (rows.alpha >= 1f) return
        rows.animate().cancel()
        rows.animate().alpha(1f).setStartDelay(GlintMotion.TITLE_HOME_ROWS_WAIT).setDuration(GlintMotion.TITLE_HOME_ROWS_BACK).setInterpolator(GlintMotion.SETTLE).start()
    }

    private fun dp(v: View, d: Float) = d * v.resources.displayMetrics.density

    /** A title page arriving under Home's still picture: it lifts once every part is [ready], or after TITLE_WAIT_MAX. */
    class Arrival internal constructor(private val waiting: MutableSet<String>, private val go: () -> Unit) {
        fun ready(part: String) { if (waiting.remove(part) && waiting.isEmpty()) go() }
    }

    /**
     * The title page arriving: Home's still picture (when it opened from Home) stays over it until
     * [hero]'s words and the page's scores line are in (TV build 217: lifted on the name alone, the
     * scores and story came after); then it lifts while [buttons] then [rows] rise in.
     */
    fun arrive(activity: Activity, hero: HomeHero, buttons: List<View>, rows: View): Arrival? {
        val lift = PageFade.arrive(activity, 0, held = true)
        if (lift == null) { rise(buttons, rows); return null }
        for (v in buttons + rows) v.alpha = 0f
        var done = false
        fun go(why: String) { if (done) return; done = true; mark("lifted ($why)"); okAt = 0L; hero.atOnce = false; lift()
            // One frame later, so the rise starts on a page already drawn.
            rows.postOnAnimation { rise(buttons, rows) } }
        val arrival = Arrival(mutableSetOf("words", "scores")) { go("ready") }
        hero.atOnce = true
        hero.onWordsIn = { mark("words in"); arrival.ready("words") }
        rows.postDelayed({ go("waited the most") }, GlintMotion.TITLE_WAIT_MAX)
        activity.window.decorView.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean { activity.window.decorView.viewTreeObserver.removeOnPreDrawListener(this); mark("page's first frame"); return true }
        })
        return arrival
    }

    /** [buttons] then [rows] rise in under the words. */
    fun rise(buttons: List<View>, rows: View) {
        fun up(v: View, wait: Long, time: Long) {
            v.alpha = 0f
            v.translationY = dp(v, GlintMotion.TITLE_RISE_DP)
            // As one drawn layer: the parts slide as pictures, not drawn again each frame (TV build 221: 30-58 ms a frame).
            v.animate().alpha(1f).translationY(0f).setStartDelay(wait).setDuration(time).setInterpolator(GlintMotion.SOFT).withLayer().start()
        }
        for (b in buttons) up(b, GlintMotion.TITLE_BUTTONS_WAIT, GlintMotion.TITLE_BUTTONS_IN)
        up(rows, GlintMotion.TITLE_ROWS_WAIT, GlintMotion.TITLE_ROWS_IN)
    }

    /** Back on the title page: the buttons and rows sink away, then the page closes onto Home. */
    fun leave(activity: Activity, parts: List<View>) {
        for (v in parts) {
            v.animate().cancel()
            v.animate().alpha(0f).translationY(dp(v, GlintMotion.TITLE_RISE_DP)).setStartDelay(0).setDuration(GlintMotion.TITLE_BACK_OUT).setInterpolator(GlintMotion.SOFT).withLayer().start()
        }
        parts.firstOrNull()?.postDelayed({
            if (activity.isFinishing) return@postDelayed
            PageFade.leave(activity, still = true) {
                activity.finish()
                @Suppress("DEPRECATION") activity.overridePendingTransition(0, 0)
            }
        }, GlintMotion.TITLE_BACK_OUT) ?: activity.finish()
    }
}
