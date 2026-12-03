package com.osama.xtreamtv

import android.animation.ObjectAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

/**
 * Plan fd20: the quiet line at the top of Settings → Ratings that says where the library stands
 * ("Library: 13,749 of 21,916 movies and 5,846 of 6,548 series matched · filling"), with a thin
 * Royal bar under it. Counted on its own thread every 5 s, only while Settings is in front and the
 * Ratings section is open; the screen's thread only sets the text and the bar.
 */
class LibraryLine(context: Context) {
    /** The line and its bar, one under the other: add it to the page. */
    val view: LinearLayout
    private val text: TextView
    private val bar: ProgressBar
    private var running = false
    private var busy = false
    private var lastShown: String? = null

    init {
        val d = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        text = TextView(context).apply {
            textSize = 13f
            setTextColor(context.themeColor(R.attr.appTextSecondary))
            // Short line, full width: it wraps to a second line at the biggest sizes, never cut.
            isSingleLine = false
            setPadding(dp(10), dp(2), dp(10), dp(4))
            text = "Library: counting…"
        }
        bar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            isIndeterminate = false
            progressTintList = ColorStateList.valueOf(context.themeColor(R.attr.appAccent))
            progressBackgroundTintList = ColorStateList.valueOf(0x24FFFFFF)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(3)).apply {
                leftMargin = dp(10); rightMargin = dp(10); bottomMargin = dp(12)
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        view = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            addView(text)
            addView(bar)
        }
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) = stop()
        })
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!running || !view.isAttachedToWindow) return
            refresh()
            view.postDelayed(this, EVERY_MS)
        }
    }

    /** Starts (or goes on) counting: Settings came to the front with Ratings open. */
    fun start() {
        if (running) return
        running = true
        view.removeCallbacks(tick)
        view.post(tick)
    }

    /** Stops counting: Settings left the front, or another section opened. */
    fun stop() {
        running = false
        view.removeCallbacks(tick)
    }

    private fun refresh() {
        if (busy) return
        busy = true
        worker.execute {
            val line = runCatching { count(view.context.applicationContext) }.getOrNull()
            view.post {
                busy = false
                if (line == null || !running) return@post
                if (line.text != lastShown) { text.text = line.text; lastShown = line.text }
                val to = (line.share * 1000).toInt().coerceIn(0, 1000)
                if (to != bar.progress) ObjectAnimator.ofInt(bar, "progress", bar.progress, to).apply {
                    duration = GlintMotion.BAR_FILL
                    interpolator = DecelerateInterpolator()
                    start()
                }
            }
        }
    }

    private class Line(val text: String, val share: Double)

    companion object {
        private const val EVERY_MS = 5_000L
        /** One quiet thread for every Settings screen: counting never waits on the screen or the other way round. */
        private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "LibraryLine").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
        /**
         * The playlist's sizes seen last, kept while the big lists are out of memory (under the
         * screensaver they leave it): the line keeps its "of 21,916" instead of losing it.
         */
        @Volatile private var lastTotals: Triple<String, Int, Int>? = null

        private fun n(v: Int) = "%,d".format(v)

        private fun count(context: Context): Line {
            val pl = Prefs(context).activeId
            var movies = 0
            var series = 0
            if (pl != null) {
                // The titles of this playlist with their own match (a work id). "local/…" are titles
                // nobody could name: saved, but not matched. A match marked wrong does not count.
                Ratings.db.readableDatabase.rawQuery(
                    "SELECT type, COUNT(*) FROM titles WHERE pl = ? AND ref IS NOT NULL AND ref NOT LIKE 'local/%' " +
                        "AND (how IS NULL OR how != 'WRONG') GROUP BY type",
                    arrayOf(pl),
                ).use { c ->
                    while (c.moveToNext()) when (c.getString(0)) {
                        ContentType.MOVIE.name -> movies = c.getInt(1)
                        ContentType.SERIES.name -> series = c.getInt(1)
                    }
                }
            }
            val movieList = Session.streamCache["${ContentType.MOVIE.name}:__all__"]
            val seriesList = Session.streamCache["${ContentType.SERIES.name}:__all__"]
            var movieTotal = movieList?.size ?: -1
            var seriesTotal = seriesList?.size ?: -1
            val kept = lastTotals?.takeIf { it.first == pl }
            if (movieTotal < 0) movieTotal = kept?.second ?: -1
            if (seriesTotal < 0) seriesTotal = kept?.third ?: -1
            if (pl != null && (movieList != null || seriesList != null)) lastTotals = Triple(pl, movieTotal, seriesTotal)
            // Titles that left the playlist keep their match in the library: never more than the playlist has.
            if (movieTotal >= 0) movies = movies.coerceAtMost(movieTotal)
            if (seriesTotal >= 0) series = series.coerceAtMost(seriesTotal)

            fun part(found: Int, of: Int, word: String) = if (of >= 0) "${n(found)} of ${n(of)} $word" else "${n(found)} $word"
            val counts = part(movies, movieTotal, "movies") + " and " + part(series, seriesTotal, "series") + " matched"
            val p = RatingsFill.progress()
            val where = when (p.state) {
                RatingsFill.State.OFF -> if (Ratings.isOn && !Ratings.fillWhole) "filling is switched off" else "not filling"
                RatingsFill.State.STARTING -> "starting once the playlist is loaded"
                RatingsFill.State.FILLING, RatingsFill.State.DETAILS -> "filling"
                RatingsFill.State.REFRESHING -> "renewing old scores"
                RatingsFill.State.IDS_ONLY -> "today's score lookups are used, still matching titles"
                RatingsFill.State.TOMORROW -> "today's score lookups are used, continuing tomorrow"
                RatingsFill.State.BROWSING -> "paused while you use the remote"
                RatingsFill.State.PLAYBACK -> "paused while something plays"
                RatingsFill.State.OFFLINE -> "waiting for the internet"
                RatingsFill.State.DONE -> "done"
                RatingsFill.State.BAD_KEY -> "stopped, the MDBList key was not accepted"
                RatingsFill.State.STOPPED -> "stopped, trying again once the internet works"
            }
            val total = (movieTotal.coerceAtLeast(0) + seriesTotal.coerceAtLeast(0))
            // The bar: matched titles of the whole playlist; with no sizes known, the fill's own count.
            val share = when {
                total > 0 -> (movies + series).toDouble() / total
                p.total > 0 -> p.ready.toDouble() / p.total
                else -> 0.0
            }
            return Line("Library: $counts · $where", share)
        }
    }
}
