package com.osama.xtreamtv

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors

/**
 * Problem reports to the family dashboard (plan r10; owner 27 Nov and 2 Dec "Yes, agree"; keeper side built 4 Dec).
 *
 * A TV with the family library code sends, to `<library>/<folder>/updates/problem`:
 * - at once: a crash (kept when Android ends the app, sent at the next start), a freeze (the screen not answering
 *   for over 5 s), a problem marked with OK ("Report a problem");
 * - once a day: yesterday's counts (crashes, freezes, stalls, lists, channels and videos that failed) and health.
 *
 * With each: TV model, Android, Glint version, the TV's nickname, and the parts A–E and G of the agreed list
 * (why Android closed Glint, the last 20 pages and keys, the background job, memory, list sizes, the connection).
 * Never logins, addresses, keys, the library code, playlist/category/channel names, or what was watched or searched;
 * titles only when this TV's "Include titles" is on. Every text passes through [Redact] here, and again on the keeper.
 *
 * Switch: Settings > Help and about > Problem report > "Send problems to the family dashboard", ON by default,
 * shown only with a family library code. At most 5 sends a UTC day (the keeper's limit too); a report that could
 * not go is kept (at most [QUEUE_MAX], 2 days) and tried at the next chance.
 */
object FamilyReports {
    private const val PREFS = "family_problems"
    private const val QUEUE_MAX = 12
    private const val DAY_LIMIT = 5
    private const val KEEP_MS = 2 * 86_400_000L
    private const val STEPS = 20
    private const val BODY_MAX = 15 * 1024
    private const val MARK_WAIT_MS = 20_000L
    private const val CLEARED = "cleared"

    private lateinit var app: Application
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "family-reports").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val sp get() = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val steps = ArrayDeque<String>()
    @Volatile private var drops = 0
    @Volatile private var lastFlushAt = 0L

    /** The switch (Settings). On by default. */
    var on: Boolean
        get() = ::app.isInitialized && sp.getBoolean("on", true)
        set(value) { sp.edit().putBoolean("on", value).apply() }

    /** Shown in Settings only on a TV with the family library code. */
    fun available(c: Context): Boolean = LibraryCode.saved(c) != null

    fun init(application: Application) {
        app = application
        // Android 11+: why the last run ended (A). Read once, off the screen's thread, then whatever waits is sent.
        io.execute {
            runCatching { lastExit() }
            rollDay()
        }
        main.postDelayed({ flush() }, 30_000)
    }

    // ---- What happens on the TV ----

    /** A page opened or a key pressed (B): page names and arrows only, never titles. */
    fun step(what: String) {
        synchronized(steps) {
            if (steps.lastOrNull() == what && what !in KEYS) return   // the same page twice in a row: once
            steps.addLast(what.take(40))
            while (steps.size > STEPS) steps.removeFirst()
        }
    }
    private val KEYS = setOf("Up", "Down", "Left", "Right", "OK", "Back")

    fun dropped() { drops++ }

    /** Counted for the daily line: crashes, freezes, stalls, lists_failed, live_failed, video_failed. */
    fun count(what: String) {
        if (!::app.isInitialized) return
        io.execute { rollDay(); bump(what) }
    }

    private fun bump(what: String, commit: Boolean = false) {
        val c = counts()
        c.put(what, c.optInt(what, 0) + 1)
        val e = sp.edit().putString("counts", c.toString())
        if (commit) e.commit() else e.apply()
    }

    /** The highest memory seen today, in MB (from Diag's 2-minute sample). */
    fun memory(appMb: Long) {
        if (!::app.isInitialized) return
        io.execute { rollDay(); if (appMb > sp.getLong("mem_peak", 0)) sp.edit().putLong("mem_peak", appMb).apply() }
    }

    /** How long Home took to show at this start, in ms (each of the day's starts: its middle and its slowest go in the daily line). */
    fun started(ms: Long) {
        if (!::app.isInitialized) return
        io.execute {
            rollDay()
            val all = (sp.getString("home_all", "").orEmpty().split(',').filter { it.isNotEmpty() } + ms.toString()).takeLast(40)
            sp.edit().putString("home_all", all.joinToString(",")).apply { if (sp.getLong("start_ms", 0) == 0L) putLong("start_ms", ms) }.apply()
        }
    }

    /** The screen stood still for [ms]. */
    fun stopped(ms: Long, counts: Boolean) {
        if (!::app.isInitialized) return
        io.execute { rollDay(); if (counts) bump("stalls"); if (ms > sp.getLong("stop_max", 0)) sp.edit().putLong("stop_max", ms).apply() }
    }

    /** The middle of the day's starts (the lower one of two), or null. Plain; unit tested. */
    internal fun middle(all: List<Long>): Long? = all.sorted().let { if (it.isEmpty()) null else it[(it.size - 1) / 2] }

    /** From the crash handler, on the crashing thread: kept at once (commit), sent at the next start. */
    fun crash(error: Throwable, screen: String) {
        if (!::app.isInitialized) return
        runCatching {
            val body = problemBody("crash", System.currentTimeMillis(), sig(error), error.message.orEmpty(), stackOf(error), screen = screen)
            enqueue("crash", body, commit = true)
            bump("crashes", commit = true)
        }
    }

    /** From Diag's watchdog: the screen did not answer for [ms] (over 5 s); [stack] read while it was stuck. */
    fun freeze(ms: Long, screen: String, stack: Array<StackTraceElement>?) {
        if (!::app.isInitialized) return
        val at = System.currentTimeMillis()
        io.execute {
            rollDay()
            bump("freezes")
            val body = problemBody("freeze", at, "freeze@$screen", "", stack?.let { stackLines(it.toList(), null) }.orEmpty(), freezeMs = ms, screen = screen)
            enqueue("freeze", body)
            flushNow()
        }
    }

    /** From Diag at a start: the last run froze on [screen] and never answered again. Android's own word on it comes first. */
    fun frozenLastTime(at: Long, screen: String, where: String) {
        if (!::app.isInitialized) return
        io.execute {
            if (anrTold) return@execute
            bump("freezes")
            enqueue("freeze", problemBody("freeze", at, "freeze@$screen", "Glint was closed before it answered again", where, freezeMs = 5_000, screen = screen))
        }
    }
    private var anrTold = false   // (io thread only)

    @Volatile private var markAt = 0L
    @Volatile private var markScreen = ""
    @Volatile private var markType: String? = null

    /** "Report a problem" pressed: sent after the reason is picked (or [MARK_WAIT_MS] later without one). */
    fun marked(screen: String) {
        if (!::app.isInitialized) return
        markAt = System.currentTimeMillis()
        markScreen = screen
        markType = null
        main.removeCallbacks(sendMark)
        main.postDelayed(sendMark, MARK_WAIT_MS)
    }

    fun markReason(type: String) {
        if (markAt == 0L) return
        markType = type
        main.removeCallbacks(sendMark)
        main.post(sendMark)
    }

    private val sendMark = Runnable {
        val at = markAt
        if (at == 0L) return@Runnable
        markAt = 0L
        val screen = markScreen
        val type = markType.orEmpty()
        io.execute {
            val body = problemBody("marked", at, screen, type, "", screen = screen)
            enqueue("marked", body)
            flushNow()
        }
    }

    // ---- What is on screen (F and the title) ----

    /** A copy of what the player is playing (part F); no address, no name. */
    class Video(val kind: String, val container: String?, val codec: String?, val audio: String?, val w: Int?, val h: Int?,
                val fps: Double?, val kbps: Int?, val posS: Long?, val error: String?)

    @Volatile private var video: Video? = null
    @Volatile private var videoAt = 0L
    @Volatile private var titleScreen: String? = null
    @Volatile private var titleName: String? = null

    /** The player hands its facts over as they change; null when it closes. */
    fun video(v: Video?) { video = v; videoAt = System.currentTimeMillis() }

    /** The film or series on [screen] (a channel's name is never given); sent only with "Include titles". */
    fun title(screen: String, name: String?) { titleScreen = screen; titleName = name?.takeIf { it.isNotBlank() } }

    private fun videoPart(v: Video): JSONObject = JSONObject().put("kind", v.kind).apply {
        v.container?.let { put("container", it) }; v.codec?.let { put("codec", it) }; v.audio?.let { put("audio", it) }
        v.w?.let { put("w", it) }; v.h?.let { put("h", it) }; v.fps?.let { put("fps", Math.round(it * 1000) / 1000.0) }
        v.kbps?.let { put("kbps", it) }; v.posS?.let { put("pos_s", it) }; v.error?.let { put("error", it) }
    }

    // ---- Sending ----

    /** Sends what waits (and yesterday's daily line), at most once a minute unless something new came. */
    fun flush() {
        if (!::app.isInitialized) return
        val now = SystemClock.elapsedRealtime()
        if (lastFlushAt != 0L && now - lastFlushAt < 60_000) return
        lastFlushAt = now
        io.execute { runCatching { FamilySwitches.settle() }; flushNow(); runCatching { FullReport.maybe(app) } }
    }

    private fun flushNow() {
        rollDay()
        val code = LibraryCode.saved(app)
        val server = LibraryCode.server(app)
        val queue = queue().filter { System.currentTimeMillis() - it.optLong("at", 0) < KEEP_MS }
        if (!on || code == null || server.isEmpty()) { saveQueue(queue); return }
        val kept = mutableListOf<JSONObject>()
        for (item in queue) {
            // "cleared" (owner, 15 Dec): not one of the day's 5, and nothing is stored for it.
            if (item.optString("kind") == CLEARED) {
                val status = LibraryFetch.postProblem(server, code, item.optString("body"))
                if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintProblems", "$CLEARED: answer $status")
                if (status == 410) { LibraryUpdate.removedByFamily(app); kept.clear(); break }
                if (clearedTriesAgain(status)) kept += item
                continue
            }
            if (sentToday() >= DAY_LIMIT) { kept += item; continue }
            // The daily line says which switches act, and its answer brings the dashboard's list (FamilySwitches).
            val daily = item.optString("kind") == "daily"
            val body = item.optString("body").let { b -> if (daily) runCatching { JSONObject(b).put("sw", FamilySwitches.names()).toString() }.getOrDefault(b) else b }
            val status = LibraryFetch.postProblem(server, code, body, if (daily) { text -> FamilySwitches.answered(text) } else null)
            if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintProblems", "${item.optString("kind")}: answer $status")
            when {
                status == 200 -> countSent()
                status == 429 -> { countSent(full = true); kept += item }
                status == 410 -> { LibraryUpdate.removedByFamily(app); kept.clear(); break }
                // Not this format, too big, family full: never again.
                status == 400 || status == 413 || status == 403 -> Diag.log("family", "a problem report was refused (answer $status)")
                // No answer, a server fault, or a keeper without this address yet (404/405, 4 Dec): kept, tried again later.
                else -> kept += item
            }
        }
        saveQueue(kept)
    }

    /**
     * "Share, then clear" reached Sent (owner, 15 Dec, "Only if it clears"): this TV's reports go from the family
     * dashboard too. The problems still waiting here were in the shared report, so they are not sent after it;
     * the daily line stays. Nothing is sent with the switch off or without a family code.
     */
    fun cleared() {
        if (!::app.isInitialized) return
        io.execute {
            if (!on || LibraryCode.saved(app) == null) return@execute
            val at = System.currentTimeMillis()
            synchronized(this) {
                val keep = queue().filter { it.optString("kind") == "daily" } +
                    JSONObject().put("kind", CLEARED).put("at", at)
                        .put("body", JSONObject().put("v", 1).put("id", LibraryUpdate.tvCode(app)).put("kind", CLEARED).put("at", at).toString())
                saveQueue(keep)
            }
            flushNow()
        }
    }

    /** A "cleared" note is tried again only when the library could not be reached or had a fault; an older keeper (400) never gets it again. */
    internal fun clearedTriesAgain(status: Int): Boolean = status == 0 || status in 500..599

    private fun utcDay(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())
    private fun localDay(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    private fun sentToday(): Int = if (sp.getString("sent_day", "") == utcDay()) sp.getInt("sent_n", 0) else 0
    private fun countSent(full: Boolean = false) {
        sp.edit().putString("sent_day", utcDay()).putInt("sent_n", if (full) DAY_LIMIT else sentToday() + 1).apply()
    }

    private fun queue(): List<JSONObject> = runCatching {
        val a = JSONArray(sp.getString("queue", "[]"))
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    }.getOrDefault(emptyList())

    private fun saveQueue(items: List<JSONObject>) {
        sp.edit().putString("queue", JSONArray(items.takeLast(QUEUE_MAX)).toString()).commit()
    }

    @Synchronized
    private fun enqueue(kind: String, body: String, commit: Boolean = false) {
        val items = queue() + JSONObject().put("kind", kind).put("at", System.currentTimeMillis()).put("body", body)
        // The newest are kept; a daily line is never pushed out by problems.
        val keep = items.filter { it.optString("kind") == "daily" }.takeLast(4) + items.filter { it.optString("kind") != "daily" }.takeLast(QUEUE_MAX - 2)
        val e = sp.edit().putString("queue", JSONArray(keep.sortedBy { it.optLong("at") }).toString())
        if (commit) e.commit() else e.apply()
    }

    private fun counts(): JSONObject = runCatching { JSONObject(sp.getString("counts", "{}")) }.getOrDefault(JSONObject())

    /** A new day on the TV: the last day's daily line joins the queue and the counts start again. */
    @Synchronized
    private fun rollDay() {
        val today = localDay()
        val day = sp.getString("day", null)
        // An update in the middle of a day closes that day's line for the old version: before and after can be compared (21 Dec).
        val version = LibraryUpdate.appVersion(BuildConfig.VERSION_NAME)
        val was = sp.getString("counts_app", null)
        if (day == today && was == version) return
        if (day == today && was == null) { sp.edit().putString("counts_app", version).apply(); return }
        if (day != null) {
            val health = JSONObject()
            sp.getLong("start_ms", 0).takeIf { it > 0 }?.let { health.put("start_ms", it) }
            val homes = sp.getString("home_all", "").orEmpty().split(',').mapNotNull { it.toLongOrNull() }
            middle(homes)?.let { health.put("home_ms", it.coerceAtMost(600_000)) }
            homes.maxOrNull()?.let { health.put("home_max_ms", it.coerceAtMost(600_000)) }
            sp.getLong("stop_max", 0).takeIf { it > 0 }?.let { health.put("stop_max_ms", it.coerceAtMost(600_000)) }
            sp.getLong("mem_peak", 0).takeIf { it > 0 }?.let { health.put("mem_peak_mb", it) }
            runCatching { StorageUse.freeBytes(app) / 1_048_576 }.getOrNull()?.takeIf { it >= 0 }?.let { health.put("free_mb", it) }
            runCatching { StorageUse.parts(app).sumOf { it.bytes } / 1_048_576 }.getOrNull()?.let { health.put("app_mb", it) }
            runCatching { app.getDatabasePath("titles.db").length() / 1_048_576 }.getOrNull()?.let { health.put("library_mb", it) }
            val c = counts()
            val zero = JSONObject()
            for (k in COUNTS) zero.put(k, c.optInt(k, 0))
            enqueue("daily", dailyBody(day, zero, health, was ?: version))
        }
        sp.edit().putString("day", today).putString("counts", "{}").putLong("start_ms", 0).putLong("mem_peak", 0)
            .putString("counts_app", version).remove("home_all").remove("stop_max").apply()
    }
    private val COUNTS = listOf("crashes", "freezes", "stalls", "lists_failed", "live_failed", "video_failed")

    // ---- Android's reason for the last end (A) ----

    private fun lastExit() {
        if (Build.VERSION.SDK_INT < 30) return
        val am = app.getSystemService(android.app.ActivityManager::class.java) ?: return
        val info = am.getHistoricalProcessExitReasons(app.packageName, 0, 1).firstOrNull() ?: return
        val seen = sp.getLong("exit_seen", 0)
        sp.edit().putLong("exit_seen", info.timestamp).apply()
        if (seen == 0L || info.timestamp <= seen) return   // the first run of this feature: nothing old is sent
        val reason = exitWord(info.reason)
        val exit = JSONObject().put("reason", reason).put("desc", clean(info.description.orEmpty(), 200)).put("at", info.timestamp)
        when (info.reason) {
            // A Java crash was kept by the crash handler: it gets the reason too.
            android.app.ApplicationExitInfo.REASON_CRASH -> attachExit(exit)
            android.app.ApplicationExitInfo.REASON_ANR -> {
                bump("freezes")
                anrTold = true
                enqueue("freeze", problemBody("freeze", info.timestamp, "anr@${lastScreen()}", "Android said Glint was not answering", "", exit = exit, screen = lastScreen()))
            }
            android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> {
                bump("crashes")
                enqueue("crash", problemBody("crash", info.timestamp, "native@${lastScreen()}", "", "", exit = exit, screen = lastScreen()))
            }
            else -> Unit   // low memory, closed by the user or by an update: not a problem of its own
        }
    }

    private fun lastScreen(): String = app.getSharedPreferences("xtream", Context.MODE_PRIVATE).getString("diag_last_screen", "?") ?: "?"

    private fun attachExit(exit: JSONObject) {
        val items = queue()
        val crash = items.lastOrNull { it.optString("kind") == "crash" } ?: return
        runCatching {
            val body = JSONObject(crash.optString("body"))
            val parts = body.optJSONObject("parts") ?: JSONObject().also { body.put("parts", it) }
            if (!parts.has("exit")) { parts.put("exit", exit); crash.put("body", body.toString()); saveQueue(items) }
        }
    }

    internal fun exitWord(reason: Int): String = when (reason) {
        1 -> "EXIT_SELF"; 2 -> "SIGNALED"; 3 -> "LOW_MEMORY"; 4 -> "CRASH"; 5 -> "CRASH_NATIVE"; 6 -> "ANR"
        7 -> "INITIALIZATION_FAILURE"; 8 -> "PERMISSION_CHANGE"; 9 -> "EXCESSIVE_RESOURCE_USAGE"; 10 -> "USER_REQUESTED"
        11 -> "USER_STOPPED"; 12 -> "DEPENDENCY_DIED"; 13 -> "OTHER"; 14 -> "FREEZER"; 15 -> "PACKAGE_STATE_CHANGE"; 16 -> "PACKAGE_UPDATED"
        else -> "UNKNOWN"
    }

    // ---- The body (format v1, keeper problems.js) ----

    private fun tv(): JSONObject {
        val nick = LibraryUpdate.nick(app).take(24)
        return JSONObject().put("model", Build.MODEL.orEmpty().take(40)).put("android", Build.VERSION.RELEASE?.takeWhile { it.isDigit() }?.toIntOrNull() ?: Build.VERSION.SDK_INT)   // "11", as in the match report
            .put("app", LibraryUpdate.appVersion(BuildConfig.VERSION_NAME)).apply { if (nick.isNotBlank()) put("nick", clean(nick, 24)) }
    }

    private fun head(kind: String, at: Long): JSONObject = JSONObject().put("v", 1).put("id", LibraryUpdate.tvCode(app)).put("kind", kind)
        .put("at", at).put("tv", tv()).put("titles", Diag.includeTitles)

    private fun problemBody(
        kind: String, at: Long, sig: String, text: String, stack: String,
        freezeMs: Long = 0, exit: JSONObject? = null, screen: String,
    ): String {
        val parts = JSONObject()
        exit?.let { parts.put("exit", it) }
        parts.put("steps", JSONArray(synchronized(steps) { steps.toList() }.map { clean(it, 40) }))
        HeavyGate.running?.let { parts.put("job", clean(it, 60)) }
        runCatching { parts.put("mem", memoryPart()) }
        runCatching { lists()?.let { parts.put("lists", it) } }
        runCatching { parts.put("net", netPart()) }
        // The player's facts while it is open (or when it was the last page before a crash).
        video?.takeIf { screen == "Player" || System.currentTimeMillis() - videoAt < 60_000 }?.let { runCatching { parts.put("video", videoPart(it)) } }
        val o = head(kind, at).put("sig", clean(sig, 160))
        if (Diag.includeTitles && titleScreen == screen) titleName?.let { o.put("title", clean(it, 120)) }
        if (text.isNotBlank()) o.put("text", clean(text, 300))
        if (stack.isNotBlank()) o.put("stack", clean(stack, 4000))
        if (freezeMs > 0) o.put("freeze_ms", freezeMs)
        o.put("parts", parts)
        return fit(o, screen)
    }

    private fun dailyBody(day: String, counts: JSONObject, health: JSONObject, version: String): String =
        head("daily", System.currentTimeMillis()).also { it.optJSONObject("tv")?.put("app", version) }   // the version these counts belong to
            .put("day", day).put("counts", counts).put("health", health).toString()

    /** Within the keeper's 16 KB: the stack is shortened first, then the steps go. */
    private fun fit(o: JSONObject, screen: String): String {
        var s = o.toString()
        while (s.toByteArray().size > BODY_MAX && o.optString("stack").length > 200) {
            o.put("stack", o.optString("stack").let { it.take(it.length / 2) })
            s = o.toString()
        }
        if (s.toByteArray().size > BODY_MAX) { o.optJSONObject("parts")?.remove("steps"); s = o.toString() }
        if (s.toByteArray().size > BODY_MAX) s = head(o.optString("kind"), o.optLong("at")).put("sig", o.optString("sig")).toString()
        return s
    }

    private fun memoryPart(): JSONObject {
        val rt = Runtime.getRuntime()
        val am = app.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val info = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        return JSONObject().put("java_mb", (rt.totalMemory() - rt.freeMemory()) / 1_048_576)
            .put("native_mb", android.os.Debug.getNativeHeapAllocatedSize() / 1_048_576)
            .put("total_mb", info.totalMem / 1_048_576)
            .put("free_mb", (StorageUse.freeBytes(app) / 1_048_576).coerceAtLeast(0))
    }

    /** Numbers only (E): how big the playlist's lists are. */
    private fun lists(): JSONObject? {
        val c = Session.streamCache
        val live = c["LIVE:__all__"]?.size
        val movies = c["MOVIE:__all__"]?.size
        val series = c["SERIES:__all__"]?.size
        if (live == null && movies == null && series == null) return null
        return JSONObject().apply { live?.let { put("live", it) }; movies?.let { put("movies", it) }; series?.let { put("series", it) } }
    }

    private fun netPart(): JSONObject {
        val o = JSONObject().put("drops", drops)
        val cm = app.getSystemService(android.net.ConnectivityManager::class.java)
        val caps = if (Build.VERSION.SDK_INT >= 23) cm?.getNetworkCapabilities(cm.activeNetwork) else null
        val kind = when {
            caps == null -> "none"
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile"
            else -> "other"
        }
        o.put("kind", kind)
        caps?.linkDownstreamBandwidthKbps?.takeIf { it > 0 }?.let { o.put("mbps", it / 1000.0) }
        return o
    }

    private fun clean(text: String, max: Int): String = Redact.clean(text, Diag.secretsForReports()).take(max)

    // ---- Plain parts (unit tested) ----

    /** "IllegalStateException@PlayerActivity.onStop": the exception and the first frame of Glint's own code. */
    internal fun sig(error: Throwable): String {
        val root = generateSequence(error) { it.cause }.take(6).last()
        val frame = (error.stackTrace.firstOrNull { it.className.startsWith("com.osama.") } ?: root.stackTrace.firstOrNull { it.className.startsWith("com.osama.") }
            ?: error.stackTrace.firstOrNull())
        val where = frame?.let { "${it.className.substringAfterLast('.').substringBefore('$')}.${it.methodName}" } ?: "?"
        return "${error.javaClass.simpleName}@$where".take(160)
    }

    /** Glint's own lines first, then the rest; the causes after. */
    internal fun stackOf(error: Throwable): String {
        val out = StringBuilder()
        var e: Throwable? = error
        var depth = 0
        while (e != null && depth < 4) {
            if (depth > 0) out.append("Caused by ").append(e.javaClass.simpleName).append(": ").append(e.message.orEmpty().take(120)).append('\n')
            out.append(stackLines(e.stackTrace.toList(), 30))
            e = e.cause
            depth++
        }
        return out.toString().take(4000)
    }

    internal fun stackLines(frames: List<StackTraceElement>, max: Int?): String {
        fun line(f: StackTraceElement) = "${f.className.substringAfterLast('.')}.${f.methodName}(${f.fileName ?: "?"}:${f.lineNumber})"
        val ours = frames.filter { it.className.startsWith("com.osama.") }
        val rest = frames.filterNot { it.className.startsWith("com.osama.") }.take(8)
        val all = (ours + rest).let { if (max != null) it.take(max) else it.take(40) }
        return all.joinToString("\n", postfix = "\n") { line(it) }
    }

    /** Test builds only (PROBLEM broadcast): a marked problem now, and the queue sent at once. */
    fun sendForTests(what: String) {
        if (!BuildConfig.GLINT_TEST || !::app.isInitialized) return
        io.execute {
            when (what) {
                "daily" -> { sp.edit().putString("day", "2000-01-01").remove("sent_day").apply(); rollDay() }   // (and the day's limit starts again)
                "freeze" -> { bump("freezes"); enqueue("freeze", problemBody("freeze", System.currentTimeMillis(), "freeze@${Diag.screen}", "test", "", freezeMs = 5200, screen = Diag.screen)) }
                else -> enqueue("marked", problemBody("marked", System.currentTimeMillis(), Diag.screen, "Other", "", screen = Diag.screen))
            }
            android.util.Log.i("GlintProblems", "test $what queued; ${queue().size} waiting; ${sentToday()} sent today (UTC)")
            flushNow()
        }
    }
}
