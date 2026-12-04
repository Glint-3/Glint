package com.osama.xtreamtv

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.SystemClock
import org.json.JSONObject
import java.io.IOException

/**
 * The whole-playlist fill (work list Sections 1-7, 2026-11-10): the scores of every movie and series
 * that has an id, asked for quietly in the background, so they are there before a title is shown.
 * It replaces the Home-only pre-fill.
 *
 * Stability first:
 * - One low-priority thread does everything; nothing here runs on the screen's thread.
 * - One request at a time, and one step at a time: a step is either one MDBList group request
 *   ([BATCH] ids, counted by MDBList as one) or one provider request for a movie's details (its id,
 *   cast, director, genre, year and length).
 * - Pace: a step every 5 s while the app is idle (no key for 10 s); nothing while the owner is
 *   browsing; a step every 30 s during steady playback (or none, by the setting); nothing while a
 *   video buffers or starts. In the background it goes on only under the TV's screensaver (see
 *   "Under the screensaver" below), never with the screen off or another app in front.
 * - Any error is logged (counts only) and tried again later; it never reaches the app.
 * - [RESERVE] lookups a day are left for browsing.
 *
 * Privacy: MDBList gets ids, the media type and the key, nothing else. The order (Continue watching
 * and favourites first) is only used here. Logs carry counts, never ids, titles, the key or addresses.
 * Where the fill stopped is not stored separately: a title is done when its answer is in the database,
 * so closing the app or restarting the TV loses nothing.
 */
object RatingsFill {
    /** The largest group MDBList accepted as one request (tested 2026-11-10: 25, 50, 100 and 200 all one request). */
    const val BATCH = 200
    /** Lookups left for normal browsing each day. */
    const val RESERVE = 100

    private const val IDLE_AFTER_KEY_MS = 10_000L

    /** True while the family library's daily update writes (TV check 28 Nov: it waited 13.7 s for the fill's steps). */
    @Volatile var libraryApplying = false
    private const val IDLE_STEP_MS = 5_000L
    /** TMDB steps are small (a search and a title's details): one every 1.5 s while idle. */
    private const val TMDB_STEP_MS = 1_500L
    private const val PLAYING_STEP_MS = 30_000L
    /** The provider's pace under the screensaver (one light request each time). */
    private const val PROVIDER_IDLE_STEP_MS = 1_200L
    /** At full speed: two questions a second (each is one small request). */
    private const val PROVIDER_FAST_STEP_MS = 500L
    /** Films asked from TMDB at the same moment at full speed. */
    private const val FAST_DETAILS = 8
    /**
     * Glint test builds only (a measurement, never a setting): how many films are asked from TMDB at
     * the same moment. Above [FAST_DETAILS] it is a burst: reading known films comes before every
     * other question, to find the pace a TV can really hold. Not kept between starts.
     */
    @Volatile var burst = 0
    private const val BURST_MAX = 32
    private var clueLate = 0
    /** Films read whole before this queue was made (any version of the harvest): for [askedAndKnown]. */
    private var knownFilms = HashSet<String>()
    private val missedPosters = ArrayList<Pair<String, String>>()
    /** Names asked from TMDB at the same moment at full speed. */
    private const val FAST_LOOKUPS = 6
    private var asked = 0; private var missed = 0; private var missTmdbPoster = 0; private var missNameYear = 0; private var missNoYear = 0
    private var lastOnlineLook = 0L
    private val detailPool by lazy { java.util.concurrent.Executors.newFixedThreadPool(BURST_MAX) { r -> Thread(r, "fill-details").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } } }
    private const val STEADY_MS = 15_000L
    private val RETRY_MS = longArrayOf(30_000L, 120_000L, 600_000L)

    enum class State {
        OFF, STARTING, FILLING, BROWSING, PLAYBACK, TOMORROW, OFFLINE, DONE, BAD_KEY, STOPPED,
        /** Every title has scores; old ones are being asked again (after Refresh saved scores, or when they expire). */
        REFRESHING,
        /** The day's lookups are used, but ids are still being found for tomorrow. */
        IDS_ONLY,
        /** Every score is in; cast, director, genres, the story and keywords are being added (TMDB). */
        DETAILS,
    }

    /**
     * A title waiting. One with no id also carries its name and poster address (the same texts the
     * list holds, not copies), so TMDB can be asked after the big lists have left memory.
     */
    private class Job(val type: ContentType, val id: String, val ref: String?, val year: String?, val rank: Long, val refresh: Boolean = false,
        val name: String? = null, val image: String? = null,
        /** Asked from TMDB again with the new name rules: the provider already said it has no id. */
        val retry: Boolean = false,
        /** The provider was asked and had no id: TMDB by its name, never the provider again. */
        val owed: Boolean = false,
        /** Matched on its name alone ([ref]): the provider's own film number confirms or corrects it. */
        val verify: Boolean = false,
        /** No film number, several films of its name: its details are read again for the running time. */
        val minutes: Boolean = false) {
        /** How many times the provider gave no answer for it. */
        var tries = 0
    }

    /**
     * The fill's rules (fd5). 2 (2026-11-18): TMDB is asked with the golden-set name rules, titles
     * with no year too, and every title given up before is asked once more.
     */
    private const val FILL_RULES = 4

    // This session, for the diagnostics report's summary (counts only).
    @Volatile private var groupsSent = 0
    @Volatile private var titlesAsked = 0
    @Volatile private var titlesFound = 0
    @Volatile private var providerAsked = 0

    /** One line for the report's summary; null when the fill has done nothing since the app started. */
    fun summaryLine(): String? {
        if (total == 0 && groupsSent == 0) return null
        return "${state.name.lowercase()} · $ready of $total ready · since the app started: $groupsSent groups ($titlesAsked titles, $titlesFound found) · " +
            "TMDB named $tmdbFound of $tmdbAsked · provider asked $providerAsked · $noId without an id · details added $detailsAdded, $detailsLeft to go" +
            (if (idleRuns > 0 || idleRun) " · while idle (screensaver or screen off): $idleRuns times, $idleMinutes min, $idleTitles titles" + (if (idleRun) " (working now)" else "") else "") +
            (if (offMinutes > 0 || screenOff) " · with the screen off: $offMinutes min" + (if (screenOff && idleRun) " (now)" else "") else "") +
            (if (!Ratings.fillWhenIdle) " · keep filling when idle: off" else "")
    }

    private lateinit var app: Application
    @Volatile private var foreground = 0
    @Volatile private var thread: Thread? = null

    @Volatile var state = State.OFF
        private set

    // The player: open, playing, buffering; and since when it has played steadily.
    @Volatile private var playerOpen = false
    /** A film, an episode or a live channel plays in the player (the daily library update waits). */
    val playerIsOpen: Boolean get() = playerOpen
    @Volatile private var playing = false
    @Volatile private var buffering = false
    @Volatile private var steadySince = 0L

    // The queue: only the worker thread touches it.
    private val idQueue = ArrayDeque<Job>()
    private val refQueue = ArrayList<Job>()
    /** Movies TMDB didn't recognise: their details are asked from the provider, one every 5 s. */
    private val providerQueue = ArrayDeque<Job>()
    /**
     * The minutes read (owner and main session, 25 Nov): titles with no film number whose name has several
     * films, read once more for the provider's running time ([Harvest.pickByMinutes]). The lane's last kind
     * of question: only when its own queue is empty, at its own pace and pauses; never in the first minute
     * after the queue is made, while the library downloads or is taken in, or while a list is read again;
     * at most [MINUTES_A_DAY] a day; five failures in a row stop it until the next start.
     */
    private val minutesQueue = ArrayDeque<Job>()
    /** Test builds only: the running-time pick and its minutes read off (glinttest.LIBRARY --ez minutes_off true), to time the queue without them. */
    @Volatile var minutesOffForTests = false
    private const val MINUTES_A_DAY = 3_000
    private const val MINUTES_AFTER_START_MS = 60_000L
    @Volatile private var minutesFails = 0
    @Volatile private var minutesStopped = false
    private var minutesRead = 0
    /**
     * Titles whose id is known but whose work has no cast, genres, story or keywords yet (the scores
     * come from MDBList with nothing else): TMDB is asked once per work, by its id.
     */
    private val detailQueue = ArrayDeque<Job>()
    /** Works TMDB has been asked everything about (from the database, kept up to date here). */
    private var fullRefs = HashSet<String>()
    @Volatile private var detailsLeft = 0
    private var detailTurn = false
    @Volatile private var detailsAdded = 0
    @Volatile private var lastProviderAt = 0L
    private var tmdbAsked = 0
    private var tmdbFound = 0
    // For the time estimate: titles taken for TMDB, how many went on to the provider, and the time it took.
    @Volatile private var tmdbTried = 0
    @Volatile private var tmdbPassedOn = 0
    @Volatile private var tmdbSpentMs = 0L
    private var builtFor: String? = null
    private var builtAt = 0L
    /** Which lists the queue was made from: their identity and size, not the lists (they must be free to leave memory). */
    private var builtLists: List<Long> = emptyList()
    private fun mark(list: List<StreamItem>?): Long = if (list == null) -1L else System.identityHashCode(list).toLong() * 100_000L + list.size
    @Volatile private var stale = true

    // Progress, for Settings.
    @Volatile private var total = 0
    @Volatile private var ready = 0
    @Volatile private var noId = 0
    @Volatile private var idsLeft = 0
    @Volatile private var refsLeft = 0
    /** Of [idsLeft], how many wait for TMDB (the rest wait for the provider). */
    @Volatile private var quickLeft = 0

    private var lastStepAt = 0L
    private var lastBatchAt = 0L
    @Volatile private var fails = 0
    @Volatile private var retryAt = 0L
    @Volatile private var stopped = false
    private var stoppedAt = 0L

    /**
     * The lanes (2026-11-20). The provider, TMDB and MDBList are asked beside each other, each at its
     * own pace, where they waited for each other in one line before:
     * - the worker's lane: TMDB (names looked up, known films read; several at the same moment at
     *   full speed) and MDBList's groups;
     * - the provider's lane ([providerTick], its own thread): one movie's details at a time.
     * [gate] guards the queue and the counts; it is let go while a lane waits for an answer
     * ([unlocked]), so the other lane works meanwhile. [work] is held by a lane for its whole step
     * and, alone, by the library backup, restore, clear and undo ([exclusive]): those never overlap
     * a step, as before.
     */
    internal val gate = java.util.concurrent.locks.ReentrantLock(true)
    internal val work = java.util.concurrent.locks.ReentrantReadWriteLock(true)

    /** The library backup, restore, clear and undo: no lane is in a step meanwhile. */
    internal inline fun <T> exclusive(block: () -> T): T {
        val w = work.writeLock(); w.lock()
        try { gate.lock(); try { return block() } finally { gate.unlock() } } finally { w.unlock() }
    }

    /** One step of a lane, with the queue in hand. */
    private inline fun <T> step(block: () -> T): T {
        val r = work.readLock(); r.lock()
        try { gate.lock(); try { return block() } finally { gate.unlock() } } finally { r.unlock() }
    }

    /** Inside a step: the queue is let go while an answer is waited for, and taken again. */
    private inline fun <T> unlocked(block: () -> T): T {
        gate.unlock()
        try { return block() } finally { gate.lock() }
    }

    /** A new queue was made: what a lane took from the old one is dropped. */
    @Volatile private var made = 0

    /** Playlists already checked this session for titles kept from a restore. */
    private val adopted = HashSet<String>()

    /** Home's rows: their titles go right after Continue watching and favourites ("TYPE:id"). */
    @Volatile private var homeFirst: Set<String> = emptySet()

    fun init(application: Application) {
        app = application
        watchScreen()
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                foreground++
                endIdleRun("the app is on screen again")
                if (thread == null) start()
            }
            override fun onActivityStopped(activity: Activity) {
                foreground = (foreground - 1).coerceAtLeast(0)
                if (foreground == 0) {
                    leftFrontAt = SystemClock.elapsedRealtime()
                    // The screensaver took the screen from the app: the fill may go on under it.
                    if (dreaming) beginIdleRun()
                }
            }
            override fun onActivityCreated(activity: Activity, state: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    // ---- Under the screensaver (approved 2026-11-12) ----
    //
    // The TV's first night (2026-11-11): the screensaver came on 5 minutes after the last key, Android
    // put the app in the background, and the fill stood still for 20 hours with 22,000 titles to go.
    // Now: when the screensaver takes the screen from the app, the fill goes on, kept alive by a small
    // service with a notice (FillService). It ends when the screensaver ends, the screen goes off, the
    // app comes back, or there is nothing left to do. Another app in front: never.
    //
    // 2026-11-13 (owner: the TV keeps its Wi-Fi with the screen off): the screen going off no longer
    // stops it. The service keeps the processor and Wi-Fi awake while it works ([FillService]); it
    // ends when the app is opened, the screen comes back on another app, or nothing is left.

    @Volatile private var dreaming = false
    @Volatile private var idleRun = false
    @Volatile private var leftFrontAt = 0L
    private var idleRunAt = 0L
    private var idleRunReady = 0
    private var listsReleased = false
    private var dreamAt = 0L
    // This session, for the report's summary.
    @Volatile private var idleRuns = 0
    @Volatile private var idleMinutes = 0L
    @Volatile private var idleTitles = 0
    /** The screen is off (since [screenOffAt]); minutes filled with it off, this session. */
    @Volatile private var screenOff = false
    private var screenOffAt = 0L
    @Volatile private var offMinutes = 0L

    /** True while the fill is working under the screensaver. */
    val underScreensaver: Boolean get() = idleRun

    private fun watchScreen() {
        val filter = android.content.IntentFilter().apply {
            addAction(android.content.Intent.ACTION_DREAMING_STARTED)
            addAction(android.content.Intent.ACTION_DREAMING_STOPPED)
            addAction(android.content.Intent.ACTION_SCREEN_OFF)
            addAction(android.content.Intent.ACTION_SCREEN_ON)
        }
        runCatching {
            app.registerReceiver(object : android.content.BroadcastReceiver() {
                override fun onReceive(context: android.content.Context, intent: android.content.Intent) = screenEvent(intent.action)
            }, filter)
        }
    }

    private fun screenEvent(action: String?) {
        when (action) {
            android.content.Intent.ACTION_DREAMING_STARTED -> {
                // Only when this app was the one on screen (it is stopped a moment before or after).
                val front = foreground > 0 || SystemClock.elapsedRealtime() - leftFrontAt < 15_000
                dreaming = front
                dreamAt = SystemClock.elapsedRealtime()
                note("screensaver started, the app was ${if (front) "on screen" else "not on screen"}")
                if (front && foreground == 0) beginIdleRun()
            }
            android.content.Intent.ACTION_DREAMING_STOPPED -> {
                if (dreamAt != 0L) note("screensaver ended after ${(SystemClock.elapsedRealtime() - dreamAt) / 60_000} min")
                dreaming = false; dreamAt = 0L
                endIdleRun("the screensaver ended")
            }
            android.content.Intent.ACTION_SCREEN_OFF -> {
                if (dreamAt != 0L) note("the screen went off ${(SystemClock.elapsedRealtime() - dreamAt) / 60_000} min after the screensaver started")
                val front = foreground > 0 || dreaming || idleRun || SystemClock.elapsedRealtime() - leftFrontAt < 15_000
                dreaming = false; dreamAt = 0L
                screenOff = true
                screenOffAt = SystemClock.elapsedRealtime()
                // The fill goes on with the screen off when this app was the one on screen (or already
                // filling under the screensaver); another app on screen: it stays stopped.
                note("screen off, the app was ${if (front) "on screen: filling goes on" else "not on screen"}")
                if (front && !idleRun) beginIdleRun()
            }
            android.content.Intent.ACTION_SCREEN_ON -> {
                if (screenOff) {
                    val minutes = (SystemClock.elapsedRealtime() - screenOffAt) / 60_000
                    if (idleRun) offMinutes += minutes
                    note("screen on after $minutes min off" + if (idleRun) ", $ready of $total ready" else "")
                }
                screenOff = false
                // The family library's daily update gets its chance (it checks its own rules: once in 20 h, no player).
                LibraryUpdate.maybe(app, "screen")
                // The TV woke to its own home or another app (not this one): the fill stops there.
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    if (idleRun && foreground == 0 && !dreaming && !screenOff) endIdleRun("the screen came back on another app")
                }, 15_000)
            }
        }
    }

    /** The automatic checks stand in for the TV's screensaver and its screen going off. Test builds only. */
    internal fun screenEventForTests(action: String) { if (BuildConfig.DEBUG) screenEvent(action) }

    @Synchronized private fun beginIdleRun() {
        if (idleRun || !Ratings.isOn || !Ratings.fillWhole || !Ratings.fillWhenIdle || !Ratings.keyWorks) return
        if (state == State.DONE || stopped) return
        // Android may refuse a service started from the background (12 and later): then nothing changes.
        if (!FillService.start(app)) { note("fill: the TV did not allow filling while idle"); return }
        idleRunAt = SystemClock.elapsedRealtime()
        idleRunReady = ready
        listsReleased = false
        idleRun = true
        note("fill: goes on while the TV is idle (${if (screenOff) "screen off" else "screensaver"}), $ready of $total ready")
    }

    @Synchronized private fun endIdleRun(why: String) {
        if (!idleRun) return
        idleRun = false
        FillService.stop(app)
        // What was found is written to the database now, off the screen's thread.
        Thread({ runCatching { Ratings.flush() } }, "ratings-fill-save").start()
        val minutes = (SystemClock.elapsedRealtime() - idleRunAt) / 60_000
        idleRuns++; idleMinutes += minutes; idleTitles += (ready - idleRunReady).coerceAtLeast(0)
        if (screenOff) offMinutes += (SystemClock.elapsedRealtime() - screenOffAt) / 60_000
        note("fill: stopped after $minutes min idle ($why), ${(ready - idleRunReady).coerceAtLeast(0)} more titles ready, $ready of $total")
    }

    /** Android's limit for this kind of background work was reached (6 hours a day on Android 15). */
    internal fun serviceTimedOut() = endIdleRun("Android's daily limit for background work")

    /** The TV would not show the notice the service needs. */
    internal fun serviceRefused() = endIdleRun("the TV did not allow it")

    @Synchronized private fun start() {
        if (thread != null) return
        thread = Thread({
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
            // The app's start (lists, Home) comes first.
            lastStepAt = SystemClock.uptimeMillis() + 20_000
            while (true) {
                try {
                    Thread.sleep(if (runCatching { Ratings.fillFast }.getOrDefault(false)) 250 else 1000)
                    tick()
                } catch (t: Throwable) {
                    // Never the app's problem: logged without private data, tried again later.
                    note("fill: ${t.javaClass.simpleName}, will try again")
                    failed()
                }
            }
        }, "ratings-fill").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
        Thread({
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
            while (true) {
                try {
                    Thread.sleep(200)
                    providerTick()
                } catch (t: Throwable) {
                    note("fill: provider lane ${t.javaClass.simpleName}, will try again")
                    runCatching { Thread.sleep(5_000) }
                }
            }
        }, "fill-provider").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
    }

    // ---- What the rest of the app tells the fill ----

    /** The player's state: [open] while its screen shows; the fill slows down or waits. */
    fun player(open: Boolean, isPlaying: Boolean, isBuffering: Boolean) {
        if (isPlaying && !playing) steadySince = SystemClock.uptimeMillis()
        playerOpen = open
        playing = open && isPlaying
        buffering = open && isBuffering
    }

    /**
     * A video is starting, buffering, or not yet steady: the library's download and import wait (the
     * hotspot and the TV's one writer are the video's first). Same rule as the fill's own pause.
     */
    fun videoBusy(): Boolean = playerOpen && (buffering || (playing && SystemClock.uptimeMillis() - steadySince < STEADY_MS))

    /** The queue is made again (a refresh, another playlist, new titles). */
    fun rebuild() { stale = true }

    /** Remove key: the fill stops and its queue is emptied. */
    fun reset() {
        stale = true
        total = 0; ready = 0; noId = 0; idsLeft = 0; refsLeft = 0
        state = State.OFF
    }

    /** Home's rows, so their titles are filled early. Kept on the TV only. */
    fun homeRows(items: List<StreamItem>) {
        val set = HashSet<String>()
        for (i in items) if (i.type != ContentType.LIVE) set.add("${i.type.name}:${i.ratingId ?: i.id}")
        if (set != homeFirst) { homeFirst = set; if (state == State.DONE) return else stale = true }
    }

    /** A category was opened: the ones opened most are filled before the rest. Kept on the TV only. */
    fun noteCategory(type: ContentType, categoryId: String?) {
        if (type == ContentType.LIVE || categoryId == null || !Ratings.fillOn) return
        val pl = Prefs(app).activeId ?: return
        runCatching {
            val sp = Stores.open(app, "ratings_fill")
            val o = JSONObject(sp.getString("opens_$pl", "{}") ?: "{}")
            val k = "${type.name}:$categoryId"
            o.put(k, o.optInt(k) + 1)
            sp.edit().putString("opens_$pl", o.toString()).apply()
        }
    }

    // ---- For Settings ----

    class Progress(val state: State, val ready: Int, val total: Int, val noId: Int, val secondsLeft: Long, val needsTomorrow: Boolean, val detailsLeft: Int = 0)

    fun progress(): Progress {
        val batches = (refsLeft + idsLeft + BATCH - 1) / BATCH
        val quick = if (Tmdb.usable) quickLeft else 0
        // Of the titles TMDB has been asked about this session, the share it could not name goes on to
        // the provider (one every 5 s). Before 30 titles have been tried, half is assumed.
        val toProvider = if (tmdbTried >= 30) tmdbPassedOn.toDouble() / tmdbTried else 0.5
        val perQuick = (TMDB_STEP_MS + if (tmdbTried > 0) tmdbSpentMs / tmdbTried else 1000L) / 1000.0
        val details = if (Tmdb.usable) detailsLeft else 0
        val seconds = (quick * perQuick + details * (TMDB_STEP_MS + 500) / 1000.0 + (idsLeft - quick + quick * toProvider) * (IDLE_STEP_MS / 1000) + batches * (IDLE_STEP_MS / 1000)).toLong()
        val allowance = (Ratings.left() - RESERVE).coerceAtLeast(0)
        return Progress(state, ready, total, noId, seconds, batches > allowance, details)
    }

    // ---- The worker ----

    private fun tick() {
        val background = foreground == 0
        if (background && !idleRun) return
        // With a family library and no keys (or a refused key) it still runs: the library's matches, the
        // running-time pick and the provider's own answers; MDBList and TMDB are left out (library by code, 26 Nov).
        if (!Ratings.fillWhole || !(Ratings.isOn || Ratings.libraryOn)) { state = State.OFF; endIdleRun("the fill is switched off"); return }
        if (Ratings.isOn && !Ratings.keyWorks && !Ratings.libraryOn) { state = State.BAD_KEY; endIdleRun("the key was not accepted"); return }
        if (background && !Ratings.fillWhenIdle) { endIdleRun("switched off in Settings"); return }
        if (libraryApplying) return   // the library's daily update goes first; the fill carries on after it
        val now = SystemClock.uptimeMillis()
        val fast = Ratings.fillFast
        // At full speed it only steps aside for two seconds after a key, so moving stays smooth.
        if (!background && now - Diag.lastKeyAt < (if (fast) 2_000L else IDLE_AFTER_KEY_MS)) { if (state != State.DONE) state = State.BROWSING; return }
        if (playerOpen) {
            if (!Ratings.fillDuringPlayback && (playing || buffering)) { state = State.PLAYBACK; return }
            if (buffering || (playing && now - steadySince < STEADY_MS)) { state = State.PLAYBACK; return }
        }
        val quick = !playing && Tmdb.usable && (idQueue.isNotEmpty() || detailQueue.isNotEmpty())
        // Under the screensaver nobody is watching: TMDB steps twice as often (still far inside TMDB's
        // limits); the whole library then fills in one night instead of two (fd5, 2026-11-18).
        // The provider's own answers come first for movies (fd5, measured 2026-11-18: the provider has
        // the TMDB id for 88% of the movies the names could not match): one question every 1.2 s under the
        // screensaver, every 5 s otherwise, on its own clock beside TMDB's.
        // Left alone for two minutes with the app in front counts like the screensaver (2026-11-18: the
        // TV stayed awake on Home all evening, so the fast pace never started).
        val resting = fast || background || now - Diag.lastKeyAt > 120_000L
        val tmdbStep = if (resting) TMDB_STEP_MS / 2 else TMDB_STEP_MS
        // (The provider is asked in its own lane, [providerTick].)
        if (now - lastStepAt < (if (playing) PLAYING_STEP_MS else if (quick) tmdbStep else IDLE_STEP_MS)) return
        // Stopped after repeated failures: tried again once the internet works and 15 minutes have passed
        // (TV report 2026-11-13: it stayed stopped from 04:14 until the app was closed, internet back or not).
        if (stopped && online() && SystemClock.uptimeMillis() - stoppedAt > 15 * 60_000L) {
            stopped = false; fails = 0; retryAt = 0L
            note("fill: trying again (the internet works again)")
        }
        if (stopped) { state = State.STOPPED; endIdleRun("too many failed requests"); return }
        if (now < retryAt) {
            // Waiting because there was no internet: looked at every half minute, and carried on as
            // soon as it is back (TV, 2026-11-20: the connection came back and the fill still waited).
            val waitingForInternet = fails > RETRY_MS.size && now - lastOnlineLook > 30_000L
            if (waitingForInternet) lastOnlineLook = now
            if (waitingForInternet && online()) {
                retryAt = 0L; fails = 0
                note("fill: the internet is back, carrying on")
            } else { state = State.OFFLINE; return }
        }

        val pl = Prefs(app).activeId ?: return
        val lists = listOf(ContentType.MOVIE, ContentType.SERIES).map { Session.streamCache["${it.name}:__all__"] }
        val marks = lists.map(::mark)
        val none = lists.all { it == null }
        // The lists are not in memory (under the screensaver, or just back from it) and the queue made
        // from them is still good: it is worked on as it is. The queue carries what it needs.
        val keep = none && !stale && builtFor == pl
        // New lists (another playlist, a reload with new titles): the queue is made again.
        if (!keep && (stale || builtFor != pl || marks != builtLists || now - builtAt > 6 * 60 * 60 * 1000L)) {
            if (none) {
                state = State.STARTING; lastStepAt = now
                endIdleRun("the lists were not in memory")
                return
            }
            // "Make the queue again" asked for from here on (a setting changed, a key saved) is for the
            // next one: the mark is taken down before the queue is made, not after.
            stale = false
            try { build(pl, lists) } catch (t: Throwable) { stale = true; throw t }
            builtLists = marks
            lastStepAt = now
            return
        }
        // TMDB is there (a key that works). [Tmdb.usable] is also false for the seconds or minutes after
        // TMDB said "slow down": that is a wait, never a reason to treat titles as if there were no TMDB
        // (code check, 2026-11-20: series were dropped and owed questions lost on one 429).
        val tmdbOn = Tmdb.hasKey && Tmdb.keyWorks
        val detailsWait = detailQueue.isNotEmpty() && tmdbOn
        // Read last: the provider's lane may hold a title it took from its queue and has not answered yet.
        if (idQueue.isEmpty() && refQueue.isEmpty() && providerQueue.isEmpty() && !detailsWait && !providerBusy) {
            if (Ratings.fillFast) { Ratings.fillFast = false; note("fill: done, full speed switched off") }
            state = State.DONE; endIdleRun("everything is filled"); return
        }
        // Under the screensaver for half a minute with the queue ready: the big lists leave memory.
        // They are read again from the TV's own copy when the app comes back.
        if (background && !listsReleased && SystemClock.elapsedRealtime() - idleRunAt > 30_000) {
            listsReleased = true
            Session.streamCache.clear()
            note("fill: the big lists left memory, the queue keeps ${idQueue.size + providerQueue.size + refQueue.size} titles")
        }

        val noIdsLeft = idQueue.isEmpty() && providerQueue.isEmpty()
        val batchDue = refQueue.isNotEmpty() && now - lastBatchAt >= IDLE_STEP_MS && (refQueue.size >= BATCH || noIdsLeft || now - lastBatchAt > 10 * 60 * 1000L)
        val canAsk = System.currentTimeMillis() >= Ratings.blockedUntil() && Ratings.left() > RESERVE
        step {
            // The library data may have been restored or cleared while this waited: start from a new queue.
            if (stale) return
            val bursting = burst > FAST_DETAILS && fast && detailQueue.isNotEmpty() && Tmdb.usable
            if (bursting) { detailStep(); lastStepAt = 0L; return }
            when {
                batchDue && canAsk -> batchStep(pl)
                // Finding ids and completing titles that already have one take turns with TMDB: the
                // titles with scores are the ones on screen, and should not wait for thousands of others.
                idQueue.isNotEmpty() && Tmdb.usable -> {
                    detailTurn = !detailTurn
                    if (detailTurn && detailQueue.isNotEmpty()) detailStep() else tmdbStep(pl)
                }
                !noIdsLeft && !Ratings.askProvider -> {
                    // "Ask the provider for missing IDs" is off: these titles are left to their own pages
                    // (nothing is saved about them, so they are tried again when the switch goes back on).
                    // (Titles waiting only to be checked have their match already: they are not "no id".)
                    val left = providerQueue.count { !it.verify } + if (tmdbOn) 0 else idQueue.size
                    providerQueue.clear()
                    if (!tmdbOn) idQueue.clear()
                    total -= left; noId += left
                    counts()
                    return
                }
                // The provider's lane asks the provider; here TMDB completes the titles whose id is known.
                !noIdsLeft -> if (!playing && detailQueue.isNotEmpty() && Tmdb.usable) detailStep() else return
                detailQueue.isNotEmpty() && Tmdb.usable -> detailStep()
                !canAsk && refQueue.isNotEmpty() -> { state = State.TOMORROW; lastStepAt = now; endIdleRun("today's lookups are used"); return }
                else -> return
            }
        }
        // Out of lookups for today while ids are still being found: said plainly.
        if (!canAsk && refQueue.isNotEmpty() && state == State.FILLING) state = State.IDS_ONLY
        lastStepAt = SystemClock.uptimeMillis()
    }

    /**
     * The queue is made in its turn among the big jobs ([HeavyGate]), and the turn comes BEFORE the locks of [step]
     * (2 Dec, on the TV: with the locks first, it waited for the turn while the library's daily update, which had the
     * turn, waited for the locks; both stood still for good).
     */
    internal fun <T> queueTurn(block: () -> T): T = HeavyGate.run("fill queue") { step(block) }

    /** The queue: type, id, reference and year only, never whole titles; in the owner's order. */
    private fun build(pl: String, lists: List<List<StreamItem>?>) {
        val builtStart = SystemClock.uptimeMillis()
        try { queueTurn { buildQueue(pl, lists); made++ } } finally {
            if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintData", "queue: made in ${SystemClock.uptimeMillis() - builtStart} ms")
        }
    }

    private fun buildQueue(pl: String, lists: List<List<StreamItem>?>) {
        idQueue.clear(); refQueue.clear(); providerQueue.clear(); detailQueue.clear(); minutesQueue.clear()
        val tmdb = Tmdb.hasKey && Tmdb.keyWorks
        fullRefs = if (tmdb) runCatching { Ratings.db.fullRefs() }.getOrDefault(HashSet()) else HashSet()
        knownFilms = runCatching { Ratings.db.harvestedRefs(1) }.getOrDefault(HashSet())
        val wanted = HashSet<String>()
        val more = ArrayList<Job>()
        val prefs = Prefs(app)
        // A playlist added after a library restore: the titles kept for it are used now.
        if (adopted.add(pl)) prefs.activePlaylist?.let { p -> runCatching { Library.adoptKept(app, p) } }
        if (tmdb) {
            val sp = Stores.open(app, "ratings_fill")
            if (sp.getInt("rules", 1) < FILL_RULES) {
                runCatching { Ratings.db.dropTaughtPosters() }
                for (p in prefs.playlists()) sp.edit().remove("self_taught_${p.id}").remove("taught_${p.id}").apply()
                val n = runCatching { Ratings.db.oweTmdbByName() }.getOrDefault(-1)
                if (n >= 0) {
                    sp.edit().putInt("rules", FILL_RULES).apply(); note("fill: new name rules, $n titles with no id asked from TMDB by name again")
                    if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintData", "owed: $n titles with no id are asked from TMDB by name again")
                }
            }
        }
        val first = HashSet<String>()
        for (type in listOf(ContentType.MOVIE, ContentType.SERIES)) {
            for (w in prefs.continueWatching(type)) first.add("${type.name}:${w.seriesId ?: w.id}")
            for (f in prefs.favorites(type)) first.add("${type.name}:${f.id}")
        }
        val home = homeFirst
        val opened: Map<String, Int> = runCatching {
            val o = JSONObject(Stores.open(app, "ratings_fill").getString("opens_$pl", "{}") ?: "{}")
            o.keys().asSequence().associateWith { o.optInt(it) }
        }.getOrDefault(emptyMap())
        var all = 0; var done = 0; var none = 0
        // The same title already answered (another playlist, or another copy here) is not asked again.
        val known = Ratings.freshByRef()
        val reused = HashMap<String, Ratings.Entry>()
        val ids = ArrayList<Job>(); val refs = ArrayList<Job>(); val toProvider = ArrayList<Job>()
        // After the upgrade that made the clues small: the room they took is given back, once.
        // Smaller library (4 Dec): the title page's data packed, Search's names for this TV's works only; then the tidying gives the room back.
        runCatching { Ratings.db.packExtrasIfDue() }.onSuccess { if (it > 0 && BuildConfig.GLINT_TEST) android.util.Log.i("GlintData", "extras packed: $it") }
        runCatching { Ratings.db.syncNameSearch() }
        if (runCatching { Ratings.db.vacuumIfDue() }.getOrDefault(false)) note("fill: the library was tidied after its upgrade")
        // The other playlists teach first, from their saved lists (once each, nobody is asked).
        val taughtNow = runCatching { Harvest.teachFromSavedLists(app, pl) }.getOrDefault(0)
        if (taughtNow > 0) {
            note("fill: $taughtNow titles of the other playlists taught their posters and names")
            if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintData", "clues: taught by $taughtNow titles of the other playlists, from their saved lists")
        }
        // One library for all playlists: the clues every playlist has taught so far.
        // Each title is looked up in the library itself: the clues are never all read into memory
        // (TV, 2026-11-20: 780,000 clues read at once took minutes and 80 MB).
        val fromClues = ArrayList<Triple<String, String, String>>()
        // Matched on the name alone (now or before): checked against the provider's own film number,
        // after every title that has no match at all (the provider is asked in the order that gives most).
        val likely = ArrayList<Pair<String, String>>()
        val verify = ArrayList<Job>()
        val teachers = ArrayList<Pair<StreamItem, String>>()
        val minutesWanted = ArrayList<Pair<String, Job>>()
        var byPoster = 0; var byName = 0; var byMinutes = 0
        // y20, owner 4 Dec: how many titles had their film at once, before any question (kept, saved by the library's
        // take-in or an earlier fill, the provider's own number, or the clues), and of how many.
        var atOnce = 0; var atKept = 0; var atNumber = 0; var titlesSeen = 0
        var minutesNanos = 0L
        for (list in lists) {
            if (list.isNullOrEmpty()) continue
            val type = list[0].type
            if (type == ContentType.LIVE) continue
            val kind = if (type == ContentType.MOVIE) "movie" else "show"
            val details = runCatching { Ratings.db.detailIds(pl, type) }.getOrDefault(HashMap())
            // The provider's running times already read (no new question): for the pick by running time.
            val t0 = System.nanoTime()
            val localMin = if (type == ContentType.MOVIE) runCatching { Ratings.db.localMinutes(pl, type) }.getOrDefault(HashMap()) else HashMap()
            // Titles whose details are kept already (read for their running time, or with it): not read again.
            val localKept = if (type == ContentType.MOVIE) runCatching { Ratings.db.localIds(pl, type) }.getOrDefault(HashSet()) else HashSet()
            minutesNanos += System.nanoTime() - t0
            if (BuildConfig.GLINT_TEST && type == ContentType.MOVIE) android.util.Log.i("GlintData", "queue: ${localMin.size} films with the provider's running time and no film number")
            if (BuildConfig.GLINT_TEST && type == ContentType.MOVIE) runCatching {
                Ratings.db.readableDatabase.rawQuery("SELECT t.state, CASE WHEN t.ref IS NULL THEN 'none' WHEN t.ref LIKE 'local/%' THEN 'local' ELSE 'film' END, " +
                    "CASE WHEN w.minutes > 0 THEN 'minutes' ELSE 'no minutes' END, count(*) FROM titles t LEFT JOIN works w ON w.ref = t.ref WHERE t.pl = ? AND t.type = 'MOVIE' GROUP BY 1, 2, 3", arrayOf(pl)).use { c ->
                    while (c.moveToNext()) android.util.Log.i("GlintData", "titles: state ${c.getInt(0)}, link ${c.getString(1)}, ${c.getString(2)}: ${c.getInt(3)}")
                }
            }
            // Matched on the name alone and not checked yet: they teach nothing (a wrong one would spread).
            val unsure = runCatching { Ratings.db.likelyIds(pl, type) }.getOrDefault(HashSet())
            val toCheck = if (type == ContentType.MOVIE && Ratings.askProvider) HashSet(unsure) else HashSet()
            for (item in list) {
                val (saved, savedRef, answered) = Ratings.fillState("$pl:${type.name}:${item.id}")
                val d = details[item.id]
                titlesSeen++
                if (saved != 2 && d?.first == RatingsDb.Detail.BAD_ID) continue
                var ref = savedRef ?: item.tmdb?.let { "tmdb/$kind/$it" } ?: d?.second
                if (savedRef != null) atKept++ else if (ref != null) atNumber++
                // No link yet: the clues may know it at once (its poster file, or its name), with no question asked.
                if (ref == null && d?.first != RatingsDb.Detail.BAD_ID) Harvest.lookup(type, item.name, item.year, item.image, item.categoryIds.firstNotNullOfOrNull { Versions.categoryYearOf["${type.name}:$it"] }, item.rating)?.let { (found, how) ->
                    ref = found
                    fromClues.add(Triple(type.name, item.id, found))
                    if (how == "poster") byPoster++ else byName++
                    if (how != "poster" && how != "name and year") { likely.add(type.name to item.id); unsure.add(item.id); if (type == ContentType.MOVIE && Ratings.askProvider) toCheck.add(item.id) }
                }
                // Still none, and its details were read before (no film number): several films of its name told
                // apart by the provider's running time. It teaches nothing (a wrong one would spread).
                val t1 = System.nanoTime()
                val byLength = if (ref == null && !minutesOffForTests && d?.first != RatingsDb.Detail.BAD_ID) localMin[item.id]?.let { m -> pickedByMinutes(type, item.name, item.year, m) } else null
                minutesNanos += System.nanoTime() - t1
                if (byLength != null) byLength.let { found ->
                    ref = found
                    fromClues.add(Triple(type.name, item.id, found))
                    byMinutes++; unsure.add(item.id)
                }
                if (ref != null) atOnce++
                // A matched title teaches its own poster file and name to the next playlist.
                if (item.id !in unsure) ref?.takeIf { it.startsWith("tmdb/") }?.let { teachers.add(item to it) }
                val key = "${type.name}:${item.id}"
                if (item.id in toCheck && type == ContentType.MOVIE) ref?.let { verify.add(Job(type, item.id, it, item.year, 0L, name = item.name, image = item.image, verify = true)) }
                val rank = FillOrder.rank(key in first, key in home, item.categoryIds.any { (opened["${type.name}:$it"] ?: 0) > 0 }, item.added)
                // Its id is known and TMDB has not been asked about it yet: once per work, whatever its scores.
                if (tmdb && ref != null && ref !in fullRefs && wanted.add(ref)) more.add(Job(type, item.id, ref, null, rank))
                if (saved == 2) { all++; done++; continue }
                val same = if (ref != null) Ratings.sameTitle(known, type, ref, if (saved == 0) item.year else null) else null
                when {
                    same != null -> { all++; done++; reused["$pl:${type.name}:${item.id}"] = same }
                    // Given up before; asked from TMDB once more with the new name rules.
                    ref == null && d?.first == RatingsDb.Detail.RETRY_TMDB && tmdb -> { all++; ids.add(Job(type, item.id, null, item.year, rank, name = item.name, image = item.image, retry = true)) }
                    // The provider had no id, TMDB by name is still owed (kept between starts).
                    ref == null && d?.first == RatingsDb.Detail.TMDB_OWED && tmdb -> { all++; ids.add(Job(type, item.id, null, item.year, rank, name = item.name, image = item.image, retry = true, owed = true)) }
                    // A movie with no id: the provider is asked first (its details usually carry the TMDB id).
                    ref == null && type == ContentType.MOVIE && Ratings.askProvider && d == null -> { all++; toProvider.add(Job(type, item.id, null, item.year, rank, name = item.name, image = item.image)) }
                    // An old answer being asked again stays counted as ready: its scores are still shown.
                    ref != null -> { all++; if (saved == 1 && answered) done++; refs.add(Job(type, item.id, ref, item.year, rank, refresh = saved == 1 && answered)) }
                    // Asked before, no id; or (without a TMDB key) a series with no id in the list: left to its page.
                    // A film among several of its name, with no running time kept: read once more for it.
                    d != null || (type != ContentType.MOVIE && !tmdb) -> {
                        none++
                        val t2 = System.nanoTime()
                        // (Its name's films are counted for all of them at once, after this loop: one pass, not one question each.)
                        val lengthKey = if (type == ContentType.MOVIE && !minutesOffForTests && Ratings.askProvider && d?.first != RatingsDb.Detail.BAD_ID && item.id !in localKept) minutesKey(item.name, item.year) else null
                        if (lengthKey != null) minutesWanted.add(lengthKey to Job(type, item.id, null, item.year, rank, name = item.name, image = item.image, minutes = true))
                        minutesNanos += System.nanoTime() - t2
                    }
                    else -> { all++; ids.add(Job(type, item.id, null, item.year, rank, name = item.name, image = item.image)) }
                }
            }
        }
        // The links found from the clues are kept (shelf C), and what this playlist teaches is added (shelf B).
        if (fromClues.isNotEmpty()) {
            runCatching { Ratings.db.putClueMatches(pl, fromClues) }
            runCatching { Ratings.db.markLikely(pl, likely) }
            for ((t, id, r) in fromClues) Ratings.noteTmdb("$pl:$t:$id", r)
        }
        // Written again only when the number of titles that teach has changed (it was every title,
        // every time the queue was made: seconds of the TV's one writer for nothing new).
        val fillStore = Stores.open(app, "ratings_fill")
        if (fillStore.getInt("self_taught_$pl", -1) != teachers.size) {
            // (Their names are cleaned only now, when there is something new to write.)
            runCatching { Ratings.db.putLearned(teachers.map { (item, ref) -> Harvest.learned(item, ref) }, RatingsDb.CLUE_PROVIDER) }
            fillStore.edit().putInt("self_taught_$pl", teachers.size).apply()
        }
        // (Counting a million clues is for the test builds' log only.)
        val clueTotal = if (BuildConfig.GLINT_TEST) runCatching { Ratings.db.clueCounts().let { it[0] + it[1] } }.getOrDefault(0) else 0
        noteAtOnce(pl, atOnce, titlesSeen, atKept, atNumber, byPoster, byName, byMinutes)
        note("fill: clues knew ${fromClues.size} titles at once ($byPoster by poster, $byName by name, $byMinutes by running time), ${teachers.size} titles teach")
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintData", "clues: matched ${fromClues.size} at once ($byPoster by poster, $byName by name, $byMinutes by running time) of ${lists.sumOf { it?.size ?: 0 }} titles; clues known $clueTotal; taught by ${teachers.size}")
        ids.sortBy { it.rank }; refs.sortBy { it.rank }; more.sortBy { it.rank }
        // Films the other playlists matched and TMDB has not been asked everything about: their posters and
        // names are the clues this playlist needs, so they are read too, after this playlist's own.
        if (tmdb) for (r in runCatching { Ratings.db.unharvestedRefs(Harvest.VERSION) }.getOrDefault(emptyList())) {
            if (wanted.add(r)) more.add(Job(if (r.startsWith("tmdb/movie/")) ContentType.MOVIE else ContentType.SERIES, "", r, null, Long.MAX_VALUE))
        }
        detailQueue.addAll(more); detailsLeft = more.size
        Ratings.adopt(reused)
        if (reused.isNotEmpty()) note("fill: ${reused.size} titles reused answers already saved")
        toProvider.sortBy { it.rank }
        // Retried movies (given up before by their names) are asked from the provider first too.
        if (Ratings.askProvider) { val (mv, other) = ids.partition { it.type == ContentType.MOVIE && it.retry && !it.owed }; ids.clear(); ids.addAll(other); toProvider.addAll(mv.map { Job(it.type, it.id, null, it.year, it.rank, name = it.name, image = it.image) }) }
        // No MDBList (a family library, no key): the titles with a film get the library's scores, never MDBList's.
        if (!Ratings.mdbListOn) { done += refs.count { !it.refresh }; refs.clear() }
        idQueue.addAll(ids); refQueue.addAll(refs); providerQueue.addAll(toProvider); providerQueue.addAll(verify)
        val t3 = System.nanoTime()
        val sharedKeys = if (minutesWanted.isEmpty()) emptySet() else runCatching { Ratings.db.sharedNameKeys(minutesWanted.map { it.first }) }.getOrDefault(emptySet())
        val lengthJobs = minutesWanted.filter { it.first in sharedKeys }.map { it.second }.sortedBy { it.rank }
        minutesQueue.addAll(lengthJobs)
        minutesNanos += System.nanoTime() - t3
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintData", "queue: running-time part took ${minutesNanos / 1_000_000} ms")
        if (lengthJobs.isNotEmpty()) note("fill: ${lengthJobs.size} films with no number share their name with others: their running time will be read")
        if (verify.isNotEmpty()) note("fill: ${verify.size} titles matched on their name alone will be checked against the provider's own number")
        total = all; ready = done; noId = none; idsLeft = ids.size + toProvider.size; refsLeft = refs.size; quickLeft = if (tmdb) ids.size else 0
        builtFor = pl; builtAt = SystemClock.uptimeMillis()
        state = if (ids.isEmpty() && refs.isEmpty() && more.isEmpty() && toProvider.isEmpty() && verify.isEmpty()) State.DONE else State.FILLING
        note("fill: queue made, $done of $all ready, ${refs.size} with an id waiting, ${ids.size} ids to find, $none without an id, ${more.size} to complete with details")
        if (BuildConfig.DEBUG) android.util.Log.d("RatingsFill", "database (titles, works, people, genres): " + Ratings.dbCountsForTests())
    }

    /** One MDBList request: up to [BATCH] titles of one type and one id family. */
    private fun batchStep(pl: String) {
        val head = refQueue[0]
        val family = head.ref!!.substringBefore('/')
        val taken = ArrayList<Job>(BATCH)
        val it = refQueue.iterator()
        while (it.hasNext() && taken.size < BATCH) {
            val j = it.next()
            if (j.type == head.type && j.ref!!.startsWith("$family/")) { taken.add(j); it.remove() }
        }
        state = if (taken.all { it.refresh } && idQueue.isEmpty() && providerQueue.isEmpty()) State.REFRESHING else State.FILLING
        val r = Ratings.fillBatch(pl, head.type, taken.map { Triple(it.id, it.ref!!, it.year) })
        lastBatchAt = SystemClock.uptimeMillis()
        if (r.code != 200) {
            refQueue.addAll(0, taken)
            when (r.code) {
                401 -> state = State.BAD_KEY
                429 -> state = State.TOMORROW
                0 -> state = State.OFF
                else -> failed()
            }
            note("fill: group of ${taken.size} not answered (${if (r.code > 0) r.code.toString() else "no connection"})")
            return
        }
        fails = 0
        for (id in r.badIds) runCatching { Ratings.db.markBadId("$pl:${head.type.name}:$id") }
        ready += taken.count { !it.refresh } - r.badIds.size
        total -= r.badIds.size
        groupsSent++; titlesAsked += taken.size; titlesFound += r.found
        refsLeft = refQueue.size
        Ratings.announce(r.changed)
        note("fill: group of ${taken.size}: ${r.found} found")
        if (idQueue.isEmpty() && refQueue.isEmpty() && providerQueue.isEmpty()) {
            if (detailQueue.isEmpty()) state = State.DONE
            note("fill: scores done, $ready of $total ready" + if (detailQueue.isEmpty()) "" else ", ${detailQueue.size} titles' details still to add")
        }
    }

    /** One work completed from TMDB by its id: cast, director, genres, length, the story, keywords, season years. */
    private fun detailStep() {
        // At full speed with nothing playing, several films are asked at the same moment (still far
        // inside TMDB's limits); otherwise one at a time.
        val many = if (Ratings.fillFast && !playerOpen) (if (burst > FAST_DETAILS) burst.coerceAtMost(BURST_MAX) else FAST_DETAILS) else 1
        val jobs = ArrayList<Job>()
        while (jobs.size < many) {
            val j = detailQueue.removeFirstOrNull() ?: break
            if (j.ref!! !in fullRefs && jobs.none { it.ref == j.ref }) jobs.add(j)
        }
        detailsLeft = detailQueue.size
        if (jobs.isEmpty()) return
        state = if (idQueue.isEmpty() && refQueue.isEmpty() && providerQueue.isEmpty()) State.DETAILS else State.FILLING
        for (j in jobs) detailsInFlight.add(j.ref!!)
        val answers = try { unlocked {
            if (jobs.size == 1) listOf(runCatching { Tmdb.details(jobs[0].type, jobs[0].ref!!) }.getOrElse { Tmdb.Result(Tmdb.Outcome.OFFLINE) })
            else detailPool.invokeAll(jobs.map { j -> java.util.concurrent.Callable { runCatching { Tmdb.details(j.type, j.ref!!) }.getOrElse { Tmdb.Result(Tmdb.Outcome.OFFLINE) } } }).map { it.get() }
        } } finally { for (j in jobs) detailsInFlight.remove(j.ref!!) }
        var offline = false
        for ((i, job) in jobs.withIndex()) {
            val ref = job.ref!!
            val r = answers[i]
            when (r.outcome) {
                Tmdb.Outcome.OFFLINE -> { detailQueue.addFirst(job); offline = true; continue }
                Tmdb.Outcome.BLOCKED -> { detailQueue.addFirst(job); continue }
                // TMDB does not have it: marked as asked, so it is not asked on every start.
                Tmdb.Outcome.NONE -> runCatching { Ratings.db.putWorkDetail(ref, RatingsDb.Detail(RatingsDb.Detail.OK, null, null, null, null, null, 0, 0, "tmdb", full = true)) }
                Tmdb.Outcome.FOUND -> runCatching { Ratings.db.putWorkDetail(ref, r.found!!.toDetail()) }
            }
            fails = 0
            fullRefs.add(ref)
            if (++detailsAdded % 200 == 0) note("fill: details added for $detailsAdded titles, ${detailQueue.size} to go")
            // (No second pass over the whole list for the new clues: each title is looked up again
            // just before it would be asked, [knownByClue].)
        }
        detailsLeft = detailQueue.size
        if (offline) { failed(); return }
        if (detailQueue.isEmpty()) {
            note("fill: details complete, $detailsAdded titles this time")
            if (idQueue.isEmpty() && refQueue.isEmpty() && providerQueue.isEmpty()) state = State.DONE
        }
    }

    /**
     * One title asked from TMDB: its name and year, checked against the poster. Found: its id, cast,
     * director, genres, year and length are saved and it joins the next MDBList group. Not found: a
     * movie goes to the provider's queue; a series is left to its page, as before.
     */
    private fun tmdbStep(pl: String) {
        fun notRecognised(job: Job) {
            if (job.retry) {
                runCatching { Ratings.db.putDetail("$pl:${job.type.name}:${job.id}", RatingsDb.Detail(RatingsDb.Detail.NO_ID, null, null, null, null, null, 0, 0, "tmdb")) }
                total--; noId++
            } else if (job.type == ContentType.MOVIE && Ratings.askProvider) providerQueue.add(job)
            else if (job.type == ContentType.MOVIE) { total--; noId++ }
            else {
                runCatching { Ratings.db.putDetail("$pl:${job.type.name}:${job.id}", RatingsDb.Detail(RatingsDb.Detail.NO_ID, null, null, null, null, null, 0, 0, "tmdb")) }
                total--; noId++
            }
        }
        // Nothing TMDB could accept (no year, not one of its posters): straight to the provider, with
        // no request and no waiting. (One a turn took hours for a playlist of 20,000 such movies.)
        // Known from the clues by now: linked with no question. At full speed with nothing playing,
        // several names are asked at the same moment.
        val many = if (Ratings.fillFast && !playerOpen) FAST_LOOKUPS else 1
        val jobs = ArrayList<Job>()
        var passed = 0
        while (jobs.size < many && passed < 3000) {
            val job = idQueue.removeFirstOrNull() ?: break
            val name = job.name
            if (name == null) { total--; passed++; continue }
            if (!Tmdb.canTry(name, job.year, job.image)) { notRecognised(job); passed++; continue }
            if (knownByClue(pl, job)) continue
            jobs.add(job)
        }
        if (jobs.isEmpty()) { counts(); return }
        state = State.FILLING
        val startedAt = SystemClock.uptimeMillis()
        val answers = unlocked {
            if (jobs.size == 1) listOf(runCatching { Tmdb.lookup(jobs[0].type, jobs[0].name!!, jobs[0].year, jobs[0].image) }.getOrElse { Tmdb.Result(Tmdb.Outcome.OFFLINE) })
            else detailPool.invokeAll(jobs.map { j -> java.util.concurrent.Callable { runCatching { Tmdb.lookup(j.type, j.name!!, j.year, j.image) }.getOrElse { Tmdb.Result(Tmdb.Outcome.OFFLINE) } } }).map { it.get() }
        }
        var offline = false
        for ((i, job) in jobs.withIndex()) {
            val r = answers[i]
            when (r.outcome) {
                Tmdb.Outcome.OFFLINE -> { idQueue.addFirst(job); offline = true; continue }
                Tmdb.Outcome.BLOCKED -> { idQueue.addFirst(job); continue }
                Tmdb.Outcome.NONE -> {
                    if (job.type == ContentType.MOVIE && Ratings.askProvider && !job.retry) tmdbPassedOn++
                    notRecognised(job)
                }
                Tmdb.Outcome.FOUND -> {
                    val f = r.found!!
                    tmdbFound++
                    val key = "$pl:${job.type.name}:${job.id}"
                    runCatching { Ratings.db.putDetail(key, f.toDetail()); if (f.sure) Ratings.db.markSure(key) }
                    val ref = "tmdb/${if (job.type == ContentType.MOVIE) "movie" else "show"}/${f.id}"
                    askedAndKnown(job, ref)
                    if (f.full) fullRefs.add(ref)
                    Ratings.noteTmdb(key, ref)
                    gotRef(pl, job, ref, job.year ?: f.year.takeIf { it > 0 }?.toString())
                }
            }
            fails = 0
            tmdbTried++
            if (++tmdbAsked % 200 == 0) note("fill: TMDB recognised $tmdbFound of $tmdbAsked titles so far")
        }
        tmdbSpentMs += SystemClock.uptimeMillis() - startedAt
        counts()
        if (offline) failed()
    }

    private fun counts() {
        idsLeft = idQueue.size + providerQueue.size
        quickLeft = idQueue.size
        refsLeft = refQueue.size
    }

    /** A title's id is known now: the same title's saved answer is used, or it joins the next MDBList group. */
    private fun gotRef(pl: String, job: Job, ref: String, year: String?) {
        val named = Ratings.howAt("$pl:${job.type.name}:${job.id}") == Ratings.How.TMDB
        val same = Ratings.sameTitle(Ratings.freshByRefCached(), job.type, ref, year, if (named) Ratings.How.TMDB else Ratings.How.ID)
        if (same != null) {
            Ratings.adopt(mapOf("$pl:${job.type.name}:${job.id}" to same))
            Ratings.announce(setOf("${job.type.name}:${job.id}"))
            ready++
        } else {
            refQueue.add(Job(job.type, job.id, ref, year, job.rank))
        }
        // Found through the provider (an id, little else): TMDB completes it.
        if (Tmdb.hasKey && Tmdb.keyWorks && ref !in fullRefs && ref !in detailsInFlight && detailQueue.none { it.ref == ref }) {
            detailQueue.addFirst(Job(job.type, job.id, ref, null, job.rank))
            detailsLeft = detailQueue.size
        }
    }

    /**
     * Clues first, questions second: just before a title would be asked from the provider or from
     * TMDB, the library is looked at once more. Learned meanwhile (another film's posters and names
     * came in): it is linked with no question.
     */
    private fun knownByClue(pl: String, job: Job): Boolean {
        val (ref, how) = Harvest.lookup(job.type, job.name, job.year, job.image) ?: return false
        runCatching { Ratings.db.putClueMatches(pl, listOf(Triple(job.type.name, job.id, ref))) }
        if (how != "poster" && how != "name and year") runCatching { Ratings.db.markLikely(pl, listOf(job.type.name to job.id)) }
        Ratings.noteTmdb("$pl:${job.type.name}:${job.id}", ref)
        gotRef(pl, job, ref, job.year)
        if (++clueLate % 200 == 0) note("fill: $clueLate titles known from the clues just before they were asked")
        return true
    }

    /**
     * A question was needed for this title. Was its film in the library already (read whole, with
     * its posters and names)? Then the clues should have known it and did not: counted, with why,
     * so the free matching between playlists is measured and not assumed (owner, 2026-11-20).
     */
    private fun askedAndKnown(job: Job, ref: String) {
        asked++
        if (ref in knownFilms) {
            missed++
            val file = Harvest.posterFileOf(job.image)
            // Its film is read once more with the posters of every language, first in line; later the
            // count says how many of the missed posters the library then holds.
            if (file != null && missedPosters.size < 2000) {
                missedPosters.add(file to ref)
                if (ref !in fullRefs && detailQueue.none { it.ref == ref }) detailQueue.addFirst(Job(job.type, "", ref, null, 0L))
            }
            val year = job.year != null || (job.name?.let { Versions.cleaned(it, null).second } != null)
            when {
                file != null -> missTmdbPoster++      // one of TMDB's files, but not one the library holds for this film
                year -> missNameYear++                // its own poster, a name with a year: the name did not match
                else -> missNoYear++                  // its own poster and no year: the rules do not decide on a name alone
            }
        }
        if (asked % 50 == 0 && BuildConfig.GLINT_TEST) {
            val held = missedPosters.count { (f, r) -> runCatching { Ratings.db.posterClue(f) }.getOrNull() == r }
            android.util.Log.i("GlintData",
                "missed: of $asked titles a question identified, $missed were films the library already had " +
                    "($missTmdbPoster with a TMDB poster file, $missNameYear own poster with a year, $missNoYear own poster and no year)" +
                    "; of ${missedPosters.size} missed posters the library now holds $held")
        }
    }

    /** Films the worker is reading from TMDB this moment (taken from the queue, not answered yet). */
    private val detailsInFlight = HashSet<String>()
    private var sameAsProvider = 0; private var correctedByProvider = 0; private var providerSilent = 0

    /**
     * The safety net. A title matched on its name alone, and now the provider's own film number
     * for it: the same film (confirmed), another film (the provider's is taken: of the two, a name
     * alone is the weaker), or no number (it stays, and is not asked again). The matches made by a
     * poster or by a name with its year are never put through this: there the provider's number
     * was the one at fault more often than the match (bench, 2026-11-20).
     */
    private fun checked(pl: String, job: Job, tmdb: String?, released: String?) {
        val key = "$pl:${job.type.name}:${job.id}"
        val theirs = tmdb?.let { "tmdb/movie/$it" }
        when {
            theirs == null -> { providerSilent++; runCatching { Ratings.db.markChecked(key) } }
            theirs == job.ref -> { sameAsProvider++; runCatching { Ratings.db.markSure(key) } }
            else -> {
                correctedByProvider++
                // The question for its scores under the film it is not goes first (it would write that
                // film's scores over the correction); the title was counted when the queue was made, so
                // the new question is a "being asked again" one and is not counted twice.
                refQueue.removeAll { it.type == job.type && it.id == job.id }
                Ratings.correctRef(key, theirs)
                Ratings.announce(setOf("${job.type.name}:${job.id}"))
                val year = released?.let { Regex("(19|20)[0-9]{2}").find(it)?.value }
                refQueue.add(Job(job.type, job.id, theirs, job.year ?: year, job.rank, refresh = true))
                if (Tmdb.hasKey && Tmdb.keyWorks && theirs !in fullRefs && theirs !in detailsInFlight && detailQueue.none { it.ref == theirs }) {
                    detailQueue.addFirst(Job(job.type, job.id, theirs, null, job.rank))
                    detailsLeft = detailQueue.size
                }
            }
        }
        val n = sameAsProvider + correctedByProvider + providerSilent
        if (n % 100 == 0) {
            note("fill: of $n titles matched on their name alone and checked, the provider's number agreed for $sameAsProvider, corrected $correctedByProvider, had none for $providerSilent")
            if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintData", "checked: of $n name-alone matches the provider agreed for $sameAsProvider, corrected $correctedByProvider, had no number for $providerSilent")
        }
    }

    private class Taken(val pl: String, val job: Job, val api: XtreamApi, val made: Int)

    /** The provider's lane has taken a title and not recorded its answer yet: the fill is not done. */
    @Volatile private var providerBusy = false
    /** The provider's own pauses: a provider that fails does not hold TMDB and MDBList back. */
    @Volatile private var providerRetryAt = 0L
    private var providerFails = 0

    /** The provider's lane: the same rests as the worker's, and its own clock. */
    private fun providerTick() {
        val background = foreground == 0
        if (background && !idleRun) return
        if (!Ratings.fillOn || !Ratings.askProvider) return
        if (background && !Ratings.fillWhenIdle) return
        if (libraryApplying) return
        val now = SystemClock.uptimeMillis()
        val fast = Ratings.fillFast
        if (!background && now - Diag.lastKeyAt < (if (fast) 2_000L else IDLE_AFTER_KEY_MS)) return
        if (playerOpen) {
            if (!Ratings.fillDuringPlayback && (playing || buffering)) return
            if (buffering || (playing && now - steadySince < STEADY_MS)) return
        }
        if (stopped || now < retryAt || now < providerRetryAt || stale) return
        // One question every 0.5 s at full speed, every 1.2 s when nobody is at the remote, every 5 s
        // otherwise, every 30 s while something plays: never faster, whatever the other lane does.
        val resting = fast || background || now - Diag.lastKeyAt > 120_000L
        val gap = if (playing) PLAYING_STEP_MS else if (fast) PROVIDER_FAST_STEP_MS else if (resting) PROVIDER_IDLE_STEP_MS else IDLE_STEP_MS
        if (now - lastProviderAt < gap) return
        providerStep()
    }

    /** One provider request: a movie's details, for its id; what else it says is kept too. */
    private fun providerStep() {
        val r = work.readLock(); r.lock()
        try {
            val t: Taken
            gate.lock()
            try {
                if (stale) return
                val pl = builtFor ?: return
                if (pl != Prefs(app).activeId) return
                // The burst (test builds): reading the known films comes first.
                if (burst > FAST_DETAILS && Ratings.fillFast && detailQueue.isNotEmpty() && Tmdb.usable) return
                // Without TMDB, the titles with no id are asked from the provider too.
                // (Without a TMDB key that works: not while TMDB only asked for a pause.)
                providerBusy = true
                val job = providerQueue.removeFirstOrNull() ?: (if (!(Tmdb.hasKey && Tmdb.keyWorks)) idQueue.removeFirstOrNull() else null)
                    ?: (if (minutesAllowed()) nextMinutesJob(pl) else null) ?: return
                lastProviderAt = SystemClock.uptimeMillis()
                // Without TMDB, a series with no id is left to its page.
                if (job.type != ContentType.MOVIE) { total--; noId++; counts(); return }
                if (!job.verify && !job.minutes && knownByClue(pl, job)) { counts(); return }
                val api = Session.api(app) ?: run { providerQueue.addFirst(job); return }
                if (!job.minutes) state = State.FILLING
                providerAsked++
                t = Taken(pl, job, api, made)
            } finally { gate.unlock() }
            val job = t.job; val pl = t.pl
            var noAnswer = false
            val info = try {
                // Background work: it waits for the screen at the provider's door (ProviderGate).
                kotlinx.coroutines.runBlocking(ProviderGate.Background) { t.api.vodInfo(job.id) }
            } catch (e: IOException) {
                if (e.message != "No details available") noAnswer = true
                null
            } catch (e: Exception) {
                // Anything else is no answer either: never "the provider has no number".
                noAnswer = true
                null
            }
            gate.lock()
            try {
                // A new queue was made meanwhile: it holds this title again.
                if (stale || made != t.made) return
                if (noAnswer && job.minutes) {
                    // Only the minutes read stops after five failures in a row (until the next start); the lane's
                    // own pause below still applies.
                    if (++minutesFails >= 5 && !minutesStopped) { minutesStopped = true; note("fill: minutes read stopped after 5 provider failures in a row (until the next start)") }
                }
                if (noAnswer) {
                    // The provider's own pause (30 s, then longer, at most 5 min). The title goes to the back
                    // of its queue, and after three tries is left for the next queue: one title the provider
                    // always fails on no longer holds every other one back (code check, 2026-11-20).
                    providerFails++
                    providerRetryAt = SystemClock.uptimeMillis() + (30_000L * providerFails).coerceAtMost(300_000L)
                    if (++job.tries < 3) providerQueue.addLast(job)
                    // For the diagnostics report: said at the first, then now and then (counts only).
                    if (providerFails == 1 || providerFails % 10 == 0) note("fill: the provider gave no answer ($providerFails in a row), its lane rests ${(providerRetryAt - SystemClock.uptimeMillis()) / 1000} s; TMDB and the scores carry on")
                    counts()
                    return
                }
                providerFails = 0
                if (job.verify) { checked(pl, job, info?.tmdb, info?.releaseDate); counts(); return }
                if (job.minutes) { minutesAnswer(pl, job, info); counts(); return }
                val key = "$pl:${job.type.name}:${job.id}"
                val year = info?.releaseDate?.let { Regex("(19|20)[0-9]{2}").find(it)?.value }
                val has = info?.tmdb != null || info?.imdb != null
                val original = info?.originalName?.trim()?.takeIf { o -> o.isNotEmpty() && o.count { it in 'A'..'Z' || it in 'a'..'z' } >= 3 }
                // No id from the provider and TMDB not asked by name yet: that question is owed, and kept.
                val owes = !has && !job.retry && Tmdb.hasKey && Tmdb.keyWorks && (original != null || job.name != null)
                runCatching {
                    Ratings.db.putDetail(key, RatingsDb.Detail(if (has) RatingsDb.Detail.OK else if (owes) RatingsDb.Detail.TMDB_OWED else RatingsDb.Detail.NO_ID, info?.tmdb, info?.imdb,
                        info?.cast?.take(600), info?.director?.take(200), info?.genre?.take(200), year?.toIntOrNull() ?: 0, minutes(info?.duration), "provider"))
                }
                val ref = info?.tmdb?.let { "tmdb/movie/$it" } ?: info?.imdb?.let { "imdb/movie/$it" }
                // No number: the running time in this same answer may tell its name's films apart (no new question).
                val byTime = if (ref == null) pickedByMinutes(job.type, job.name, job.year ?: year, minutes(info?.duration)) else null
                if (BuildConfig.GLINT_TEST && !job.verify) android.util.Log.i("GlintData", "provider read: number ${if (ref != null) "yes" else "no"}, running time ${if (minutes(info?.duration) > 0) "yes" else "no"}, pick ${if (byTime != null) "yes" else "no"}")
                when {
                    ref != null -> { askedAndKnown(job, ref); gotRef(pl, job, ref, job.year ?: year) }
                    byTime != null -> {
                        runCatching { Ratings.db.putClueMatches(pl, listOf(Triple(job.type.name, job.id, byTime))) }
                        Ratings.noteTmdb(key, byTime)
                        gotRef(pl, job, byTime, job.year ?: year)
                        if (++pickedByTime % 50 == 1) note("fill: $pickedByTime titles told apart from others of their name by the provider's running time")
                        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintData", "running time: picked a film for a title with no number ($pickedByTime so far)")
                    }
                    // Not asked from TMDB by name yet: now it is (by the provider's original name when it has one).
                    !job.retry && Tmdb.hasKey && Tmdb.keyWorks && (original != null || job.name != null) ->
                        idQueue.add(Job(job.type, job.id, null, job.year ?: year, job.rank, name = original ?: job.name, image = job.image, retry = true, owed = true))
                    else -> { total--; noId++ }
                }
                counts()
            } finally { gate.unlock() }
        } finally { providerBusy = false; r.unlock() }
    }

    private var pickedByTime = 0

    /** The minutes read may ask now: the rules above. (Under [gate].) */
    private fun minutesAllowed(): Boolean {
        if (minutesStopped || minutesQueue.isEmpty()) return false
        // Only while Glint is on screen (never in the screen-off runs).
        if (foreground == 0) return false
        if (SystemClock.uptimeMillis() - builtAt < MINUTES_AFTER_START_MS) return false
        val lib = LibraryJob.state.step
        if (lib == LibraryJob.Step.DOWNLOADING || lib == LibraryJob.Step.TAKING_IN) return false
        if (XtreamApi.refreshingLists()) return false
        if (minutesDay < 0) { val sp = Stores.open(app, "ratings_fill"); minutesDay = sp.getLong("minutes_day", 0L); minutesToday = sp.getInt("minutes_today", 0) }
        val day = System.currentTimeMillis() / 86_400_000L
        if (minutesDay != day) { minutesDay = day; minutesToday = 0 }
        return minutesToday < MINUTES_A_DAY
    }

    // The day's count of minutes reads (loaded once, saved when it changes).
    private var minutesDay = -1L
    private var minutesToday = 0

    /** The next minutes job whose title has no film yet (one linked meanwhile costs no read). (Under [gate].) */
    private fun nextMinutesJob(pl: String): Job? {
        while (true) {
            val job = minutesQueue.removeFirstOrNull() ?: return null
            if (runCatching { Ratings.db.refOf("$pl:${job.type.name}:${job.id}") }.getOrNull() == null) return job
        }
    }

    /** Several films of this name in the library (the minutes read is only for those). */
    /** The name key a minutes read would look up (no year in the name: a year decides first), or null. */
    private fun minutesKey(name: String?, year: String?): String? {
        if (name == null) return null
        val (clean, written) = Versions.cleaned(name, year)
        if (written != null || year?.let { YEAR_IN.containsMatchIn(it) } == true) return null
        return Harvest.nameKey("MOVIE", clean)
    }

    private val YEAR_IN = Regex("(19|20)[0-9]{2}")

    /** A minutes-read answer: the running time kept (or -1), the pick tried; a film number in it is taken too. */
    private fun minutesAnswer(pl: String, job: Job, info: VodInfo?) {
        val key = "$pl:${job.type.name}:${job.id}"
        minutesFails = 0
        minutesToday++
        Stores.open(app, "ratings_fill").edit().putLong("minutes_day", minutesDay).putInt("minutes_today", minutesToday).apply()
        minutesRead++
        val m = minutes(info?.duration)
        runCatching { Ratings.db.putLocalMinutes(key, m) }
        val year = info?.releaseDate?.let { Regex("(19|20)[0-9]{2}").find(it)?.value }
        val numbered = info?.tmdb?.let { "tmdb/movie/$it" }
        val ref = numbered ?: pickedByMinutes(job.type, job.name, job.year ?: year, m)
        if (ref != null) {
            runCatching { Ratings.db.putClueMatches(pl, listOf(Triple(job.type.name, job.id, ref))) }
            Ratings.noteTmdb(key, ref)
            gotRef(pl, job, ref, job.year ?: year)
            if (numbered == null) pickedByTime++
        }
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintData", "minutes read: time ${if (m > 0) "yes" else "no"}, number ${if (numbered != null) "yes" else "no"}, pick ${if (ref != null && numbered == null) "yes" else "no"}")
        if (minutesRead % 100 == 0) note("fill: minutes read $minutesRead, $pickedByTime told apart by running time, ${minutesQueue.size} left")
    }

    /** [Harvest.pickByMinutes] against the library as it is now (the clues and the films' lengths). */
    private fun pickedByMinutes(type: ContentType, name: String?, year: String?, minutes: Int): String? =
        if (type != ContentType.MOVIE || minutes <= 0) null else runCatching {
            Harvest.pickByMinutes(type, name, year, minutes,
                { k -> runCatching { Ratings.db.nameClues(k) }.getOrDefault(emptyList()) },
                { r -> runCatching { Ratings.db.workMinutes(r) }.getOrDefault(0) })
        }.getOrNull()

    /**
     * The title page read a film's details (its one question on opening): when the film has no match yet,
     * its running time may tell its name's films apart. Linked like a clue (kept, never taught on), its
     * scores and TMDB details follow in the lanes. Returns the film, or null. Off the screen's thread.
     */
    fun linkByMinutesOnPage(item: StreamItem, duration: String?): String? {
        if (item.type != ContentType.MOVIE) return null
        val pl = Prefs(app).activeId ?: return null
        val key = "$pl:${item.type.name}:${item.id}"
        if (runCatching { Ratings.db.refOf(key) }.getOrNull() != null) return null
        val ref = pickedByMinutes(item.type, item.name, item.year, minutes(duration)) ?: return null
        runCatching { Ratings.db.putClueMatches(pl, listOf(Triple(item.type.name, item.id, ref))) }
        Ratings.noteTmdb(key, ref)
        gate.lock()
        try {
            if (builtFor == pl) gotRef(pl, Job(item.type, item.id, null, item.year, 0L, name = item.name, image = item.image), ref, item.year)
        } finally { gate.unlock() }
        note("fill: a title page told a film apart from others of its name by the provider's running time")
        return ref
    }

    /** "01:45:00", "105 min", "105" -> 105; 0 when unknown. */
    private fun minutes(text: String?): Int {
        val t = text?.trim().orEmpty()
        if (t.isEmpty()) return 0
        val p = t.split(':').mapNotNull { it.trim().toIntOrNull() }
        return when {
            t.contains(':') && p.size == 3 -> p[0] * 60 + p[1]
            t.contains(':') && p.size == 2 -> p[0] * 60 + p[1]
            else -> Regex("\\d+").find(t)?.value?.toIntOrNull()?.takeIf { it < 1000 } ?: 0
        }
    }

    /** The TV has a working internet connection now. */
    private fun online(): Boolean = runCatching {
        val cm = app.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        if (android.os.Build.VERSION.SDK_INT >= 23) cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        else @Suppress("DEPRECATION") (cm.activeNetworkInfo?.isConnected == true)
    }.getOrDefault(false)

    /** Counts only: never ids, titles, the key or addresses. */
    /**
     * y20 (owner, 4 Dec): the "at once" count, for the problem report (Diag's summary) and the borrowed-playlist day:
     * the first look at a playlist is kept as it was, the latest one beside it.
     */
    private fun noteAtOnce(pl: String, atOnce: Int, titles: Int, kept: Int, number: Int, poster: Int, name: Int, minutes: Int) {
        if (titles == 0) return
        val pct = atOnce * 100 / titles
        val line = "$atOnce of $titles titles ($pct%): $kept kept, $number by the provider's number, $poster by poster, $name by name, $minutes by running time"
        val store = Stores.open(app, "ratings_fill")
        val e = store.edit().putString("at_once_last_$pl", line)
        // Only a real first look (almost nothing kept from before): a playlist filled long ago would read as all "kept".
        if (!store.contains("at_once_first_$pl") && kept * 20 < titles) e.putString("at_once_first_$pl", "$line · ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).format(java.util.Date())}")
        e.apply()
        note("fill: at once $line")
    }

    /** For Diag's summary: the first and the latest "at once" count of [pl], or null before the first fill. */
    fun atOnceLines(pl: String): Pair<String?, String?> {
        val store = Stores.open(app, "ratings_fill")
        return store.getString("at_once_first_$pl", null) to store.getString("at_once_last_$pl", null)
    }

    private fun note(text: String) {
        Diag.log("ratings", text)
        if (BuildConfig.DEBUG) android.util.Log.d("RatingsFill", text)
        // Test builds: the queue's counts and the provider lane's own notes (counts only, never titles).
        else if (BuildConfig.GLINT_TEST && (text.startsWith("fill: queue made") || text.contains("provider") || text.contains("running time"))) android.util.Log.i("GlintData", text)
    }

    /**
     * A request failed: wait 30 s, then 2 min, then 10 min; after that, until the app starts again.
     * With no internet at all (the TV's report, 2026-11-13: the connection dropped at 04:02 with the
     * screen off and filling stood still until noon), it keeps checking every 20 minutes instead:
     * nothing reaches the services while offline, so the daily allowance is not used.
     */
    private fun failed() {
        fails++
        if (fails > RETRY_MS.size && !online()) {
            retryAt = SystemClock.uptimeMillis() + 20 * 60_000L
            state = State.OFFLINE
            if (fails == RETRY_MS.size + 1) note("fill: no internet, checking again every 20 min")
            return
        }
        if (fails > RETRY_MS.size) { stopped = true; stoppedAt = SystemClock.uptimeMillis(); state = State.STOPPED; return }
        retryAt = SystemClock.uptimeMillis() + RETRY_MS[fails - 1]
        state = State.OFFLINE
    }
}

/** Which title the fill asks for first: the smaller number. */
internal object FillOrder {
    /** On screen, then on Home, then in a category the user opens, then the rest; newest first inside each group (Home's "recently added" rows come from there). */
    fun rank(onScreen: Boolean, onHome: Boolean, openedCategory: Boolean, added: Long): Long {
        val tier = when { onScreen -> 0L; onHome -> 1L; openedCategory -> 2L; else -> 3L }
        return tier * 100_000_000_000L + (99_999_999_999L - added.coerceIn(0, 99_999_999_999L))
    }
}
