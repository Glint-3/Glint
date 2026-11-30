package com.osama.xtreamtv

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject

/**
 * "Remind me" in the TV guide (owner approved, 26 Nov answer 6): a quiet message on screen one minute
 * before a programme starts, only while Glint is open. Kept across restarts; past ones are dropped.
 */
object GuideReminders {

    data class Reminder(val channelId: String, val channel: String, val title: String, val start: Long)

    private const val BEFORE_SEC = 60L
    private val main = Handler(Looper.getMainLooper())
    private var app: Context? = null
    private val shown = HashSet<String>()

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("guide_sources", Context.MODE_PRIVATE)
    private fun now() = System.currentTimeMillis() / 1000
    private fun keyOf(r: Reminder) = "${r.channelId}@${r.start}"

    fun all(c: Context): List<Reminder> = runCatching {
        val a = JSONArray(prefs(c).getString("reminders", "[]"))
        (0 until a.length()).map { a.getJSONObject(it) }.map { o -> Reminder(o.getString("id"), o.optString("ch"), o.optString("t"), o.getLong("s")) }
    }.getOrDefault(emptyList()).filter { it.start > now() - 300 }

    private fun save(c: Context, list: List<Reminder>) {
        val a = JSONArray()
        for (r in list) a.put(JSONObject().put("id", r.channelId).put("ch", r.channel).put("t", r.title).put("s", r.start))
        prefs(c).edit().putString("reminders", a.toString()).apply()
    }

    fun isSet(c: Context, channelId: String, start: Long) = all(c).any { it.channelId == channelId && it.start == start }

    /** Set or clear a reminder; true when it is now set. */
    fun toggle(c: Context, r: Reminder): Boolean {
        val list = all(c)
        val on = list.none { it.channelId == r.channelId && it.start == r.start }
        save(c, if (on) list + r else list.filterNot { it.channelId == r.channelId && it.start == r.start })
        return on
    }

    /** From the app's start: a look every 20 seconds while the app runs. */
    fun init(context: Context) {
        app = context.applicationContext
        main.removeCallbacks(tick)
        main.postDelayed(tick, 20_000)
    }

    private val tick = object : Runnable {
        override fun run() {
            val c = app ?: return
            runCatching {
                val t = now()
                for (r in all(c)) {
                    if (r.start - t in 0..BEFORE_SEC && shown.add(keyOf(r))) {
                        val a = PhonePanel.currentActivity()
                        if (a != null && !a.isFinishing) MessagePill.show(a, "In 1 minute: ${r.title}  ·  ${r.channel}", android.widget.Toast.LENGTH_LONG)
                    }
                }
            }
            main.postDelayed(this, 20_000)
        }
    }
}
