package com.osama.xtreamtv

import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * Test builds only: when the screen's thread does not answer for a second, what it is doing is
 * written to the log ("GlintStall"), so a freeze names its own cause (the TV froze about five
 * seconds on Back from the player, 21 Nov, and no timing around the suspects found it).
 */
object StallWatch {
    @Volatile private var answeredAt = 0L

    fun start() {
        if (!BuildConfig.GLINT_TEST) return
        val main = Handler(Looper.getMainLooper())
        answeredAt = SystemClock.uptimeMillis()
        Thread({
            var reported = 0L
            while (true) {
                val asked = SystemClock.uptimeMillis()
                main.post { answeredAt = SystemClock.uptimeMillis() }
                try { Thread.sleep(500) } catch (e: InterruptedException) { return@Thread }
                val waited = SystemClock.uptimeMillis() - answeredAt
                if (answeredAt < asked && waited >= 1_000 && asked - reported >= 1_000) {
                    reported = asked
                    val stack = Looper.getMainLooper().thread.stackTrace.take(22).joinToString(" < ") {
                        it.className.substringAfterLast('.') + "." + it.methodName + ":" + it.lineNumber
                    }
                    android.util.Log.i("GlintStall", "screen thread busy ${waited} ms · $stack")
                }
            }
        }, "stall-watch").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }
}
