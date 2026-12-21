package com.osama.xtreamtv

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * The screen's thread blocked (Foundations fd19): when it does not answer for over [LIMIT_MS],
 * the diagnostics get one line saying for how long, on which screen, and where in the app's code
 * it was stuck ("hang" lines in the problem report). At most one line a minute; the ones in
 * between are counted in the next line.
 *
 * How: a quiet thread puts a tiny message on the screen's thread once a second. When it has not
 * been taken after [LIMIT_MS], the screen's thread is busy: its stack is read right then (that is
 * where it is stuck), then the thread waits until the message is taken to know how long it was.
 * Cheap when nothing is wrong: one message and one wake-up a second, nothing written.
 *
 * Only while a screen is in front, or during the app's first seconds (a slow start is the most
 * useful thing to see). Deep sleep is not counted (uptime clock).
 *
 * Privacy: only class and method names with line numbers of the code (no values, titles,
 * addresses or logins); the line also goes through Diag's own clean-up like every other line.
 * The longer freezes (5 s) keep their own "freeze" line from Diag's watchdog.
 */
object HangWatch {

    /** From here a stop is noted (21 Dec: the plan's goal is none over 0.7 s, and only stops of a second were seen). */
    private const val LIMIT_MS = 700L
    /** From here it counts in the day's "stalls", as it always has: the versions stay comparable. */
    private const val COUNT_MS = 1_000L
    private const val EVERY_MS = 60_000L
    private const val START_MS = 20_000L
    /** Long enough: a longer block is reported with this as its length ("over 30 s"). */
    private const val LONGEST_MS = 30_000L

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var asked = 0L
    @Volatile private var answered = 0L
    private val pong = Runnable { answered = asked }
    @Volatile private var started = false

    private var lastLogAt = 0L
    private var lastMs = 0L
    private var skipped = 0

    fun start() {
        if (started) return
        started = true
        Thread({ runCatching { loop() } }, "hang-watch").apply { isDaemon = true }.start()
    }

    private fun watching(): Boolean {
        if (Diag.inFront) return true
        if (Build.VERSION.SDK_INT < 24) return false
        return SystemClock.uptimeMillis() - android.os.Process.getStartUptimeMillis() < START_MS
    }

    private fun loop() {
        while (true) {
            Thread.sleep(LIMIT_MS)
            if (!watching()) continue
            // The last message was taken: send the next one and look again in a second.
            if (answered == asked) {
                asked++
                main.post(pong)
                continue
            }
            // Not taken after a second: the screen's thread is stuck. Where, right now.
            val stuckSince = SystemClock.uptimeMillis() - LIMIT_MS
            val where = runCatching { place(Looper.getMainLooper().thread.stackTrace) }.getOrDefault("?")
            // Test builds: the whole place in the log too (class, method and line only), to find a block.
            if (BuildConfig.GLINT_TEST) runCatching {
                val st = Looper.getMainLooper().thread.stackTrace
                android.util.Log.w("GlintHang", st.take(40).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" })
            }
            val screen = Diag.screen
            while (answered != asked && SystemClock.uptimeMillis() - stuckSince < LONGEST_MS) Thread.sleep(50)
            val ms = SystemClock.uptimeMillis() - stuckSince
            FamilyReports.stopped(ms, counts = ms >= COUNT_MS)
            val now = SystemClock.uptimeMillis()
            // One line a minute, but a much longer stop is never hidden behind a short one.
            if (lastLogAt != 0L && now - lastLogAt < EVERY_MS && ms < lastMs * 2) {
                skipped++
                continue
            }
            lastLogAt = now
            lastMs = ms
            val length = if (ms >= LONGEST_MS) "over ${LONGEST_MS / 1000} s" else "${ms / 100 / 10.0} s"
            val more = if (skipped > 0) " · $skipped more in the last minute" else ""
            skipped = 0
            Diag.log("hang", "screen thread blocked $length on $screen · at $where$more")
        }
    }

    /**
     * "Class.method:line < …": the top two lines (what it was doing) and the first six of the app's
     * own code (who asked for it). Class names without their package.
     */
    internal fun place(stack: Array<StackTraceElement>): String {
        fun name(e: StackTraceElement) = "${e.className.substringAfterLast('.')}.${e.methodName}:${e.lineNumber}"
        val top = stack.take(2)
        val ours = stack.drop(2).filter { it.className.startsWith("com.osama.") }.take(6)
        return (top + ours).joinToString(" < ") { name(it) }.ifEmpty { "?" }
    }
}
