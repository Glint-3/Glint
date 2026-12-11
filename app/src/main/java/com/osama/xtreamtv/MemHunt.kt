package com.osama.xtreamtv

import android.os.Debug
import android.os.SystemClock
import android.util.Log

/**
 * Test builds only, when asked from the computer (adb shell setprop debug.glint.hunt 1): the first 12 seconds of a
 * start, five times a second: native and Java memory, and where in Glint's code each thread is.
 */
object MemHunt {
    fun start() {
        if (!BuildConfig.GLINT_TEST) return
        Thread({
            val on = runCatching { Runtime.getRuntime().exec(arrayOf("getprop", "debug.glint.hunt")).inputStream.bufferedReader().readText().trim() == "1" }.getOrDefault(false)
            if (!on) return@Thread
            val from = SystemClock.uptimeMillis()
            while (SystemClock.uptimeMillis() - from < 12_000) {
                val rt = Runtime.getRuntime()
                val where = Thread.getAllStackTraces().entries.mapNotNull { (t, s) ->
                    if (t === Thread.currentThread()) return@mapNotNull null
                    val ours = s.indexOfFirst { it.className.startsWith("com.osama.xtreamtv") }
                    if (ours < 0 || s.isEmpty() || s[0].methodName in IDLE) return@mapNotNull null
                    fun f(e: StackTraceElement) = e.className.substringAfterLast('.') + "." + e.methodName + ":" + e.lineNumber
                    t.name.take(14) + "{" + f(s[0]) + " < " + s.drop(ours).filter { it.className.startsWith("com.osama.xtreamtv") }.take(4).joinToString(" < ") { f(it) } + "}"
                }
                Log.i("GlintHunt", "${SystemClock.uptimeMillis() - from} ms native ${Debug.getNativeHeapAllocatedSize() / 1048576} java ${(rt.totalMemory() - rt.freeMemory()) / 1048576} " + where.joinToString(" "))
                Thread.sleep(200)
            }
        }, "mem-hunt").apply { isDaemon = true }.start()
    }

    private val IDLE = setOf("park", "wait", "sleep", "nativePollOnce", "parkNanos")
}
