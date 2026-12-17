package com.osama.xtreamtv

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.UUID
import java.util.zip.GZIPInputStream

/**
 * The family library's daily updates on the TV (owner, 26 Nov: "the updates installed in the background";
 * plan: side-session notes library-tv-side-plan.md, reviewed by the main session 27 Nov).
 *
 * One run: the signed daily index (keeper/daily) -> the days after the last one taken (or after the day this
 * TV's library was built) -> each part downloaded and checked -> applied one whole day at a time -> the TV's
 * match counts sent for the family dashboard (when "Share match counts" is on).
 *
 * When: the screen comes on, once the playlist's lists are loaded (looked at each minute after the first; a run that
 * did not finish is tried again after 30 minutes, at most), and Android's job scheduler once a day while the TV sleeps. Never while a video or a live channel plays, never
 * during the first library download, Restore or Undo; at most once in 20 hours.
 * Logs counts and times only: never the code, the folder, an address, a name or a title.
 */
object LibraryUpdate {
    private const val PREFS = "library"
    private const val EVERY_MS = 20 * 3_600_000L
    /** How often an open app looks whether a run is due (a few reads of memory; a run itself is far rarer). */
    private const val LOOK_MS = 60_000L
    /** A run that did not finish the day is tried again no sooner than this. */
    internal const val RETRY_MS = 30 * 60_000L
    /** One of the two lists that never comes (a provider without series, or one that fails) is waited for this long. */
    internal const val ONE_LIST_MS = 10 * 60_000L
    private const val FIRST_MINUTE_MS = 60_000L
    private const val PIECE = 500
    private const val WAIT_MAX_MS = 10 * 60_000L
    const val JOB_ID = 0x61B0   // the daily job's fixed id (main's review: scheduled once, never reset)

    private val running = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var initAt = 0L
    @Volatile private var stopAsked = false
    /** The live screen's muted preview plays (LiveActivity tells it: main session's file). */
    @Volatile var livePlaying = false

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Called once from Ratings.init: the open-app checks and the sleeping-TV job. */
    fun init(app: Context) {
        initAt = SystemClock.elapsedRealtime()
        (app.applicationContext as? android.app.Application)?.let { LibraryNote.init(it) }
        val main = Handler(Looper.getMainLooper())
        val tick = object : Runnable {
            override fun run() {
                val now = SystemClock.elapsedRealtime()
                if (LibraryCode.saved(app) != null && due(app) && !running.get() && listsReady() && lookAgain(now, triedAt)) maybe(app, "open")
                main.postDelayed(this, LOOK_MS)
            }
        }
        main.postDelayed(tick, FIRST_MINUTE_MS + 5_000L)
        // A first download the TV stopped (L2): carried on after the first minute, as the daily update waits too.
        main.postDelayed({ runCatching { LibraryJob.resume(app) } }, FIRST_MINUTE_MS)
        runCatching { scheduleJob(app) }.onFailure { Diag.log("library", "daily job not scheduled: ${it.javaClass.simpleName}") }
    }

    /** The job is scheduled once (a fixed id, only when not pending: each start must not reset its 24 h). */
    private fun scheduleJob(app: Context) {
        val js = app.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
        val pending = if (Build.VERSION.SDK_INT >= 24) js.getPendingJob(JOB_ID) != null else js.allPendingJobs.any { it.id == JOB_ID }
        if (pending) return
        val info = JobInfo.Builder(JOB_ID, ComponentName(app, LibraryUpdateJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPersisted(true)
            .apply { if (Build.VERSION.SDK_INT >= 24) setPeriodic(24 * 3_600_000L, 6 * 3_600_000L) else setPeriodic(24 * 3_600_000L) }
            .build()
        js.schedule(info)
    }

    /** A chance to update (screen on, the open-app tick): starts its own thread when nothing stands in the way. */
    fun maybe(context: Context, reason: String) {
        val app = context.applicationContext
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintLibrary", "daily update: a chance ($reason)")
        if (running.get() || !ready(app, reason)) return
        Thread({ run(app, reason) }, "library-update").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
    }

    /** When a run with the playlist last started (elapsed time), 0 = not since Glint started. */
    @Volatile private var triedAt = 0L

    /** An open app's look: never tried, or long enough after the last try (plain; unit tested). */
    internal fun lookAgain(now: Long, tried: Long): Boolean = tried == 0L || now - tried >= RETRY_MS

    /**
     * The playlist's lists a run needs (plain; unit tested). Both, or the one that is there once the other has had
     * [ONE_LIST_MS] to come: a day must not be marked as taken with half the playlist, nor wait for ever.
     */
    internal fun listsReady(movies: List<*>?, series: List<*>?, sinceStart: Long): Boolean =
        !(movies.isNullOrEmpty() && series.isNullOrEmpty()) && ((movies != null && series != null) || sinceStart >= ONE_LIST_MS)

    private fun listsReady(): Boolean = listsReady(Session.streamCache["MOVIE:__all__"], Session.streamCache["SERIES:__all__"], SystemClock.elapsedRealtime() - initAt)

    private fun due(app: Context): Boolean = System.currentTimeMillis() - prefs(app).getLong("daily_ok_at", 0L) >= EVERY_MS

    /**
     * Someone is using the remote (owner's TV, 17 Dec: the update wrote for 3 to 5 minutes while Home was being
     * browsed, and Home stood still): a run waits for [QUIET_MS] without a key. Not for ever: a TV that is never left
     * alone with Glint open updates anyway once the last good update is [BEHIND_MS] old (plain; unit tested).
     */
    internal fun remoteInUse(upNow: Long, lastKey: Long, wallNow: Long, lastOk: Long): Boolean =
        lastKey > 0L && upNow - lastKey < QUIET_MS && lastOk > 0L && wallNow - lastOk < BEHIND_MS
    internal const val QUIET_MS = 5 * 60_000L
    internal const val BEHIND_MS = 3 * 24 * 3_600_000L

    /** A player is open (a film, an episode or Live): nothing runs then. */
    private fun playing() = RatingsFill.playerIsOpen || livePlaying

    private fun ready(app: Context, reason: String): Boolean {
        val why = whyNot(app, reason)
        // Test builds: which rule said no (emulator check, 27 Nov: a silent "no" could not be told apart).
        if (why != null && BuildConfig.GLINT_TEST) android.util.Log.i("GlintLibrary", "daily update ($reason): not now, $why")
        return why == null
    }

    /** The first rule that stops a run now, or null (plain words, logged in test builds only). */
    private fun whyNot(app: Context, reason: String): String? {
        if (LibraryCode.saved(app) == null) return "no family code"
        if (prefs(app).getInt("version", 0) <= 0) return "no library taken in"
        if (reason != "test" && !due(app)) return "done in the last 20 h"
        // An open app waits for its playlist (2 Dec, on the TV: a run without it brings facts only, sends no report and
        // took the open app's place for hours). Only the sleeping TV's job may run without.
        if (reason != "job" && reason != "test" && !listsReady()) return "the playlist is not loaded yet"
        if (reason != "job" && reason != "test" && SystemClock.elapsedRealtime() - initAt < FIRST_MINUTE_MS) return "first minute"
        val s = LibraryJob.state.step
        if (s == LibraryJob.Step.CHECKING || s == LibraryJob.Step.DOWNLOADING || s == LibraryJob.Step.TAKING_IN) return "library download running"
        if (playing()) return "a player is open"
        if (reason != "test" && remoteInUse(SystemClock.uptimeMillis(), Diag.lastKeyAt, System.currentTimeMillis(), prefs(app).getLong("daily_ok_at", 0L))) return "the remote is in use"
        return null
    }

    /** The job scheduler asks the run to stop (the TV woke, the network went): it stops between pieces. */
    fun stop() { stopAsked = true }

    /** One run, on the caller's thread (never the screen thread, never the TV's writer). True when it finished. */
    fun run(app: Context, reason: String): Boolean {
        // One run at a time (review 28 Nov: check-then-set let the job and a screen-on run start together).
        if (!running.compareAndSet(false, true)) return false
        if (!ready(app, reason)) { running.set(false); return false }
        if (listsReady()) triedAt = SystemClock.elapsedRealtime()   // before the network: a failure too waits its 30 minutes
        stopAsked = false
        yieldLeftMs = YIELD_PER_RUN_MS
        runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
        val began = SystemClock.uptimeMillis()
        val cpuBegan = SystemClock.currentThreadTimeMillis()
        // Each stage's time (main's review, 27 Nov: the minutes before the first part must be explained).
        val laps = LinkedHashMap<String, Long>()
        var lapAt = began
        fun lap(name: String) { val now = SystemClock.uptimeMillis(); laps[name] = now - lapAt; lapAt = now }
        try {
            val code = LibraryCode.saved(app) ?: return false
            val sp = prefs(app)
            val version = sp.getInt("version", 0)
            if (sp.getString("folder", null) != LibraryCode.folderOf(code)) {
                if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintLibrary", "daily update ($reason): not now, the library is of another code")
                return false
            }
            val server = LibraryCode.server(app)
            lap("guards")
            val index = LibraryFetch.dailyIndex(server, code, version)
            lap("index and seal")
            var days = LibraryFetch.daysToTake(index, sp.getString("daily_day", null))
            var taken = 0
            // The playlist's lists, when this run has them (an open app). A cold job has none: it brings the facts of
            // films the TV already holds and keeps the day for a run with the playlist (main's review, 27 Nov).
            val items = if (!listsReady()) emptyList() else listOfNotNull(Session.streamCache["MOVIE:__all__"], Session.streamCache["SERIES:__all__"]).flatten()
            val keys = if (items.isEmpty()) null else keysFor(app, items)
            lap("keys")
            var titles = 0
            val dir = File(LibraryFetch.dir(app.filesDir), "updates")
            dir.mkdirs()
            // Step C: a TV that is new or off for longer than the kept days takes the catch-up first (the latest state
            // of every title changed since the build), then only the days after it.
            val after = sp.getString("daily_day", null) ?: index.baseDay
            // Only with the playlist's keys (main's review): a cold job could not move the day, so it would take it again.
            var changed = false
            var from = after
            if (keys != null && LibraryFetch.needsCatchUp(index, after)) {
                val delta = LibraryFetch.deltaIndex(server, code, version)
                if (after == null || delta.asOf > after) {
                    // Four files at a time (owner, 27 Nov: one by one took 21 s over a phone hotspot, mostly waiting).
                    val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
                    val files = try {
                        delta.buckets.map { p ->
                            pool.submit<File> {
                                runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
                                val out = File(dir, "catchup-" + p.path.removePrefix("updates/").replace('/', '-'))
                                LibraryFetch.dailyPart(server, code, p, out, paused = { waitOrStop(); false }, cancelled = { stopAsked })
                                out
                            }
                        }.map { f -> try { f.get() } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e } }
                    } finally { pool.shutdownNow() }
                    lap("download catch-up")
                    titles += HeavyGate.run("library day") { applyDay(files, keys) }
                    lap("apply catch-up")
                    files.forEach { it.delete() }
                    if (keys != null) sp.edit().putString("daily_day", delta.asOf).apply()
                    days = index.days.filter { it.day > delta.asOf }
                    changed = true
                    from = delta.asOf
                }
            }
            // Never across a gap (review 28 Nov): the days must follow on from the last day taken (or the catch-up);
            // else nothing is taken and the day stays, until the keeper's catch-up covers it.
            if (keys != null && days.isNotEmpty() && !LibraryFetch.followsOn(from, days.first())) {
                Diag.log("library", "daily update: a gap before the kept days, waiting for the catch-up")
                days = emptyList()
            }
            for (d in days) {
                val files = d.parts.mapIndexed { n, p ->
                    if (n == 0) lap("to the first part")
                    val out = File(dir, p.path.removePrefix("updates/").replace('/', '-'))
                    LibraryFetch.dailyPart(server, code, p, out, paused = { waitOrStop(); false }, cancelled = { stopAsked })
                    out
                }
                lap("download ${d.day}")
                val r = HeavyGate.run("library day") { applyDay(files, keys) }
                lap("apply ${d.day}")
                titles += r
                if (keys != null) { sp.edit().putString("daily_day", d.day).apply(); taken++ }   // never a half day, never without the playlist
            }
            // Old parts go: only the kept days' files stay.
            val keep = index.days.flatMap { d -> d.parts.map { it.path.removePrefix("updates/").replace('/', '-') } }.toSet()
            dir.listFiles()?.forEach { if (it.name !in keep) it.delete() }
            if (changed || days.isNotEmpty()) {
                Ratings.saver.submit { Ratings.reload() }.get()
                runCatching { GlintArt.forget() }
                RatingsFill.rebuild()
            }
            if (keys != null) sp.edit().putLong("daily_ok_at", System.currentTimeMillis()).apply()
            lap("refresh")
            // Days still to take AFTER this run (owner, 27 Nov: "1 day behind" right after catching up was wrong).
            report(app, server, code, version, days.size - taken, items)
            lap("report")
            // The family TV guide list and this TV's offers (LibraryGuides), once a day with the update.
            if (LibraryCode.saved(app) != null) LibraryGuides.refresh(app, server, code, nick(app))   // (not after a removal)
            lap("guides")
            // The complete name list (format 2): taken when the TV has none or an older one; a failure waits for the next day.
            if (LibraryCode.saved(app) != null) try {
                LibraryList.ensure(app, server, code, paused = { waitOrStop(); false }, cancelled = { stopAsked })
            } catch (e: LibraryFetch.Problem) {
                if (e.kind != LibraryFetch.Problem.Kind.NOT_FOUND) Diag.log("library", "name list: ${e.kind}")
            } catch (e: Exception) {
                Diag.log("library", "name list failed: ${e.javaClass.simpleName}")
            }
            lap("name list")
            // The changes layer beside the list (owner's choice A, 6 Dec): the days after its base day, folded in weekly.
            if (LibraryCode.saved(app) != null) try {
                val said = keepLayer(server, code, version, index, dir)
                Diag.log("library", "changes layer: $said")
                if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintLibrary", "changes layer: $said")
            } catch (e: LibraryFetch.Problem) {
                Diag.log("library", "changes layer: ${e.kind}")
            } catch (e: Exception) {
                Diag.log("library", "changes layer failed: ${e.javaClass.simpleName}")
                if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintLibrary", "changes layer failed: $e")
            }
            lap("changes layer")
            tidyFiles(app)
            // Step 5 (7 Dec): the old library rows the complete list already holds go, once per list version.
            if (LibraryCode.saved(app) != null) try {
                val db = Ratings.db.writableDatabase
                if (LibraryMoveOver.due(db)) {
                    val r = HeavyGate.run("library move-over") { LibraryMoveOver.run(db, keepGoing = { waitOrStop(); !stopAsked }) }
                    Diag.log("library", "move-over: $r")
                    if (r.done && r.names > 0) Ratings.db.rebuildNamesLater(db)
                    if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintLibrary", "move-over: $r")
                }
            } catch (e: Exception) {
                Diag.log("library", "move-over failed: ${e.javaClass.simpleName}")
                if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintLibrary", "move-over failed: $e")
            }
            lap("move-over")
            // What can be fetched again, kept like a cache (CacheExpiry): once a day, after the update.
            runCatching {
                HeavyGate.run("cache expiry") { CacheExpiry.runIfDue(Ratings.db.writableDatabase) }?.let { r ->
                    Diag.log("library", "cache expiry: $r")
                    if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintLibrary", "cache expiry: $r")
                }
            }
            lap("cache expiry")
            val times = laps.entries.joinToString(", ") { "${it.key} ${it.value} ms" } + "; processor ${SystemClock.currentThreadTimeMillis() - cpuBegan} ms"
            Diag.log("library", "daily update ($reason): ${days.size} days, $titles titles, ${(SystemClock.uptimeMillis() - began) / 1000} s" + (if (keys == null) ", facts only (no playlist yet)" else "") + "; $times")
            if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintLibrary", "daily update times: $times")
            if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintLibrary", "daily update ($reason): ${days.size} days, $titles titles, keys=${keys != null}")
            return true
        } catch (e: LibraryFetch.NewerLibrary) {
            // R10: the family library was rebuilt: taken again in the background with the saved code (as a stopped
            // first download is carried on), then the daily updates start again from the new library.
            Diag.log("library", "daily update: a newer family library (v${e.version}), taking it")
            LibraryCode.saved(app)?.let { prefs(app).edit().putString("pending", it).apply() }
            android.os.Handler(android.os.Looper.getMainLooper()).post { runCatching { LibraryJob.resume(app) } }
            return false
        } catch (e: LibraryFetch.Problem) {
            Diag.log("library", "daily update ($reason): ${e.kind}")
            if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintLibrary", "daily update ($reason): problem ${e.kind}")
            return false
        } catch (e: Exception) {
            Diag.log("library", "daily update ($reason) failed: ${e.javaClass.simpleName}")
            if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintLibrary", "daily update ($reason) failed: ${e.javaClass.simpleName}")
            return false
        } finally {
            // The keys go from memory after the run (kept on the TV: read back in about a second next time).
            keysCache = null
            running.set(false)
        }
    }

    /**
     * Files done with go (9 Dec storage check: 30 MB of days already read and 9 MB of first-download files no part of
     * the app reads stayed on the owner's TV). After each daily run; test builds also on the computer's word.
     */
    fun tidyFiles(app: Context): String = runCatching {
        val sp = prefs(app)
        val dir = File(LibraryFetch.dir(app.filesDir), "updates")
        val db = Ratings.db.readableDatabase
        val listReady = Format2Store.ready(db)
        val layerDay = if (listReady) PackedLayer.day(db) ?: Format2Store.baseDate(db) else null
        val spent = spentDays(dir.list().orEmpty().toList(), sp.getString("daily_day", null), layerDay, listReady)
        spent.forEach { File(dir, it).delete() }
        val top = LibraryFetch.dir(app.filesDir)
        val unread = if (sp.getInt("version", 0) > 0 && !sp.contains("pending")) unreadFirstFiles(top.list().orEmpty().toList()) else emptyList()
        unread.forEach { File(top, it).delete() }
        val said = "files done with: ${spent.size} days, ${unread.size} first-download files"
        if (spent.isNotEmpty() || unread.isNotEmpty()) Diag.log("library", said)
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintLibrary", "$said (daily day ${sp.getString("daily_day", null)}, layer day $layerDay)")
        said
    }.getOrElse { "files done with: failed ${it.javaClass.simpleName}" }

    /**
     * Day files ("2026-11-27-1.gz") both readers are done with: the daily update ([dailyDay]) and, when the TV holds the
     * complete list, the changes layer ([layerDay], else nothing goes: the layer may still need them). Plain; unit tested.
     */
    internal fun spentDays(names: List<String>, dailyDay: String?, layerDay: String?, listReady: Boolean): List<String> {
        val done = dailyDay ?: return emptyList()
        val upTo = if (listReady) minOf(done, layerDay ?: return emptyList()) else done
        return names.filter { n -> DAY_FILE.matches(n) && n.substring(0, 10) <= upTo }
    }
    private val DAY_FILE = Regex("""\d{4}-\d{2}-\d{2}-\d+\.gz""")

    /** First-download files read only while the library is taken in, or never (names, popular seasons). Plain; unit tested. */
    internal fun unreadFirstFiles(names: List<String>): List<String> = names.filter { FIRST_UNREAD.matches(it) }
    private val FIRST_UNREAD = Regex("""(names|seasons-popular|scores)\.[0-9a-f]{8}\.jsonl?\.gz""")

    /**
     * Keeps the changes layer ([PackedLayer]) up to date: a fold that is due first (never a day read during a half fold),
     * then every kept day after the layer's day (else after the list's base day), in order, with the catch-up first when
     * the kept days do not follow on. Day files still on the TV from the daily update are used as they are.
     */
    internal fun keepLayer(server: String, code: String, version: Int, index: LibraryFetch.DailyIndex, dir: File): String {
        val db = Ratings.db.writableDatabase
        if (!Format2Store.ready(db)) return "no list yet"
        PackedLayer.ensureTables(db)
        val said = StringBuilder()
        if (PackedLayer.foldDue(db, System.currentTimeMillis())) {
            val r = HeavyGate.run("library fold") { PackedLayer.fold(db, keepGoing = { waitOrStop(); !stopAsked }) }
            Format2Store.changed?.invoke()
            said.append(r).append("; ")
            if (!r.done) return said.append("days wait for the fold").toString()
        }
        val from = PackedLayer.day(db) ?: Format2Store.baseDate(db) ?: return said.append("no base day").toString()
        var days = index.days.filter { it.day > from }
        if (days.isEmpty()) return said.append("up to date ($from), ${PackedLayer.films(db)} films").toString()
        // Every waiting day read in one go (each film written once, as its last change); the day moves only when all are in.
        val files = ArrayList<File>()
        val temp = ArrayList<File>()
        var after = from
        if (!LibraryFetch.followsOn(from, days.first())) {
            // The catch-up holds every title changed since the daily updates' own base: usable when that is not after ours.
            val base1 = index.baseDay
            if (base1 == null || base1 > from) return said.append("a gap after $from the catch-up cannot fill").toString()
            val delta = LibraryFetch.deltaIndex(server, code, version)
            if (delta.asOf <= from) return said.append("a gap after $from, waiting for the catch-up").toString()
            for (p in delta.buckets) {
                val out = File(dir, "layer-" + p.path.removePrefix("updates/").replace('/', '-'))
                LibraryFetch.dailyPart(server, code, p, out, paused = { waitOrStop(); false }, cancelled = { stopAsked })
                files.add(out); temp.add(out)
            }
            after = delta.asOf
            days = days.filter { it.day > delta.asOf }
            if (days.isNotEmpty() && !LibraryFetch.followsOn(after, days.first())) days = emptyList()   // the rest after a later run
        }
        for (d in days) {
            for (p in d.parts) {
                val out = File(dir, p.path.removePrefix("updates/").replace('/', '-'))
                LibraryFetch.dailyPart(server, code, p, out, paused = { waitOrStop(); false }, cancelled = { stopAsked })
                files.add(out)
            }
            after = d.day
        }
        val lines = try {
            HeavyGate.run("library layer") { PackedLayer.feed(db, files, keepGoing = { waitOrStop(); !stopAsked }) }
        } finally { temp.forEach { it.delete() } }
        PackedLayer.setDay(db, after)
        Format2Store.changed?.invoke()
        return said.append("read ${days.size} days after $from ($lines lines), now ${PackedLayer.films(db)} films up to $after; ${PackedLayer.lastFeed}").toString()
    }

    @Volatile private var keysCache: Pair<List<Int>, LibraryImport.Keys>? = null

    /**
     * The playlist's keys, made once while its lists stay the same: kept in memory for this run of the app and on the
     * TV between runs (TV check 28 Nov: 74 s each daily update on an Android 10 TV), by the lists' fingerprint.
     */
    private fun keysFor(app: Context, items: List<StreamItem>): LibraryImport.Keys {
        val id = listOfNotNull(Session.streamCache["MOVIE:__all__"], Session.streamCache["SERIES:__all__"]).flatMap { listOf(System.identityHashCode(it), it.size) }
        keysCache?.let { (k, v) -> if (k == id) return v }
        val keys = LibraryImport.keysCached(File(LibraryFetch.dir(app.filesDir), LibraryImport.KEYS_FILE), items)
        return keys.also { keysCache = id to it }
    }

    /** Waits while a player is open or a video starts; a long wait or a stop ends the run (the next chance retries). */
    /**
     * TV check 28 Nov (Home 11 points less smooth during the update): the update steps aside while someone is using the
     * remote, as the fill does, and carries on two seconds after the last key.
     */
    private fun yieldToRemote() {
        // At most 10 minutes of stepping aside in one run (main's review): long browsing never stops the update for good.
        while (yieldLeftMs > 0 && SystemClock.uptimeMillis() - Diag.lastKeyAt < 2_000L) {
            Thread.sleep(250); yieldLeftMs -= 250
            if (yieldLeftMs <= 0) Diag.log("library", "daily update: 10 minutes given to the remote, carrying on regardless")
        }
    }
    @Volatile private var yieldLeftMs = YIELD_PER_RUN_MS
    private const val YIELD_PER_RUN_MS = 10 * 60_000L

    private fun waitOrStop() {
        yieldToRemote()
        val start = SystemClock.uptimeMillis()
        while (playing() || RatingsFill.videoBusy()) {
            if (stopAsked || SystemClock.uptimeMillis() - start > WAIT_MAX_MS) throw LibraryFetch.Problem(LibraryFetch.Problem.Kind.NO_INTERNET, "stopped")
            Thread.sleep(1_000)
        }
        if (stopAsked) throw LibraryFetch.Problem(LibraryFetch.Problem.Kind.NO_INTERNET, "stopped")
    }

    // ---- applying a day ----

    /** What one piece of daily lines brings (plain; unit tested through [plan]). */
    internal class Piece(
        val names: List<RatingsDb.LibraryName>, val posters: List<Pair<String, String>>,
        val works: List<RatingsDb.LibraryWork>, val art: List<Pair<String, RatingsDb.ArtRow>>, val gone: List<String>,
    )

    /**
     * One piece of daily lines for this TV (plain; unit tested): a card whose name keys (the app's own rule,
     * Harvest.nameKey, on the plain names) or poster codes match the playlist's [keys] brings its clues and
     * its facts; a card of a film the TV already holds ([held]) brings its facts even with no clue; {"gone"}
     * lines are collected. With no playlist ([keys] null) only held films' facts are taken.
     */
    internal fun plan(lines: List<String>, keys: LibraryImport.Keys?, held: Set<String>): Piece {
        val names = ArrayList<RatingsDb.LibraryName>()
        val posters = ArrayList<Pair<String, String>>()
        val works = ArrayList<RatingsDb.LibraryWork>()
        val art = ArrayList<Pair<String, RatingsDb.ArtRow>>()
        val gone = ArrayList<String>()
        for (ln in lines) {
            val o = runCatching { JSONObject(ln) }.getOrNull() ?: continue
            o.optString("gone").takeIf { it.length > 1 && (it[0] == 'm' || it[0] == 's') }?.let { gone.add(LibraryImport.refOf(it)); return@let }
            // {"score"}: the weekly IMDb + critics refresh (keeper/daily/src/scores.js), for films the TV holds, through
            // putLibraryWorks' ScoreKeep rules (a newer score replaces, an empty one never erases, an older one fills).
            o.optJSONObject("score")?.let { sc ->
                val sid = sc.optString("id")
                if (sid.length > 1 && (sid[0] == 'm' || sid[0] == 's')) {
                    val sref = LibraryImport.refOf(sid)
                    if (sref in held) {
                        val imdb = sc.optDouble("imdb", Double.NaN).takeIf { !it.isNaN() && it > 0 }?.let { "%.1f".format(java.util.Locale.US, it) }
                        val rt = if (sc.has("rt")) sc.optInt("rt", -1).takeIf { it in 0..100 } else null
                        if (imdb != null || rt != null) works.add(RatingsDb.LibraryWork(sref, 0, 0, null, null, null, 0, 0, null, null, 0, imdb, rt, sc.optLong("at") * 1000))
                    }
                }
            }
            val card = o.optJSONObject("card") ?: continue
            val id = card.optString("id")
            if (id.length < 2 || (id[0] != 'm' && id[0] != 's')) continue
            val ref = LibraryImport.refOf(id)
            var taken = false
            if (keys != null) {
                val k = id[0]
                val kind = LibraryImport.kindName(k)
                val set = keys.names[k].orEmpty()
                val year = card.optInt("y")
                fun keyOf(n: String) = Harvest.nameKey(kind, n)?.substringAfter('|')
                val mainKeys = HashSet<String>()
                card.optJSONArray("n")?.let { a -> for (i in 0 until a.length()) keyOf(a.optString(i))?.let { mainKeys.add(it) } }
                for (key in mainKeys) if (key in set) { names.add(RatingsDb.LibraryName("$kind|$key", ref, year, 0)); taken = true }
                card.optJSONArray("nt")?.let { a ->
                    for (i in 0 until a.length()) {
                        val raw = a.optString(i)
                        // A title in a writing system none of the playlist's keys use cannot match: no key made for it.
                        val block = LibraryImport.blockOf(raw)
                        if (block != null && block !in keys.blocks) continue
                        val key = keyOf(raw) ?: continue
                        if (key in set && key !in mainKeys) {
                            names.add(RatingsDb.LibraryName("$kind|$key", ref, year, 0, if (LibraryImport.latinOnly(key)) RatingsDb.CLUE_PROVIDER_SURE else RatingsDb.CLUE_TMDB))
                            taken = true
                        }
                    }
                }
                val codes = keys.posters[k].orEmpty()
                card.optJSONArray("ph")?.let { a -> for (i in 0 until a.length()) codes[a.optString(i)]?.let { files -> for (f in files) posters.add(f to ref); taken = true } }
            }
            if (taken || ref in held) {
                works.add(LibraryImport.workOf(card, ref))
                val (plain, ar) = LibraryImport.artOf(card)
                art.add(ref to plain); art.add("$ref|ar" to ar)
            }
        }
        return Piece(names, posters, works, art, gone)
    }

    /** The refs of a piece's cards (to ask which ones the TV already holds). Plain. */
    fun refsOf(lines: List<String>): List<String> = lines.mapNotNull { ln ->
        val i = ln.indexOf("\"id\":\"")
        if (i < 0 || !(ln.startsWith("{\"card\"") || ln.startsWith("{\"score\""))) null else {
            val end = ln.indexOf('"', i + 6)
            if (end < 0) null else ln.substring(i + 6, end).takeIf { it.length > 1 && (it[0] == 'm' || it[0] == 's') }?.let { LibraryImport.refOf(it) }
        }
    }

    /** Applies one day's part files, in pieces on the TV's one writer. Returns the cards read. */
    /** Where an apply's time went (TV check 28 Nov: 39-50 s a day, 127 s for a catch-up on an Android 10 TV). */
    class ApplyTimes { @Volatile var plan = 0L; var held = 0L; var waited = 0L; var write = 0L }
    @Volatile var lastApply: ApplyTimes? = null

    private fun applyDay(files: List<File>, keys: LibraryImport.Keys?): Int {
        val db = Ratings.db
        val t = ApplyTimes()
        // The plans (name keys of each card: the slow part) on up to 2 threads, the writes in order on the one writer.
        val pool = java.util.concurrent.Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors().coerceIn(1, 2))   // 2: room left for Home while you scroll
        val pending = java.util.ArrayDeque<java.util.concurrent.Future<Piece>>()
        var count = 0
        // With the complete list in (and its changes layer), a day's names and posters of films on no playlist are not
        // kept as rows (7 Dec: they piled up again day after day); those of films on the playlists stay (Search, own posters).
        val here: Set<String>? = if (!runCatching { Format2Store.ready(db.writableDatabase) }.getOrDefault(false)) null else HashSet<String>().also { set ->
            db.readableDatabase.rawQuery("SELECT DISTINCT ref FROM titles WHERE ref LIKE 'tmdb/%'", null).use { c -> while (c.moveToNext()) set.add(c.getString(0)) }
        }
        fun write(p: Piece) {
            waitOrStop()
            val w0 = SystemClock.uptimeMillis()
            RatingsFill.exclusive {
                val w1 = SystemClock.uptimeMillis(); t.waited += w1 - w0
                Ratings.saver.submit {
                    val names = if (here == null) p.names else p.names.filter { it.ref in here }
                    val posters = if (here == null) p.posters else p.posters.filter { it.second in here }
                    if (names.isNotEmpty() || posters.isNotEmpty()) db.putLibraryClues(names, posters)
                    db.putLibraryDaily(p.works, p.art)
                    db.removeLibraryRef(p.gone)
                }.get()
                t.write += SystemClock.uptimeMillis() - w1
            }
        }
        fun drain(keep: Int) { while (pending.size > keep) write(try { pending.removeFirst().get() } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e }) }
        try {
            RatingsFill.libraryApplying = true   // inside the try: whatever is thrown, the finally lets the fill go on (main's review)
            var batch = ArrayList<String>(PIECE)
            fun submit() {
                if (batch.isEmpty()) return
                val lines = batch; batch = ArrayList(PIECE)
                count += lines.size
                pending.addLast(pool.submit<Piece> {
                    runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
                    yieldToRemote()
                    val h0 = SystemClock.uptimeMillis()
                    val held = db.worksHeld(refsOf(lines))
                    val h1 = SystemClock.uptimeMillis()
                    val p = plan(lines, keys, held)
                    synchronized(t) { t.held += h1 - h0; t.plan += SystemClock.uptimeMillis() - h1 }
                    p
                })
                drain(4)   // at most a few plans ahead (memory)
            }
            for (f in files) {
                BufferedReader(InputStreamReader(GZIPInputStream(f.inputStream().buffered(64 * 1024)), Charsets.UTF_8)).use { r ->
                    while (true) {
                        val ln = r.readLine() ?: break
                        if (ln.isEmpty()) continue
                        batch.add(ln)
                        if (batch.size >= PIECE) submit()
                    }
                }
            }
            submit()
            drain(0)
        } finally { pool.shutdownNow(); RatingsFill.libraryApplying = false }
        lastApply = t
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintLibrary", "apply detail: plan ${t.plan} ms (threads together), held ${t.held} ms, waited for the fill ${t.waited} ms, write ${t.write} ms")
        return count
    }

    // ---- the match report (main's rules, 26-27 Nov) ----

    /** "Share match counts with the family library" (Settings); on by default for a TV with a family code. */
    fun shareOn(c: Context) = prefs(c).getBoolean("share_counts", true)
    fun setShare(c: Context, on: Boolean) = prefs(c).edit().putBoolean("share_counts", on).apply()
    fun nick(c: Context) = prefs(c).getString("nick", "") ?: ""
    fun setNick(c: Context, typed: String) = prefs(c).edit().putString("nick", cleanNick(typed)).apply()

    /** The nickname as the keeper takes it: letters, digits, space ' . _ -; trimmed; at most 24. Plain; unit tested. */
    fun cleanNick(typed: String): String =
        typed.filter { it.isLetterOrDigit() || it in " '._-" }.trim().replace(Regex(" {2,}"), " ").take(24).trim()

    /** "3.0.0-glint" -> "3.0.0" (the keeper's rule: digits and dots). Plain. */
    fun appVersion(name: String?): String = (name ?: "").takeWhile { it.isDigit() || it == '.' }.take(16).ifEmpty { "0" }

    /** The report's body: exactly these fields, nothing else (main's rules). Plain; unit tested. */
    fun reportBody(id: String, nick: String, fm: Int, ft: Int, sm: Int, st: Int, lv: Int, behind: Int, app: String, android: Int, pl: String? = null, pn: Int = 0,
                   joined: Long = 0L, was: String? = null): String =
        JSONObject().put("id", id).put("nick", nick).put("fm", fm).put("ft", ft).put("sm", sm).put("st", st)
            .put("lv", lv).put("behind", behind).put("app", app).put("android", android)
            .apply { if (pl != null) { put("pl", pl); put("pn", pn) } }
            // when the code was given on this TV (a TV removed on the dashboard and given the code again comes back), and
            // once, the TV's earlier random code (its card is carried over instead of a second one)
            .apply { if (joined > 0) put("joined", joined); if (was != null && was != id) put("was", was) }.toString()

    /**
     * This TV's report code (owner, 28 Nov: one TV must stay one card, also after the app is installed again): made
     * from the TV's own Android ID for this app's signing key (it never leaves the TV as it is: a one-way hash, in the
     * UUID form the keeper takes). A TV without a usable ID keeps a random code as before. Plain; unit tested.
     */
    fun tvCodeOf(androidId: String?): String? {
        val a = androidId?.trim()?.lowercase()?.takeIf { it.length >= 8 && it != "9774d56d682e549c" && it.any { c -> c != '0' } } ?: return null
        val h = java.security.MessageDigest.getInstance("SHA-256").digest("glint-tv:$a".toByteArray())
        h[6] = ((h[6].toInt() and 0x0f) or 0x40).toByte()   // version 4 form
        h[8] = ((h[8].toInt() and 0x3f) or 0x80).toByte()   // variant
        val x = h.take(16).joinToString("") { "%02x".format(it) }
        return "${x.substring(0, 8)}-${x.substring(8, 12)}-${x.substring(12, 16)}-${x.substring(16, 20)}-${x.substring(20, 32)}"
    }

    internal fun tvCode(app: Context): String {
        val own = runCatching { android.provider.Settings.Secure.getString(app.contentResolver, android.provider.Settings.Secure.ANDROID_ID) }.getOrNull()
        tvCodeOf(own)?.let { return it }
        val sp = prefs(app)
        return sp.getString("tv_id", null) ?: UUID.randomUUID().toString().also { sp.edit().putString("tv_id", it).apply() }
    }

    /**
     * The report's code for a playlist (owner, 28 Nov: one line per playlist on the dashboard): a random code made on
     * this TV the first time, kept per playlist; never its name, server or login. Plain storage in the library prefs.
     */
    internal fun playlistCode(c: Context, playlistId: String): String {
        val sp = prefs(c)
        val map = runCatching { JSONObject(sp.getString("pl_codes", "{}")) }.getOrDefault(JSONObject())
        map.optString(playlistId).takeIf { it.length == 36 }?.let { return it }
        val made = UUID.randomUUID().toString()
        sp.edit().putString("pl_codes", map.put(playlistId, made).toString()).apply()
        return made
    }

    /** Test builds only (the LIBRARY broadcast's report_now): the daily match report now, with the playlist as read. */
    fun reportForTests(app: Context) {
        if (!BuildConfig.GLINT_TEST) return
        val code = LibraryCode.saved(app) ?: return
        val items = listOfNotNull(Session.streamCache["MOVIE:__all__"], Session.streamCache["SERIES:__all__"]).flatten()
        report(app, LibraryCode.server(app), code, prefs(app).getInt("version", 0), 0, items)
    }

    private fun report(app: Context, server: String, code: String, version: Int, behind: Int, items: List<StreamItem>) {
        if (!shareOn(app) || items.isEmpty()) return
        val pl = Prefs(app).activeId ?: return
        val sp = prefs(app)
        val id = tvCode(app)
        val was = sp.getString("tv_id", null)?.takeIf { it != id }   // the earlier random code, until the keeper has carried it over
        val ft = items.count { it.type == ContentType.MOVIE }
        val st = items.count { it.type == ContentType.SERIES }
        val fm = Ratings.db.matchedCount(pl, ContentType.MOVIE).coerceAtMost(ft)
        val sm = Ratings.db.matchedCount(pl, ContentType.SERIES).coerceAtMost(st)
        val androidMajor = Build.VERSION.RELEASE?.takeWhile { it.isDigit() }?.toIntOrNull() ?: Build.VERSION.SDK_INT
        // Which playlist of this TV (its place in the TV's list, "Playlist 2"), and its own random code.
        val pn = (Prefs(app).playlists().indexOfFirst { it.id == pl } + 1).coerceIn(0, 99)   // 0 = not found (main's review)
        val body = reportBody(id, nick(app), fm, ft, sm, st, version, behind, appVersion(BuildConfig.VERSION_NAME), androidMajor, playlistCode(app, pl), pn,
            LibraryCode.givenAt(app), was)
        val status = LibraryFetch.postReport(server, code, body)
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintLibrary", "match report: answer $status${if (was != null) " (earlier code sent once)" else ""}")
        if (status == 200 && was != null) sp.edit().putString("tv_id", id).apply()
        if (status == 410) removedByFamily(app)
    }

    /**
     * The code taken off on this TV (Settings) or changed to another family's (owner, 28 Nov): the dashboard of the
     * library it leaves is told, so this TV's card goes at once. Sent in the background; when the internet is down the
     * card still leaves by itself after 7 days without a report. Only the TV's report code is sent.
     */
    fun tellLeaving(app: Context, code: String) {
        val server = LibraryCode.server(app).takeIf { it.isNotEmpty() } ?: return
        val body = JSONObject().put("id", tvCode(app)).put("leave", true).apply { prefs(app).getString("tv_id", null)?.let { put("was", it) } }.toString()
        Thread({
            val status = LibraryFetch.postReport(server, code, body)
            if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintLibrary", "leaving told to the dashboard: answer $status")
        }, "library-leave").apply { isDaemon = true; start() }
    }

    /**
     * Owner, 28 Nov (option A): removed on the family dashboard. The TV lets go of the library code (no more daily
     * updates) and keeps everything it already took in; typing the code again brings it back as the same card (the
     * report says when the code was given, later than the removal).
     */
    fun removedByFamily(app: Context) {
        LibraryCode.forget(app, tell = false)   // (the dashboard already has no card for it)
        Diag.log("library", "removed on the family dashboard: library code let go, titles kept")
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintLibrary", "removed on the family dashboard: code let go")
    }

    /** Leaving the family code (LibraryCode.forget): the TV's random number and the day mark go too. */
    // The TV's report code and its playlists' codes stay (owner, 28 Nov: the same TV showed as TV 2, 3 and 4 on the
    // dashboard after the library was taken in again): random codes, never a name or login; a TV that stops reporting
    // leaves the dashboard by itself after 7 days (keeper TV_SILENT_DAYS).
    fun forget(c: Context) { prefs(c).edit().remove("daily_day").remove("daily_ok_at").remove("pending").remove("undo_kept").apply(); LibraryGuides.forget(c) }
}
