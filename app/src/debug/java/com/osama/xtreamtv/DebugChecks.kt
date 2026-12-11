package com.osama.xtreamtv

import android.content.BroadcastReceiver
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.StrictMode
import android.util.Log
import leakcanary.AppWatcher
import leakcanary.LeakCanary

/**
 * Debug builds only (GitHub's pretend TVs; never in the app a TV installs):
 *  - StrictMode: every disk, network or database use on the screen's thread, one "GlintStrict" line
 *    per place in the code.
 *  - LeakCanary: it only watches. When the walk asks at its end, what was closed and is still in memory
 *    is named in "GlintLeak" lines:
 *        adb shell am broadcast -a glint.test.LEAKS -p com.osama.xtreamtv.glinttest
 * A provider, so it starts before the app's own code does.
 */
class DebugChecks : ContentProvider() {
    override fun onCreate(): Boolean {
        // Not in unit tests (Robolectric makes providers too).
        if (Build.FINGERPRINT == "robolectric") return true
        runCatching { strict() }
        runCatching { leaks() }
        return true
    }

    private fun strict() {
        if (Build.VERSION.SDK_INT < 28) return
        val seen = java.util.Collections.synchronizedSet(HashSet<String>())
        val writer = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "glint-strict").apply { isDaemon = true } }
        StrictMode.setThreadPolicy(
            StrictMode.ThreadPolicy.Builder().detectDiskReads().detectDiskWrites().detectNetwork()
                .penaltyListener(writer) { v ->
                    val ours = v.stackTrace.filter { it.className.startsWith("com.osama.xtreamtv") }.take(3)
                    // Android's own work, and the app's start-up marks, are not ours to fix.
                    if (ours.isEmpty()) return@penaltyListener
                    val place = ours.joinToString(" < ") { it.className.substringAfterLast('.') + "." + it.methodName + ":" + it.lineNumber }
                    val kind = v.javaClass.simpleName.removeSuffix("Violation")
                    if (seen.add("$kind $place")) Log.i("GlintStrict", "$kind at $place")
                }.build(),
        )
    }

    private fun leaks() {
        // Watching only: no memory picture (read inside the app it needs more memory than the TV gives it), no notes on screen.
        LeakCanary.config = LeakCanary.config.copy(dumpHeap = false, eventListeners = emptyList())
        LeakCanary.showLeakDisplayActivityLauncherIcon(false)
    }

    /** Asked by the walk at its end: what was closed and is still in memory after a clean-up, by name. */
    class Ask : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            Log.i("GlintLeak", "asked")
            Thread({
                runCatching {
                    // A closed screen may be held a few seconds by an animation or a picture still loading.
                    repeat(4) { Runtime.getRuntime().gc(); System.runFinalization(); Thread.sleep(3_000) }
                    val kept = AppWatcher.objectWatcher.retainedObjects.map { it.javaClass.name.substringAfterLast('.') }.groupingBy { it }.eachCount()
                    for ((name, n) in kept.entries.sortedByDescending { it.value }) Log.i("GlintLeak", "leak of $name ($n)")
                    Log.i("GlintLeak", "done: ${kept.size} leaks")
                }.onFailure { Log.i("GlintLeak", "done: could not look, ${it.javaClass.simpleName}") }
            }, "glint-leaks").start()
        }
    }

    override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) = null
    override fun getType(uri: Uri) = null
    override fun insert(uri: Uri, v: ContentValues?) = null
    override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
}
