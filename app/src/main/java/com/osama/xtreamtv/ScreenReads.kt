package com.osama.xtreamtv

import android.os.Build
import android.os.StrictMode
import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Test builds, when asked: every read or write of storage made on the screen's thread is named once, with the
 * app's own line that made it (the plan's rule "the screen's thread only draws", 17 Dec).
 *
 *   adb shell setprop debug.glint.screenreads 1      then start the app
 *   adb logcat -s GlintScreenReads                   each place once, as it is first seen
 *   adb shell am broadcast -a com.osama.xtreamtv.debug.SCREEN_READS -p <package>     the list so far, most often first
 *
 * Off unless asked: catching each one costs time, and the speed runs measure the same test build.
 * Nothing private is written: class names and line numbers only.
 */
object ScreenReads {
    private const val TAG = "GlintScreenReads"
    private val seen = ConcurrentHashMap<String, AtomicInteger>()
    private val worker = Executors.newSingleThreadExecutor { job -> Thread(job, "screen-reads").apply { priority = Thread.MIN_PRIORITY; isDaemon = true } }

    /** The app's own frames of a stack, nearest first: "Ratings.entry:531 < Ratings.refOf:560 < ...". */
    internal fun place(stack: Array<StackTraceElement>, own: String = "com.osama.xtreamtv."): String {
        val mine = stack.filter { it.className.startsWith(own) && !it.className.startsWith(own + "ScreenReads") }
        if (mine.isEmpty()) return stack.firstOrNull { !it.className.startsWith("android.os.StrictMode") && !it.className.startsWith("dalvik.") && !it.className.startsWith("java.lang.Thread") }
            ?.let { "(not Glint's own) " + it.className.substringAfterLast('.') + "." + it.methodName } ?: "(unknown)"
        return mine.take(7).joinToString(" < ") { it.className.removePrefix(own).substringBefore('$') + "." + it.methodName + ":" + it.lineNumber }
    }

    /** The list so far, most often first. */
    internal fun lines(): List<String> = seen.entries.sortedByDescending { it.value.get() }.map { "${it.value.get()}x  ${it.key}" }

    fun start(app: android.app.Application) {
        if (!BuildConfig.GLINT_TEST || Build.VERSION.SDK_INT < 28) return
        val asked = runCatching {
            Class.forName("android.os.SystemProperties").getMethod("get", String::class.java, String::class.java).invoke(null, "debug.glint.screenreads", "") as String
        }.getOrDefault("")
        if (asked != "1") return
        StrictMode.setThreadPolicy(
            StrictMode.ThreadPolicy.Builder().detectDiskReads().detectDiskWrites()
                .penaltyListener(worker) { v ->
                    val kind = v.javaClass.simpleName.removeSuffix("Violation")
                    val key = kind + ": " + place(v.stackTrace)
                    if (seen.getOrPut(key) { AtomicInteger() }.incrementAndGet() == 1) Log.i(TAG, key)
                }.build()
        )
        Log.i(TAG, "on: storage reads and writes on the screen's thread are named here")
        app.registerReceiver(object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context, i: android.content.Intent) {
                Log.i(TAG, "list: ${seen.size} places")
                lines().forEach { Log.i(TAG, it) }
            }
        }, android.content.IntentFilter("com.osama.xtreamtv.debug.SCREEN_READS"), if (Build.VERSION.SDK_INT >= 33) android.content.Context.RECEIVER_EXPORTED else 0)
    }
}
