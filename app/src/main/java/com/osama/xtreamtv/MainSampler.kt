package com.osama.xtreamtv

import android.content.Context
import android.content.Intent
import androidx.appcompat.app.AppCompatActivity

/**
 * Glint test builds: what the screen's thread is busy with on a page.
 *   adb shell am broadcast -a com.osama.xtreamtv.glinttest.SAMPLE [--ei seconds 12]
 * Its stack every 6 ms, counted by the app's own function nearest the top and by the chain of the
 * app's functions; the busiest are logged under "GlintSample". Registered by Home and the Movies
 * and Series pages (the open page answers; a page behind it is stopped, so only one samples).
 */
object MainSampler {

    /**
     * Test builds (5 Dec, Home start on the TV): with `setprop debug.glint.startsample 1`, the screen's thread is
     * sampled from the app's first moment for 9 s (a broadcast reaches a busy start too late).
     */
    /** Home is shown: the start's sampling ends there (only the wait is counted). */
    @Volatile var startDone = false

    fun atLaunch() {
        if (!BuildConfig.GLINT_TEST) return
        val on = runCatching {
            Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, "debug.glint.startsample") == "1"
        }.getOrDefault(false)
        if (on) sample(android.os.Looper.getMainLooper().thread, "start", android.os.SystemClock.uptimeMillis() + 9_000L)
    }

    fun register(a: AppCompatActivity) {
        val sampler = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (!a.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return
                sample(a.mainLooper.thread, a.javaClass.simpleName, android.os.SystemClock.uptimeMillis() + i.getIntExtra("seconds", 12) * 1000L)
            }
        }
        val filter = android.content.IntentFilter("com.osama.xtreamtv.glinttest.SAMPLE")
        if (android.os.Build.VERSION.SDK_INT >= 33) a.registerReceiver(sampler, filter, Context.RECEIVER_EXPORTED) else a.registerReceiver(sampler, filter)
        a.lifecycle.addObserver(androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_DESTROY) runCatching { a.unregisterReceiver(sampler) } })
    }

    private fun sample(main: Thread, page: String, until: Long) {
                Thread {
                    val leaf = HashMap<String, Int>()
                    val chain = HashMap<String, Int>()
                    var busy = 0
                    var all = 0
                    // One busy stretch of about 50 ms or more (a slow frame): what it was doing, by the frame's stage.
                    val run = ArrayList<String>()
                    var longs = 0
                    val stages = setOf("performMeasure", "performLayout", "performDraw", "dispatchOnPreDraw", "doProcessInputEvents", "deliverInputEvent", "handleCallback", "dispatchMessage")
                    fun endRun() {
                        if (run.size >= 8 && longs++ < 40) android.util.Log.i("GlintSample", "long ${run.size * 6} ms: " +
                            run.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(4).joinToString(" ; ") { "${it.value}x ${it.key}" })
                        run.clear()
                    }
                    while (android.os.SystemClock.uptimeMillis() < until && !(page == "start" && startDone)) {
                        val st = main.stackTrace
                        all++
                        if (st.isEmpty() || st[0].methodName == "nativePollOnce") endRun()
                        if (st.isNotEmpty() && st[0].methodName != "nativePollOnce") {
                            busy++
                            val stage = st.firstOrNull { it.methodName in stages }?.methodName ?: "?"
                            val own = st.firstOrNull { it.className.startsWith("com.osama.xtreamtv") }?.let { it.className.substringAfterLast('.').take(24) + "." + it.methodName.take(24) + ":" + it.lineNumber }
                                ?: listOfNotNull(st.getOrNull(0), st.getOrNull(3), st.getOrNull(7)).joinToString(" < ", "(", ")") { it.className.substringAfterLast('.').take(20) + "." + it.methodName.take(20) }
                            run.add("$stage $own")
                            val ours = st.filter { it.className.startsWith("com.osama.xtreamtv") }
                            val top = st[0].className.substringAfterLast('.') + "." + st[0].methodName
                            val first = ours.firstOrNull()?.let { it.className.substringAfterLast('.') + "." + it.methodName + ":" + it.lineNumber } ?: "(system)"
                            leaf["$first <- $top"] = (leaf["$first <- $top"] ?: 0) + 1
                            val path = ours.take(4).reversed().joinToString(" > ") { it.className.substringAfterLast('.').take(22) + "." + it.methodName.take(22) }.ifEmpty { "(system) " + st.take(40).lastOrNull { f -> f.className.startsWith("android.view") || f.className.startsWith("androidx.recyclerview") }?.let { f -> f.className.substringAfterLast('.') + "." + f.methodName } }
                            chain[path] = (chain[path] ?: 0) + 1
                        }
                        Thread.sleep(6)
                    }
                    android.util.Log.i("GlintSample", "$page busy $busy of $all samples")
                    for ((k, v) in chain.entries.sortedByDescending { it.value }.take(16)) android.util.Log.i("GlintSample", "chain $v  $k")
                    for ((k, v) in leaf.entries.sortedByDescending { it.value }.take(16)) android.util.Log.i("GlintSample", "leaf $v  $k")
                }.start()
    }
}
