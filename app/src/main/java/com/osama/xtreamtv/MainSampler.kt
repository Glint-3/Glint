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

    fun register(a: AppCompatActivity) {
        val sampler = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (!a.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return
                val main = a.mainLooper.thread
                val until = android.os.SystemClock.uptimeMillis() + i.getIntExtra("seconds", 12) * 1000L
                val page = a.javaClass.simpleName
                Thread {
                    val leaf = HashMap<String, Int>()
                    val chain = HashMap<String, Int>()
                    var busy = 0
                    var all = 0
                    while (android.os.SystemClock.uptimeMillis() < until) {
                        val st = main.stackTrace
                        all++
                        if (st.isNotEmpty() && st[0].methodName != "nativePollOnce") {
                            busy++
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
        val filter = android.content.IntentFilter("com.osama.xtreamtv.glinttest.SAMPLE")
        if (android.os.Build.VERSION.SDK_INT >= 33) a.registerReceiver(sampler, filter, Context.RECEIVER_EXPORTED) else a.registerReceiver(sampler, filter)
        a.lifecycle.addObserver(androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_DESTROY) runCatching { a.unregisterReceiver(sampler) } })
    }
}
