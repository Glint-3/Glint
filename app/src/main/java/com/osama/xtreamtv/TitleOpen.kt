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
    /** Where Home's words stood (screen y by view id) when the title was opened, for them to travel from. */
    private var homeWords: Map<Int, Int> = emptyMap()
    private val WORD_LINES = listOf(R.id.hero_reason, R.id.hero_title_box, R.id.hero_logo, R.id.hero_chips, R.id.hero_story)
    private fun yOf(v: View) = IntArray(2).also { v.getLocationOnScreen(it) }[1]

    /**
     * Home opens [intent] (made by DetailsActivity.intent). The title page is asked for at once
     * (t16 v2, owner 4 Dec): on the TV both pages share one screen worker, so nothing can move while
     * the page is built (build 222 recorded: a still picture for almost 1 s, then the words jumped).
     * Home stays as it is, kept as a picture over the page; the one movement comes once the page is
     * ready. [wordsToo]: Home's hero shows this title, so its words travel to the page's lines.
     */
    fun from(activity: Activity, rows: View, intent: Intent, wordsToo: Boolean = false) {
        if (intent.component?.className != TitleActivity::class.java.name) { activity.startActivity(intent); return }
        // A second OK while the page is asked for opens nothing twice.
        if (rows.getTag(R.id.title_open_busy) == true) return
        rows.setTag(R.id.title_open_busy, true)
        okAt = android.os.SystemClock.uptimeMillis()
        mark("OK")
        homeWords = if (!wordsToo) emptyMap() else WORD_LINES.mapNotNull { id -> activity.findViewById<View?>(id)?.takeIf { it.isShown && it.height > 0 }?.let { id to yOf(it) } }.toMap()
        PageFade.leave(activity, still = true) {
            if (activity.isFinishing) return@leave
            mark("Home's picture taken, page asked for")
            activity.startActivity(intent)
            @Suppress("DEPRECATION") activity.overridePendingTransition(0, 0)
        }
    }

    /** Home again: its rows as they were (whatever left them faded). */
    fun rowsBack(rows: View) {
        rows.setTag(R.id.title_open_busy, false)
        if (rows.alpha >= 1f) return
        rows.animate().cancel()
        rows.animate().alpha(1f).setStartDelay(GlintMotion.TITLE_HOME_ROWS_WAIT).setDuration(GlintMotion.TITLE_HOME_ROWS_BACK).setInterpolator(GlintMotion.SETTLE).start()
    }

    private fun dp(v: View, d: Float) = d * v.resources.displayMetrics.density

    /**
     * A title page arriving under Home's still picture: it moves once every part is [ready] and the
     * screen's worker has a quiet moment, or after TITLE_WAIT_MAX. Work that would draw while it
     * moves ([hold]) waits for the end of the movement.
     */
    class Arrival internal constructor(private val waiting: MutableSet<String>, private val go: () -> Unit) {
        internal var settled = false
        private val later = ArrayList<() -> Unit>()
        fun ready(part: String) { if (waiting.remove(part) && waiting.isEmpty()) go() }
        /** [block] now when the page is still, else at the end of its movement. True: it waits. */
        fun hold(block: () -> Unit): Boolean { if (settled) return false; later += block; return true }
        internal fun settle() { if (settled) return; settled = true; val all = later.toList(); later.clear(); for (b in all) b() }
    }

    /**
     * The title page arriving: Home's still picture (when it opened from Home) stays over it until
     * [hero]'s words and the scores are in and the page is drawn; then one movement: the picture
     * fades off, the words travel from Home's lines to the page's, [buttons] then [rows] rise in.
     */
    fun arrive(activity: Activity, hero: HomeHero, buttons: List<View>, rows: View): Arrival? {
        val lift = PageFade.arrive(activity, 0, held = true)
        if (lift == null) { rise(buttons, rows); homeWords = emptyMap(); return null }
        for (v in buttons + rows) v.alpha = 0f
        val from = homeWords
        homeWords = emptyMap()
        var started = false
        lateinit var arrival: Arrival
        fun move(why: String) {
            if (started) return
            started = true
            mark("moves ($why)")
            okAt = 0L
            hero.atOnce = false
            lift()
            words(activity, from)
            rise(buttons, rows)
            rows.postDelayed({ arrival.settle() }, maxOf(GlintMotion.TITLE_ROWS_WAIT + GlintMotion.TITLE_ROWS_IN, GlintMotion.TITLE_WORDS_MOVE) + 40)
        }
        // Ready: two frames drawn, then the first quiet moment of the screen's worker (the page's
        // first work done), so the movement has the worker to itself.
        fun whenQuiet() {
            android.view.Choreographer.getInstance().postFrameCallback {
                android.view.Choreographer.getInstance().postFrameCallback {
                    android.os.Looper.myQueue().addIdleHandler { rows.post { move("ready") }; false }
                }
            }
        }
        arrival = Arrival(mutableSetOf("words", "scores")) { whenQuiet() }
        hero.atOnce = true
        hero.onWordsIn = { mark("words in"); arrival.ready("words") }
        rows.postDelayed({ move("waited the most") }, GlintMotion.TITLE_WAIT_MAX)
        activity.window.decorView.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean { activity.window.decorView.viewTreeObserver.removeOnPreDrawListener(this); mark("page's first frame"); return true }
        })
        return arrival
    }

    /** The page's words travel from where Home had them ([from]: screen y by view id) to their own lines; the scores line fades in. */
    private fun words(activity: Activity, from: Map<Int, Int>) {
        for ((id, homeY) in from) {
            val v = activity.findViewById<View?>(id)?.takeIf { it.isShown } ?: continue
            val dy = (homeY - yOf(v)).toFloat()
            if (kotlin.math.abs(dy) < 2f) continue
            v.translationY = dy
            v.animate().translationY(0f).setStartDelay(0).setDuration(GlintMotion.TITLE_WORDS_MOVE).setInterpolator(GlintMotion.SOFT).withLayer().start()
        }
        activity.findViewById<View?>(R.id.title_scores_row)?.takeIf { it.isShown && from.isNotEmpty() }?.let { s ->
            s.alpha = 0f
            s.animate().alpha(1f).setStartDelay(GlintMotion.TITLE_BUTTONS_WAIT).setDuration(GlintMotion.TITLE_WORDS_MOVE).setInterpolator(GlintMotion.SOFT).withLayer().start()
        }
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

    /**
     * Back on the title page: the page as it is is kept as a picture at once and the page closes;
     * Home comes up under the picture, which fades off (TV build 223, owner 4 Dec: Back took too
     * long, about 0.33 s before Home even started: the parts sank first, then the picture was taken).
     */
    fun leave(activity: Activity, @Suppress("UNUSED_PARAMETER") parts: List<View>) {
        okAt = android.os.SystemClock.uptimeMillis()
        mark("Back")
        returning = true
        PageFade.leave(activity, still = true) {
            if (activity.isFinishing) return@leave
            mark("page's picture taken, closing")
            activity.finish()
            @Suppress("DEPRECATION") activity.overridePendingTransition(0, 0)
        }
    }

    /** A title page closed onto Home: Home's returning work waits for the fade. */
    private var returning = false
    fun takeReturning(): Boolean { val r = returning; returning = false; return r }

    /** The end of a measured step (test builds): later marks belong to nothing. */
    fun endMarks() { okAt = 0L }
}
