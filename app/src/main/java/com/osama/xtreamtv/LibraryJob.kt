package com.osama.xtreamtv

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Getting and taking in the shared library, behind the "Get a library by code" page (slice C).
 *
 * One job at a time, on its own background thread (never the screen thread, never the TV's writer):
 * check the code (the manifest), download the first download, take it in for the active playlist.
 * It goes on when the page is left (Home fills as titles are matched); the page and Home watch its
 * [state]. Logs counts only, never the code or an address.
 */
object LibraryJob {
    enum class Step { IDLE, CHECKING, FOUND, DOWNLOADING, TAKING_IN, READY, PROBLEM }

    class State(
        val step: Step,
        val bytesDone: Long = 0,
        val bytesAll: Long = 0,
        /** Films of the library taken for this playlist's titles so far. */
        val films: Int = 0,
        /** The first taken films' posters (picture paths), most popular first. */
        val posters: List<String> = emptyList(),
        val problem: LibraryFetch.Problem.Kind? = null,
        /** Titles of the playlist read so far before matching (TV check 28 Nov: minutes with no sign of progress). */
        val prepDone: Int = 0,
        val prepAll: Int = 0,
        /** The taking-in step: keys, match, write, clues (owner, 28 Nov: the page says what is happening, with numbers). */
        val stage: String = "",
    )

    @Volatile var state = State(Step.IDLE)
        private set
    private val main = Handler(Looper.getMainLooper())
    /** Called on the screen thread with each new state. */
    val watchers = CopyOnWriteArraySet<(State) -> Unit>()
    @Volatile private var manifest: LibraryFetch.Manifest? = null
    @Volatile private var code: String? = null
    @Volatile private var cancelled = false
    @Volatile private var thread: Thread? = null
    @Volatile private var appRef: Context? = null

    private fun set(s: State) {
        state = s
        main.post { for (w in watchers) w(s) }
    }

    /** The size of the first download, once the code was found (said before anything downloads). */
    val firstBytes: Long get() = manifest?.firstBytes ?: 0L

    /**
     * L2 (leftovers): the TV killed the app during the first download or the taking in. The code was saved as
     * "pending" before the download; on the next start (LibraryUpdate.init, after the first minute) the job checks it
     * again and carries on where it stopped (the downloaded parts are kept). A "no" on the page clears the mark.
     */
    fun resume(context: Context) {
        val app = context.applicationContext
        val c = LibraryCode.normalize(prefs(app).getString("pending", null)) ?: return
        // Also after "no internet": a TV wakes before its Wi-Fi, and nobody presses Try again for work behind the screen.
        val again = state.step == Step.IDLE || (state.step == Step.PROBLEM && state.problem == LibraryFetch.Problem.Kind.NO_INTERNET)
        if (thread?.isAlive == true || !again) return
        Diag.log("library", "carrying on with the library after a stop")
        (app as? android.app.Application)?.let { LibraryNote.followOnHome(it) }
        check(app, c, startWhenFound = true)
    }

    /** The sleeping TV's job: a library left half way is carried on, and waited for (off the screen's thread). */
    fun finishForJob(context: Context, stopped: () -> Boolean) {
        val app = context.applicationContext
        if (prefs(app).getString("pending", null) == null) return
        main.post { runCatching { resume(app) } }
        while (!stopped()) {
            Thread.sleep(2_000)
            if (prefs(app).getString("pending", null) == null) return
            if (state.step == Step.PROBLEM && thread?.isAlive != true) return
        }
    }

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("library", Context.MODE_PRIVATE)

    /** Checks a code: the library's manifest. FOUND (with its size) or PROBLEM (NOT_FOUND, NO_INTERNET, …). */
    fun check(context: Context, typed: String, startWhenFound: Boolean = false) {
        val c = LibraryCode.normalize(typed) ?: return set(State(Step.PROBLEM, problem = LibraryFetch.Problem.Kind.NOT_FOUND))
        val server = LibraryCode.server(context)
        if (thread?.isAlive == true) return
        cancelled = false
        set(State(Step.CHECKING))
        thread = Thread({
            try {
                val sp = context.applicationContext.getSharedPreferences("library", Context.MODE_PRIVATE)
                val m = LibraryFetch.manifest(server, c, sp.getInt("version", 0), sp.getString("folder", null))
                // Left (or "I don't have a code") while checking: nothing more happens.
                if (cancelled) { set(State(Step.IDLE)); return@Thread }
                manifest = m; code = c
                set(State(Step.FOUND, 0, m.firstBytes))
                if (startWhenFound) main.post { start(context) }
            } catch (e: LibraryFetch.Problem) {
                if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintLibrary", "check: problem ${e.kind}")
                set(State(Step.PROBLEM, problem = e.kind))
            } catch (e: Exception) {
                if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintLibrary", "check failed: ${e.javaClass.simpleName}")
                set(State(Step.PROBLEM, problem = LibraryFetch.Problem.Kind.NO_INTERNET))
            }
        }, "library-job").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
    }

    /** Downloads and takes in the library the checked code leads to. */
    fun start(context: Context) {
        val app = context.applicationContext
        val m = manifest ?: return
        val c = code ?: return
        if (thread?.isAlive == true) return
        // Only from a code just found (or a retry) and not left since: a "no" is never undone (independent review).
        if (cancelled || (state.step != Step.FOUND && state.step != Step.PROBLEM)) return
        val server = LibraryCode.server(app)
        val dir = LibraryFetch.dir(app.filesDir)
        appRef = app
        prefs(app).edit().putString("pending", c).apply()
        set(State(Step.DOWNLOADING, 0, m.firstBytes))
        thread = Thread({
            val began = android.os.SystemClock.uptimeMillis()
            try {
                // TV build 92: the fill built its whole queue for 29,000 titles during the import (37 s of work, memory
                // on top of the import's own): it waits until the library is in, as it does for the daily update.
                RatingsFill.libraryApplying = true
                // The playlist's lists, read now (Home uses the same read: Session.all).
                val api = Session.api(app) ?: throw LibraryFetch.Problem(LibraryFetch.Problem.Kind.NO_INTERNET, "no playlist")
                val lists = Thread { runCatching { kotlinx.coroutines.runBlocking { Session.all(api, ContentType.MOVIE); Session.all(api, ContentType.SERIES) } } }.apply { isDaemon = true; start() }
                var last = 0L
                LibraryFetch.download(server, c, m, dir, paused = { RatingsFill.videoBusy() }, cancelled = { cancelled },
                    progress = { done, all ->
                        val now = android.os.SystemClock.uptimeMillis()
                        if (now - last > 250 || done >= all) { last = now; set(State(Step.DOWNLOADING, done, all)) }
                    })
                val downloaded = android.os.SystemClock.uptimeMillis() - began
                LibraryCode.save(app, c)
                lists.join(120_000)
                val items = listOfNotNull(Session.streamCache["MOVIE:__all__"], Session.streamCache["SERIES:__all__"]).flatten()
                if (items.isEmpty()) throw LibraryFetch.Problem(LibraryFetch.Problem.Kind.NO_INTERNET, "no lists")
                val posters = ArrayList<String>()
                var films = 0
                set(State(Step.TAKING_IN, m.firstBytes, m.firstBytes))
                // As Restore does: a copy kept first, so "Undo last change" puts the library back (main session's review);
                // timed as its own stage for the TV gate.
                val undoAt = android.os.SystemClock.uptimeMillis()
                // L5: a retry after a stopped import keeps the FIRST copy (from before the library), never a half-taken one.
                if (!prefs(app).getBoolean("undo_kept", false)) {
                    // Marked kept only when the copy was really written (TV check 28 Nov: Android 10, too little free room).
                    if (Library.keepUndo(app)) prefs(app).edit().putBoolean("undo_kept", true).apply()
                }
                val undoMs = android.os.SystemClock.uptimeMillis() - undoAt
                Diag.log("library", "undo copy kept in $undoMs ms")
                if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintLibrary", "stage undo copy $undoMs ms")
                val r = LibraryImport.run(dir, m, items,
                    progress = { stage, done, of, f ->
                        if (stage == "keys") set(State(Step.TAKING_IN, m.firstBytes, m.firstBytes, 0, emptyList(), prepDone = done, prepAll = of, stage = stage))
                        else { films = f; set(State(Step.TAKING_IN, m.firstBytes, m.firstBytes, f, ArrayList(posters), prepDone = done, prepAll = of, stage = stage)) }
                    },
                    poster = { p -> if (posters.size < 15) { posters.add(p); set(State(Step.TAKING_IN, m.firstBytes, m.firstBytes, films, ArrayList(posters), prepDone = state.prepDone, prepAll = state.prepAll, stage = state.stage)) } })
                app.getSharedPreferences("library", Context.MODE_PRIVATE).edit()
                    .putInt("version", m.version).putString("folder", LibraryCode.folderOf(c)).putLong("taken_at", System.currentTimeMillis()).putInt("films", r.films)
                    .remove("pending").remove("undo_kept").remove("daily_day").remove("daily_ok_at")
                    .remove("steps").remove("steps_for").remove("steps_in").remove("steps_all").apply()
                // The import's own files are done with (a TV check found a TV 93% full): the matching and show files go;
                // the title-details index and season files stay for the title pages.
                for (p in m.match + m.show + listOfNotNull(m.scores, m.names, m.seasonsPopular)) runCatching { java.io.File(dir, p).delete() }   // review: the old library's day mark never drives the new one
                Diag.log("library", "library ready: ${m.firstBytes / 1_048_576} MB in ${downloaded / 1000} s, taken in ${(android.os.SystemClock.uptimeMillis() - began - downloaded) / 1000} s")
                if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintLibrary", "library ready: ${m.firstBytes / 1_048_576} MB in ${downloaded / 1000} s, taken in ${(android.os.SystemClock.uptimeMillis() - began - downloaded) / 1000} s")
                set(State(Step.READY, m.firstBytes, m.firstBytes, r.films, ArrayList(posters)))
            } catch (e: LibraryFetch.Problem) {
                set(State(Step.PROBLEM, problem = e.kind))
            } catch (e: Exception) {
                Diag.log("library", "library failed: ${e.javaClass.simpleName}")
                if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintLibrary", "library failed: ${e.javaClass.simpleName}")
                // A TV that filled up during the import says so plainly (the page offers "Free up space").
                val full = e is android.database.sqlite.SQLiteFullException || (e is java.io.IOException && (e.message ?: "").contains("ENOSPC|No space".toRegex()))
                set(State(Step.PROBLEM, problem = if (full) LibraryFetch.Problem.Kind.NO_ROOM else LibraryFetch.Problem.Kind.BROKEN))
            } finally {
                RatingsFill.libraryApplying = false   // the fill carries on (it rebuilds with the library in)
            }
        }, "library-job").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
    }

    /** The person said no or left: a found code is let go (nothing downloads), a download stops. */
    fun cancel() {
        cancelled = true
        appRef?.let { prefs(it).edit().remove("pending").remove("undo_kept").apply() }   // a "no" is never undone by a restart
        if (thread?.isAlive != true && (state.step == Step.FOUND || state.step == Step.PROBLEM)) { manifest = null; code = null; set(State(Step.IDLE)) }
    }

    /**
     * "Try again" after a problem: when the code was already found (the internet dropped during the
     * download), the download goes on where it stopped (the parts kept); else back to the code.
     */
    fun retry(context: Context) {
        if (thread?.isAlive == true) return
        if (manifest != null && code != null && state.step == Step.PROBLEM) { cancelled = false; start(context) } else reset()
    }

    /**
     * Test builds only (the Glint test app): point the library at the laptop and open the page.
     *   adb shell am broadcast -a com.osama.xtreamtv.glinttest.LIBRARY --es server http://10.0.2.2:8787/ [--ez open true] [--ez forget true]
     * "forget" removes this TV's code and the downloaded files (the TV's library itself is not touched).
     * Logs that it was set, never the address.
     */
    fun listenForTests(app: android.app.Application) {
        if (!BuildConfig.GLINT_TEST) return
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) {
                i.getStringExtra("server")?.let { LibraryCode.setServerForTests(app, it.ifBlank { null }) }
                // --es family_test on|off: a made-up family code for the made-up dashboard (glint_family_check.py). Never over a real code.
                when (i.getStringExtra("family_test")) {
                    "on" -> if (LibraryCode.saved(app) == null && LibraryCode.server(app).startsWith("http://127.0.0.1")) LibraryCode.save(app, "TESTTEST")
                    "off" -> if (LibraryCode.saved(app) == "TESTTEST") LibraryCode.forget(app, tell = false)
                }
                if (i.getBooleanExtra("forget", false)) {
                    LibraryCode.forget(app)
                    app.getSharedPreferences("library", Context.MODE_PRIVATE).edit().remove("asked").remove("version").remove("folder").remove("pending").remove("undo_kept").apply()
                    LibraryFetch.dir(app.filesDir).deleteRecursively()
                    reset()
                }
                // --ez reimport true: the first import again with the saved code (owner, 28 Nov: every page state checked on
                // the emulator before a merge): the downloaded files and kept keys go, the job carries on as after a stop.
                if (i.getBooleanExtra("reimport", false)) {
                    val c = LibraryCode.saved(app)
                    if (c != null && thread?.isAlive != true) {
                        LibraryFetch.dir(app.filesDir).deleteRecursively()
                        app.getSharedPreferences("library", Context.MODE_PRIVATE).edit().remove("version").remove("folder").remove("undo_kept").putString("pending", c).commit()
                        reset(); resume(app)
                    }
                }
                android.util.Log.i("GlintLibrary", "test: server set=${i.hasExtra("server")} forget=${i.getBooleanExtra("forget", false)} reimport=${i.getBooleanExtra("reimport", false)}")
                if (i.getBooleanExtra("durations", false)) probeDurations(app)
                // --ez packed_compare true: today's rows against the complete packed list on this TV's titles (PackedCompare); --ez packed_clear true removes the list.
                if (i.getBooleanExtra("packed_compare", false)) PackedCompare.start(app)
                if (i.getBooleanExtra("packed_clear", false)) Thread { PackedCompare.clear() }.start()
                // --ez cards_all true: film details by number for every film this playlist needs (held or not: the writes only
                // fill what is missing), to count and time them; --ez cards_missing true: only films the TV does not hold.
                if (i.getBooleanExtra("cards_all", false) || i.getBooleanExtra("cards_missing", false)) Thread({
                    val code = LibraryCode.saved(app)
                    val db = Ratings.db.writableDatabase
                    val packed = Format2Store.clues(db)
                    if (code == null || packed == null) android.util.Log.i("GlintLibrary", "film details: no code or no list") else try {
                        val items = listOfNotNull(Session.streamCache["MOVIE:__all__"], Session.streamCache["SERIES:__all__"]).flatten()
                        val t0 = android.os.SystemClock.uptimeMillis()
                        var refs: Collection<String> = LibraryCards.neededRefs(items, Prefs(app).activeId)
                        android.util.Log.i("GlintLibrary", "film details: ${items.size} titles need ${refs.size} films (decided in ${android.os.SystemClock.uptimeMillis() - t0} ms)")
                        if (i.getBooleanExtra("cards_missing", false)) { val held = Ratings.db.worksHeld(refs); refs = refs.filter { it !in held }; android.util.Log.i("GlintLibrary", "film details: ${refs.size} not held") }
                        if (i.hasExtra("cards_limit")) refs = refs.take(i.getIntExtra("cards_limit", 500))
                        val m = LibraryFetch.manifest2(LibraryCode.server(app), code)
                        LibraryCards.take(app, LibraryCode.server(app), code, refs, packed, m.cardsMax)
                    } catch (e: Exception) { android.util.Log.i("GlintLibrary", "film details problem: ${(e as? LibraryFetch.Problem)?.kind ?: e.javaClass.simpleName}") }
                }, "library-cards-test").apply { isDaemon = true; start() }
                // --ez newplaylist_open true: the "Getting your new playlist ready" page for the active playlist (as after adding it).
                // --ez newplaylist_fresh true (with newplaylist_open): every title decided afresh, answers compared with the last fresh run.
                if (i.hasExtra("newplaylist_fresh")) NewPlaylistJob.freshForTest = i.getBooleanExtra("newplaylist_fresh", false)
                // --es newplaylist_trace "bee movie,persona": those titles log what the matching saw (tag GlintTrace).
                if (i.hasExtra("newplaylist_trace")) NewPlaylistJob.traceForTest = i.getStringExtra("newplaylist_trace")?.split(',')?.map { it.trim().lowercase() }?.filter { it.isNotEmpty() }
                // --es newplaylist_show downloading|ask|nointernet|noroom: the page in that state (mock-ups' numbers, nothing downloaded).
                i.getStringExtra("newplaylist_show")?.let { w -> NewPlaylistJob.showForTest(w); app.startActivity(GlintNewPlaylistActivity.intent(app).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                if (i.getBooleanExtra("newplaylist_open", false)) app.startActivity(GlintNewPlaylistActivity.intent(app).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                // --ez moveover true: the move-over now (old library rows the complete list holds go); --ez moveover_again true: forget it was done.
                if (i.getBooleanExtra("moveover", false) || i.getBooleanExtra("moveover_again", false)) Thread({
                    val db = Ratings.db.writableDatabase
                    if (i.getBooleanExtra("moveover_again", false)) LibraryMoveOver.forget(db)
                    if (i.getBooleanExtra("moveover", false)) {
                        val r = HeavyGate.run("library move-over") { LibraryMoveOver.run(db) }
                        android.util.Log.i("GlintLibrary", "move-over: $r")
                    }
                }, "moveover-test").start()
                // --ez oldnames_out true: TEST (7 Dec) - copies every old name row to old_names_backup.db, then removes them from
                // titles.db; --ez oldnames_back true puts them back from that copy. To see if matching still needs them.
                if (i.getBooleanExtra("oldnames_out", false) || i.getBooleanExtra("oldnames_back", false)) Thread({
                    val out = i.getBooleanExtra("oldnames_out", false)
                    val r = runCatching { HeavyGate.run("old names test") { OldNamesTest.run(app, Ratings.db.writableDatabase, out) } }
                    android.util.Log.i("GlintLibrary", "old names ${if (out) "out" else "back"}: ${r.getOrElse { "failed: ${it.javaClass.simpleName}" }}")
                }, "oldnames-test").start()
                // --ez layer_fold true: folds the changes layer into the list now; --ez layer_status true: logs its size and day.
                if (i.getBooleanExtra("layer_status", false) || i.getBooleanExtra("layer_fold", false) || i.getBooleanExtra("layer_reset", false)) Thread({
                    val db = Ratings.db.writableDatabase
                    // --ez layer_reset true: empties the layer (it is read again from the list's base day at the next update).
                    if (i.getBooleanExtra("layer_reset", false)) { PackedLayer.reset(db); Format2Store.changed?.invoke() }
                    if (i.getBooleanExtra("layer_fold", false)) {
                        val r = HeavyGate.run("library fold") { PackedLayer.fold(db) }
                        Format2Store.changed?.invoke()
                        android.util.Log.i("GlintLibrary", "changes layer: $r")
                    }
                    android.util.Log.i("GlintLibrary", "changes layer: ${PackedLayer.films(db)} films, day ${PackedLayer.day(db)}, base day ${Format2Store.baseDate(db)}")
                }, "layer-test").start()
                // --es layer_feed FILE: reads that day file (in the app's files folder) into the changes layer, timed; --es layer_answers
                // FILE: writes a fingerprint of every group's lines, the list's and the layer's together (to compare two builds).
                if (i.hasExtra("layer_feed") || i.hasExtra("layer_answers") || i.hasExtra("day_apply")) Thread({
                    val db = Ratings.db.writableDatabase
                    i.getStringExtra("layer_feed")?.let { f ->
                        val t0 = android.os.SystemClock.uptimeMillis(); val cpu = android.os.Process.getElapsedCpuTime()
                        val r = runCatching { PackedLayer.feed(db, listOf(java.io.File(app.filesDir, f))) }
                        Format2Store.changed?.invoke()
                        android.util.Log.i("GlintLibrary", "layer feed: $r in ${android.os.SystemClock.uptimeMillis() - t0} ms, processor ${android.os.Process.getElapsedCpuTime() - cpu} ms; ${PackedLayer.lastFeed}; now ${PackedLayer.films(db)} films")
                    }
                    // --es day_apply FILE: the update's other half, that day read into the films this TV holds, timed.
                    i.getStringExtra("day_apply")?.let { f ->
                        val t0 = android.os.SystemClock.uptimeMillis()
                        val r = runCatching { LibraryUpdate.applyForTests(app, java.io.File(app.filesDir, f)) }
                        android.util.Log.i("GlintLibrary", "day applied: $r in ${android.os.SystemClock.uptimeMillis() - t0} ms")
                    }
                    i.getStringExtra("layer_answers")?.let { f ->
                        val read = PackedLayer.view(db).let { l -> { part: Format2.Part, g: Int, base: String -> l?.lines(part, g, base) ?: base.split('\n') } }
                        val t0 = android.os.SystemClock.uptimeMillis()
                        java.io.File(app.filesDir, f).bufferedWriter().use { w ->
                            for (part in Format2.Part.values().take(3)) for (g in 0 until Format2.GROUPS) {
                                val z = db.rawQuery("SELECT z FROM packed WHERE id = ?", arrayOf((part.ordinal * Format2.GROUPS + g).toString())).use { c -> if (c.moveToFirst()) c.getBlob(0) else null }
                                val lines = read(part, g, z?.let(Format2::inflate) ?: "").filter { it.isNotEmpty() }.distinct().sorted()
                                w.write("$part $g ${lines.size} ${lines.hashCode()}\n")
                            }
                        }
                        android.util.Log.i("GlintLibrary", "layer answers written in ${android.os.SystemClock.uptimeMillis() - t0} ms")
                    }
                }, "layer-feed-test").start()
                // --ez list_get true: the complete name list from the family library now (LibraryList.ensure); --ez list_forget true removes it.
                if (i.getBooleanExtra("list_forget", false)) Thread { LibraryList.forget(app); android.util.Log.i("GlintLibrary", "name list forgotten") }.start()
                if (i.getBooleanExtra("list_get", false)) Thread({
                    val code = LibraryCode.saved(app)
                    if (code == null) android.util.Log.i("GlintLibrary", "name list: no code") else try {
                        var last = 0L
                        val r = LibraryList.ensure(app, LibraryCode.server(app), code, progress = { d, a -> val now = android.os.SystemClock.uptimeMillis(); if (now - last > 5000) { last = now; android.util.Log.i("GlintLibrary", "name list: ${d / 1_048_576} of ${a / 1_048_576} MB") } })
                        android.util.Log.i("GlintLibrary", "name list done: took=${r.took} v${r.version} using=${Clues.usingPacked}")
                    } catch (e: Exception) { android.util.Log.i("GlintLibrary", "name list problem: ${(e as? LibraryFetch.Problem)?.kind ?: e.javaClass.simpleName}") }
                }, "library-list-test").apply { isDaemon = true; start() }
                // --ez gc true: the Java heap's live part after a collection (TV check 28 Nov: the heap figure during
                // the keys includes short-lived scraps; this tells what is really held).
                if (i.getBooleanExtra("gc", false)) Thread {
                    val rt = Runtime.getRuntime(); repeat(2) { System.gc(); Thread.sleep(300) }
                    android.util.Log.i("GlintLibrary", "heap after gc: ${(rt.totalMemory() - rt.freeMemory()) / 1_048_576} MB used of ${rt.maxMemory() / 1_048_576} MB")
                }.start()
                // Act as a TV with a family library and no keys (the saved keys stay untouched).
                // --ez report_now true: the match report now (a dashboard removal answers 410: the TV lets go of the code)
                if (i.getBooleanExtra("report_now", false)) Thread({ LibraryUpdate.reportForTests(app) }, "library-report-test").apply { isDaemon = true; start() }
                if (i.hasExtra("heap_stages")) LibraryImport.heapPerStageForTests = i.getBooleanExtra("heap_stages", false)
                if (i.hasExtra("code_only")) { Ratings.keysIgnoredForTests = i.getBooleanExtra("code_only", false); RatingsFill.rebuild() }
                // One daily library update now (no 20 h or first-minute rule): adb ... --ez daily true
                // --ez daily_again true: the last taken day is forgotten first (the same day is taken again, to time it).
                if (i.getBooleanExtra("daily_again", false)) app.getSharedPreferences("library", Context.MODE_PRIVATE).edit().remove("daily_day").commit()
                // --es daily_from 2026-09-01: the TV acts as if its last taken day were that day (step C: a TV off for
                // months takes the catch-up first).
                i.getStringExtra("daily_from")?.takeIf { Regex("^\\d{4}-\\d{2}-\\d{2}$").matches(it) }?.let { app.getSharedPreferences("library", Context.MODE_PRIVATE).edit().putString("daily_day", it).commit() }
                // --es steps http://127.0.0.1:8090/ : a made-up catch-up of 128 files, taken in as a new TV would (LibraryUpdate.stepsTest)
                i.getStringExtra("steps")?.let { app.getSharedPreferences("library", Context.MODE_PRIVATE).edit().putString("steps_test", it)
                    .remove("daily_day").remove("daily_ok_at").remove("steps").remove("steps_for").remove("steps_in").remove("steps_all").commit() }
                if (i.getBooleanExtra("daily", false)) Thread({ LibraryUpdate.run(app, "test") }, "library-update-test").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
                if (i.hasExtra("minutes_off")) { RatingsFill.minutesOffForTests = i.getBooleanExtra("minutes_off", false); RatingsFill.rebuild() }
                if (i.getBooleanExtra("open", false)) app.startActivity(GlintLibraryActivity.intent(app, setup = false).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
        val filter = android.content.IntentFilter("com.osama.xtreamtv.glinttest.LIBRARY")
        // L3 (leftovers): only a sender holding DUMP may send it: adb's shell has it, no installed app can get it.
        val onlyShell = android.Manifest.permission.DUMP
        if (android.os.Build.VERSION.SDK_INT >= 33) app.registerReceiver(receiver, filter, onlyShell, null, Context.RECEIVER_EXPORTED)
        else app.registerReceiver(receiver, filter, onlyShell, null)
    }

    /**
     * Test builds only (matching bench, 25 Nov): the running time the provider gives for a list of films.
     * Reads <external files>/probe-ids.txt (one film id per line), asks get_vod_info for each as background
     * work through the one door (ProviderGate: paced, the screen first), and writes probe-durations.tsv
     * (id, seconds, release year, the provider's TMDB number) beside it, every 50 films. Nothing is kept in the library.
     *   adb shell am broadcast -p com.osama.xtreamtv.glinttest -a com.osama.xtreamtv.glinttest.LIBRARY --ez durations true
     */
    private fun probeDurations(app: android.app.Application) {
        if (!BuildConfig.GLINT_TEST) return
        val dir = app.getExternalFilesDir(null) ?: return
        val ids = java.io.File(dir, "probe-ids.txt").takeIf { it.exists() }?.readLines()?.map { it.trim() }?.filter { it.isNotEmpty() } ?: return
        Thread({
            val api = Session.api(app) ?: return@Thread
            val out = java.io.File(dir, "probe-durations.tsv")
            val done = if (out.exists()) out.readLines().map { it.substringBefore('\t') }.toHashSet() else HashSet()
            val year = Regex("(19|20)[0-9]{2}")
            var n = 0
            var errors = 0
            for (id in ids) {
                if (id in done) continue
                // One at a time, at least half a second apart; five errors in a row stop it (main session's conditions).
                Thread.sleep(500)
                val root = runCatching { kotlinx.coroutines.runBlocking(ProviderGate.Background) { api.rawForTests("action" to "get_vod_info", "vod_id" to id) } }.getOrNull() as? org.json.JSONObject
                if (root == null) { if (++errors >= 5) { android.util.Log.i("GlintLibrary", "probe durations: stopped after 5 errors in a row, $n read"); return@Thread }; continue }
                errors = 0
                val info = root.optJSONObject("info")
                val secs = (info?.optString("duration_secs")?.toLongOrNull() ?: 0L).takeIf { it > 0 }
                    ?: info?.optString("duration")?.split(':')?.mapNotNull { it.toLongOrNull() }?.takeIf { it.size == 3 }?.let { it[0] * 3600 + it[1] * 60 + it[2] } ?: 0L
                val y = (info?.optString("releasedate") ?: "").let { year.find(it)?.value }.orEmpty()
                val tmdb = info?.optString("tmdb_id")?.takeIf { it.isNotBlank() && it != "null" }.orEmpty()
                out.appendText("$id\t$secs\t$y\t$tmdb\n")
                if (++n % 50 == 0) android.util.Log.i("GlintLibrary", "probe durations: $n of ${ids.size}")
            }
            android.util.Log.i("GlintLibrary", "probe durations: done, $n read")
        }, "library-probe").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
    }

    /** Back to the start (a new code, a closed problem). */
    fun reset() { if (thread?.isAlive != true) { manifest = null; code = null; set(State(Step.IDLE)) } }
}
