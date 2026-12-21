package com.osama.xtreamtv

import android.content.Context
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.GZIPOutputStream

/**
 * What the family dashboard may ask of this TV (step 2 of the light TV plan; owner, 21 Dec): three switches that can
 * only make it calmer, and its full report. Nothing is fetched for it: the answer to the TV's own daily line and match
 * report carries the whole list of switches that are on, and the number of an open request.
 *
 * Only the names below are known; anything else in an answer is passed over. No address, command or text is ever taken
 * from it. The playlist, the login, what is watched, My list and watch progress are never touched.
 */
object FamilySwitches {
    /** The library stops filling in details in the background; the daily update of new titles still runs. */
    const val PAUSE = "pause_background"
    /** A weak TV: Look's Light, fewer saved posters, no moving previews. */
    const val LIGHT = "light_mode"
    /** The full report once a day, until the time given with it. */
    const val DETAILED = "detailed_reports"
    private val KNOWN = setOf(PAUSE, LIGHT, DETAILED)

    // In the app's main settings file, which every start reads anyway: no further file for the first screen to wait for.
    private const val FILE = "xtream"
    private const val KEY = "family_switches"

    /** What an answer says: the switches that are on (with their end, 0 = none), and the open request. */
    internal class Answer(val set: Map<String, Long>, val ask: String?)

    /** Plain; unit tested. Null when the text is not such an answer: the TV then keeps what it has. */
    internal fun parse(text: String?): Answer? = runCatching {
        val o = JSONObject(text ?: return null)
        val a = o.optJSONArray("set") ?: return null
        val set = LinkedHashMap<String, Long>()
        for (i in 0 until a.length()) {
            val s = a.optJSONObject(i) ?: continue
            val name = s.optString("name")
            if (name in KNOWN) set[name] = s.optLong("until", 0L).coerceAtLeast(0L)
        }
        Answer(set, (if (o.isNull("ask")) "" else o.optString("ask")).takeIf { ASK.matches(it) })
    }.getOrNull()
    private val ASK = Regex("[A-Za-z0-9_-]{1,64}")

    /** Plain; unit tested. */
    internal fun isOn(set: Map<String, Long>, name: String, now: Long): Boolean = set[name]?.let { it == 0L || now < it } ?: false

    /** What acts now; null until read. */
    @Volatile private var applied: Map<String, Long>? = null
    private lateinit var app: Context

    fun init(context: Context) { app = context.applicationContext }

    private fun sp() = app.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private fun decode(text: String?): Map<String, Long> = parse(text)?.set ?: emptyMap()

    fun on(name: String): Boolean {
        if (!::app.isInitialized) return false
        val set = applied ?: decode(sp().getString(KEY, null)).also { applied = it }
        return set.isNotEmpty() && isOn(set, name, System.currentTimeMillis())
    }

    /** The names acting now, for the TV's reports ("on since" on the dashboard is only said once the TV says so). */
    fun names(): JSONArray = JSONArray(KNOWN.filter { on(it) })

    /** An answer to a report of this TV (200 and 429 only), on the thread that sent it. */
    fun answered(text: String) {
        val a = parse(text) ?: return
        val now = JSONObject().put("set", JSONArray(a.set.map { (n, u) -> JSONObject().put("name", n).apply { if (u > 0) put("until", u) } })).toString()
        if (now != sp().getString(KEY, null)) {
            sp().edit().putString(KEY, now).apply()
            Diag.log("family", "switches from the dashboard: ${a.set.keys.joinToString(", ").ifEmpty { "none" }}")
        }
        settle()
        FullReport.asked(app, a.ask)
    }

    /** The newest list acts from now on, unless something is playing: then when it is over. */
    fun settle() {
        if (!::app.isInitialized) return
        if (RatingsFill.playerIsOpen || LibraryUpdate.livePlaying) return
        // With no family code, or both reports off, the dashboard could never switch anything back: nothing stays on.
        if (!sp().contains(KEY)) { applied = emptyMap(); return }
        if (LibraryCode.saved(app) == null || (!FamilyReports.on && !LibraryUpdate.shareOn(app))) {
            sp().edit().remove(KEY).apply()
            applied = emptyMap()
            return
        }
        applied = decode(sp().getString(KEY, null))
    }
}

/**
 * This TV's full report to the family dashboard (owner, 21 Dec: "like the share report do, so we can fix the issues from
 * the different devices"): the very text of Settings > Share report ([Diag.fullReport]), packed. It goes when the
 * dashboard asks, once a day while "detailed reports" is on, and once about three days after an update.
 *
 * The keeper cannot look through it, so the TV does: every line is cleaned again, then searched for every saved login,
 * server and code, as they are and as they look in an address. One found: nothing is sent.
 */
object FullReport {
    internal const val MAX_BYTES = 512 * 1024
    private const val AFTER_UPDATE_MS = 3 * 86_400_000L
    private const val AGAIN_MS = 15 * 60_000L
    private const val PREFS = "family_problems"
    private val busy = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var triedAt = 0L

    private fun sp(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun utcDay(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())
    private fun version() = LibraryUpdate.appVersion(BuildConfig.VERSION_NAME)

    /** The dashboard's open request, repeated in each answer until it is answered. */
    fun asked(app: Context, number: String?) {
        if (number != null && number != sp(app).getString("full_done", null) && number != sp(app).getString("full_ask", null)) {
            sp(app).edit().putString("full_ask", number).apply()
            triedAt = 0L
        }
        maybe(app)
    }

    /** Plain; unit tested: why a report is due now ("daily", "update" or the request's number), or null. */
    internal fun due(ask: String?, detailed: Boolean, today: String, dailyDone: String?, sinceVersion: Long, now: Long, version: String, updateDone: String?): String? = when {
        ask != null -> ask
        detailed && dailyDone != today -> "daily"
        sinceVersion > 0 && now - sinceVersion >= AFTER_UPDATE_MS && updateDone != version -> "update"
        else -> null
    }

    /** At any chance (a page opened, an answer came): sends the report that is due, in the background, never beside a video. */
    fun maybe(app: Context) {
        val now = SystemClock.elapsedRealtime()
        if (triedAt != 0L && now - triedAt < AGAIN_MS) return
        if (!FamilyReports.on || RatingsFill.playerIsOpen || LibraryUpdate.livePlaying) return
        if (!busy.compareAndSet(false, true)) return
        Thread({
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                val code = LibraryCode.saved(app)
                val server = LibraryCode.server(app)
                if (code != null && server.isNotEmpty()) {
                    val p = sp(app)
                    if (p.getString("full_version", null) != version())
                        p.edit().putString("full_version", version()).putLong("full_version_at", System.currentTimeMillis()).apply()
                    val why = due(p.getString("full_ask", null), FamilySwitches.on(FamilySwitches.DETAILED), utcDay(), p.getString("full_daily", null),
                        p.getLong("full_version_at", 0L), System.currentTimeMillis(), version(), p.getString("full_update", null))
                    if (why != null) { triedAt = now; HeavyGate.run("full report") { send(app, server, code, why) } }
                }
            } catch (t: Throwable) {
                Diag.log("family", "full report: ${t.javaClass.simpleName}")
            } finally { busy.set(false) }
        }, "full-report").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
    }

    private fun send(app: Context, server: String, code: String, why: String) {
        val secrets = Diag.secretsForReports()
        val text = ready(Diag.fullReport(), secrets)
        if (text == null) {
            // Never tried again with this request: the same text would hold it again.
            Diag.log("family", "full report not sent: a saved login was found in it")
            done(app, why)
            return
        }
        val packed = pack(text, MAX_BYTES)
        val status = LibraryFetch.postFullReport(server, code, packed, LibraryUpdate.tvCode(app), why, version())
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintProblems", "full report ($why): answer $status, ${text.length / 1024} KB, packed ${packed.size / 1024} KB")
        when (status) {
            200, 409 -> { done(app, why); Diag.log("family", "full report ${if (status == 200) "sent" else "not needed"}, ${packed.size / 1024} KB") }
            410 -> LibraryUpdate.removedByFamily(app)
            0, 429, in 500..599 -> Unit   // tried again at a later chance
            else -> { done(app, why); Diag.log("family", "full report refused (answer $status)") }
        }
    }

    private fun done(app: Context, why: String) {
        val e = sp(app).edit()
        when (why) {
            "daily" -> e.putString("full_daily", utcDay())
            "update" -> e.putString("full_update", version())
            else -> e.putString("full_done", why).remove("full_ask")
        }
        e.apply()
    }

    /** Each line cleaned again, then searched; null when something private is still in it. Plain; unit tested. */
    internal fun ready(text: String, secrets: List<String>): String? {
        val out = StringBuilder(text.length)
        for (line in text.lineSequence()) out.append(Redact.clean(line, secrets)).append('\n')
        val s = out.toString()
        return if (holds(s, secrets)) null else s
    }

    /** One of [secrets] in [text], as it is or as an address writes it (one letter or two could be anything). Plain; unit tested. */
    internal fun holds(text: String, secrets: List<String>): Boolean = secrets.filter { it.length >= 3 }.any { s ->
        val web = java.net.URLEncoder.encode(s, "UTF-8")
        listOf(s, web, web.replace("+", "%20")).distinct().any { text.contains(it, ignoreCase = true) }
    }

    /** Packed within [max]: a report that is too long loses its oldest entries, and says so. Plain; unit tested. */
    internal fun pack(text: String, max: Int): ByteArray {
        fun gz(t: String) = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(t.toByteArray(Charsets.UTF_8)) } }.toByteArray()
        var packed = gz(text)
        if (packed.size <= max) return packed
        val lines = text.lines()
        val first = lines.indexOfFirst { ENTRY.containsMatchIn(it) }.let { if (it < 0) lines.size else it }
        val head = lines.subList(0, first)
        var entries = lines.subList(first, lines.size)
        var dropped = 0
        while (packed.size > max && entries.isNotEmpty()) {
            val n = (entries.size / 5).coerceAtLeast(1)
            entries = entries.subList(n, entries.size)
            dropped += n
            packed = gz((head + "($dropped older entries left out: the report was too long)" + entries).joinToString("\n"))
        }
        return packed
    }
    private val ENTRY = Regex("^#\\d+\\s")
}
